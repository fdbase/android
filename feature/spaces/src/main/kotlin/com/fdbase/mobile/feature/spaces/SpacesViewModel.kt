package com.fdbase.mobile.feature.spaces

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.model.FileTreeNode
import com.fdbase.mobile.core.model.FileTreeNodeKind
import com.fdbase.mobile.core.model.SearchHit
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.model.UiManifest
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.toneir.UiManifestMobileResolver
import com.fdbase.mobile.core.toneir.UiManifestSlotDecision
import kotlinx.collections.immutable.persistentListOf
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

class SpacesViewModel(
    private val endpoint: ServerEndpoint,
    private val apiClient: FdbaseApiClient,
    private val offlineCacheStore: OfflineCacheStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SpacesUiState())
    val uiState: StateFlow<SpacesUiState> = _uiState.asStateFlow()

    private val _effects = Channel<SpacesEffect>(Channel.BUFFERED)
    val effects: Flow<SpacesEffect> = _effects.receiveAsFlow()

    fun loadSpaces() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val (spacesResult, manifestResult) = coroutineScope {
                val spacesDeferred = async { apiClient.listSpaces(endpoint) }
                val manifestDeferred = async { apiClient.fetchUiManifest(endpoint) }
                spacesDeferred.await() to manifestDeferred.await()
            }

            when (spacesResult) {
                is AppResult.Success -> {
                    val spaces = spacesResult.value
                    offlineCacheStore.cacheSpaces(endpoint.serverId, spaces)
                    val fallbacks = manifestResult.getOrNull()?.let(::resolveSpaceFallbacks).orEmpty()
                    _uiState.update {
                        it.copy(
                            spaces = spaces.toImmutableList(),
                            fallbackCards = fallbacks.toImmutableList(),
                            isLoading = false,
                            isOffline = false,
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    val err = spacesResult.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                        _effects.send(SpacesEffect.SessionExpired)
                        return@launch
                    }
                    val cached = offlineCacheStore.readSpaces(endpoint.serverId)
                    _uiState.update {
                        it.copy(
                            spaces = cached.toImmutableList(),
                            isLoading = false,
                            isOffline = true,
                            error = if (cached.isNotEmpty()) null else err,
                        )
                    }
                }
            }
        }
    }

    fun openSpace(space: SpaceSummary) {
        loadTree(space = space, path = "", nextStack = emptyList())
    }

    fun openSpaceBySlug(slug: String) {
        val existing = _uiState.value.spaces.firstOrNull { it.slug == slug }
            ?: SpaceSummary(id = slug, slug = slug, name = slug)
        openSpace(existing)
    }

    fun openTreeNode(node: FileTreeNode) {
        val space = _uiState.value.activeSpace ?: return
        when (node.kind) {
            FileTreeNodeKind.DIRECTORY -> {
                val nextStack = _uiState.value.pathStack + _uiState.value.currentPath
                loadTree(space = space, path = node.path, nextStack = nextStack)
            }

            FileTreeNodeKind.FILE -> {
                loadFilePreview(spaceSlug = space.slug, path = node.path)
            }
        }
    }

    fun openSearchHit(hit: SearchHit) {
        val path = hit.path?.takeIf { it.isNotBlank() } ?: return
        val matchedSpace = _uiState.value.spaces.firstOrNull { it.slug == hit.spaceSlug }
            ?: SpaceSummary(id = hit.spaceSlug, slug = hit.spaceSlug, name = hit.spaceSlug)
        _uiState.update { it.copy(activeSpace = matchedSpace) }
        loadFilePreview(spaceSlug = hit.spaceSlug, path = path)
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                error = null,
                pane = if (query.isBlank() && it.pane == SpacesPane.SEARCH) {
                    if (it.activeSpace != null) SpacesPane.TREE else SpacesPane.LIST
                } else {
                    it.pane
                },
            )
        }
    }

    fun submitSearch() {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) return
        val scopedSlug = _uiState.value.activeSpace?.slug

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pane = SpacesPane.SEARCH,
                    isSearching = true,
                    error = null,
                )
            }
            when (val result = apiClient.search(endpoint, query = query, spaceSlug = scopedSlug, limit = 30)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            searchHits = result.value.toImmutableList(),
                            isSearching = false,
                            isOffline = false,
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    val err = result.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isSearching = false, error = err) }
                        _effects.send(SpacesEffect.SessionExpired)
                    } else {
                        _uiState.update { it.copy(isSearching = false, error = err) }
                    }
                }
            }
        }
    }

    fun navigateUp(): Boolean {
        val state = _uiState.value
        return when (state.pane) {
            SpacesPane.FILE_PREVIEW -> {
                _uiState.update {
                    it.copy(
                        pane = if (it.activeSpace != null) SpacesPane.TREE else SpacesPane.LIST,
                        previewFile = null,
                        error = null,
                    )
                }
                true
            }

            SpacesPane.SEARCH -> {
                _uiState.update {
                    it.copy(
                        pane = if (it.activeSpace != null) SpacesPane.TREE else SpacesPane.LIST,
                        searchHits = persistentListOf(),
                        error = null,
                    )
                }
                true
            }

            SpacesPane.TREE -> {
                val space = state.activeSpace
                if (space != null && state.pathStack.isNotEmpty()) {
                    val parentPath = state.pathStack.last()
                    val remaining = state.pathStack.dropLast(1)
                    loadTree(space = space, path = parentPath, nextStack = remaining)
                } else {
                    _uiState.update {
                        it.copy(
                            pane = SpacesPane.LIST,
                            activeSpace = null,
                            currentPath = "",
                            pathStack = persistentListOf(),
                            treeNodes = persistentListOf(),
                            error = null,
                        )
                    }
                }
                true
            }

            SpacesPane.LIST -> false
        }
    }

    fun onOpenExternalUrl(url: String) {
        viewModelScope.launch {
            _effects.send(SpacesEffect.OpenExternalUrl(url))
        }
    }

    private fun loadTree(
        space: SpaceSummary,
        path: String,
        nextStack: List<String>,
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pane = SpacesPane.TREE,
                    activeSpace = space,
                    currentPath = path,
                    pathStack = nextStack.toImmutableList(),
                    isLoading = true,
                    error = null,
                )
            }
            val result = apiClient.fetchSpaceTree(
                endpoint = endpoint,
                spaceSlug = space.slug,
                path = path.takeIf { it.isNotBlank() },
            )
            when (result) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            treeNodes = result.value.toImmutableList(),
                            isLoading = false,
                            isOffline = false,
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    val err = result.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                        _effects.send(SpacesEffect.SessionExpired)
                    } else {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                    }
                }
            }
        }
    }

    private fun loadFilePreview(spaceSlug: String, path: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pane = SpacesPane.FILE_PREVIEW,
                    previewFile = null,
                    isLoading = true,
                    error = null,
                )
            }
            when (val result = apiClient.fetchSpaceFile(endpoint, spaceSlug, path)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            previewFile = result.value,
                            isLoading = false,
                            isOffline = false,
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    val err = result.error
                    if (err.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                        _effects.send(SpacesEffect.SessionExpired)
                    } else {
                        _uiState.update { it.copy(isLoading = false, error = err) }
                    }
                }
            }
        }
    }

    private fun resolveSpaceFallbacks(manifest: UiManifest): List<SpaceFallbackCardItem> {
        return manifest.slots
            .filter { it.slot in SPACE_SLOTS }
            .sortedBy { it.order }
            .mapNotNull { slot ->
                when (val decision = UiManifestMobileResolver.resolve(slot, manifest.allowedEntryOrigins)) {
                    is UiManifestSlotDecision.RenderSummaryCard -> SpaceFallbackCardItem(
                        slot = decision.slot,
                        fallback = decision.fallback,
                        safeEntryUrl = decision.safeEntryUrl,
                    )
                    else -> null
                }
            }
    }

    companion object {
        private val SPACE_SLOTS = setOf(
            "space.rightPanel",
            "space.previewTab",
            "space.fileAction",
            "resource.drawer",
        )
    }
}
