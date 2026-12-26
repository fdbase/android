package com.fdbase.mobile

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.fdbase.mobile.core.common.AppDispatchers
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.AppRuntimeConfig
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.diagnostics.DiagnosticsService
import com.fdbase.mobile.core.diagnostics.FDBCrashHandler
import com.fdbase.mobile.core.diagnostics.PendingCrashReport
import com.fdbase.mobile.core.model.BrandConfig
import com.fdbase.mobile.core.model.FdbDeepLinkParser
import com.fdbase.mobile.core.model.FdbRoute
import com.fdbase.mobile.core.model.ServerProfile
import com.fdbase.mobile.core.model.ShellNavigationPolicy
import com.fdbase.mobile.core.model.ShellTabKind
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.network.FdbSseClient
import com.fdbase.mobile.core.network.MutableActiveServerSessionProvider
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.security.CredentialVault
import com.fdbase.mobile.core.tone.LocalToneContentColor
import com.fdbase.mobile.core.tone.ToneBottomBar
import com.fdbase.mobile.core.tone.ToneBottomBarItem
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneNavigationRail
import com.fdbase.mobile.core.tone.ToneBrandOverride
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneL2Disclosure
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import com.fdbase.mobile.di.FdbServerRegistry
import com.fdbase.mobile.feature.approvals.ApprovalsRoute
import com.fdbase.mobile.feature.approvals.ApprovalsViewModel
import com.fdbase.mobile.feature.calendar.CalendarRoute
import com.fdbase.mobile.feature.calendar.CalendarViewModel
import com.fdbase.mobile.feature.chat.ChatRoute
import com.fdbase.mobile.feature.chat.ChatViewModel
import com.fdbase.mobile.feature.hub.HubRoute
import com.fdbase.mobile.feature.hub.HubViewModel
import com.fdbase.mobile.feature.kb.KbRoute
import com.fdbase.mobile.feature.kb.KbViewModel
import com.fdbase.mobile.feature.onboarding.OnboardingRoute
import com.fdbase.mobile.feature.onboarding.OnboardingViewModel
import com.fdbase.mobile.feature.ontology.OntologyRoute
import com.fdbase.mobile.feature.ontology.OntologyViewModel
import com.fdbase.mobile.feature.settings.SettingsRoute
import com.fdbase.mobile.feature.settings.SettingsViewModel
import com.fdbase.mobile.feature.spaces.SpacesPane
import com.fdbase.mobile.feature.spaces.SpacesRoute
import com.fdbase.mobile.feature.spaces.SpacesViewModel
import com.fdbase.mobile.feature.tables.TablesRoute
import com.fdbase.mobile.feature.tables.TablesViewModel
import com.fdbase.mobile.feature.voicecapture.VoiceCaptureRoute
import com.fdbase.mobile.feature.voicecapture.VoiceCaptureViewModel
import com.fdbase.mobile.navigation.FdbNavKey
import com.fdbase.mobile.navigation.toShellNavKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FdbShellDependencies @Inject constructor(
    @ApplicationContext val appContext: Context,
    val dispatchers: AppDispatchers,
    val runtimeConfig: AppRuntimeConfig,
    val offlineCacheStore: OfflineCacheStore,
    val credentialVault: CredentialVault,
    val diagnosticsService: DiagnosticsService,
    val crashHandler: FDBCrashHandler,
    val activeServerSessionProvider: MutableActiveServerSessionProvider,
    val serverRegistry: FdbServerRegistry,
)

private enum class MainTab(
    val kind: ShellTabKind,
    val id: String,
    val label: String,
    val navKey: FdbNavKey,
) {
    HUB(ShellTabKind.HUB, "hub", "指挥中心", FdbNavKey.Hub),
    APPROVALS(ShellTabKind.APPROVALS, "approvals", "审批", FdbNavKey.Approvals),
    SPACES(ShellTabKind.SPACES, "spaces", "空间", FdbNavKey.Spaces),
    SETTINGS(ShellTabKind.SETTINGS, "settings", "设置", FdbNavKey.Settings),
    ;

    companion object {
        fun fromKind(kind: ShellTabKind): MainTab = when (kind) {
            ShellTabKind.HUB -> HUB
            ShellTabKind.APPROVALS -> APPROVALS
            ShellTabKind.SPACES -> SPACES
            ShellTabKind.SETTINGS -> SETTINGS
        }
    }
}

@Composable
fun FdbShellApp(
    deps: FdbShellDependencies,
    themeMode: ThemeMode,
    pendingDeepLinkFlow: StateFlow<String?>,
    onConsumeDeepLink: () -> Unit,
    onInitialRestoreComplete: () -> Unit = {},
    onLaunchCustomTab: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onRequestBiometric: (title: String, subtitle: String, onResult: (Boolean) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onboardingViewModel: OnboardingViewModel = hiltViewModel()
    val sessionStoreHost: SessionScopedViewModelStoreHost = hiltViewModel()
    val hostViewModelStoreOwner = LocalViewModelStoreOwner.current

    var isRestoringSession by remember { mutableStateOf(true) }
    var activeServer by remember { mutableStateOf<ServerProfile?>(null) }
    var isAddingServer by rememberSaveable { mutableStateOf(false) }
    var brandConfig by remember { mutableStateOf<BrandConfig?>(null) }
    var orgMode by remember { mutableStateOf<String?>(null) }
    var pendingApprovalsCount by remember { mutableIntStateOf(0) }
    var pendingCrashReport by remember { mutableStateOf<PendingCrashReport?>(null) }
    var crashNoteInput by remember { mutableStateOf("") }
    var isSendingCrash by remember { mutableStateOf(false) }
    var crashRecoveryError by remember { mutableStateOf<HumanError?>(null) }
    var pendingPostAuthNavKey by remember { mutableStateOf<FdbNavKey?>(null) }

    val backStack = rememberNavBackStack(FdbNavKey.Hub)

    // Initial asynchronous session & brand restore (zero blocking main-thread I/O, zero pre-consent telemetry)
    LaunchedEffect(deps) {
        val restored = withContext(deps.dispatchers.io) {
            val server = deps.offlineCacheStore.getActiveServerProfile()
                ?: deps.offlineCacheStore.listServerProfiles().firstOrNull()
            if (server != null) {
                deps.serverRegistry.hydrateSpkiPinsForServer(server.id, server.baseUrl)
                val creds = deps.credentialVault.readCredentials(server.id)
                if (creds?.hasAuthSecret == true) {
                    val cachedBrand = deps.offlineCacheStore.readBrand(server.id)
                    server to cachedBrand
                } else {
                    null
                }
            } else {
                null
            }
        }
        if (restored != null) {
            val (server, cachedBrand) = restored
            deps.activeServerSessionProvider.setActiveServer(server)
            deps.serverRegistry.resetUnauthorizedGate(server.id)
            activeServer = server
            brandConfig = cachedBrand
        } else {
            deps.activeServerSessionProvider.setActiveServer(null)
        }
        isRestoringSession = false
        onInitialRestoreComplete()

        // Collect historical exits & check pending crash reports only after consent is confirmed
        val pendingCrash = withContext(deps.dispatchers.io) {
            runCatching { deps.crashHandler.collectHistoricalProcessExits(deps.appContext) }
            val prefs = deps.diagnosticsService.loadPreferences()
            if (prefs.consentConfirmed && prefs.crashReportingEnabled) {
                deps.diagnosticsService.listPendingCrashes().firstOrNull()
            } else {
                null
            }
        }
        pendingCrashReport = pendingCrash

        // Strictly respect 3B opt-in consent: NEVER send telemetry before consentConfirmed == true
        withContext(deps.dispatchers.io) {
            val prefs = deps.diagnosticsService.loadPreferences()
            if (prefs.consentConfirmed && prefs.telemetryEnabled) {
                runCatching {
                    deps.diagnosticsService.sendTelemetryIfDue(
                        appVersion = deps.runtimeConfig.clientVersion,
                        osVersion = "Android ${Build.VERSION.RELEASE ?: "unknown"} (API ${Build.VERSION.SDK_INT})",
                    )
                }
            }
        }
    }

    // Consume incoming `fdb://` deep links from Intent / Chrome Custom Tabs / QR scanner
    val pendingDeepLink by pendingDeepLinkFlow.collectAsStateWithLifecycle()
    LaunchedEffect(pendingDeepLink, activeServer, isAddingServer, isRestoringSession) {
        val raw = pendingDeepLink ?: return@LaunchedEffect
        if (isRestoringSession) return@LaunchedEffect
        val route = FdbDeepLinkParser.parse(raw)
        onConsumeDeepLink()
        if (route == null) return@LaunchedEffect

        when (route) {
            is FdbRoute.PairConfirm -> {
                onboardingViewModel.resetForm()
                isAddingServer = activeServer != null
                onboardingViewModel.handlePairDeepLink(route.origin, route.code)
            }

            is FdbRoute.AuthCallback -> {
                val canRestoreOidc = onboardingViewModel.hasPendingOidcSession ||
                    onboardingViewModel.hasRestorableOidcSession()
                if (activeServer == null || isAddingServer || canRestoreOidc) {
                    if (canRestoreOidc && activeServer != null) {
                        isAddingServer = true
                    }
                    onboardingViewModel.handleOidcCallback(route.rawUri)
                }
            }

            FdbRoute.Onboarding -> {
                onboardingViewModel.resetForm()
                isAddingServer = true
            }

            else -> {
                val targetKey = route.toShellNavKey() ?: return@LaunchedEffect
                if (activeServer != null) {
                    isAddingServer = false
                    navigateToNavKey(backStack, targetKey)
                } else {
                    pendingPostAuthNavKey = targetKey
                }
            }
        }
    }

    val brandOverride = remember(brandConfig) {
        brandConfig?.palette?.let(::ToneBrandOverride)
    }

    ToneTheme(
        themeMode = themeMode,
        brandOverride = brandOverride,
    ) {
        val colors = ToneTheme.colors
        val server = activeServer

        if (isRestoringSession) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.bg),
            )
            return@ToneTheme
        }

        if (server == null || isAddingServer) {
            OnboardingRoute(
                viewModel = onboardingViewModel,
                onAuthenticated = { profile ->
                    scope.launch {
                        deps.serverRegistry.hydrateSpkiPinsForServer(profile.id, profile.baseUrl)
                        deps.serverRegistry.resetUnauthorizedGate(profile.id)
                        deps.activeServerSessionProvider.setActiveServer(profile)
                        val nextBrand = withContext(deps.dispatchers.io) {
                            deps.offlineCacheStore.readBrand(profile.id)
                        }
                        sessionStoreHost.clearSession(profile.id)
                        onboardingViewModel.resetForm()
                        activeServer = profile
                        brandConfig = nextBrand
                        orgMode = null
                        pendingApprovalsCount = 0
                        isAddingServer = false
                        val deferredTarget = pendingPostAuthNavKey
                        pendingPostAuthNavKey = null
                        resetBackStackTo(backStack, FdbNavKey.Hub)
                        if (deferredTarget != null && deferredTarget != FdbNavKey.Hub) {
                            navigateToNavKey(backStack, deferredTarget)
                        }
                    }
                },
                onLaunchCustomTab = onLaunchCustomTab,
                canNavigateBack = server != null && isAddingServer,
                onNavigateBack = { isAddingServer = false },
            )
        } else {
            val transitionAfterServerSignOut: (ServerProfile, Boolean) -> Unit = { signedOutServer, expired ->
                scope.launch {
                    withContext(deps.dispatchers.io) {
                        deps.offlineCacheStore.wipeServer(signedOutServer.id)
                        deps.credentialVault.clearServer(signedOutServer.id)
                        deps.serverRegistry.evictServerSession(
                            serverId = signedOutServer.id,
                            baseUrl = signedOutServer.baseUrl,
                            reason = if (expired) "session_expired" else "logout",
                        )
                    }

                    val nextActive = if (expired) {
                        null
                    } else {
                        withContext(deps.dispatchers.io) {
                            val remaining = deps.offlineCacheStore.listServerProfiles()
                                .firstOrNull { it.id != signedOutServer.id }
                            if (remaining != null) {
                                deps.serverRegistry.hydrateSpkiPinsForServer(remaining.id, remaining.baseUrl)
                                val creds = deps.credentialVault.readCredentials(remaining.id)
                                if (creds?.hasAuthSecret == true) {
                                    deps.offlineCacheStore.setActiveServer(remaining.id)
                                    remaining to deps.offlineCacheStore.readBrand(remaining.id)
                                } else {
                                    null
                                }
                            } else {
                                null
                            }
                        }
                    }

                    // P0-2: Physically clear all session-scoped ViewModels & Nav3 entry ViewModels
                    sessionStoreHost.clearSession(signedOutServer.id)
                    onboardingViewModel.resetForm()

                    if (nextActive != null) {
                        val (nextServer, nextBrand) = nextActive
                        deps.serverRegistry.resetUnauthorizedGate(nextServer.id)
                        deps.activeServerSessionProvider.setActiveServer(nextServer)
                        activeServer = nextServer
                        brandConfig = nextBrand
                    } else {
                        deps.activeServerSessionProvider.setActiveServer(null)
                        activeServer = null
                        brandConfig = null
                    }
                    orgMode = null
                    pendingApprovalsCount = 0
                    isAddingServer = false
                    resetBackStackTo(backStack, FdbNavKey.Hub)
                }
            }

            val sessionEpoch = sessionStoreHost.sessionEpochFor(server.id)
            val sessionHandle = remember(server.id, sessionEpoch, hostViewModelStoreOwner) {
                sessionStoreHost.acquireSession(
                    serverId = server.id,
                    factoryDelegate = hostViewModelStoreOwner as? HasDefaultViewModelProviderFactory,
                )
            }

            key(server.id, sessionHandle.epoch) {
                CompositionLocalProvider(LocalViewModelStoreOwner provides sessionHandle.owner) {
                    AuthenticatedShell(
                        deps = deps,
                        server = server,
                        sessionEpoch = sessionHandle.epoch,
                    backStack = backStack,
                    orgMode = orgMode,
                    pendingApprovalsCount = pendingApprovalsCount,
                    onOrgModeChanged = { orgMode = it },
                    onPendingApprovalsCountChanged = { pendingApprovalsCount = it },
                    onBrandUpdated = { updated -> brandConfig = updated },
                    onOpenExternalUrl = { candidate ->
                        resolveExternalUrl(server.baseUrl, candidate)?.let(onOpenExternalUrl)
                    },
                    onOpenDeepLink = { uri ->
                        val parsed = FdbDeepLinkParser.parse(uri)
                        when (parsed) {
                            is FdbRoute.PairConfirm -> {
                                onboardingViewModel.resetForm()
                                isAddingServer = true
                                onboardingViewModel.handlePairDeepLink(parsed.origin, parsed.code)
                            }
                            is FdbRoute.AuthCallback -> Unit
                            FdbRoute.Onboarding -> {
                                onboardingViewModel.resetForm()
                                isAddingServer = true
                            }
                            null -> Unit
                            else -> parsed.toShellNavKey()?.let { navigateToNavKey(backStack, it) }
                        }
                    },
                    onCopyDiagnostic = onCopyText,
                    onRequestBiometric = onRequestBiometric,
                    onSwitchServer = { nextServer ->
                        scope.launch {
                            deps.serverRegistry.abortActiveVoiceCapture(server.id, reason = "server_switched")
                            deps.serverRegistry.hydrateSpkiPinsForServer(nextServer.id, nextServer.baseUrl)
                            deps.serverRegistry.resetUnauthorizedGate(nextServer.id)
                            deps.activeServerSessionProvider.setActiveServer(nextServer)
                            val nextBrand = withContext(deps.dispatchers.io) {
                                deps.offlineCacheStore.readBrand(nextServer.id)
                            }
                            activeServer = nextServer
                            brandConfig = nextBrand
                            orgMode = null
                            pendingApprovalsCount = 0
                            resetBackStackTo(backStack, FdbNavKey.Hub)
                        }
                    },
                    onAddServer = {
                        onboardingViewModel.resetForm()
                        isAddingServer = true
                    },
                        onSessionExpired = { transitionAfterServerSignOut(server, true) },
                        onLoggedOut = { transitionAfterServerSignOut(server, false) },
                    )
                }
            }
        }

        // Next-launch calm opt-in crash recovery sheet (never auto-sends without user confirmation)
        val activeCrash = pendingCrashReport
        ToneBottomSheet(
            visible = activeCrash != null,
            onDismissRequest = {
                activeCrash?.let { report ->
                    scope.launch {
                        deps.diagnosticsService.discardPendingCrash(report.id)
                        crashNoteInput = ""
                        crashRecoveryError = null
                        pendingCrashReport = deps.diagnosticsService.listPendingCrashes().firstOrNull()
                    }
                }
            },
            title = "上次意外退出，帮我们修复它",
        ) {
            if (activeCrash != null) {
                val spacing = ToneTheme.spacing
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(spacing.space3),
                ) {
                    ToneText(
                        text = "应用已自动移除所有凭据、令牌与个人路径信息。您可以补充说明或展开预览完整脱敏报告。",
                        color = colors.inkSecondary,
                        style = ToneTheme.typography.caption,
                    )
                    crashRecoveryError?.let { err ->
                        ToneHumanErrorView(error = err, onAction = { crashRecoveryError = null })
                    }
                    ToneTextField(
                        value = crashNoteInput,
                        onValueChange = { crashNoteInput = it },
                        label = "补充说明（可选）",
                        placeholder = "例如：打开审批详情时意外退出",
                        singleLine = false,
                    )
                    ToneL2Disclosure(title = "预览脱敏诊断报告") {
                        ToneText(
                            text = activeCrash.redactedPayloadJson,
                            color = colors.inkMuted,
                            style = ToneTheme.typography.code,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space3),
                    ) {
                        ToneButton(
                            label = "忽略",
                            onClick = {
                                scope.launch {
                                    deps.diagnosticsService.discardPendingCrash(activeCrash.id)
                                    crashNoteInput = ""
                                    crashRecoveryError = null
                                    pendingCrashReport = deps.diagnosticsService.listPendingCrashes().firstOrNull()
                                }
                            },
                            variant = ToneButtonVariant.Secondary,
                            enabled = !isSendingCrash,
                            modifier = Modifier.weight(1f),
                        )
                        ToneButton(
                            label = "发送报告",
                            onClick = {
                                scope.launch {
                                    isSendingCrash = true
                                    crashRecoveryError = null
                                    val res = deps.diagnosticsService.sendPendingCrash(
                                        id = activeCrash.id,
                                        userNote = crashNoteInput.trim().takeIf { it.isNotEmpty() },
                                    )
                                    isSendingCrash = false
                                    when (res) {
                                        is AppResult.Success -> {
                                            crashNoteInput = ""
                                            pendingCrashReport = deps.diagnosticsService.listPendingCrashes().firstOrNull()
                                        }
                                        is AppResult.Failure -> {
                                            crashRecoveryError = res.error
                                        }
                                    }
                                }
                            },
                            variant = ToneButtonVariant.Primary,
                            enabled = !isSendingCrash,
                            loading = isSendingCrash,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedShell(
    deps: FdbShellDependencies,
    server: ServerProfile,
    sessionEpoch: Long,
    backStack: NavBackStack<NavKey>,
    orgMode: String?,
    pendingApprovalsCount: Int,
    onOrgModeChanged: (String?) -> Unit,
    onPendingApprovalsCountChanged: (Int) -> Unit,
    onBrandUpdated: (BrandConfig) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    onCopyDiagnostic: (String) -> Unit,
    onRequestBiometric: (title: String, subtitle: String, onResult: (Boolean) -> Unit) -> Unit,
    onSwitchServer: (ServerProfile) -> Unit,
    onAddServer: () -> Unit,
    onSessionExpired: () -> Unit,
    onLoggedOut: () -> Unit,
) {
    val endpoint = remember(server.id, server.baseUrl) {
        ServerEndpoint(serverId = server.id, baseUrl = server.baseUrl)
    }

    // All feature ViewModels obtained exclusively through session-scoped Hilt ViewModelStore (ZERO raw remember construction)
    val hubViewModel: HubViewModel = hiltViewModel(key = "hub_${server.id}_$sessionEpoch")
    val approvalsViewModel: ApprovalsViewModel = hiltViewModel(key = "approvals_${server.id}_$sessionEpoch")
    val spacesViewModel: SpacesViewModel = hiltViewModel(key = "spaces_${server.id}_$sessionEpoch")
    val settingsViewModel: SettingsViewModel = hiltViewModel(key = "settings_${server.id}_$sessionEpoch")

    // P0-2: React to single-flight HTTP 401 unauthorized events
    LaunchedEffect(server.id) {
        deps.serverRegistry.unauthorizedEvents.collect { expiredServerId ->
            if (expiredServerId == server.id) {
                onSessionExpired()
            }
        }
    }

    // P0-2: Real-time auth revocation SSE stream (/api/v1/auth/events)
    LaunchedEffect(server.id, server.baseUrl) {
        try {
            deps.serverRegistry.sseClientFor(server.baseUrl)
                .streamAuthEvents(endpoint)
                .collect { frame ->
                    val eventName = frame.event.trim().lowercase()
                    if (eventName == FdbSseClient.EVENT_AUTH_REVOKED ||
                        eventName == FdbSseClient.EVENT_SESSION_REVOKED ||
                        eventName == FdbSseClient.EVENT_KILL_SWITCH
                    ) {
                        onSessionExpired()
                    }
                }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            FdbLogger.w("AuthenticatedShell", "Auth SSE stream ended", t)
        }
    }

    val hubUiState by hubViewModel.uiState.collectAsStateWithLifecycle()
    val approvalsUiState by approvalsViewModel.uiState.collectAsStateWithLifecycle()
    val spacesUiState by spacesViewModel.uiState.collectAsStateWithLifecycle()
    val currentKey = (backStack.lastOrNull() as? FdbNavKey) ?: FdbNavKey.Hub

    val popBack: () -> Unit = {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        } else if (currentKey != FdbNavKey.Hub) {
            resetBackStackTo(backStack, FdbNavKey.Hub)
        }
    }

    val hasSpaceDetailInternalBack = currentKey is FdbNavKey.SpaceDetail && (
        spacesUiState.pane == SpacesPane.FILE_PREVIEW ||
            spacesUiState.pane == SpacesPane.SEARCH ||
            (spacesUiState.pane == SpacesPane.TREE && spacesUiState.pathStack.isNotEmpty())
        )

    val hasInternalSubPane = (currentKey is FdbNavKey.Approvals && approvalsUiState.selectedApproval != null) ||
        (currentKey is FdbNavKey.Spaces && spacesUiState.pane != SpacesPane.LIST) ||
        hasSpaceDetailInternalBack

    // Predictive Back handling for sub-screens, internal panes & secondary tabs
    BackHandler(enabled = hasInternalSubPane || backStack.size > 1 || currentKey != FdbNavKey.Hub) {
        if (currentKey is FdbNavKey.Approvals && approvalsUiState.selectedApproval != null) {
            approvalsViewModel.closeDetail()
            return@BackHandler
        }
        if (currentKey is FdbNavKey.Spaces && spacesViewModel.navigateUp()) {
            return@BackHandler
        }
        if (hasSpaceDetailInternalBack && spacesViewModel.navigateUp()) {
            return@BackHandler
        }
        popBack()
    }

    val showBottomBar = currentKey !is FdbNavKey.Chat &&
        currentKey !is FdbNavKey.VoiceCapture &&
        currentKey !is FdbNavKey.KnowledgeBase &&
        currentKey !is FdbNavKey.Tables &&
        currentKey !is FdbNavKey.Calendar &&
        currentKey !is FdbNavKey.Ontology

    val visibleTabs = remember(orgMode, pendingApprovalsCount) {
        ShellNavigationPolicy.visibleTabs(
            orgMode = orgMode,
            pendingApprovalsCount = pendingApprovalsCount,
        ).map(MainTab::fromKind)
    }

    val selectedTab = when (currentKey) {
        FdbNavKey.Hub, is FdbNavKey.ExtensionView -> MainTab.HUB
        FdbNavKey.Approvals, is FdbNavKey.ApprovalDetail -> MainTab.APPROVALS
        FdbNavKey.Spaces, is FdbNavKey.SpaceDetail -> MainTab.SPACES
        FdbNavKey.Settings -> MainTab.SETTINGS
        else -> MainTab.HUB
    }

    val bottomItems = remember(visibleTabs, pendingApprovalsCount) {
        visibleTabs.map { tab ->
            ToneBottomBarItem(
                id = tab.id,
                label = tab.label,
                badgeCount = if (tab == MainTab.APPROVALS) pendingApprovalsCount else 0,
                icon = { selected ->
                    TabVectorIcon(
                        tab = tab,
                        selected = selected,
                        modifier = Modifier.semantics { testTag = "tab_${tab.id}" },
                    )
                },
            )
        }
    }

    val selectedBottomIndex = visibleTabs.indexOf(selectedTab).coerceAtLeast(0)

    val latestPopBack by rememberUpdatedState(popBack)
    val latestHubViewModel by rememberUpdatedState(hubViewModel)
    val latestApprovalsViewModel by rememberUpdatedState(approvalsViewModel)
    val latestSpacesViewModel by rememberUpdatedState(spacesViewModel)
    val latestSettingsViewModel by rememberUpdatedState(settingsViewModel)
    val latestHubSpaces by rememberUpdatedState(hubUiState.spaces)
    val latestSpacesList by rememberUpdatedState(spacesUiState.spaces)
    val latestOnOpenExternalUrl by rememberUpdatedState(onOpenExternalUrl)
    val latestOnOpenDeepLink by rememberUpdatedState(onOpenDeepLink)
    val latestOnBrandUpdated by rememberUpdatedState(onBrandUpdated)
    val latestOnOrgModeChanged by rememberUpdatedState(onOrgModeChanged)
    val latestOnPendingApprovalsCountChanged by rememberUpdatedState(onPendingApprovalsCountChanged)
    val latestOnSessionExpired by rememberUpdatedState(onSessionExpired)
    val latestOnRequestBiometric by rememberUpdatedState(onRequestBiometric)
    val latestOnLoggedOut by rememberUpdatedState(onLoggedOut)
    val latestOnSwitchServer by rememberUpdatedState(onSwitchServer)
    val latestOnAddServer by rememberUpdatedState(onAddServer)
    val latestOnCopyDiagnostic by rememberUpdatedState(onCopyDiagnostic)

    val navContent = remember(backStack, server.id, sessionEpoch) {
        movableContentOf {
            NavDisplay(
                backStack = backStack,
                onBack = { latestPopBack() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                entryProvider = entryProvider {
                    entry<FdbNavKey.Hub> {
                        HubRoute(
                            viewModel = latestHubViewModel,
                            onOpenConversation = { convId ->
                                backStack.add(FdbNavKey.Chat(conversationId = convId))
                            },
                            onOpenApprovals = {
                                selectTopTab(backStack, MainTab.APPROVALS)
                            },
                            onOpenApprovalDetail = { approvalId ->
                                backStack.add(FdbNavKey.ApprovalDetail(approvalId = approvalId))
                            },
                            onOpenSpace = { slug ->
                                backStack.add(FdbNavKey.SpaceDetail(slug = slug))
                            },
                            onOpenVoiceCapture = {
                                backStack.add(FdbNavKey.VoiceCapture)
                            },
                            onOpenExternalUrl = { latestOnOpenExternalUrl(it) },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                            onBrandUpdated = { latestOnBrandUpdated(it) },
                            onOrgModeChanged = { latestOnOrgModeChanged(it) },
                            onPendingApprovalsCountChanged = { latestOnPendingApprovalsCountChanged(it) },
                            onSessionExpired = { latestOnSessionExpired() },
                        )
                    }

                    entry<FdbNavKey.ExtensionView> { extKey ->
                        HubRoute(
                            viewModel = latestHubViewModel,
                            onOpenConversation = { convId ->
                                backStack.add(FdbNavKey.Chat(conversationId = convId))
                            },
                            onOpenApprovals = {
                                selectTopTab(backStack, MainTab.APPROVALS)
                            },
                            onOpenApprovalDetail = { approvalId ->
                                backStack.add(FdbNavKey.ApprovalDetail(approvalId = approvalId))
                            },
                            onOpenSpace = { slug ->
                                backStack.add(FdbNavKey.SpaceDetail(slug = slug))
                            },
                            onOpenVoiceCapture = {
                                backStack.add(FdbNavKey.VoiceCapture)
                            },
                            onOpenExternalUrl = { latestOnOpenExternalUrl(it) },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                            onBrandUpdated = { latestOnBrandUpdated(it) },
                            onOrgModeChanged = { latestOnOrgModeChanged(it) },
                            onPendingApprovalsCountChanged = { latestOnPendingApprovalsCountChanged(it) },
                            onSessionExpired = { latestOnSessionExpired() },
                            initialPluginSlug = extKey.pluginSlug,
                        )
                    }

                    entry<FdbNavKey.Chat> { chatKey ->
                        val chatViewModel: ChatViewModel = hiltViewModel(
                            key = "chat_${server.id}_${sessionEpoch}_${chatKey.conversationId.orEmpty()}",
                        )
                        DisposableEffect(chatViewModel) {
                            onDispose { chatViewModel.disconnectStream() }
                        }
                        ChatRoute(
                            viewModel = chatViewModel,
                            conversationId = chatKey.conversationId,
                            onNavigateBack = { latestPopBack() },
                            onSessionRevoked = { latestOnSessionExpired() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                            onOpenApprovalDetail = { approvalId ->
                                if (!approvalId.isNullOrBlank()) {
                                    navigateToNavKey(backStack, FdbNavKey.ApprovalDetail(approvalId))
                                } else {
                                    selectTopTab(backStack, MainTab.APPROVALS)
                                }
                            },
                        )
                    }

                    entry<FdbNavKey.Approvals> {
                        ApprovalsRoute(
                            viewModel = latestApprovalsViewModel,
                            onPendingCountChanged = { latestOnPendingApprovalsCountChanged(it) },
                            onRequestBiometric = { title, subtitle, onResult ->
                                latestOnRequestBiometric(title, subtitle, onResult)
                            },
                            onSessionExpired = { latestOnSessionExpired() },
                        )
                    }

                    entry<FdbNavKey.ApprovalDetail> { detailKey ->
                        ApprovalsRoute(
                            viewModel = latestApprovalsViewModel,
                            onPendingCountChanged = { latestOnPendingApprovalsCountChanged(it) },
                            onRequestBiometric = { title, subtitle, onResult ->
                                latestOnRequestBiometric(title, subtitle, onResult)
                            },
                            onSessionExpired = { latestOnSessionExpired() },
                            initialApprovalId = detailKey.approvalId,
                            onBackFromDeepLink = { latestPopBack() },
                        )
                    }

                    entry<FdbNavKey.Spaces> {
                        SpacesRoute(
                            viewModel = latestSpacesViewModel,
                            onOpenExternalUrl = { latestOnOpenExternalUrl(it) },
                            onSessionExpired = { latestOnSessionExpired() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                            onOpenApprovalDetail = { approvalId ->
                                if (!approvalId.isNullOrBlank()) {
                                    backStack.add(FdbNavKey.ApprovalDetail(approvalId = approvalId))
                                } else {
                                    selectTopTab(backStack, MainTab.APPROVALS)
                                }
                            },
                        )
                    }

                    entry<FdbNavKey.SpaceDetail> { spaceKey ->
                        SpacesRoute(
                            viewModel = latestSpacesViewModel,
                            onOpenExternalUrl = { latestOnOpenExternalUrl(it) },
                            onSessionExpired = { latestOnSessionExpired() },
                            initialSpaceSlug = spaceKey.slug,
                            onBackFromDeepLink = { latestPopBack() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                            onOpenApprovalDetail = { approvalId ->
                                if (!approvalId.isNullOrBlank()) {
                                    backStack.add(FdbNavKey.ApprovalDetail(approvalId = approvalId))
                                } else {
                                    selectTopTab(backStack, MainTab.APPROVALS)
                                }
                            },
                        )
                    }

                    entry<FdbNavKey.Settings> {
                        SettingsRoute(
                            viewModel = latestSettingsViewModel,
                            onLoggedOut = { latestOnLoggedOut() },
                            onSessionExpired = { latestOnSessionExpired() },
                            onServerSwitched = { latestOnSwitchServer(it) },
                            onAddServerRequested = { latestOnAddServer() },
                            onCopyDiagnostic = { latestOnCopyDiagnostic(it) },
                        )
                    }

                    entry<FdbNavKey.VoiceCapture> {
                        val voiceViewModel: VoiceCaptureViewModel = hiltViewModel(
                            key = "voice_${server.id}_$sessionEpoch",
                        )
                        VoiceCaptureRoute(
                            viewModel = voiceViewModel,
                            availableTargetSpaces = latestSpacesList.ifEmpty { latestHubSpaces },
                            onNavigateBack = { latestPopBack() },
                        )
                    }

                    entry<FdbNavKey.KnowledgeBase> { kbKey ->
                        val kbViewModel: KbViewModel = hiltViewModel(
                            key = "kb_${server.id}_${sessionEpoch}_${kbKey.spaceSlug}",
                        )
                        KbRoute(
                            spaceSlug = kbKey.spaceSlug,
                            viewModel = kbViewModel,
                            onBack = { latestPopBack() },
                            onSessionExpired = { latestOnSessionExpired() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                        )
                    }

                    entry<FdbNavKey.Tables> { tablesKey ->
                        val tablesViewModel: TablesViewModel = hiltViewModel(
                            key = "tables_${server.id}_${sessionEpoch}_${tablesKey.spaceSlug}",
                        )
                        TablesRoute(
                            spaceSlug = tablesKey.spaceSlug,
                            initialTableId = tablesKey.tableId,
                            viewModel = tablesViewModel,
                            onBack = { latestPopBack() },
                            onSessionExpired = { latestOnSessionExpired() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                        )
                    }

                    entry<FdbNavKey.Calendar> { calKey ->
                        val calViewModel: CalendarViewModel = hiltViewModel(
                            key = "calendar_${server.id}_${sessionEpoch}_${calKey.spaceSlug.orEmpty()}",
                        )
                        CalendarRoute(
                            spaceSlug = calKey.spaceSlug,
                            viewModel = calViewModel,
                            onBack = { latestPopBack() },
                            onSessionExpired = { latestOnSessionExpired() },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                        )
                    }

                    entry<FdbNavKey.Ontology> { ontKey ->
                        val ontViewModel: OntologyViewModel = hiltViewModel(
                            key = "ontology_${server.id}_${sessionEpoch}_${ontKey.spaceSlug}",
                        )
                        OntologyRoute(
                            spaceSlug = ontKey.spaceSlug,
                            initialNamespace = ontKey.namespace,
                            viewModel = ontViewModel,
                            onBack = { latestPopBack() },
                            onSessionExpired = { latestOnSessionExpired() },
                            onOpenApprovalDetail = { approvalId ->
                                backStack.add(FdbNavKey.ApprovalDetail(approvalId = approvalId))
                            },
                            onOpenDeepLink = { latestOnOpenDeepLink(it) },
                        )
                    }
                },
            )
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ToneTheme.colors.bg),
    ) {
        val useNavigationRail = maxWidth >= 600.dp
        if (useNavigationRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (showBottomBar) {
                    ToneNavigationRail(
                        items = bottomItems,
                        selectedIndex = selectedBottomIndex,
                        onSelect = { index ->
                            visibleTabs.getOrNull(index)?.let { tab ->
                                selectTopTab(backStack, tab)
                            }
                        },
                        modifier = Modifier.semantics { testTag = "shell_navigation_rail" },
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    navContent()
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(1f)) {
                    navContent()
                }
                if (showBottomBar) {
                    ToneBottomBar(
                        items = bottomItems,
                        selectedIndex = selectedBottomIndex,
                        onSelect = { index ->
                            visibleTabs.getOrNull(index)?.let { tab ->
                                selectTopTab(backStack, tab)
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun resetBackStackTo(backStack: NavBackStack<NavKey>, target: FdbNavKey) {
    backStack.clear()
    backStack.add(target)
}

private fun selectTopTab(backStack: NavBackStack<NavKey>, tab: MainTab) {
    resetBackStackTo(backStack, tab.navKey)
}

private fun navigateToNavKey(backStack: NavBackStack<NavKey>, target: FdbNavKey) {
    when (target) {
        FdbNavKey.Hub, FdbNavKey.Approvals, FdbNavKey.Spaces, FdbNavKey.Settings -> {
            resetBackStackTo(backStack, target)
        }
        else -> {
            if (backStack.isEmpty()) {
                backStack.add(FdbNavKey.Hub)
            }
            backStack.add(target)
        }
    }
}

private fun resolveExternalUrl(serverBaseUrl: String, candidate: String): String? {
    val trimmed = candidate.trim()
    if (trimmed.startsWith("https://", ignoreCase = true)) return trimmed
    if (trimmed.startsWith("/")) {
        return "${serverBaseUrl.trimEnd('/')}$trimmed"
    }
    return null
}

/**
 * Crisp 1.5.dp architectural vector icons for the 4 bottom tabs (obeying P0-06).
 */
@Composable
private fun TabVectorIcon(
    tab: MainTab,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val tint = LocalToneContentColor.current
    Canvas(modifier = modifier.size(18.dp)) {
        val strokeWidth = if (selected) 1.8.dp.toPx() else 1.5.dp.toPx()
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
        val w = size.width
        val h = size.height
        val pad = strokeWidth

        when (tab) {
            MainTab.HUB -> {
                val cell = (w - pad * 3f) / 2f
                val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                drawRoundRect(tint, Offset(pad, pad), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad * 2f + cell, pad), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad, pad * 2f + cell), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad * 2f + cell, pad * 2f + cell), Size(cell, cell), r, style = stroke)
            }

            MainTab.APPROVALS -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(pad, pad),
                    size = Size(w - pad * 2f, h - pad * 2f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.30f, h * 0.52f), Offset(w * 0.45f, h * 0.67f), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.45f, h * 0.67f), Offset(w * 0.72f, h * 0.36f), strokeWidth, StrokeCap.Round)
            }

            MainTab.SPACES -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(pad, h * 0.24f),
                    size = Size(w - pad * 2f, h * 0.64f),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = stroke,
                )
                drawLine(tint, Offset(pad, h * 0.24f), Offset(w * 0.44f, h * 0.24f), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(pad + 1f, h * 0.14f), Offset(w * 0.38f, h * 0.14f), strokeWidth, StrokeCap.Round)
            }

            MainTab.SETTINGS -> {
                drawLine(tint, Offset(pad, h * 0.30f), Offset(w - pad, h * 0.30f), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(pad, h * 0.70f), Offset(w - pad, h * 0.70f), strokeWidth, StrokeCap.Round)
                drawCircle(tint, radius = 2.4.dp.toPx(), center = Offset(w * 0.36f, h * 0.30f), style = stroke)
                drawCircle(tint, radius = 2.4.dp.toPx(), center = Offset(w * 0.66f, h * 0.70f), style = stroke)
            }
        }
    }
}
