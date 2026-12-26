package com.fdbase.mobile

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.diagnostics.PendingCrashReport
import com.fdbase.mobile.core.model.BrandConfig
import com.fdbase.mobile.core.model.FdbDeepLinkParser
import com.fdbase.mobile.core.model.FdbRoute
import com.fdbase.mobile.core.model.ServerProfile
import com.fdbase.mobile.core.model.ShellNavigationPolicy
import com.fdbase.mobile.core.model.ShellTabKind
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.tone.LocalToneContentColor
import com.fdbase.mobile.core.tone.ToneBottomBar
import com.fdbase.mobile.core.tone.ToneBottomBarItem
import com.fdbase.mobile.core.tone.ToneBrandOverride
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneL2Disclosure
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import com.fdbase.mobile.feature.approvals.ApprovalsRoute
import com.fdbase.mobile.feature.approvals.ApprovalsViewModel
import com.fdbase.mobile.feature.chat.ChatRoute
import com.fdbase.mobile.feature.chat.ChatViewModel
import com.fdbase.mobile.feature.hub.HubRoute
import com.fdbase.mobile.feature.hub.HubViewModel
import com.fdbase.mobile.feature.onboarding.OnboardingRoute
import com.fdbase.mobile.feature.onboarding.OnboardingViewModel
import com.fdbase.mobile.feature.settings.SettingsRoute
import com.fdbase.mobile.feature.settings.SettingsViewModel
import com.fdbase.mobile.feature.spaces.SpacesRoute
import com.fdbase.mobile.feature.spaces.SpacesViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

private enum class MainTab(
    val kind: ShellTabKind,
    val id: String,
    val label: String,
    val route: FdbRoute,
) {
    HUB(ShellTabKind.HUB, "hub", "指挥中心", FdbRoute.Hub),
    APPROVALS(ShellTabKind.APPROVALS, "approvals", "审批", FdbRoute.Approvals),
    SPACES(ShellTabKind.SPACES, "spaces", "空间", FdbRoute.Spaces),
    SETTINGS(ShellTabKind.SETTINGS, "settings", "设置", FdbRoute.Settings),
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
    container: FdbAppContainer,
    themeMode: ThemeMode,
    pendingDeepLinkFlow: StateFlow<String?>,
    onConsumeDeepLink: () -> Unit,
    onLaunchCustomTab: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onRequestBiometric: (title: String, subtitle: String, onResult: (Boolean) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()

    var isRestoringSession by remember { mutableStateOf(true) }
    var activeServer by remember { mutableStateOf<ServerProfile?>(null) }
    var isAddingServer by remember { mutableStateOf(false) }
    var brandConfig by remember { mutableStateOf<BrandConfig?>(null) }
    var orgMode by remember { mutableStateOf<String?>(null) }
    var pendingApprovalsCount by remember { mutableIntStateOf(0) }
    var pendingCrashReport by remember { mutableStateOf<PendingCrashReport?>(null) }
    var crashNoteInput by remember { mutableStateOf("") }
    var isSendingCrash by remember { mutableStateOf(false) }
    var crashRecoveryError by remember { mutableStateOf<HumanError?>(null) }

    val backStack = remember { mutableStateListOf<FdbRoute>(FdbRoute.Hub) }

    // Initial asynchronous session restore (zero blocking main-thread I/O)
    LaunchedEffect(container) {
        val restored = withContext(container.dispatchers.io) {
            val server = container.offlineCacheStore.getActiveServerProfile()
                ?: container.offlineCacheStore.listServerProfiles().firstOrNull()
            if (server != null) {
                container.hydrateSpkiPinsForServer(server.id, server.baseUrl)
                val creds = container.credentialVault.readCredentials(server.id)
                if (creds?.hasAuthSecret == true) {
                    val cachedBrand = container.offlineCacheStore.readBrand(server.id)
                    server to cachedBrand
                } else {
                    null
                }
            } else {
                null
            }
        }
        val pendingCrash = withContext(container.dispatchers.io) {
            container.collectHistoricalProcessExits()
            container.diagnosticsService.listPendingCrashes().firstOrNull()
        }
        activeServer = restored?.first
        brandConfig = restored?.second
        pendingCrashReport = pendingCrash
        isRestoringSession = false

        scope.launch {
            container.diagnosticsService.sendTelemetryIfDue(
                appVersion = container.clientVersion,
                osVersion = "Android ${Build.VERSION.RELEASE ?: "unknown"} (API ${Build.VERSION.SDK_INT})",
            )
        }
    }

    val onboardingViewModel = remember(container) {
        OnboardingViewModel(
            apiClient = container.apiClient,
            credentialVault = container.credentialVault,
            offlineCacheStore = container.offlineCacheStore,
            oidcCoordinator = container.oidcCoordinator,
            clientVersion = container.clientVersion,
            allowDebugLoopbackHttp = container.allowDebugLoopbackHttp,
            diagnosticsService = container.diagnosticsService,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" },
            onSpkiPinApproved = { host, pin, replace -> container.registerSpkiPin(host, pin, replace = replace) },
        )
    }

    // Consume deep links (`fdb://pair`, `fdb://auth/callback`, `fdb://hub|chat|approvals|spaces|settings`)
    LaunchedEffect(pendingDeepLinkFlow, isRestoringSession) {
        if (isRestoringSession) return@LaunchedEffect
        pendingDeepLinkFlow.collect { rawUri ->
            if (rawUri.isNullOrBlank()) return@collect
            onConsumeDeepLink()

            val parsedUri = runCatching { URI(rawUri.trim()) }.getOrNull()
            if (parsedUri?.scheme.equals("fdb", ignoreCase = true) &&
                parsedUri?.host.equals("auth", ignoreCase = true)
            ) {
                if (onboardingViewModel.hasPendingOidcSession) {
                    if (activeServer != null) {
                        isAddingServer = true
                    }
                    onboardingViewModel.handleOidcCallback(rawUri)
                }
                return@collect
            }

            when (val route = FdbDeepLinkParser.parse(rawUri)) {
                is FdbRoute.AuthCallback -> {
                    if (onboardingViewModel.hasPendingOidcSession) {
                        if (activeServer != null) {
                            isAddingServer = true
                        }
                        onboardingViewModel.handleOidcCallback(route.rawUri)
                    }
                }

                is FdbRoute.PairConfirm -> {
                    if (activeServer != null) {
                        isAddingServer = true
                    }
                    onboardingViewModel.handlePairDeepLink(route.origin, route.code)
                }

                is FdbRoute.Hub,
                is FdbRoute.Chat,
                is FdbRoute.Approvals,
                is FdbRoute.ApprovalDetail,
                is FdbRoute.Spaces,
                is FdbRoute.SpaceDetail,
                is FdbRoute.Settings,
                is FdbRoute.VoiceCapture,
                is FdbRoute.ExtensionView -> {
                    if (activeServer != null) {
                        isAddingServer = false
                        navigateToRoute(backStack, route)
                    }
                }

                FdbRoute.Onboarding, null -> Unit
            }
        }
    }

    ToneTheme(
        themeMode = themeMode,
        brandOverride = ToneBrandOverride.from(brandConfig?.palette),
    ) {
        val colors = ToneTheme.colors
        val server = activeServer

        when {
            isRestoringSession -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bg),
                )
            }

            server == null || isAddingServer -> {
                if (isAddingServer && server != null) {
                    BackHandler { isAddingServer = false }
                }
                OnboardingRoute(
                    viewModel = onboardingViewModel,
                    onAuthenticated = { newProfile ->
                        activeServer = newProfile
                        brandConfig = null
                        orgMode = null
                        pendingApprovalsCount = 0
                        isAddingServer = false
                        backStack.clear()
                        backStack.add(FdbRoute.Hub)
                    },
                    onLaunchCustomTab = onLaunchCustomTab,
                    canNavigateBack = isAddingServer && server != null,
                    onNavigateBack = { isAddingServer = false },
                )
            }

            else -> {
                val transitionAfterServerSignOut: suspend (ServerProfile, Boolean) -> Unit = { endedServer, clearSpkiPins ->
                    val nextActive = withContext(container.dispatchers.io) {
                        container.abortAndPurgeVoiceCapture(
                            serverId = endedServer.id,
                            reason = if (clearSpkiPins) "logout" else "session_expired",
                        )
                        if (clearSpkiPins) {
                            container.clearSpkiPinsForBaseUrl(endedServer.baseUrl)
                        }
                        val remaining = container.offlineCacheStore.listServerProfiles()
                            .firstOrNull { candidate ->
                                candidate.id != endedServer.id &&
                                    container.credentialVault.readCredentials(candidate.id)?.hasAuthSecret == true
                            }
                        if (remaining != null) {
                            container.offlineCacheStore.setActiveServer(remaining.id)
                            container.hydrateSpkiPinsForServer(remaining.id, remaining.baseUrl)
                            val nextBrand = container.offlineCacheStore.readBrand(remaining.id)
                            remaining to nextBrand
                        } else {
                            null
                        }
                    }
                    if (nextActive != null) {
                        activeServer = nextActive.first
                        brandConfig = nextActive.second
                        orgMode = null
                        pendingApprovalsCount = 0
                        backStack.clear()
                        backStack.add(FdbRoute.Hub)
                    } else {
                        activeServer = null
                        brandConfig = null
                        orgMode = null
                        pendingApprovalsCount = 0
                        backStack.clear()
                        backStack.add(FdbRoute.Hub)
                    }
                }

                AuthenticatedShell(
                    container = container,
                    server = server,
                    backStack = backStack,
                    orgMode = orgMode,
                    pendingApprovalsCount = pendingApprovalsCount,
                    onOrgModeChanged = { orgMode = it },
                    onPendingApprovalsCountChanged = { pendingApprovalsCount = it },
                    onBrandUpdated = { brandConfig = it },
                    onOpenExternalUrl = { url ->
                        val resolved = resolveExternalUrl(server.baseUrl, url)
                        if (resolved != null) onOpenExternalUrl(resolved)
                    },
                    onOpenDeepLink = { uri ->
                        FdbDeepLinkParser.parse(uri)?.let { route ->
                            if (route is FdbRoute.PairConfirm) {
                                isAddingServer = true
                                onboardingViewModel.handlePairDeepLink(route.origin, route.code)
                            } else {
                                navigateToRoute(backStack, route)
                            }
                        }
                    },
                    onCopyDiagnostic = onCopyText,
                    onRequestBiometric = onRequestBiometric,
                    onSwitchServer = { switched ->
                        scope.launch {
                            val nextBrand = withContext(container.dispatchers.io) {
                                if (switched.id != server.id) {
                                    container.abortActiveVoiceCapture(server.id, reason = "server_switched")
                                }
                                container.hydrateSpkiPinsForServer(switched.id, switched.baseUrl)
                                container.offlineCacheStore.readBrand(switched.id)
                            }
                            brandConfig = nextBrand
                            orgMode = null
                            pendingApprovalsCount = 0
                            activeServer = switched
                            backStack.clear()
                            backStack.add(FdbRoute.Hub)
                        }
                    },
                    onAddServer = { isAddingServer = true },
                    onSessionExpired = {
                        scope.launch {
                            withContext(container.dispatchers.io) {
                                container.abortAndPurgeVoiceCapture(server.id, reason = "session_expired")
                                val existing = container.credentialVault.readCredentials(server.id)
                                if (existing != null && existing.spkiPins.isNotEmpty()) {
                                    container.credentialVault.saveCredentials(
                                        server.id,
                                        existing.copy(
                                            bearerToken = null,
                                            sessionCookie = null,
                                            refreshHint = null,
                                            sessionId = null,
                                            tokenExpiresAt = null,
                                        ),
                                    )
                                } else {
                                    container.credentialVault.clearServer(server.id)
                                }
                            }
                            transitionAfterServerSignOut(server, false)
                        }
                    },
                    onLoggedOut = {
                        scope.launch {
                            transitionAfterServerSignOut(server, true)
                        }
                    },
                )
            }
        }
    
        // Non-blocking Tone UI Crash Recovery Sheet
        val activeCrash = pendingCrashReport
        ToneBottomSheet(
            visible = activeCrash != null,
            onDismissRequest = {
                activeCrash?.let { report ->
                    scope.launch {
                        container.diagnosticsService.discardPendingCrash(report.id)
                        crashNoteInput = ""
                        crashRecoveryError = null
                        pendingCrashReport = container.diagnosticsService.listPendingCrashes().firstOrNull()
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
                                    container.diagnosticsService.discardPendingCrash(activeCrash.id)
                                    crashNoteInput = ""
                                    crashRecoveryError = null
                                    pendingCrashReport = container.diagnosticsService.listPendingCrashes().firstOrNull()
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
                                    val res = container.diagnosticsService.sendPendingCrash(
                                        id = activeCrash.id,
                                        userNote = crashNoteInput.trim().takeIf { it.isNotEmpty() },
                                    )
                                    isSendingCrash = false
                                    when (res) {
                                        is AppResult.Success -> {
                                            crashNoteInput = ""
                                            pendingCrashReport = container.diagnosticsService.listPendingCrashes().firstOrNull()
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
    container: FdbAppContainer,
    server: ServerProfile,
    backStack: MutableList<FdbRoute>,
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

    val hubViewModel = remember(endpoint) {
        HubViewModel(
            endpoint = endpoint,
            apiClient = container.apiClient,
            offlineCacheStore = container.offlineCacheStore,
            fallbackWorkspaceName = server.name,
        )
    }
    val approvalsViewModel = remember(endpoint) {
        ApprovalsViewModel(
            endpoint = endpoint,
            apiClient = container.apiClient,
            offlineCacheStore = container.offlineCacheStore,
        )
    }
    val spacesViewModel = remember(endpoint) {
        SpacesViewModel(
            endpoint = endpoint,
            apiClient = container.apiClient,
            offlineCacheStore = container.offlineCacheStore,
        )
    }
    val settingsViewModel = remember(endpoint) {
        SettingsViewModel(
            endpoint = endpoint,
            apiClient = container.apiClient,
            credentialVault = container.credentialVault,
            offlineCacheStore = container.offlineCacheStore,
            themePreferenceStore = container.themePreferenceStore,
            diagnosticsService = container.diagnosticsService,
            appVersion = container.clientVersion,
        )
    }

    val approvalsUiState by approvalsViewModel.uiState.collectAsStateWithLifecycle()
    val spacesUiState by spacesViewModel.uiState.collectAsStateWithLifecycle()
    val currentRoute = backStack.lastOrNull() ?: FdbRoute.Hub

    val popBack: () -> Unit = {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        } else if (currentRoute != FdbRoute.Hub) {
            backStack[0] = FdbRoute.Hub
        }
    }

    val hasInternalSubPane = (currentRoute is FdbRoute.Approvals && approvalsUiState.selectedApproval != null) ||
        (currentRoute is FdbRoute.Spaces && spacesUiState.pane != com.fdbase.mobile.feature.spaces.SpacesPane.LIST)

    // Predictive Back handling for sub-screens, internal panes & secondary tabs
    BackHandler(enabled = hasInternalSubPane || backStack.size > 1 || currentRoute != FdbRoute.Hub) {
        if (currentRoute is FdbRoute.Approvals && approvalsUiState.selectedApproval != null) {
            approvalsViewModel.closeDetail()
            return@BackHandler
        }
        if (currentRoute is FdbRoute.Spaces && spacesViewModel.navigateUp()) {
            return@BackHandler
        }
        popBack()
    }

    if (currentRoute is FdbRoute.Chat) {
        val convId = currentRoute.conversationId ?: "default"
        val chatViewModel = remember(endpoint, convId) {
            ChatViewModel(
                endpoint = endpoint,
                conversationId = convId,
                apiClient = container.apiClient,
                eventStreamSource = container.chatEventStreamSource(endpoint.baseUrl),
                offlineCacheStore = container.offlineCacheStore,
            )
        }
        DisposableEffect(chatViewModel) {
            onDispose { chatViewModel.disconnectStream() }
        }
        ChatRoute(
            viewModel = chatViewModel,
            onNavigateBack = popBack,
            onSessionRevoked = onSessionExpired,
            onOpenDeepLink = onOpenDeepLink,
            onOpenApprovalDetail = { approvalId ->
                if (!approvalId.isNullOrBlank()) {
                    navigateToRoute(backStack, FdbRoute.ApprovalDetail(approvalId))
                } else {
                    selectTopTab(backStack, MainTab.APPROVALS)
                }
            },
        )
        return
    }

    val visibleTabs = remember(orgMode, pendingApprovalsCount) {
        ShellNavigationPolicy.visibleTabs(
            orgMode = orgMode,
            pendingApprovalsCount = pendingApprovalsCount,
        ).map(MainTab::fromKind)
    }

    val selectedTab = when (currentRoute) {
        FdbRoute.Hub, is FdbRoute.ExtensionView -> MainTab.HUB
        FdbRoute.Approvals, is FdbRoute.ApprovalDetail -> MainTab.APPROVALS
        FdbRoute.Spaces, is FdbRoute.SpaceDetail -> MainTab.SPACES
        FdbRoute.Settings -> MainTab.SETTINGS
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ToneTheme.colors.bg),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            when (currentRoute) {
                FdbRoute.Hub, is FdbRoute.ExtensionView -> {
                    val requestedPluginSlug = (currentRoute as? FdbRoute.ExtensionView)?.pluginSlug
                    HubRoute(
                        viewModel = hubViewModel,
                        onOpenConversation = { convId ->
                            backStack.add(FdbRoute.Chat(conversationId = convId))
                        },
                        onOpenApprovals = {
                            selectTopTab(backStack, MainTab.APPROVALS)
                        },
                        onOpenApprovalDetail = { approvalId ->
                            backStack.add(FdbRoute.ApprovalDetail(approvalId = approvalId))
                        },
                        onOpenSpace = { slug ->
                            backStack.add(FdbRoute.SpaceDetail(slug = slug))
                        },
                        onOpenExternalUrl = onOpenExternalUrl,
                        onOpenDeepLink = onOpenDeepLink,
                        onBrandUpdated = onBrandUpdated,
                        onOrgModeChanged = onOrgModeChanged,
                        onPendingApprovalsCountChanged = onPendingApprovalsCountChanged,
                        onSessionExpired = onSessionExpired,
                        initialPluginSlug = requestedPluginSlug,
                    )
                }

                FdbRoute.Approvals, is FdbRoute.ApprovalDetail -> {
                    val detailId = (currentRoute as? FdbRoute.ApprovalDetail)?.approvalId
                    ApprovalsRoute(
                        viewModel = approvalsViewModel,
                        onPendingCountChanged = onPendingApprovalsCountChanged,
                        onRequestBiometric = onRequestBiometric,
                        onSessionExpired = onSessionExpired,
                        initialApprovalId = detailId,
                        onBackFromDeepLink = if (detailId != null) popBack else null,
                    )
                }

                FdbRoute.Spaces, is FdbRoute.SpaceDetail -> {
                    val slug = (currentRoute as? FdbRoute.SpaceDetail)?.slug
                    SpacesRoute(
                        viewModel = spacesViewModel,
                        onOpenExternalUrl = onOpenExternalUrl,
                        onSessionExpired = onSessionExpired,
                        initialSpaceSlug = slug,
                        onOpenDeepLink = onOpenDeepLink,
                        onOpenApprovalDetail = { approvalId ->
                            if (!approvalId.isNullOrBlank()) {
                                backStack.add(FdbRoute.ApprovalDetail(approvalId = approvalId))
                            } else {
                                selectTopTab(backStack, MainTab.APPROVALS)
                            }
                        },
                    )
                }

                FdbRoute.Settings -> {
                    SettingsRoute(
                        viewModel = settingsViewModel,
                        onLoggedOut = onLoggedOut,
                        onServerSwitched = onSwitchServer,
                        onAddServerRequested = onAddServer,
                        onCopyDiagnostic = onCopyDiagnostic,
                    )
                }

                else -> Unit
            }
        }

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

private fun selectTopTab(backStack: MutableList<FdbRoute>, tab: MainTab) {
    backStack.clear()
    backStack.add(tab.route)
}

private fun navigateToRoute(backStack: MutableList<FdbRoute>, route: FdbRoute) {
    when (route) {
        FdbRoute.Hub, FdbRoute.Approvals, FdbRoute.Spaces, FdbRoute.Settings -> {
            backStack.clear()
            backStack.add(route)
        }
        else -> {
            if (backStack.isEmpty()) {
                backStack.add(FdbRoute.Hub)
            }
            backStack.add(route)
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
                // Architectural 2x2 command grid
                val cell = (w - pad * 3f) / 2f
                val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                drawRoundRect(tint, Offset(pad, pad), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad * 2f + cell, pad), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad, pad * 2f + cell), Size(cell, cell), r, style = stroke)
                drawRoundRect(tint, Offset(pad * 2f + cell, pad * 2f + cell), Size(cell, cell), r, style = stroke)
            }

            MainTab.APPROVALS -> {
                // Rounded check box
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
                // Minimal folder outline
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
                // Minimal sliders icon
                drawLine(tint, Offset(pad, h * 0.30f), Offset(w - pad, h * 0.30f), strokeWidth, StrokeCap.Round)
                drawLine(tint, Offset(pad, h * 0.70f), Offset(w - pad, h * 0.70f), strokeWidth, StrokeCap.Round)
                drawCircle(tint, radius = 2.4.dp.toPx(), center = Offset(w * 0.36f, h * 0.30f), style = stroke)
                drawCircle(tint, radius = 2.4.dp.toPx(), center = Offset(w * 0.66f, h * 0.70f), style = stroke)
            }
        }
    }
}
