package com.fdbase.mobile.core.model

import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

@Serializable
sealed interface FdbRoute {
    @Serializable
    data object Onboarding : FdbRoute

    @Serializable
    data object Hub : FdbRoute

    @Serializable
    data class Chat(val conversationId: String? = null) : FdbRoute

    @Serializable
    data object Approvals : FdbRoute

    @Serializable
    data class ApprovalDetail(val approvalId: String) : FdbRoute

    @Serializable
    data object Spaces : FdbRoute

    @Serializable
    data class SpaceDetail(val slug: String) : FdbRoute

    @Serializable
    data object Settings : FdbRoute

    @Serializable
    data class ExtensionView(
        val pluginSlug: String,
        val slotId: String? = null,
    ) : FdbRoute

    @Serializable
    data class PairConfirm(val origin: String, val code: String) : FdbRoute {
        override fun toString(): String = "PairConfirm(origin=$origin, code=[REDACTED])"
    }
}

object FdbDeepLinkParser {
    fun parse(rawUri: String): FdbRoute? {
        val uri = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("fdb", ignoreCase = true)) return null

        val host = uri.host?.lowercase().orEmpty()
        val segments = uri.path
            ?.split("/")
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val query = parseQuery(uri.rawQuery) ?: return null

        return when (host) {
            "pair" -> {
                val origin = query["origin"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                val code = query["code"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                FdbRoute.PairConfirm(origin = origin, code = code)
            }
            "hub" -> FdbRoute.Hub
            "chat" -> FdbRoute.Chat(conversationId = segments.firstOrNull())
            "approvals" -> {
                val id = segments.firstOrNull()
                if (id != null) FdbRoute.ApprovalDetail(approvalId = id) else FdbRoute.Approvals
            }
            "spaces" -> {
                val slug = segments.firstOrNull()
                if (slug != null) FdbRoute.SpaceDetail(slug = slug) else FdbRoute.Spaces
            }
            "settings" -> FdbRoute.Settings
            "ext" -> {
                val slug = segments.firstOrNull()?.takeIf { it.matches(Regex("^[a-z][a-z0-9-]{0,63}$")) } ?: return null
                val slotId = segments.getOrNull(1)
                FdbRoute.ExtensionView(pluginSlug = slug, slotId = slotId)
            }
            else -> null
        }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return runCatching {
            val result = linkedMapOf<String, String>()
            for (pair in rawQuery.split("&")) {
                if (pair.isBlank()) continue
                val idx = pair.indexOf('=')
                val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
                val rawVal = if (idx >= 0) pair.substring(idx + 1) else ""
                val key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name())
                val value = URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name())
                result[key] = value
            }
            result
        }.getOrNull()
    }
}
