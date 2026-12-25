package com.fdbase.mobile.feature.hub

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.model.ApprovalStatus
import com.fdbase.mobile.core.model.UiManifest
import com.fdbase.mobile.core.network.CreateConversationRequest
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.toneir.UiManifestMobileResolver
import com.fdbase.mobile.core.toneir.UiManifestSlotDecision
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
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
            val (bootstrapResult, conversationsResult) = coroutineScope {
                val bootstrapDeferred = async {
                    apiClient.fetchShellBootstrap(endpoint, ifNoneMatch = lastBootstrapEtag)
                }
                val conversationsDeferred = async {
                    apiClient.listConversations(endpoint, limit = 30)
                }
                bootstrapDeferred.await() to conversationsDeferred.await()
            }

            when (bootstrapResult) {
                is AppResult.Success -> {
                    val cached = bootstrapResult.value
                    if (cached.etag != null) {
                        lastBootstrapEtag = cached.etag
                    }
                    val bootstrap = cached.value
                    val liveConversations = conversationsResult.getOrNull()
                    if (liveConversations != null) {
                        offlineCacheStore.cacheConversations(endpoint.serverId, liveConversations)
                    }
                    val conversations = liveConversations
                        ?: offlineCacheStore.readConversations(endpoint.serverId)

                    if (bootstrap != null) {
                        offlineCacheStore.cacheSpaces(endpoint.serverId, bootstrap.spaces)
                        offlineCacheStore.cacheBrand(endpoint.serverId, bootstrap.brand, cached.etag)
                        val (widgets, fallbacks) = resolveHubManifestSlots(bootstrap.uiManifest)
                        val resolvedWorkspace = bootstrap.me?.org?.name?.takeIf { it.isNotBlank() }
                            ?: bootstrap.brand.brandNameZh?.takeIf { it.isNotBlank() }
                            ?: bootstrap.brand.brandName.takeIf { it.isNotBlank() }
                            ?: fallbackWorkspaceName

                        _uiState.update {
                            it.copy(
                                workspaceName = resolvedWorkspace,
                                userDisplayName = bootstrap.me?.user?.displayName.orEmpty(),
                                pendingApprovalsCount = bootstrap.pendingApprovalsCount,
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
                        // 304 Not Modified: keep current workspace data and refresh conversations
                        _uiState.update {
                            it.copy(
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
        if (_uiState.value.isCreatingConversation) return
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
                            conversations = updatedList.toImmutableList(),
                            isCreatingConversation = false,
                            error = null,
                        )
                    }
                    _effects.send(HubEffect.OpenConversation(created.id))
                }

                is AppResult.Failure -> {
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
