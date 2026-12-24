package com.fdbase.mobile.core.toneir

import com.fdbase.mobile.core.model.MobileFallbackMode
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrValidationResult
import com.fdbase.mobile.core.model.UiManifestSlot
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface UiEntryUrlValidationResult {
    data class Valid(val normalizedUrl: String) : UiEntryUrlValidationResult
    data class Invalid(val reason: String) : UiEntryUrlValidationResult
}

sealed interface UiManifestSlotDecision {
    data class RenderNativeL1(
        val slot: UiManifestSlot,
        val document: ToneIrDocument,
    ) : UiManifestSlotDecision

    data class RenderSummaryCard(
        val slot: UiManifestSlot,
        val fallback: MobileFallbackPolicy,
        val safeEntryUrl: String?,
    ) : UiManifestSlotDecision

    data object HideSlot : UiManifestSlotDecision

    data class Rejected(val reason: String) : UiManifestSlotDecision
}

/**
 * Evaluates `/api/v1/extensions/ui-manifest` slot contributions for native mobile rendering
 * and graceful `platforms` / `mobile_fallback` degradation (docs/TONE_UI_MOBILE_SPEC.md §4).
 */
object UiManifestMobileResolver {
    val STANDARD_UI_SLOTS: Set<String> = setOf(
        "nav.workspace",
        "nav.operations",
        "view.route",
        "space.rightPanel",
        "space.previewTab",
        "space.fileBadge",
        "space.fileAction",
        "resource.drawer",
        "hub.toolRenderer",
        "hub.contextProvider",
        "command.provider",
        "settings.opsSection",
    )

    private val FORBIDDEN_SCHEMES: Set<String> = setOf(
        "http",
        "javascript",
        "data",
        "vbscript",
        "file",
        "blob",
    )

    fun validateUiEntryUrl(
        entryUrl: String?,
        allowedEntryOrigins: List<String> = emptyList(),
    ): UiEntryUrlValidationResult {
        val raw = entryUrl?.trim()
        if (raw.isNullOrEmpty()) {
            return UiEntryUrlValidationResult.Invalid("entry_url is empty")
        }
        if (raw.any { it.code < 0x20 || it.code == 0x7F } || raw.contains('\\')) {
            return UiEntryUrlValidationResult.Invalid("entry_url contains illegal control characters or backslashes")
        }
        if (DefaultToneIrValidator.containsXssVector(raw)) {
            return UiEntryUrlValidationResult.Invalid("entry_url contains XSS payload")
        }

        val decoded = runCatching {
            URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
        if (containsPathTraversal(raw) || containsPathTraversal(decoded)) {
            return UiEntryUrlValidationResult.Invalid("entry_url must not contain path traversal ('..')")
        }

        val lower = raw.lowercase()
        val colonIdx = lower.indexOf(':')
        val slashIdx = lower.indexOf('/')
        if (colonIdx > 0 && (slashIdx == -1 || colonIdx < slashIdx)) {
            val scheme = lower.substring(0, colonIdx)
            if (scheme in FORBIDDEN_SCHEMES) {
                return UiEntryUrlValidationResult.Invalid("entry_url scheme '$scheme:' is forbidden")
            }
            if (scheme != "https") {
                return UiEntryUrlValidationResult.Invalid("entry_url scheme '$scheme:' is not allowed; only https or relative paths are permitted")
            }
        }

        // Same-origin relative path (e.g. "/api/v1/ext/.../editor.html")
        if (raw.startsWith("/")) {
            if (raw.startsWith("//")) {
                return UiEntryUrlValidationResult.Invalid("Protocol-relative entry_url '//' is forbidden")
            }
            return UiEntryUrlValidationResult.Valid(raw)
        }

        // Absolute HTTPS URL must match allowedEntryOrigins
        val uri = runCatching { URI(raw) }.getOrNull()
            ?: return UiEntryUrlValidationResult.Invalid("entry_url is not a valid URI")
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            return UiEntryUrlValidationResult.Invalid("Absolute entry_url must use https with a valid host")
        }

        val normalizedOrigin = normalizeHttpsOrigin(uri)
            ?: return UiEntryUrlValidationResult.Invalid("Unable to normalize entry_url origin")
        val normalizedAllowed = allowedEntryOrigins.mapNotNull { candidate ->
            runCatching { URI(candidate.trim()) }.getOrNull()?.let(::normalizeHttpsOrigin)
        }.toSet()

        if (normalizedOrigin !in normalizedAllowed) {
            return UiEntryUrlValidationResult.Invalid(
                "entry_url origin '$normalizedOrigin' is not in allowed_entry_origins",
            )
        }

        return UiEntryUrlValidationResult.Valid(raw)
    }

    fun resolve(
        slot: UiManifestSlot,
        allowedEntryOrigins: List<String> = emptyList(),
        validator: ToneIrValidator = DefaultToneIrValidator,
    ): UiManifestSlotDecision {
        if (slot.slot !in STANDARD_UI_SLOTS) {
            return UiManifestSlotDecision.Rejected("Non-standard UI manifest slot '${slot.slot}'")
        }

        val normalizedTier = slot.renderTier.trim().lowercase()
        val platforms = slot.meta?.platforms.orEmpty().map { it.trim().lowercase() }
        val explicitlyExcludesMobile = platforms.isNotEmpty() && "mobile" !in platforms
        val fallback = slot.meta?.mobileFallback

        return when (normalizedTier) {
            "l1_block", "l1" -> {
                if (explicitlyExcludesMobile) {
                    return fallbackDecision(slot, fallback, safeEntryUrl = null)
                }
                val doc = slot.meta?.toneIr
                    ?: return UiManifestSlotDecision.Rejected("L1 slot '${slot.id}' is missing meta.tone_ir")
                when (val result = validator.validate(doc)) {
                    is ToneIrValidationResult.Valid -> UiManifestSlotDecision.RenderNativeL1(
                        slot = slot,
                        document = doc,
                    )

                    is ToneIrValidationResult.Invalid -> UiManifestSlotDecision.Rejected(
                        "Invalid Tone IR in slot '${slot.id}': ${result.issues.firstOrNull()?.code ?: "validation_failed"}",
                    )
                }
            }

            "l2_iframe", "l3_iframe", "l2", "l3" -> {
                val safeEntryUrl = if (!slot.entryUrl.isNullOrBlank()) {
                    when (val urlCheck = validateUiEntryUrl(slot.entryUrl, allowedEntryOrigins)) {
                        is UiEntryUrlValidationResult.Valid -> urlCheck.normalizedUrl
                        is UiEntryUrlValidationResult.Invalid -> {
                            return UiManifestSlotDecision.Rejected(urlCheck.reason)
                        }
                    }
                } else {
                    null
                }
                // Mobile NEVER embeds arbitrary L2/L3 iframes in WebView; degrades cleanly via mobile_fallback.
                fallbackDecision(slot, fallback, safeEntryUrl)
            }

            else -> UiManifestSlotDecision.Rejected("Unsupported render_tier '${slot.renderTier}'")
        }
    }

    private fun fallbackDecision(
        slot: UiManifestSlot,
        fallback: MobileFallbackPolicy?,
        safeEntryUrl: String?,
    ): UiManifestSlotDecision {
        return when (fallback?.mode) {
            MobileFallbackMode.SUMMARY_CARD -> UiManifestSlotDecision.RenderSummaryCard(
                slot = slot,
                fallback = fallback,
                safeEntryUrl = safeEntryUrl,
            )

            MobileFallbackMode.HIDE, null -> UiManifestSlotDecision.HideSlot
        }
    }

    private fun containsPathTraversal(candidate: String): Boolean {
        val pathPart = candidate.substringBefore('?').substringBefore('#')
        return pathPart == ".." ||
            pathPart.startsWith("../") ||
            pathPart.endsWith("/..") ||
            pathPart.contains("/../")
    }

    private fun normalizeHttpsOrigin(uri: URI): String? {
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.port
        return if (port == -1 || port == 443) {
            "https://$host"
        } else {
            "https://$host:$port"
        }
    }
}
