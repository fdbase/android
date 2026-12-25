package com.fdbase.mobile.core.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.DefaultAppDispatchers
import com.fdbase.mobile.core.common.ErrorCause
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.common.HumanErrorPresenter
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Pure-native OkHttp L2 Wire v1 diagnostics, feedback, and 24h-throttled telemetry client
 * with hard offline circuit-breaker (`ADR-0009`).
 */
class DiagnosticsClient(
    private val preferences: DiagnosticsPreferences,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val isOnlineProvider: () -> Boolean = { true },
    private val dispatchers: AppDispatchers = DefaultAppDispatchers(),
    private val appVersion: String = "0.1.0",
    private val osVersion: String = "Android",
    private val nowIsoProvider: () -> String = { Instant.now().toString() },
) : DiagnosticsService {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    override suspend fun loadPreferences(): DiagnosticsPreferencesSnapshot =
        withContext(dispatchers.io) { preferences.load() }

    override suspend fun setCrashReportingEnabled(enabled: Boolean): DiagnosticsPreferencesSnapshot =
        withContext(dispatchers.io) { preferences.setCrashReportingEnabled(enabled) }

    override suspend fun setTelemetryEnabled(enabled: Boolean): DiagnosticsPreferencesSnapshot =
        withContext(dispatchers.io) { preferences.setTelemetryEnabled(enabled) }

    override suspend fun setOnboardingConsent(enabled: Boolean): DiagnosticsPreferencesSnapshot =
        withContext(dispatchers.io) { preferences.setOnboardingConsent(enabled) }

    override suspend fun resetInstallId(): DiagnosticsPreferencesSnapshot =
        withContext(dispatchers.io) { preferences.resetInstallId() }

    override suspend fun listPendingCrashes(): List<PendingCrashReport> =
        withContext(dispatchers.io) { preferences.listPendingCrashes() }

    override suspend fun discardPendingCrash(id: String) {
        withContext(dispatchers.io) { preferences.removePendingCrash(id) }
    }

    override suspend fun sendPendingCrash(id: String, userNote: String?): AppResult<Unit> =
        withContext(dispatchers.io) {
            if (!isOnlineProvider()) {
                return@withContext AppResult.Failure(offlineHumanError())
            }
            val report = preferences.readPendingCrash(id) ?: return@withContext AppResult.Success(Unit)
            val prefs = preferences.load()
            val cleanedNote = userNote?.trim()?.takeIf { it.isNotEmpty() }?.let(DiagnosticsRedactor::redact)

            val wirePayload = DiagnosticsWireCrashPayload(
                installId = prefs.installId,
                reportId = report.id,
                platform = report.platform,
                appVersion = report.appVersion,
                osVersion = report.osVersion,
                kind = report.kind,
                occurredAt = report.occurredAtIso8601,
                summary = DiagnosticsRedactor.redact(report.summary),
                payloadJson = DiagnosticsRedactor.redact(report.redactedPayloadJson),
                userNote = cleanedNote,
            )

            val request = buildWireRequest(
                baseUrl = prefs.ingestBaseUrl,
                path = "/v1/crashes",
                payloadJson = json.encodeToString(wirePayload),
            )
            when (val res = executeRequest(request)) {
                is AppResult.Success -> {
                    preferences.removePendingCrash(id)
                    AppResult.Success(Unit)
                }
                is AppResult.Failure -> res
            }
        }

    override suspend fun submitFeedback(submission: FeedbackSubmission): AppResult<FeedbackTicketReceipt> =
        withContext(dispatchers.io) {
            if (!isOnlineProvider()) {
                return@withContext AppResult.Failure(offlineHumanError())
            }
            val trimmedDesc = submission.description.trim()
            if (trimmedDesc.isEmpty()) {
                return@withContext AppResult.Failure(
                    HumanError(
                        title = "请填写问题描述",
                        message = "简要描述您遇到的问题或建议后再提交。",
                        recoveryAction = ErrorRecoveryAction.FIX_INPUT,
                        diagnostic = "empty_feedback_description",
                    ),
                )
            }

            val prefs = preferences.load()
            val wirePayload = DiagnosticsWireFeedbackPayload(
                installId = prefs.installId,
                platform = "android",
                appVersion = appVersion,
                osVersion = DiagnosticsRedactor.redact(osVersion),
                category = submission.category.wireValue,
                description = DiagnosticsRedactor.redact(trimmedDesc),
                contact = submission.contact?.trim()?.takeIf { it.isNotEmpty() }?.let(DiagnosticsRedactor::redact),
                diagnosticsSummary = if (submission.includeDiagnostics) {
                    submission.diagnosticsSummary?.trim()?.takeIf { it.isNotEmpty() }?.let(DiagnosticsRedactor::redact)
                } else {
                    null
                },
            )

            val request = buildWireRequest(
                baseUrl = prefs.ingestBaseUrl,
                path = "/v1/feedback",
                payloadJson = json.encodeToString(wirePayload),
            )
            when (val res = executeRequest(request)) {
                is AppResult.Success -> {
                    val receipt = runCatching {
                        json.decodeFromString<FeedbackTicketReceipt>(res.value)
                    }.getOrNull()?.takeIf { it.ticketCode.isNotBlank() }
                        ?: FeedbackTicketReceipt(ticketCode = "FDB-${UUID.randomUUID().toString().take(8).uppercase()}")
                    AppResult.Success(receipt)
                }
                is AppResult.Failure -> res
            }
        }

    override suspend fun sendTelemetryIfDue(appVersion: String, osVersion: String): Boolean =
        withContext(dispatchers.io) {
            if (!isOnlineProvider()) return@withContext false
            if (!preferences.shouldSendTelemetryNow()) return@withContext false
            val prefs = preferences.load()
            if (!prefs.telemetryEnabled) return@withContext false

            val wirePayload = DiagnosticsWireTelemetryPayload(
                installId = prefs.installId,
                platform = "android",
                appVersion = appVersion,
                osVersion = DiagnosticsRedactor.redact(osVersion),
                sentAt = nowIsoProvider(),
            )
            val request = buildWireRequest(
                baseUrl = prefs.ingestBaseUrl,
                path = "/v1/telemetry",
                payloadJson = json.encodeToString(wirePayload),
            )
            when (executeRequest(request)) {
                is AppResult.Success -> {
                    preferences.markTelemetrySent()
                    true
                }
                is AppResult.Failure -> false
            }
        }

    fun buildWireRequest(
        baseUrl: String,
        path: String,
        payloadJson: String,
    ): Request {
        val cleanBase = baseUrl.trim().trimEnd('/')
        return Request.Builder()
            .url("$cleanBase$path")
            .header("Accept", "application/json")
            .header("X-FDB-Wire-Version", "v1")
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun executeRequest(request: Request): AppResult<String> = runCatching {
        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body.string()
            if (response.isSuccessful) {
                AppResult.Success(bodyStr)
            } else {
                AppResult.Failure(HumanErrorPresenter.present(ErrorCause.HttpStatus(response.code)))
            }
        }
    }.getOrElse { throwable ->
        AppResult.Failure(HumanErrorPresenter.present(ErrorCause.Unexpected(throwable)))
    }

    private fun offlineHumanError(): HumanError = HumanError(
        title = "当前处于离线状态",
        message = "请连接网络后再发送报告或反馈，您的内容已安全保留。",
        recoveryAction = ErrorRecoveryAction.CHECK_NETWORK,
        diagnostic = "offline_circuit_breaker",
    )

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        fun isDeviceOnline(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }
}
