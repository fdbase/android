package com.fdbase.mobile.navigation

import androidx.navigation3.runtime.NavKey
import com.fdbase.mobile.core.model.FdbRoute
import kotlinx.serialization.Serializable

/**
 * Navigation 3 [NavKey] definitions mirroring [FdbRoute] for authenticated shell destinations.
 */
@Serializable
sealed interface FdbNavKey : NavKey {
    @Serializable
    data object Hub : FdbNavKey

    @Serializable
    data class Chat(val conversationId: String? = null) : FdbNavKey

    @Serializable
    data object Approvals : FdbNavKey

    @Serializable
    data class ApprovalDetail(val approvalId: String) : FdbNavKey

    @Serializable
    data object Spaces : FdbNavKey

    @Serializable
    data class SpaceDetail(val slug: String) : FdbNavKey

    @Serializable
    data object Settings : FdbNavKey

    @Serializable
    data object VoiceCapture : FdbNavKey

    @Serializable
    data class ExtensionView(
        val pluginSlug: String,
        val slotId: String? = null,
    ) : FdbNavKey

    @Serializable
    data class KnowledgeBase(val spaceSlug: String) : FdbNavKey

    @Serializable
    data class Tables(
        val spaceSlug: String,
        val tableId: String? = null,
    ) : FdbNavKey

    @Serializable
    data class Calendar(val spaceSlug: String? = null) : FdbNavKey

    @Serializable
    data class Ontology(
        val spaceSlug: String,
        val namespace: String? = null,
    ) : FdbNavKey
}

fun FdbRoute.toShellNavKey(): FdbNavKey? = when (this) {
    FdbRoute.Hub -> FdbNavKey.Hub
    is FdbRoute.Chat -> FdbNavKey.Chat(conversationId = conversationId)
    FdbRoute.Approvals -> FdbNavKey.Approvals
    is FdbRoute.ApprovalDetail -> FdbNavKey.ApprovalDetail(approvalId = approvalId)
    FdbRoute.Spaces -> FdbNavKey.Spaces
    is FdbRoute.SpaceDetail -> FdbNavKey.SpaceDetail(slug = slug)
    FdbRoute.Settings -> FdbNavKey.Settings
    FdbRoute.VoiceCapture -> FdbNavKey.VoiceCapture
    is FdbRoute.ExtensionView -> FdbNavKey.ExtensionView(pluginSlug = pluginSlug, slotId = slotId)
    is FdbRoute.KnowledgeBase -> FdbNavKey.KnowledgeBase(spaceSlug = spaceSlug)
    is FdbRoute.Tables -> FdbNavKey.Tables(spaceSlug = spaceSlug, tableId = tableId)
    is FdbRoute.Calendar -> FdbNavKey.Calendar(spaceSlug = spaceSlug)
    is FdbRoute.Ontology -> FdbNavKey.Ontology(spaceSlug = spaceSlug, namespace = namespace)
    FdbRoute.Onboarding,
    is FdbRoute.PairConfirm,
    is FdbRoute.AuthCallback -> null
}
