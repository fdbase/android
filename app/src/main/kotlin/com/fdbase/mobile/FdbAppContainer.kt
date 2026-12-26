package com.fdbase.mobile

import android.content.Context
import android.os.Build
import android.content.pm.ApplicationInfo
import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.DefaultAppDispatchers
import com.fdbase.mobile.core.database.FdbaseDatabase
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.database.RoomOfflineCacheStore
import com.fdbase.mobile.core.diagnostics.DiagnosticsClient
import com.fdbase.mobile.core.diagnostics.DiagnosticsPreferences
import com.fdbase.mobile.core.diagnostics.DiagnosticsService
import com.fdbase.mobile.core.diagnostics.FDBCrashHandler
import com.fdbase.mobile.core.model.ApprovalDecision
import com.fdbase.mobile.core.model.ApprovalItem
import com.fdbase.mobile.core.model.ApprovalTimelineEntry
import com.fdbase.mobile.core.model.BrandConfig
import com.fdbase.mobile.core.model.ChatMessage
import com.fdbase.mobile.core.model.ConversationSummary
import com.fdbase.mobile.core.model.DashboardOverview
import com.fdbase.mobile.core.model.FileTreeNode
import com.fdbase.mobile.core.model.OidcProvider
import com.fdbase.mobile.core.model.PairCodePreview
import com.fdbase.mobile.core.model.SearchHit
import com.fdbase.mobile.core.model.ServerCapabilities
import com.fdbase.mobile.core.model.ShellAuthMe
import com.fdbase.mobile.core.model.ShellBootstrap
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.model.UiManifest
import com.fdbase.mobile.core.network.ActiveAuthSession
import com.fdbase.mobile.core.network.ApprovalCountSummary
import com.fdbase.mobile.core.network.CachedResponse
import com.fdbase.mobile.core.network.CancelAgentRunResult
import com.fdbase.mobile.core.network.CaptureSessionSyncClient
import com.fdbase.mobile.core.network.ConversationUnreadSummary
import com.fdbase.mobile.core.network.CreateAgentRunRequest
import com.fdbase.mobile.core.network.CreateConversationRequest
import com.fdbase.mobile.core.network.DecideApprovalResponse
import com.fdbase.mobile.core.network.DesktopExchangeRequest
import com.fdbase.mobile.core.network.ExecuteOntologyActionRequest
import com.fdbase.mobile.core.network.FdbHttpClientFactory
import com.fdbase.mobile.core.network.FdbSseClient
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.GetAgentRunResult
import com.fdbase.mobile.core.network.HeadlessAgentRun
import com.fdbase.mobile.core.network.LoginRequest
import com.fdbase.mobile.core.network.LoginResponse
import com.fdbase.mobile.core.network.MutableAppForegroundState
import com.fdbase.mobile.core.network.OkHttpCaptureSessionSyncClient
import com.fdbase.mobile.core.network.OkHttpFdbaseApiClient
import com.fdbase.mobile.core.network.OntologyActionExecuteResponse
import com.fdbase.mobile.core.network.OntologyBatchQueryRequest
import com.fdbase.mobile.core.network.OntologyBatchQueryResponse
import com.fdbase.mobile.core.network.PairCodeRedeemRequest
import com.fdbase.mobile.core.network.PairCodeRedeemResponse
import com.fdbase.mobile.core.network.SendMessageRequest
import com.fdbase.mobile.core.network.SendMessageResult
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.ServerHealthResponse
import com.fdbase.mobile.core.network.SpaceFileContent
import com.fdbase.mobile.core.network.StartAgentRunResult
import com.fdbase.mobile.core.network.TriggerConversationRunRequest
import com.fdbase.mobile.core.network.TriggerConversationRunResult
import com.fdbase.mobile.core.security.CredentialVault
import com.fdbase.mobile.core.security.OidcPkceCoordinator
import com.fdbase.mobile.core.security.TinkCredentialVault
import com.fdbase.mobile.core.voicecapture.AndroidAudioFocusController
import com.fdbase.mobile.core.voicecapture.AndroidAudioRecordInputSource
import com.fdbase.mobile.core.voicecapture.AndroidAudioRouteMonitor
import com.fdbase.mobile.core.voicecapture.AndroidHardwareAudioEffectsController
import com.fdbase.mobile.core.voicecapture.AndroidMicrophoneForegroundController
import com.fdbase.mobile.core.voicecapture.AndroidPhoneCallStateObserver
import com.fdbase.mobile.core.voicecapture.VoiceCaptureEngine
import com.fdbase.mobile.feature.chat.ChatEventStreamSource
import com.fdbase.mobile.feature.settings.DataStoreThemePreferenceStore
import com.fdbase.mobile.feature.settings.ThemePreferenceStore
import okhttp3.OkHttpClient
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight, zero-KAPT constructor DI container.
 *
 * All disk, Keystore, Room, and OkHttp resources are initialized lazily off the main thread
 * so `Application.onCreate()` performs zero blocking I/O.
 */
class FdbAppContainer(
    private val appContext: Context,
) {
    val dispatchers: AppDispatchers = DefaultAppDispatchers()
    val foregroundState: MutableAppForegroundState = MutableAppForegroundState(initialForeground = true)
    val oidcCoordinator: OidcPkceCoordinator = OidcPkceCoordinator()

    val clientVersion: String by lazy {
        runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_APP_VERSION
    }

    val allowDebugLoopbackHttp: Boolean by lazy {
        (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    val database: FdbaseDatabase by lazy {
        FdbaseDatabase.create(appContext)
    }

    val offlineCacheStore: OfflineCacheStore by lazy {
        RoomOfflineCacheStore.fromDatabase(database)
    }

    val credentialVault: CredentialVault by lazy {
        TinkCredentialVault(appContext)
    }

    val themePreferenceStore: ThemePreferenceStore by lazy {
        DataStoreThemePreferenceStore(appContext)
    }

    val diagnosticsPreferences: DiagnosticsPreferences by lazy {
        DiagnosticsPreferences(baseDir = appContext.filesDir)
    }

    val crashHandler: FDBCrashHandler by lazy {
        FDBCrashHandler(
            preferences = diagnosticsPreferences,
            appVersion = clientVersion,
            previousHandler = Thread.getDefaultUncaughtExceptionHandler(),
        )
    }

    val diagnosticsService: DiagnosticsService by lazy {
        DiagnosticsClient(
            preferences = diagnosticsPreferences,
            httpClient = baseHttpClient,
            isOnlineProvider = { DiagnosticsClient.isDeviceOnline(appContext) },
            dispatchers = dispatchers,
            appVersion = clientVersion,
            osVersion = "Android ${Build.VERSION.RELEASE ?: "unknown"} (API ${Build.VERSION.SDK_INT})",
        )
    }

    fun collectHistoricalProcessExits() {
        crashHandler.collectHistoricalProcessExits(appContext)
    }

    private val baseHttpClient: OkHttpClient by lazy {
        FdbHttpClientFactory.createBaseClient()
    }

    private val approvedPinsByHost = ConcurrentHashMap<String, Set<String>>()
    private val httpClientsByHost = ConcurrentHashMap<String, OkHttpClient>()
    private val apiClientsByHost = ConcurrentHashMap<String, OkHttpFdbaseApiClient>()
    private val sseClientsByHost = ConcurrentHashMap<String, FdbSseClient>()
    private val captureSyncClientsByHost = ConcurrentHashMap<String, OkHttpCaptureSessionSyncClient>()
    private val voiceCaptureEnginesByServer = ConcurrentHashMap<String, VoiceCaptureEngine>()

    fun registerSpkiPin(host: String, pin: String, replace: Boolean = false) {
        val cleanHost = host.trim().lowercase()
        val cleanPin = pin.trim()
        if (cleanHost.isEmpty() || cleanPin.isEmpty()) return
        if (replace) {
            approvedPinsByHost[cleanHost] = setOf(cleanPin)
        } else {
            approvedPinsByHost.compute(cleanHost) { _, existing ->
                (existing.orEmpty() + cleanPin)
            }
        }
    }

    fun clearSpkiPinsForBaseUrl(baseUrl: String) {
        val host = extractHost(baseUrl) ?: return
        approvedPinsByHost.remove(host)
    }

    suspend fun hydrateSpkiPinsForServer(serverId: String, baseUrl: String) {
        val host = extractHost(baseUrl) ?: return
        val pins = credentialVault.readSpkiPins(serverId)
        if (pins.isNotEmpty()) {
            approvedPinsByHost[host] = pins
        }
    }

    val apiClient: FdbaseApiClient by lazy {
        HostRoutingFdbaseApiClient { baseUrl ->
            apiClientForBaseUrl(baseUrl)
        }
    }

    fun chatEventStreamSource(baseUrl: String): ChatEventStreamSource {
        val sseClient = sseClientForBaseUrl(baseUrl)
        return ChatEventStreamSource.from(sseClient)
    }

    fun captureSessionSyncClient(baseUrl: String): CaptureSessionSyncClient {
        val host = extractHost(baseUrl) ?: DEFAULT_HOST_KEY
        return captureSyncClientsByHost.computeIfAbsent(host) {
            OkHttpCaptureSessionSyncClient(
                httpClient = httpClientForBaseUrl(baseUrl),
                credentialVault = credentialVault,
                dispatchers = dispatchers,
            )
        }
    }

    fun voiceCaptureStorageDir(serverId: String): File =
        VoiceCaptureEngine.serverStorageDir(File(appContext.filesDir, "voice-capture"), serverId)

    fun voiceCaptureEngine(serverId: String, baseUrl: String): VoiceCaptureEngine =
        voiceCaptureEnginesByServer.computeIfAbsent(serverId) {
            VoiceCaptureEngine(
                storageRootDir = voiceCaptureStorageDir(serverId),
                foregroundController = AndroidMicrophoneForegroundController(appContext),
                audioFocusController = AndroidAudioFocusController(appContext),
                audioRouteMonitor = AndroidAudioRouteMonitor(appContext),
                hardwareEffectsController = AndroidHardwareAudioEffectsController(),
                audioInputSource = AndroidAudioRecordInputSource(),
                syncClient = captureSessionSyncClient(baseUrl),
                phoneCallObserver = AndroidPhoneCallStateObserver(appContext),
            )
        }

    fun createVoiceCaptureEngine(baseUrl: String, serverId: String = DEFAULT_HOST_KEY): VoiceCaptureEngine =
        voiceCaptureEngine(serverId = serverId, baseUrl = baseUrl)

    fun abortActiveVoiceCapture(serverId: String, reason: String = "server_switched") {
        voiceCaptureEnginesByServer[serverId]?.abortCapture(reason)
    }

    fun abortAndPurgeVoiceCapture(serverId: String, reason: String = "logout") {
        voiceCaptureEnginesByServer.remove(serverId)?.abortAndPurgeStorage(reason)
        val serverDir = voiceCaptureStorageDir(serverId)
        runCatching {
            if (serverDir.exists()) {
                serverDir.deleteRecursively()
            }
        }
    }

    private fun httpClientForBaseUrl(baseUrl: String): OkHttpClient {
        val host = extractHost(baseUrl) ?: return baseHttpClient
        return httpClientsByHost.computeIfAbsent(host) { h ->
            FdbHttpClientFactory.forServerHost(
                baseClient = baseHttpClient,
                host = h,
                approvedPinsProvider = { approvedPinsByHost[h].orEmpty() },
            )
        }
    }

    private fun apiClientForBaseUrl(baseUrl: String): OkHttpFdbaseApiClient {
        val host = extractHost(baseUrl) ?: DEFAULT_HOST_KEY
        return apiClientsByHost.computeIfAbsent(host) {
            OkHttpFdbaseApiClient(
                httpClient = httpClientForBaseUrl(baseUrl),
                credentialVault = credentialVault,
                dispatchers = dispatchers,
            )
        }
    }

    private fun sseClientForBaseUrl(baseUrl: String): FdbSseClient {
        val host = extractHost(baseUrl) ?: DEFAULT_HOST_KEY
        return sseClientsByHost.computeIfAbsent(host) {
            FdbSseClient(
                baseHttpClient = httpClientForBaseUrl(baseUrl),
                credentialVault = credentialVault,
                dispatchers = dispatchers,
                foregroundState = foregroundState,
            )
        }
    }

    private fun extractHost(baseUrl: String): String? =
        runCatching { URI(baseUrl.trim()).host?.lowercase() }.getOrNull()?.takeIf { it.isNotBlank() }

    companion object {
        private const val DEFAULT_APP_VERSION = "0.1.0"
        private const val DEFAULT_HOST_KEY = "_default"
    }
}

private class HostRoutingFdbaseApiClient(
    private val clientFor: (String) -> FdbaseApiClient,
) : FdbaseApiClient {
    override suspend fun fetchCapabilities(baseUrl: String): AppResult<ServerCapabilities> =
        clientFor(baseUrl).fetchCapabilities(baseUrl)

    override suspend fun fetchHealth(baseUrl: String): AppResult<ServerHealthResponse> =
        clientFor(baseUrl).fetchHealth(baseUrl)

    override suspend fun fetchCapabilitiesWithEtag(
        baseUrl: String,
        ifNoneMatch: String?,
    ): AppResult<CachedResponse<ServerCapabilities>> =
        clientFor(baseUrl).fetchCapabilitiesWithEtag(baseUrl, ifNoneMatch)

    override suspend fun fetchShellBootstrap(
        endpoint: ServerEndpoint,
        ifNoneMatch: String?,
    ): AppResult<CachedResponse<ShellBootstrap>> =
        clientFor(endpoint.baseUrl).fetchShellBootstrap(endpoint, ifNoneMatch)

    override suspend fun fetchBrand(endpoint: ServerEndpoint): AppResult<BrandConfig> =
        clientFor(endpoint.baseUrl).fetchBrand(endpoint)

    override suspend fun login(endpoint: ServerEndpoint, request: LoginRequest): AppResult<LoginResponse> =
        clientFor(endpoint.baseUrl).login(endpoint, request)

    override suspend fun fetchAuthMe(endpoint: ServerEndpoint): AppResult<ShellAuthMe> =
        clientFor(endpoint.baseUrl).fetchAuthMe(endpoint)

    override suspend fun listAuthSessions(endpoint: ServerEndpoint): AppResult<List<ActiveAuthSession>> =
        clientFor(endpoint.baseUrl).listAuthSessions(endpoint)

    override suspend fun revokeAuthSession(endpoint: ServerEndpoint, sessionId: String): AppResult<Boolean> =
        clientFor(endpoint.baseUrl).revokeAuthSession(endpoint, sessionId)

    override suspend fun logout(endpoint: ServerEndpoint): AppResult<Boolean> =
        clientFor(endpoint.baseUrl).logout(endpoint)

    override suspend fun previewPairCode(baseUrl: String, code: String): AppResult<PairCodePreview> =
        clientFor(baseUrl).previewPairCode(baseUrl, code)

    override suspend fun redeemPairCode(
        baseUrl: String,
        request: PairCodeRedeemRequest,
    ): AppResult<PairCodeRedeemResponse> =
        clientFor(baseUrl).redeemPairCode(baseUrl, request)

    override suspend fun listOidcProviders(baseUrl: String): AppResult<List<OidcProvider>> =
        clientFor(baseUrl).listOidcProviders(baseUrl)

    override suspend fun exchangeDesktopOidcCode(
        baseUrl: String,
        request: DesktopExchangeRequest,
    ): AppResult<LoginResponse> =
        clientFor(baseUrl).exchangeDesktopOidcCode(baseUrl, request)

    override suspend fun listSpaces(endpoint: ServerEndpoint): AppResult<List<SpaceSummary>> =
        clientFor(endpoint.baseUrl).listSpaces(endpoint)

    override suspend fun fetchSpaceTree(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        path: String?,
    ): AppResult<List<FileTreeNode>> =
        clientFor(endpoint.baseUrl).fetchSpaceTree(endpoint, spaceSlug, path)

    override suspend fun fetchSpaceFile(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        path: String,
    ): AppResult<SpaceFileContent> =
        clientFor(endpoint.baseUrl).fetchSpaceFile(endpoint, spaceSlug, path)

    override suspend fun search(
        endpoint: ServerEndpoint,
        query: String,
        spaceSlug: String?,
        limit: Int?,
    ): AppResult<List<SearchHit>> =
        clientFor(endpoint.baseUrl).search(endpoint, query, spaceSlug, limit)

    override suspend fun listConversations(
        endpoint: ServerEndpoint,
        spaceSlug: String?,
        limit: Int?,
        offset: Int?,
    ): AppResult<List<ConversationSummary>> =
        clientFor(endpoint.baseUrl).listConversations(endpoint, spaceSlug, limit, offset)

    override suspend fun createConversation(
        endpoint: ServerEndpoint,
        request: CreateConversationRequest,
    ): AppResult<ConversationSummary> =
        clientFor(endpoint.baseUrl).createConversation(endpoint, request)

    override suspend fun fetchUnreadSummary(
        endpoint: ServerEndpoint,
        spaceSlug: String?,
    ): AppResult<ConversationUnreadSummary> =
        clientFor(endpoint.baseUrl).fetchUnreadSummary(endpoint, spaceSlug)

    override suspend fun listMessages(
        endpoint: ServerEndpoint,
        conversationId: String,
        afterSeq: Long?,
        limit: Int?,
    ): AppResult<List<ChatMessage>> =
        clientFor(endpoint.baseUrl).listMessages(endpoint, conversationId, afterSeq, limit)

    override suspend fun sendMessage(
        endpoint: ServerEndpoint,
        conversationId: String,
        request: SendMessageRequest,
    ): AppResult<SendMessageResult> =
        clientFor(endpoint.baseUrl).sendMessage(endpoint, conversationId, request)

    override suspend fun triggerConversationRun(
        endpoint: ServerEndpoint,
        conversationId: String,
        request: TriggerConversationRunRequest,
    ): AppResult<TriggerConversationRunResult> =
        clientFor(endpoint.baseUrl).triggerConversationRun(endpoint, conversationId, request)

    override suspend fun stopConversation(endpoint: ServerEndpoint, conversationId: String): AppResult<Boolean> =
        clientFor(endpoint.baseUrl).stopConversation(endpoint, conversationId)

    override suspend fun markConversationRead(
        endpoint: ServerEndpoint,
        conversationId: String,
        lastReadSeq: Long,
    ): AppResult<Boolean> =
        clientFor(endpoint.baseUrl).markConversationRead(endpoint, conversationId, lastReadSeq)

    override suspend fun createAgentRun(
        endpoint: ServerEndpoint,
        request: CreateAgentRunRequest,
    ): AppResult<StartAgentRunResult> =
        clientFor(endpoint.baseUrl).createAgentRun(endpoint, request)

    override suspend fun listAgentRuns(
        endpoint: ServerEndpoint,
        spaceSlug: String?,
        conversationId: String?,
        status: String?,
        limit: Int?,
        offset: Int?,
    ): AppResult<List<HeadlessAgentRun>> =
        clientFor(endpoint.baseUrl).listAgentRuns(endpoint, spaceSlug, conversationId, status, limit, offset)

    override suspend fun getAgentRun(
        endpoint: ServerEndpoint,
        runId: String,
    ): AppResult<GetAgentRunResult> =
        clientFor(endpoint.baseUrl).getAgentRun(endpoint, runId)

    override suspend fun cancelAgentRun(
        endpoint: ServerEndpoint,
        runId: String,
        reason: String?,
    ): AppResult<CancelAgentRunResult> =
        clientFor(endpoint.baseUrl).cancelAgentRun(endpoint, runId, reason)

    override suspend fun listApprovals(
        endpoint: ServerEndpoint,
        status: String?,
        spaceSlug: String?,
        limit: Int?,
        offset: Int?,
    ): AppResult<List<ApprovalItem>> =
        clientFor(endpoint.baseUrl).listApprovals(endpoint, status, spaceSlug, limit, offset)

    override suspend fun fetchApprovalCount(
        endpoint: ServerEndpoint,
        status: String?,
        spaceSlug: String?,
    ): AppResult<ApprovalCountSummary> =
        clientFor(endpoint.baseUrl).fetchApprovalCount(endpoint, status, spaceSlug)

    override suspend fun fetchApproval(endpoint: ServerEndpoint, approvalId: String): AppResult<ApprovalItem> =
        clientFor(endpoint.baseUrl).fetchApproval(endpoint, approvalId)

    override suspend fun fetchApprovalTimeline(
        endpoint: ServerEndpoint,
        approvalId: String,
    ): AppResult<List<ApprovalTimelineEntry>> =
        clientFor(endpoint.baseUrl).fetchApprovalTimeline(endpoint, approvalId)

    override suspend fun decideApproval(
        endpoint: ServerEndpoint,
        approvalId: String,
        decision: ApprovalDecision,
        idempotencyKey: String,
    ): AppResult<DecideApprovalResponse> =
        clientFor(endpoint.baseUrl).decideApproval(endpoint, approvalId, decision, idempotencyKey)

    override suspend fun fetchDashboardOverview(
        endpoint: ServerEndpoint,
        days: Int?,
        spaceSlug: String?,
    ): AppResult<DashboardOverview> =
        clientFor(endpoint.baseUrl).fetchDashboardOverview(endpoint, days, spaceSlug)

    override suspend fun fetchUiManifest(endpoint: ServerEndpoint): AppResult<UiManifest> =
        clientFor(endpoint.baseUrl).fetchUiManifest(endpoint)

    override suspend fun invokeExtensionRoute(
        endpoint: ServerEndpoint,
        slug: String,
        path: String,
        method: String,
        queryParams: Map<String, String>,
        bodyJson: String?,
        idempotencyKey: String?,
        extraHeaders: Map<String, String>,
    ): AppResult<String> =
        clientFor(endpoint.baseUrl).invokeExtensionRoute(
            endpoint = endpoint,
            slug = slug,
            path = path,
            method = method,
            queryParams = queryParams,
            bodyJson = bodyJson,
            idempotencyKey = idempotencyKey,
            extraHeaders = extraHeaders,
        )

    override suspend fun executeOntologyAction(
        endpoint: ServerEndpoint,
        spaceSlug: String,
        namespace: String,
        actionType: String,
        request: ExecuteOntologyActionRequest,
        idempotencyKey: String?,
    ): AppResult<OntologyActionExecuteResponse> =
        clientFor(endpoint.baseUrl).executeOntologyAction(
            endpoint = endpoint,
            spaceSlug = spaceSlug,
            namespace = namespace,
            actionType = actionType,
            request = request,
            idempotencyKey = idempotencyKey,
        )

    override suspend fun batchQueryOntology(
        endpoint: ServerEndpoint,
        request: OntologyBatchQueryRequest,
    ): AppResult<OntologyBatchQueryResponse> =
        clientFor(endpoint.baseUrl).batchQueryOntology(endpoint = endpoint, request = request)
}
