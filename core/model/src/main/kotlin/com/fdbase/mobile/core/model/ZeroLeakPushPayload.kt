package com.fdbase.mobile.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Zero-content-leak push wake-up envelope.
 *
 * Push providers (FCM on the `play` flavor or UnifiedPush distributors on the `foss` flavor)
 * must ONLY carry opaque wake-up routing metadata. Business message bodies, titles, approval
 * parameters, and credentials are NEVER transmitted over third-party push relays; the app
 * fetches real payloads exclusively over SPKI-pinned TLS after wake-up.
 */
@Serializable
data class ZeroLeakPushPayload(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("kind")
    val kind: String,
    @SerialName("server_id")
    val serverId: String,
    @SerialName("target_route")
    val targetRoute: String,
)

/**
 * Result of sanitizing a raw incoming push data map into a [ZeroLeakPushPayload].
 */
data class PushSanitizationResult(
    val payload: ZeroLeakPushPayload,
    val strippedKeys: Set<String>,
)

/**
 * Enforces the zero-content-leak allowlist for push notification payloads.
 *
 * Only `eventId` (`event_id`), `kind`, `serverId` (`server_id`), and `targetRoute` (`target_route`)
 * are accepted. All sensitive or business-content keys (`body`, `message`, `content`, `title`,
 * `token`, `secret`, `parameters`, etc.) and any unknown fields are unconditionally stripped and
 * reported in [PushSanitizationResult.strippedKeys].
 */
object PushPayloadSanitizer {

    val ALLOWED_KEYS: Set<String> = setOf(
        "eventId",
        "event_id",
        "kind",
        "serverId",
        "server_id",
        "targetRoute",
        "target_route",
    )

    val FORBIDDEN_CONTENT_KEYS: Set<String> = setOf(
        "body",
        "message",
        "content",
        "title",
        "subtitle",
        "summary",
        "preview",
        "snippet",
        "token",
        "access_token",
        "refresh_token",
        "secret",
        "password",
        "authorization",
        "parameters",
        "params",
        "payload",
        "data",
    )

    private val ALLOWED_ROUTE_PREFIX = Regex("""^fdb://[a-z0-9_-]+(?:/[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]*)?$""")
    private val SAFE_ID_REGEX = Regex("""^[A-Za-z0-9._:-]{1,128}$""")

    /**
     * Sanitizes [rawData] by keeping only allowlisted wake-up fields and stripping every
     * non-allowlisted key (including business content and credential fields).
     *
     * Returns `null` if any required allowlisted field is missing, blank, or fails structural
     * validation (e.g., `targetRoute` is not a valid `fdb://` deep link).
     */
    fun sanitize(rawData: Map<String, String?>): PushSanitizationResult? {
        val stripped = linkedSetOf<String>()
        for (key in rawData.keys) {
            if (key !in ALLOWED_KEYS) {
                stripped.add(key)
            }
        }

        val eventId = firstNonBlank(rawData["eventId"], rawData["event_id"]) ?: return null
        val kind = rawData["kind"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val serverId = firstNonBlank(rawData["serverId"], rawData["server_id"]) ?: return null
        val targetRoute = firstNonBlank(rawData["targetRoute"], rawData["target_route"]) ?: return null

        if (!SAFE_ID_REGEX.matches(eventId)) return null
        if (!SAFE_ID_REGEX.matches(kind)) return null
        if (!SAFE_ID_REGEX.matches(serverId)) return null
        if (!ALLOWED_ROUTE_PREFIX.matches(targetRoute)) return null

        return PushSanitizationResult(
            payload = ZeroLeakPushPayload(
                eventId = eventId,
                kind = kind,
                serverId = serverId,
                targetRoute = targetRoute,
            ),
            strippedKeys = stripped.toSet(),
        )
    }

    /**
     * Strict validation variant that rejects any raw map containing forbidden content or
     * credential keys (useful for outbound server-contract / self-audit checks).
     */
    fun requireZeroLeak(rawData: Map<String, String?>): ZeroLeakPushPayload {
        val offending = rawData.keys.filter { key ->
            val lower = key.lowercase()
            lower in FORBIDDEN_CONTENT_KEYS || key !in ALLOWED_KEYS
        }
        require(offending.isEmpty()) {
            "Push payload contains forbidden non-allowlisted keys: ${offending.sorted().joinToString(", ")}"
        }
        val result = sanitize(rawData)
        return requireNotNull(result) {
            "Push payload missing required wake-up fields (eventId, kind, serverId, targetRoute)"
        }.payload
    }

    private fun firstNonBlank(primary: String?, fallback: String?): String? =
        primary?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
}
