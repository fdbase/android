package com.fdbase.mobile.core.toneir

import com.fdbase.mobile.core.model.MobileFallbackMode
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrEndpointValidationResult
import com.fdbase.mobile.core.model.ToneIrEndpointValidator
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

    /**
     * Native L1 slot (`render_tier == "l1_block"`) backed by a validated dynamic `tone_ir_endpoint`
     * that fetches a live `tone.blocks/v1` document on demand (e.g. `ext-pm` `pm.milestones.timeline`).
     */
    data class RenderDynamicL1(
        val slot: UiManifestSlot,
        val toneIrEndpoint: String,
        val pluginSlug: String,
        val subpath: String,
        val queryParams: Map<String, String> = emptyMap(),
        val fallback: MobileFallbackPolicy? = null,
        val safeEntryUrl: String? = null,
    ) : UiManifestSlotDecision

    /**
     * Mobile-degraded summary card for `l2_iframe` / `l3_iframe` slots (`mobile_fallback == "summary_card"` or `"link"`).
     * When [toneIrEndpoint] is non-null (already allowlist-validated against the slot's own plugin slug),
     * clients fetch the live `tone.blocks/v1` payload first and fall back to this static card if offline/failed.
     */
    data class RenderSummaryCard(
        val slot: UiManifestSlot,
        val fallback: MobileFallbackPolicy,
        val safeEntryUrl: String?,
        val toneIrEndpoint: String? = null,
        val pluginSlug: String? = null,
        val subpath: String? = null,
        val queryParams: Map<String, String> = emptyMap(),
    ) : UiManifestSlotDecision

    data object HideSlot : UiManifestSlotDecision

    data class Rejected(val reason: String) : UiManifestSlotDecision
}

/**
 * Evaluates `/api/v1/extensions/ui-manifest` slot contributions for native mobile rendering
 * and graceful `platforms` / `mobile_fallback` / `tone_ir_endpoint` resolution (docs/TONE_UI_MOBILE_SPEC.md §4).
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

    /**
     * Canonical Tier 1.5 Trusted ESM in-table slots (`fdbase/fdbase:server/internal/ext/contract/schema.go`).
     */
    val TRUSTED_ESM_SLOTS: Set<String> = setOf(
        "table.fieldRenderer",
        "table.view",
        "table.recordSidebar",
        "table.dataSource",
    )

    private val FORBIDDEN_SCHEMES: Set<String> = setOf(
        "http",
        "javascript",
        "data",
        "vbscript",
        "file",
        "blob",
    )

    fun validateToneIrEndpoint(
        toneIrEndpoint: String?,
        expectedPluginSlug: String? = null,
    ): ToneIrEndpointValidationResult =
        ToneIrEndpointValidator.validate(toneIrEndpoint, expectedPluginSlug)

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
        val rawTier = slot.effectiveRenderTier()
        val normalizedMode = slot.effectiveRenderMode()
        val normalizedTier = if (rawTier == "l1_block" && normalizedMode == "trusted_esm" && slot.meta?.toneIr == null) {
            "trusted_esm"
        } else {
            rawTier
        }
        val isTrustedEsmTier = normalizedTier == "trusted_esm" || normalizedTier == "l1_5_trusted_esm"
        val isAllowedSlot = slot.slot in STANDARD_UI_SLOTS || (isTrustedEsmTier && slot.slot in TRUSTED_ESM_SLOTS)
        if (!isAllowedSlot) {
            return UiManifestSlotDecision.Rejected("Non-standard UI manifest slot '${slot.slot}'")
        }

        val platforms = slot.meta?.platforms.orEmpty().map { it.trim().lowercase() }
        val explicitlyExcludesMobile = platforms.isNotEmpty() && "mobile" !in platforms
        val fallback = slot.effectiveMobileFallback()
        val rawEntryUrl = slot.effectiveEntryUrl()
        val rawToneIrEndpoint = slot.effectiveToneIrEndpoint()
        val expectedSlug = slot.normalizedExtensionSlug().takeIf { it.isNotEmpty() }

        return when (normalizedTier) {
            "l1_block", "l1" -> {
                if (explicitlyExcludesMobile) {
                    val safeEntryUrl = validateOptionalEntryUrl(rawEntryUrl, allowedEntryOrigins)
                        ?: return UiManifestSlotDecision.Rejected("Unsafe entry_url in excluded mobile L1 slot '${slot.id}'")
                    if (fallback?.mode == MobileFallbackMode.TONE_IR_COMPACT && rawToneIrEndpoint != null) {
                        val endpointCheck = validateToneIrEndpoint(rawToneIrEndpoint, expectedSlug)
                        if (endpointCheck is ToneIrEndpointValidationResult.Invalid) {
                            return UiManifestSlotDecision.Rejected(
                                "Invalid tone_ir_endpoint in slot '${slot.id}': ${endpointCheck.reason}",
                            )
                        }
                    }
                    val validEndpoint = validateOptionalToneIrEndpointForFallback(rawToneIrEndpoint, expectedSlug)
                    return fallbackDecision(
                        slot = slot,
                        fallback = fallback,
                        safeEntryUrl = safeEntryUrl.value,
                        validEndpoint = validEndpoint,
                        validator = validator,
                    )
                }

                // Prefer embedded static Tone IR when present, otherwise allowlist-validate dynamic tone_ir_endpoint.
                val embeddedDoc = slot.meta?.toneIr
                if (embeddedDoc != null) {
                    return when (val result = validator.validate(embeddedDoc)) {
                        is ToneIrValidationResult.Valid -> UiManifestSlotDecision.RenderNativeL1(
                            slot = slot,
                            document = embeddedDoc,
                        )

                        is ToneIrValidationResult.Invalid -> UiManifestSlotDecision.Rejected(
                            "Invalid Tone IR in slot '${slot.id}': ${result.issues.firstOrNull()?.code ?: "validation_failed"}",
                        )
                    }
                }

                if (rawToneIrEndpoint != null) {
                    return when (val endpointCheck = validateToneIrEndpoint(rawToneIrEndpoint, expectedSlug)) {
                        is ToneIrEndpointValidationResult.Valid -> {
                            val safeEntryUrl = if (rawEntryUrl != null) {
                                when (val entryCheck = validateUiEntryUrl(rawEntryUrl, allowedEntryOrigins)) {
                                    is UiEntryUrlValidationResult.Valid -> entryCheck.normalizedUrl
                                    is UiEntryUrlValidationResult.Invalid -> null
                                }
                            } else {
                                null
                            }
                            UiManifestSlotDecision.RenderDynamicL1(
                                slot = slot,
                                toneIrEndpoint = endpointCheck.normalizedEndpoint,
                                pluginSlug = endpointCheck.pluginSlug,
                                subpath = endpointCheck.subpath,
                                queryParams = endpointCheck.queryParams,
                                fallback = fallback,
                                safeEntryUrl = safeEntryUrl,
                            )
                        }

                        is ToneIrEndpointValidationResult.Invalid -> UiManifestSlotDecision.Rejected(
                            "Invalid tone_ir_endpoint in L1 slot '${slot.id}': ${endpointCheck.reason}",
                        )
                    }
                }

                UiManifestSlotDecision.Rejected("L1 slot '${slot.id}' is missing meta.tone_ir and tone_ir_endpoint")
            }

            "trusted_esm", "l1_5_trusted_esm" -> {
                val safeEntryUrl = if (rawEntryUrl != null) {
                    when (val urlCheck = validateUiEntryUrl(rawEntryUrl, allowedEntryOrigins)) {
                        is UiEntryUrlValidationResult.Valid -> urlCheck.normalizedUrl
                        is UiEntryUrlValidationResult.Invalid -> {
                            return UiManifestSlotDecision.Rejected(urlCheck.reason)
                        }
                    }
                } else {
                    null
                }
                val validEndpoint = if (rawToneIrEndpoint != null) {
                    when (val endpointCheck = validateToneIrEndpoint(rawToneIrEndpoint, expectedSlug)) {
                        is ToneIrEndpointValidationResult.Valid -> endpointCheck
                        is ToneIrEndpointValidationResult.Invalid -> {
                            return UiManifestSlotDecision.Rejected(
                                "Invalid tone_ir_endpoint in trusted_esm slot '${slot.id}': ${endpointCheck.reason}",
                            )
                        }
                    }
                } else {
                    null
                }
                // Pure-native Android NEVER executes browser ESM bundles; route to native Tone IR
                // (`tone_ir_compact` / `tone_ir_endpoint` / embedded `meta.tone_ir`) or summary card.
                if (fallback == null) {
                    if (validEndpoint != null) {
                        return UiManifestSlotDecision.RenderDynamicL1(
                            slot = slot,
                            toneIrEndpoint = validEndpoint.normalizedEndpoint,
                            pluginSlug = validEndpoint.pluginSlug,
                            subpath = validEndpoint.subpath,
                            queryParams = validEndpoint.queryParams,
                            fallback = MobileFallbackPolicy(mode = MobileFallbackMode.TONE_IR_COMPACT),
                            safeEntryUrl = safeEntryUrl,
                        )
                    }
                    val embeddedDoc = slot.meta?.toneIr
                    if (embeddedDoc != null) {
                        return when (val result = validator.validate(embeddedDoc)) {
                            is ToneIrValidationResult.Valid -> UiManifestSlotDecision.RenderNativeL1(
                                slot = slot,
                                document = embeddedDoc,
                            )

                            is ToneIrValidationResult.Invalid -> UiManifestSlotDecision.Rejected(
                                "Invalid Tone IR in slot '${slot.id}': ${result.issues.firstOrNull()?.code ?: "validation_failed"}",
                            )
                        }
                    }
                }
                fallbackDecision(
                    slot = slot,
                    fallback = fallback,
                    safeEntryUrl = safeEntryUrl,
                    validEndpoint = validEndpoint,
                    validator = validator,
                )
            }

            "l2_iframe", "l3_iframe", "l2", "l3" -> {
                val safeEntryUrl = if (rawEntryUrl != null) {
                    when (val urlCheck = validateUiEntryUrl(rawEntryUrl, allowedEntryOrigins)) {
                        is UiEntryUrlValidationResult.Valid -> urlCheck.normalizedUrl
                        is UiEntryUrlValidationResult.Invalid -> {
                            return UiManifestSlotDecision.Rejected(urlCheck.reason)
                        }
                    }
                } else {
                    null
                }
                if (fallback?.mode == MobileFallbackMode.TONE_IR_COMPACT && rawToneIrEndpoint != null) {
                    val endpointCheck = validateToneIrEndpoint(rawToneIrEndpoint, expectedSlug)
                    if (endpointCheck is ToneIrEndpointValidationResult.Invalid) {
                        return UiManifestSlotDecision.Rejected(
                            "Invalid tone_ir_endpoint in slot '${slot.id}': ${endpointCheck.reason}",
                        )
                    }
                }
                // Fail-closed: strip any invalid/cross-plugin tone_ir_endpoint on L2/L3 summary_card fallback slots.
                val validEndpoint = validateOptionalToneIrEndpointForFallback(rawToneIrEndpoint, expectedSlug)
                // Mobile NEVER embeds arbitrary L2/L3 iframes in WebView; degrades cleanly via mobile_fallback + optional live Tone IR.
                fallbackDecision(
                    slot = slot,
                    fallback = fallback,
                    safeEntryUrl = safeEntryUrl,
                    validEndpoint = validEndpoint,
                    validator = validator,
                )
            }

            else -> UiManifestSlotDecision.Rejected("Unsupported render_tier '$normalizedTier'")
        }
    }

    private data class OptionalUrl(val value: String?)

    private fun validateOptionalEntryUrl(
        rawEntryUrl: String?,
        allowedEntryOrigins: List<String>,
    ): OptionalUrl? {
        if (rawEntryUrl == null) return OptionalUrl(null)
        return when (val check = validateUiEntryUrl(rawEntryUrl, allowedEntryOrigins)) {
            is UiEntryUrlValidationResult.Valid -> OptionalUrl(check.normalizedUrl)
            is UiEntryUrlValidationResult.Invalid -> null
        }
    }

    private fun validateOptionalToneIrEndpointForFallback(
        rawToneIrEndpoint: String?,
        expectedSlug: String?,
    ): ToneIrEndpointValidationResult.Valid? {
        if (rawToneIrEndpoint == null) return null
        return validateToneIrEndpoint(rawToneIrEndpoint, expectedSlug) as? ToneIrEndpointValidationResult.Valid
    }

    private fun fallbackDecision(
        slot: UiManifestSlot,
        fallback: MobileFallbackPolicy?,
        safeEntryUrl: String?,
        validEndpoint: ToneIrEndpointValidationResult.Valid?,
        validator: ToneIrValidator,
    ): UiManifestSlotDecision {
        return when (fallback?.mode) {
            MobileFallbackMode.TONE_IR_COMPACT -> {
                if (validEndpoint != null) {
                    return UiManifestSlotDecision.RenderDynamicL1(
                        slot = slot,
                        toneIrEndpoint = validEndpoint.normalizedEndpoint,
                        pluginSlug = validEndpoint.pluginSlug,
                        subpath = validEndpoint.subpath,
                        queryParams = validEndpoint.queryParams,
                        fallback = fallback,
                        safeEntryUrl = safeEntryUrl,
                    )
                }
                val embeddedDoc = slot.meta?.toneIr
                if (embeddedDoc != null) {
                    return when (val result = validator.validate(embeddedDoc)) {
                        is ToneIrValidationResult.Valid -> UiManifestSlotDecision.RenderNativeL1(
                            slot = slot,
                            document = embeddedDoc,
                        )

                        is ToneIrValidationResult.Invalid -> UiManifestSlotDecision.Rejected(
                            "Invalid Tone IR in slot '${slot.id}': ${result.issues.firstOrNull()?.code ?: "validation_failed"}",
                        )
                    }
                }
                val defaultCompact = slot.defaultCompactToneIrEndpoint()
                val expectedSlug = slot.normalizedExtensionSlug().takeIf { it.isNotEmpty() }
                val compactCheck = defaultCompact?.let { validateToneIrEndpoint(it, expectedSlug) }
                if (compactCheck is ToneIrEndpointValidationResult.Valid) {
                    return UiManifestSlotDecision.RenderDynamicL1(
                        slot = slot,
                        toneIrEndpoint = compactCheck.normalizedEndpoint,
                        pluginSlug = compactCheck.pluginSlug,
                        subpath = compactCheck.subpath,
                        queryParams = compactCheck.queryParams,
                        fallback = fallback,
                        safeEntryUrl = safeEntryUrl,
                    )
                }
                UiManifestSlotDecision.RenderSummaryCard(
                    slot = slot,
                    fallback = fallback,
                    safeEntryUrl = safeEntryUrl,
                )
            }

            MobileFallbackMode.SUMMARY_CARD,
            MobileFallbackMode.LINK,
            -> UiManifestSlotDecision.RenderSummaryCard(
                slot = slot,
                fallback = fallback,
                safeEntryUrl = safeEntryUrl,
                toneIrEndpoint = validEndpoint?.normalizedEndpoint,
                pluginSlug = validEndpoint?.pluginSlug,
                subpath = validEndpoint?.subpath,
                queryParams = validEndpoint?.queryParams.orEmpty(),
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
