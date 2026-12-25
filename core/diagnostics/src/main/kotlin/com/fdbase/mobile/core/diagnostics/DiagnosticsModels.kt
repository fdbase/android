package com.fdbase.mobile.core.diagnostics

import com.fdbase.mobile.core.common.AppResult
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DiagnosticsPreferencesSnapshot(
    @SerialName("install_id")
    val installId: String,
    @SerialName("crash_reporting_enabled")
    val crashReportingEnabled: Boolean = true,
    @SerialName("telemetry_enabled")
    val telemetryEnabled: Boolean = true,
    @SerialName("ingest_base_url")
    val ingestBaseUrl: String = DEFAULT_INGEST_BASE_URL,
    @SerialName("last_telemetry_sent_at_epoch_ms")
    val lastTelemetrySentAtEpochMs: Long? = null,
) {
    companion object {
        const val DEFAULT_INGEST_BASE_URL = "https://ingest.fdbase.com"
    }
}

@Serializable
data class PendingCrashReport(
    val id: String,
    @SerialName("occurred_at")
    val occurredAtIso8601: String,
    val platform: String = "android",
    @SerialName("app_version")
    val appVersion: String,
    @SerialName("os_version")
    val osVersion: String,
    val kind: String,
    val summary: String,
    @SerialName("redacted_payload_json")
    val redactedPayloadJson: String,
)

enum class FeedbackCategory(
    val wireValue: String,
    val displayName: String,
) {
    BUG("bug", "问题反馈"),
    FEATURE("feature", "功能建议"),
    PERFORMANCE("performance", "体验卡顿"),
    OTHER("other", "其他"),
}

data class FeedbackSubmission(
    val category: FeedbackCategory,
    val description: String,
    val contact: String? = null,
    val includeDiagnostics: Boolean = true,
    val diagnosticsSummary: String? = null,
)

@Serializable
data class FeedbackTicketReceipt(
    @SerialName("ticket_code")
    val ticketCode: String,
    @SerialName("received_at")
    val receivedAt: String? = null,
)

@Serializable
data class DiagnosticsWireCrashPayload(
    @SerialName("schema_version")
    val schemaVersion: String = "v1",
    @SerialName("install_id")
    val installId: String,
    @SerialName("report_id")
    val reportId: String,
    val platform: String = "android",
    @SerialName("app_version")
    val appVersion: String,
    @SerialName("os_version")
    val osVersion: String,
    val kind: String,
    @SerialName("occurred_at")
    val occurredAt: String,
    val summary: String,
    @SerialName("payload_json")
    val payloadJson: String,
    @SerialName("user_note")
    val userNote: String? = null,
)

@Serializable
data class DiagnosticsWireFeedbackPayload(
    @SerialName("schema_version")
    val schemaVersion: String = "v1",
    @SerialName("install_id")
    val installId: String,
    val platform: String = "android",
    @SerialName("app_version")
    val appVersion: String,
    @SerialName("os_version")
    val osVersion: String,
    val category: String,
    val description: String,
    val contact: String? = null,
    @SerialName("diagnostics_summary")
    val diagnosticsSummary: String? = null,
)

@Serializable
data class DiagnosticsWireTelemetryPayload(
    @SerialName("schema_version")
    val schemaVersion: String = "v1",
    @SerialName("install_id")
    val installId: String,
    val platform: String = "android",
    @SerialName("app_version")
    val appVersion: String,
    @SerialName("os_version")
    val osVersion: String,
    @SerialName("sent_at")
    val sentAt: String,
)

interface DiagnosticsService {
    suspend fun loadPreferences(): DiagnosticsPreferencesSnapshot
    suspend fun setCrashReportingEnabled(enabled: Boolean): DiagnosticsPreferencesSnapshot
    suspend fun setTelemetryEnabled(enabled: Boolean): DiagnosticsPreferencesSnapshot
    suspend fun setOnboardingConsent(enabled: Boolean): DiagnosticsPreferencesSnapshot
    suspend fun resetInstallId(): DiagnosticsPreferencesSnapshot
    suspend fun listPendingCrashes(): List<PendingCrashReport>
    suspend fun sendPendingCrash(id: String, userNote: String? = null): AppResult<Unit>
    suspend fun discardPendingCrash(id: String)
    suspend fun submitFeedback(submission: FeedbackSubmission): AppResult<FeedbackTicketReceipt>
    suspend fun sendTelemetryIfDue(appVersion: String, osVersion: String): Boolean
}
