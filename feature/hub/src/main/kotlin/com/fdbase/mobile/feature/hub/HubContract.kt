package com.fdbase.mobile.feature.hub

import androidx.compose.runtime.Immutable
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.BrandConfig
import com.fdbase.mobile.core.model.ConversationSummary
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.SpaceSummary
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.UiManifestSlot
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

@Immutable
data class HubNativeWidgetItem(
    val slot: UiManifestSlot,
    val document: ToneIrDocument,
)

@Immutable
data class HubFallbackCardItem(
    val slot: UiManifestSlot,
    val fallback: MobileFallbackPolicy,
    val safeEntryUrl: String?,
)

enum class HubChatAvailability {
    UNKNOWN,
    AVAILABLE,
    UNAVAILABLE,
}

@Immutable
data class HubUiState(
    val workspaceName: String = "",
    val userDisplayName: String = "",
    val pendingApprovalsCount: Int = 0,
    val chatAvailability: HubChatAvailability = HubChatAvailability.UNKNOWN,
    val conversations: ImmutableList<ConversationSummary> = persistentListOf(),
    val spaces: ImmutableList<SpaceSummary> = persistentListOf(),
    val nativeWidgets: ImmutableList<HubNativeWidgetItem> = persistentListOf(),
    val fallbackCards: ImmutableList<HubFallbackCardItem> = persistentListOf(),
    val isLoading: Boolean = false,
    val isCreatingConversation: Boolean = false,
    val isOffline: Boolean = false,
    val error: HumanError? = null,
) {
    val isChatAvailable: Boolean
        get() = chatAvailability != HubChatAvailability.UNAVAILABLE
}

sealed interface HubEffect {
    data class OpenConversation(val conversationId: String) : HubEffect
    data object OpenApprovals : HubEffect
    data class OpenSpace(val slug: String) : HubEffect
    data class OpenExternalUrl(val url: String) : HubEffect
    data class OpenDeepLink(val uri: String) : HubEffect
    data class BrandUpdated(val brand: BrandConfig) : HubEffect
    data class PendingApprovalsCountChanged(val count: Int) : HubEffect
    data object SessionExpired : HubEffect
}
