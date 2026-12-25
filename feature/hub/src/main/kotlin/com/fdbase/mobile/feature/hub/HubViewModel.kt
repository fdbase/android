package com.fdbase.mobile.feature.hub

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.model.ApprovalStatus
import com.fdbase.mobile.core.model.UiManifest
import com.fdbase.mobile.core.model.WorkspaceCapabilityDiscovery
import com.fdbase.mobile.core.network.CreateConversationRequest
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.toneir.UiManifestMobileResolver
import com.fdbase.mobile.core.toneir.UiManifestSlotDecision
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class HubViewModel(
    private val endpoint: ServerEndpoint,
    private val apiClient: FdbaseApiClient,
    private val offlineCacheStore: OfflineCacheStore,
    private val fallbackWorkspaceName: String = "",
) : ViewModel() {

    private val _uiState = MutableStateFlow(HubUiState(workspaceName = fallbackWorkspaceName))
    val uiState: StateFlow<HubUiState> = _uiState.asStateFlow()

    private val _effects = Channel<HubEffect>(Channel.BUFFERED)
    val effects: Flow<HubEffect> = _effects.receiveAsFlow()

    private var lastBootstrapEtag: String? = null

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val bootstrapResult = apiClient.fetchShellBootstrap(endpoint, ifNoneMatch = lastBootstrapEtag)

            when (bootstrapResult) {
                is AppResult.Success -> {
                    val cached = bootstrapResult.value
                    if (cached.etag != null) {
                        lastBootstrapEtag = cached.etag
                    }
                    val bootstrap = cached.value

                    if (bootstrap != null) {
                        offlineCacheStore.cacheSpaces(endpoint.serverId, bootstrap.spaces)
                        offlineCacheStore.cacheBrand(endpoint.serverId, bootstrap.brand, cached.etag)
                        val (widgets, fallbacks) = resolveHubManifestSlots(bootstrap.uiManifest)
                        val resolvedWorkspace = bootstrap.me?.org?.name?.takeIf { it.isNotBlank() }
                            ?: bootstrap.brand.brandNameZh?.takeIf { it.isNotBlank() }
                            ?: bootstrap.brand.brandName.takeIf { it.isNotBlank() }
                            ?: fallbackWorkspaceName

                        val hubChatCap = WorkspaceCapabilityDiscovery.discoverHubChat(
                            uiManifest = bootstrap.uiManifest,
                            bootstrapCapabilities = bootstrap.capabilities,
                        )
                        val (chatAvailability, conversations) = if (hubChatCap.installed) {
                            fetchConversationsIfAvailable()
                        } else {
                            HubChatAvailability.UNAVAILABLE to emptyList()
                        }

                        _uiState.update {
                            it.copy(
                                workspaceName = resolvedWorkspace,
                                userDisplayName = bootstrap.me?.user?.displayName.orEmpty(),
                                pendingApprovalsCount = bootstrap.pendingApprovalsCount,
                                chatAvailability = chatAvailability,
                                conversations = conversations.toImmutableList(),
                                spaces = bootstrap.spaces.toImmutableList(),
                                nativeWidgets = widgets.toImmutableList(),
                                fallbackCards = fallbacks.toImmutableList(),
                                isLoading = false,
                                isOffline = false,
                                error = null,
                            )
                        }
                        _effects.send(HubEffect.BrandUpdated(bootstrap.brand))
                        _effects.send(HubEffect.PendingApprovalsCountChanged(bootstrap.pendingApprovalsCount))
                    } else {
                        // 304 Not Modified: keep current workspace data and refresh conversations only if Chat is enabled
                        val (chatAvailability, conversations) = if (_uiState.value.chatAvailability == HubChatAvailability.UNAVAILABLE) {
                            HubChatAvailability.UNAVAILABLE to emptyList()
                        } else {
                            fetchConversationsIfAvailable()
                        }
                        _uiState.update {
                            it.copy(
                                chatAvailability = chatAvailability,
                                conversations = conversations.toImmutableList(),
                                isLoading = false,
                                isOffline = false,
                                error = null,
                            )
                        }
                    }
                }

                is AppResult.Failure -> {
                    val err = bootstrapResult.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                        _effects.send(HubEffect.SessionExpired)
                        return@launch
                    }
                    loadOfflineFallback(err)
                }
            }
        }
    }

    private suspend fun fetchConversationsIfAvailable(): Pair<HubChatAvailability, List<com.fdbase.mobile.core.model.ConversationSummary>> {
        return when (val conversationsResult = apiClient.listConversations(endpoint, limit = 30)) {
            is AppResult.Success -> {
                val live = conversationsResult.value
                offlineCacheStore.cacheConversations(endpoint.serverId, live)
                HubChatAvailability.AVAILABLE to live
            }

            is AppResult.Failure -> {
                if (isPluginUnavailableError(conversationsResult.error)) {
                    HubChatAvailability.UNAVAILABLE to emptyList()
                } else {
                    val cached = offlineCacheStore.readConversations(endpoint.serverId)
                    HubChatAvailability.AVAILABLE to cached
                }
            }
        }
    }

    private suspend fun loadOfflineFallback(networkError: com.fdbase.mobile.core.common.HumanError) {
        val cachedConversations = offlineCacheStore.readConversations(endpoint.serverId)
        val cachedSpaces = offlineCacheStore.readSpaces(endpoint.serverId)
        val cachedApprovals = offlineCacheStore.readApprovals(endpoint.serverId)
        val cachedBrand = offlineCacheStore.readBrand(endpoint.serverId)
        val pendingCount = cachedApprovals.count { it.status == ApprovalStatus.PENDING }
        val hasCachedData = cachedConversations.isNotEmpty() || cachedSpaces.isNotEmpty() || cachedBrand != null

        val resolvedWorkspace = cachedBrand?.brandNameZh?.takeIf { it.isNotBlank() }
            ?: cachedBrand?.brandName?.takeIf { it.isNotBlank() }
            ?: _uiState.value.workspaceName.ifBlank { fallbackWorkspaceName }

        _uiState.update {
            it.copy(
                workspaceName = resolvedWorkspace,
                pendingApprovalsCount = pendingCount,
                conversations = cachedConversations.toImmutableList(),
                spaces = cachedSpaces.toImmutableList(),
                isLoading = false,
                isOffline = true,
                error = if (hasCachedData) null else networkError,
            )
        }
        _effects.send(HubEffect.PendingApprovalsCountChanged(pendingCount))
    }

    fun createNewConversation(title: String? = null) {
        if (_uiState.value.isCreatingConversation || !_uiState.value.isChatAvailable) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingConversation = true, error = null) }
            val result = apiClient.createConversation(
                endpoint = endpoint,
                request = CreateConversationRequest(title = title),
            )
            when (result) {
                is AppResult.Success -> {
                    val created = result.value
                    val updatedList = listOf(created) + _uiState.value.conversations.filterNot { it.id == created.id }
                    offlineCacheStore.cacheConversations(endpoint.serverId, updatedList)
                    _uiState.update {
                        it.copy(
                            chatAvailability = HubChatAvailability.AVAILABLE,
                            conversations = updatedList.toImmutableList(),
                            isCreatingConversation = false,
                            error = null,
                        )
                    }
                    _effects.send(HubEffect.OpenConversation(created.id))
                }

                is AppResult.Failure -> {
                    if (isPluginUnavailableError(result.error)) {
                        _uiState.update {
                            it.copy(
                                chatAvailability = HubChatAvailability.UNAVAILABLE,
                                conversations = persistentListOf(),
                                isCreatingConversation = false,
                                error = null,
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isCreatingConversation = false,
                                error = result.error,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun isPluginUnavailableError(error: HumanError): Boolean {
        val diag = error.diagnostic?.lowercase().orEmpty()
        return diag.contains("status_404") ||
            diag.contains("status=404") ||
            diag.contains("status_501") ||
            diag.contains("status=501") ||
            diag.contains("plugin_offline")
    }

    fun onConversationClicked(conversationId: String) {
        viewModelScope.launch {
            _effects.send(HubEffect.OpenConversation(conversationId))
        }
    }

    fun onApprovalsClicked() {
        viewModelScope.launch {
            _effects.send(HubEffect.OpenApprovals)
        }
    }

    fun onSpaceClicked(slug: String) {
        viewModelScope.launch {
            _effects.send(HubEffect.OpenSpace(slug))
        }
    }

    fun onOpenExternalUrl(url: String) {
        viewModelScope.launch {
            _effects.send(HubEffect.OpenExternalUrl(url))
        }
    }

    fun onOpenDeepLink(uri: String) {
        viewModelScope.launch {
            _effects.send(HubEffect.OpenDeepLink(uri))
        }
    }

    private fun resolveHubManifestSlots(
        manifest: UiManifest,
    ): Pair<List<HubNativeWidgetItem>, List<HubFallbackCardItem>> {
        val widgets = mutableListOf<HubNativeWidgetItem>()
        val fallbacks = mutableListOf<HubFallbackCardItem>()
        val sortedSlots = manifest.slots
            .filter { it.slot in HUB_SLOTS }
            .sortedBy { it.order }

        for (slot in sortedSlots) {
            when (val decision = UiManifestMobileResolver.resolve(slot, manifest.allowedEntryOrigins)) {
                is UiManifestSlotDecision.RenderNativeL1 -> {
                    widgets.add(HubNativeWidgetItem(slot = decision.slot, document = decision.document))
                }

                is UiManifestSlotDecision.RenderSummaryCard -> {
                    fallbacks.add(
                        HubFallbackCardItem(
                            slot = decision.slot,
                            fallback = decision.fallback,
                            safeEntryUrl = decision.safeEntryUrl,
                        ),
                    )
                }

                UiManifestSlotDecision.HideSlot,
                is UiManifestSlotDecision.Rejected -> Unit
            }
        }
        return widgets to fallbacks
    }

    companion object {
        private val HUB_SLOTS = setOf(
            "nav.workspace",
            "hub.contextProvider",
            "view.route",
        )
    }
}
