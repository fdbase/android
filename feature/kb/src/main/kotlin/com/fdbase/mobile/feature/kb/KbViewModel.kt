package com.fdbase.mobile.feature.kb

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.model.KbAttentionDoc
import com.fdbase.mobile.core.model.KbProposal
import com.fdbase.mobile.core.model.KbSearchHit
import com.fdbase.mobile.core.network.ActiveServerSessionProvider
import com.fdbase.mobile.core.network.ExpandedWorkspaceApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import dagger.hilt.android.lifecycle.HiltViewModel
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
import javax.inject.Inject

@HiltViewModel
class KbViewModel internal constructor(
    private val savedStateHandle: SavedStateHandle,
    private val endpoint: ServerEndpoint,
    private val apiClient: ExpandedWorkspaceApiClient,
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        activeServerProvider: ActiveServerSessionProvider,
        apiClient: ExpandedWorkspaceApiClient,
    ) : this(
        savedStateHandle,
        resolveEndpoint(savedStateHandle, activeServerProvider),
        apiClient,
    )

    constructor(
        endpoint: ServerEndpoint,
        apiClient: ExpandedWorkspaceApiClient,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ) : this(
        savedStateHandle,
        endpoint,
        apiClient,
    )

    private val _uiState = MutableStateFlow(KbUiState())
    val uiState: StateFlow<KbUiState> = _uiState.asStateFlow()

    private val _effects = Channel<KbEffect>(Channel.BUFFERED)
    val effects: Flow<KbEffect> = _effects.receiveAsFlow()

    fun load(spaceSlug: String) {
        val cleanSlug = spaceSlug.trim()
        if (cleanSlug.isEmpty()) return
        savedStateHandle[KEY_SPACE_SLUG] = cleanSlug
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    spaceSlug = cleanSlug,
                    isLoading = true,
                    error = null,
                    statusNotice = null,
                )
            }
            val (healthRes, taxRes, propRes) = coroutineScope {
                val h = async { apiClient.fetchKbHealth(endpoint, cleanSlug) }
                val t = async { apiClient.listKbTaxonomy(endpoint, cleanSlug) }
                val p = async { apiClient.listKbProposals(endpoint, cleanSlug, status = "pending", limit = 30) }
                Triple(h.await(), t.await(), p.await())
            }

            val authErr = listOf(healthRes, taxRes, propRes)
                .filterIsInstance<AppResult.Failure>()
                .firstOrNull { it.error.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN }
            if (authErr != null) {
                _uiState.update { it.copy(isLoading = false, error = authErr.error) }
                _effects.send(KbEffect.SessionExpired)
                return@launch
            }

            val firstErr = listOf(healthRes, taxRes, propRes)
                .filterIsInstance<AppResult.Failure>()
                .firstOrNull()
                ?.error

            _uiState.update { state ->
                state.copy(
                    isLoading = false,
                    health = healthRes.getOrNull() ?: state.health,
                    taxonomy = taxRes.getOrNull()?.sortedBy { it.sortOrder }?.toImmutableList() ?: state.taxonomy,
                    proposals = propRes.getOrNull()?.proposals?.toImmutableList() ?: state.proposals,
                    error = if (healthRes is AppResult.Success || propRes is AppResult.Success) null else firstErr,
                )
            }
        }
    }

    fun selectTaxonomy(slug: String?) {
        val next = if (_uiState.value.selectedTaxonomySlug == slug) null else slug
        _uiState.update { it.copy(selectedTaxonomySlug = next) }
        val term = _uiState.value.taxonomy.firstOrNull { it.slug == next }
        if (term != null && term.name.isNotBlank()) {
            _uiState.update { it.copy(searchQuery = term.name) }
            submitSearch()
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                hasSearched = if (query.isBlank()) false else it.hasSearched,
                searchHits = if (query.isBlank()) persistentListOf() else it.searchHits,
            )
        }
    }

    fun submitSearch() {
        val state = _uiState.value
        val slug = state.spaceSlug.ifBlank { savedStateHandle.get<String>(KEY_SPACE_SLUG).orEmpty() }
        val query = state.searchQuery.trim()
        if (slug.isEmpty() || query.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, error = null) }
            when (val res = apiClient.searchKb(endpoint, slug, query, limit = 20)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            hasSearched = true,
                            searchHits = res.value.toImmutableList(),
                        )
                    }
                }
                is AppResult.Failure -> {
                    if (res.error.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(isSearching = false, error = res.error) }
                        _effects.send(KbEffect.SessionExpired)
                    } else {
                        _uiState.update { it.copy(isSearching = false, error = res.error) }
                    }
                }
            }
        }
    }

    fun decideProposal(proposalId: String, approve: Boolean, note: String? = null) {
        val slug = _uiState.value.spaceSlug.ifBlank { savedStateHandle.get<String>(KEY_SPACE_SLUG).orEmpty() }
        if (slug.isEmpty() || proposalId.isBlank()) return
        val decision = if (approve) "approved" else "rejected"

        viewModelScope.launch {
            _uiState.update { it.copy(decidingProposalId = proposalId, error = null, statusNotice = null) }
            when (val res = apiClient.decideKbProposal(endpoint, slug, proposalId, decision, note)) {
                is AppResult.Success -> {
                    val remaining = _uiState.value.proposals.filterNot { it.id == proposalId }
                    val notice = when {
                        res.value.conflict -> "提案内容与最新文档存在冲突，请刷新后核对。"
                        approve -> "已批准并应用该知识提案。"
                        else -> "已忽略该知识提案。"
                    }
                    _uiState.update { state ->
                        val nextHealth = state.health?.let { h ->
                            h.copy(pendingProposalsCount = (h.pendingProposalsCount - 1).coerceAtLeast(0))
                        }
                        state.copy(
                            decidingProposalId = null,
                            proposals = remaining.toImmutableList(),
                            health = nextHealth,
                            statusNotice = notice,
                        )
                    }
                }
                is AppResult.Failure -> {
                    if (res.error.recoveryAction == ErrorRecoveryAction.SIGN_IN_AGAIN) {
                        _uiState.update { it.copy(decidingProposalId = null, error = res.error) }
                        _effects.send(KbEffect.SessionExpired)
                    } else {
                        _uiState.update { it.copy(decidingProposalId = null, error = res.error) }
                    }
                }
            }
        }
    }

    fun openHitPreview(hit: KbSearchHit) {
        val title = hit.headingPath.ifBlank { hit.sourceUri.substringAfterLast('/').ifBlank { "知识片段" } }
        val body = buildString {
            if (hit.headingPath.isNotBlank()) {
                appendLine("### ${hit.headingPath}")
                appendLine()
            }
            appendLine(hit.snippet.ifBlank { "暂无正文摘要。" })
        }
        _uiState.update {
            it.copy(
                previewDoc = KbInlineDocPreview(
                    title = title,
                    subtitle = hit.sourceUri.ifBlank { hit.sourceKind },
                    markdownContent = body,
                    sourcePath = hit.sourceUri.takeIf { uri -> uri.isNotBlank() },
                ),
            )
        }
    }

    fun openProposalPreview(proposal: KbProposal) {
        val body = buildString {
            if (proposal.rationale.isNotBlank()) {
                appendLine("**变更说明**")
                appendLine(proposal.rationale)
                appendLine()
            }
            if (proposal.summaryPoints.isNotEmpty()) {
                proposal.summaryPoints.forEach { pt -> appendLine("- $pt") }
                appendLine()
            }
            if (proposal.proposedContent.isNotBlank()) {
                appendLine(proposal.proposedContent)
            } else if (proposal.unifiedDiff.isNotBlank()) {
                appendLine("```diff")
                appendLine(proposal.unifiedDiff)
                appendLine("```")
            }
        }.ifBlank { "该提案暂无更多正文内容。" }

        _uiState.update {
            it.copy(
                previewDoc = KbInlineDocPreview(
                    title = proposal.title.ifBlank { "知识治理提案" },
                    subtitle = proposal.targetRelPath.ifBlank { proposal.proposalType },
                    markdownContent = body,
                    sourcePath = proposal.targetRelPath.takeIf { path -> path.isNotBlank() },
                ),
            )
        }
    }

    fun openAttentionDocPreview(doc: KbAttentionDoc) {
        val body = buildString {
            appendLine("- 路径：`${doc.relPath}`")
            appendLine("- 生命周期：${doc.lifecycleStatus.ifBlank { "待确认" }}")
            appendLine("- 复核状态：${doc.reviewState.ifBlank { "待复核" }}")
            val nextReview = doc.nextReviewAt
            if (!nextReview.isNullOrBlank()) {
                appendLine("- 下次复核：${nextReview.take(10)}")
            }
        }
        _uiState.update {
            it.copy(
                previewDoc = KbInlineDocPreview(
                    title = doc.name.ifBlank { doc.relPath.substringAfterLast('/') },
                    subtitle = doc.relPath,
                    markdownContent = body,
                    sourcePath = doc.relPath,
                ),
            )
        }
    }

    fun closePreview() {
        _uiState.update { it.copy(previewDoc = null) }
    }

    fun dismissStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun openSpaceDeepLink() {
        val slug = _uiState.value.spaceSlug
        if (slug.isBlank()) return
        viewModelScope.launch {
            _effects.send(KbEffect.OpenDeepLink("fdb://spaces/$slug"))
        }
    }

    companion object {
        private const val KEY_SERVER_ID = "kb_server_id"
        private const val KEY_BASE_URL = "kb_base_url"
        private const val KEY_SPACE_SLUG = "kb_space_slug"

        private fun resolveEndpoint(
            savedStateHandle: SavedStateHandle,
            activeServerProvider: ActiveServerSessionProvider,
        ): ServerEndpoint {
            val active = activeServerProvider.activeEndpoint
            if (active != null) {
                savedStateHandle[KEY_SERVER_ID] = active.serverId
                savedStateHandle[KEY_BASE_URL] = active.baseUrl
                return active
            }
            return ServerEndpoint(
                serverId = savedStateHandle.get<String>(KEY_SERVER_ID).orEmpty(),
                baseUrl = savedStateHandle.get<String>(KEY_BASE_URL).orEmpty(),
            )
        }
    }
}
