package com.fdbase.mobile.feature.spaces

import androidx.compose.runtime.Immutable
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.FileTreeNode
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.SearchHit
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.model.UiManifestSlot
import com.fdbase.mobile.core.network.SpaceFileContent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

enum class SpacesPane {
    LIST,
    TREE,
    FILE_PREVIEW,
    SEARCH,
}

@Immutable
data class SpaceFallbackCardItem(
    val slot: UiManifestSlot,
    val fallback: MobileFallbackPolicy,
    val safeEntryUrl: String?,
)

@Immutable
data class SpacesUiState(
    val pane: SpacesPane = SpacesPane.LIST,
    val spaces: ImmutableList<SpaceSummary> = persistentListOf(),
    val activeSpace: SpaceSummary? = null,
    val currentPath: String = "",
    val pathStack: ImmutableList<String> = persistentListOf(),
    val treeNodes: ImmutableList<FileTreeNode> = persistentListOf(),
    val previewFile: SpaceFileContent? = null,
    val searchQuery: String = "",
    val searchHits: ImmutableList<SearchHit> = persistentListOf(),
    val fallbackCards: ImmutableList<SpaceFallbackCardItem> = persistentListOf(),
    val isLoading: Boolean = false,
    val isSearching: Boolean = false,
    val isOffline: Boolean = false,
    val error: HumanError? = null,
)

sealed interface SpacesEffect {
    data class OpenExternalUrl(val url: String) : SpacesEffect
    data object SessionExpired : SpacesEffect
}
