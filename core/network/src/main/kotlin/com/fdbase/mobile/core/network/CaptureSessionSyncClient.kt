package com.fdbase.mobile.core.network

import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.model.CaptureAudioSegmentInfo
import com.fdbase.mobile.core.model.CaptureSessionInfo
import com.fdbase.mobile.core.model.PromotedMeetingInfo
import com.fdbase.mobile.core.security.CredentialVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Layer 6 Step 2 Control Plane synchronization client for cross-device meeting capture sessions
 * and explicit `personal-*` promotion gate.
 */
interface CaptureSessionSyncClient {
    suspend fun createCaptureSession(
        endpoint: ServerEndpoint,
        request: CreateCaptureSessionRequest,
    ): AppResult<CaptureSessionInfo>

    suspend fun uploadCaptureSegment(
        endpoint: ServerEndpoint,
        sessionId: String,
        request: UploadCaptureSegmentRequest,
        idempotencyKey: String? = null,
    ): AppResult<CaptureAudioSegmentInfo>

    suspend fun finalizeCaptureSession(
        endpoint: ServerEndpoint,
        sessionId: String,
        request: FinalizeCaptureSessionRequest = FinalizeCaptureSessionRequest(),
    ): AppResult<CaptureSessionInfo>

    suspend fun fetchCaptureSession(
        endpoint: ServerEndpoint,
        sessionId: String,
    ): AppResult<CaptureSessionInfo>

    suspend fun promoteMeeting(
        endpoint: ServerEndpoint,
        meetingId: String,
        request: PromoteMeetingRequest,
        idempotencyKey: String? = null,
    ): AppResult<PromotedMeetingInfo>
}

/**
 * Reflection-free OkHttp 5 + Kotlinx Serialization implementation of [CaptureSessionSyncClient].
 *
 * Reads Bearer token / Session Cookie solely from hardware-backed [CredentialVault] and translates
 * all HTTP/RFC 9457/network failures through [NetworkErrorMapper] into L0-safe `HumanError`.
 */
class OkHttpCaptureSessionSyncClient(
    private val httpClient: OkHttpClient,
    private val credentialVault: CredentialVault,
    private val json: Json = FdbNetworkJson.instance,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val errorLocale: ErrorLocale = ErrorLocale.ZH,
) : CaptureSessionSyncClient {

    constructor(
        httpClient: OkHttpClient,
        credentialVault: CredentialVault,
        dispatchers: AppDispatchers,
        json: Json = FdbNetworkJson.instance,
        errorLocale: ErrorLocale = ErrorLocale.ZH,
    ) : this(
        httpClient = httpClient,
        credentialVault = credentialVault,
        json = json,
        ioDispatcher = dispatchers.io,
        errorLocale = errorLocale,
    )

    override suspend fun createCaptureSession(
        endpoint: ServerEndpoint,
        request: CreateCaptureSessionRequest,
    ): AppResult<CaptureSessionInfo> =
        executeAuthenticatedJson(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "meetings", "capture-sessions"),
            method = "POST",
            bodyJson = json.encodeToString(CreateCaptureSessionRequest.serializer(), request),
            responseSerializer = CaptureSessionInfo.serializer(),
        )

    override suspend fun uploadCaptureSegment(
        endpoint: ServerEndpoint,
        sessionId: String,
        request: UploadCaptureSegmentRequest,
        idempotencyKey: String?,
    ): AppResult<CaptureAudioSegmentInfo> {
        val cleanId = sessionId.trim()
        require(cleanId.isNotEmpty()) { "sessionId must not be blank" }
        val headers = buildMap {
            idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }?.let { put("Idempotency-Key", it) }
        }
        return executeAuthenticatedJson(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "meetings", "capture-sessions", cleanId, "segments"),
            method = "POST",
            bodyJson = json.encodeToString(UploadCaptureSegmentRequest.serializer(), request),
            extraHeaders = headers,
            responseSerializer = CaptureAudioSegmentInfo.serializer(),
        )
    }

    override suspend fun finalizeCaptureSession(
        endpoint: ServerEndpoint,
        sessionId: String,
        request: FinalizeCaptureSessionRequest,
    ): AppResult<CaptureSessionInfo> {
        val cleanId = sessionId.trim()
        require(cleanId.isNotEmpty()) { "sessionId must not be blank" }
        return executeAuthenticatedJson(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "meetings", "capture-sessions", cleanId, "finalize"),
            method = "POST",
            bodyJson = json.encodeToString(FinalizeCaptureSessionRequest.serializer(), request),
            responseSerializer = CaptureSessionInfo.serializer(),
        )
    }

    override suspend fun fetchCaptureSession(
        endpoint: ServerEndpoint,
        sessionId: String,
    ): AppResult<CaptureSessionInfo> {
        val cleanId = sessionId.trim()
        require(cleanId.isNotEmpty()) { "sessionId must not be blank" }
        return executeAuthenticatedJson(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "meetings", "capture-sessions", cleanId),
            method = "GET",
            bodyJson = null,
            responseSerializer = CaptureSessionInfo.serializer(),
        )
    }

    override suspend fun promoteMeeting(
        endpoint: ServerEndpoint,
        meetingId: String,
        request: PromoteMeetingRequest,
        idempotencyKey: String?,
    ): AppResult<PromotedMeetingInfo> {
        val cleanId = meetingId.trim()
        require(cleanId.isNotEmpty()) { "meetingId must not be blank" }
        val headers = buildMap {
            idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }?.let { put("Idempotency-Key", it) }
        }
        return executeAuthenticatedJson(
            endpoint = endpoint,
            pathSegments = listOf("api", "v1", "meetings", cleanId, "promote"),
            method = "POST",
            bodyJson = json.encodeToString(PromoteMeetingRequest.serializer(), request),
            extraHeaders = headers,
            responseSerializer = PromotedMeetingInfo.serializer(),
        )
    }

    private suspend fun <T> executeAuthenticatedJson(
        endpoint: ServerEndpoint,
        pathSegments: List<String>,
        method: String,
        bodyJson: String?,
        extraHeaders: Map<String, String> = emptyMap(),
        responseSerializer: KSerializer<T>,
    ): AppResult<T> = withContext(ioDispatcher) {
        try {
            val url = buildUrl(endpoint.baseUrl, pathSegments)
            val request = buildAuthenticatedRequest(
                url = url,
                method = method,
                bodyJson = bodyJson,
                endpoint = endpoint,
                extraHeaders = extraHeaders,
            )
            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body.string()
                if (response.isSuccessful) {
                    val parsed = json.decodeFromString(responseSerializer, bodyText)
                    AppResult.Success(parsed)
                } else {
                    val failure = NetworkErrorMapper.parseHttpFailure(
                        status = response.code,
                        contentType = response.header("Content-Type"),
                        body = bodyText,
                        json = json,
                    )
                    AppResult.Failure(NetworkErrorMapper.toHumanError(failure, errorLocale))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppResult.Failure(NetworkErrorMapper.toHumanError(t, errorLocale))
        }
    }

    private suspend fun buildAuthenticatedRequest(
        url: HttpUrl,
        method: String,
        bodyJson: String?,
        endpoint: ServerEndpoint,
        extraHeaders: Map<String, String>,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")

        val origin = buildOriginHeader(url)
        if (origin != null) {
            builder.header("Origin", origin)
        }

        val creds = credentialVault.readCredentials(endpoint.serverId)
        val bearer = creds?.bearerToken?.trim()?.takeIf { it.isNotEmpty() }
        val cookie = creds?.sessionCookie?.trim()?.takeIf { it.isNotEmpty() }
        when {
            bearer != null -> builder.header("Authorization", "Bearer $bearer")
            cookie != null -> builder.header("Cookie", cookie)
        }

        for ((k, v) in extraHeaders) {
            builder.header(k, v)
        }

        val requestBody = bodyJson?.toRequestBody(JSON_MEDIA_TYPE)
        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            else -> builder.method(method.uppercase(), requestBody)
        }
        return builder.build()
    }

    private fun buildUrl(baseUrl: String, pathSegments: List<String>): HttpUrl {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IOException("Invalid server URL")
        val builder = parsed.newBuilder()
        for (segment in pathSegments) {
            builder.addPathSegment(segment)
        }
        return builder.build()
    }

    private fun buildOriginHeader(url: HttpUrl): String? {
        val defaultPort = (url.scheme == "https" && url.port == 443) ||
            (url.scheme == "http" && url.port == 80)
        return if (defaultPort) {
            "${url.scheme}://${url.host}"
        } else {
            "${url.scheme}://${url.host}:${url.port}"
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
