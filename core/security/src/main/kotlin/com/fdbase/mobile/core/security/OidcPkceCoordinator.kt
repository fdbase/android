package com.fdbase.mobile.core.security

import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Ephemeral RFC 7636 PKCE + CSRF state session for OIDC login via Chrome Custom Tabs.
 */
data class OidcPkceSession(
    val providerSlug: String,
    val state: String,
    val codeVerifier: String,
    val codeChallenge: String,
    val codeChallengeMethod: String = "S256",
    val createdAtEpochMs: Long,
) {
    override fun toString(): String =
        "OidcPkceSession(providerSlug=$providerSlug, state=[REDACTED], " +
            "codeVerifier=[REDACTED], codeChallengeMethod=$codeChallengeMethod)"
}

sealed interface OidcCallbackVerification {
    data class Verified(
        val code: String,
        val codeVerifier: String,
        val providerSlug: String,
    ) : OidcCallbackVerification

    data object StateMismatch : OidcCallbackVerification

    data object SessionExpired : OidcCallbackVerification

    data object MissingAuthorizationCode : OidcCallbackVerification

    data class ProviderError(
        val error: String,
        val description: String? = null,
    ) : OidcCallbackVerification
}

/**
 * Coordinates RFC 7636 S256 PKCE generation, Chrome Custom Tabs intent creation (zero WebView),
 * and strict CSRF `state` verification for enterprise OIDC login.
 */
class OidcPkceCoordinator(
    private val secureRandom: SecureRandom = SecureRandom(),
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    fun generateCodeVerifier(entropyBytes: Int = DEFAULT_VERIFIER_BYTES): String {
        require(entropyBytes in 32..96) {
            "RFC 7636 code_verifier entropy must be between 32 and 96 bytes"
        }
        val bytes = ByteArray(entropyBytes)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    fun generateState(entropyBytes: Int = DEFAULT_STATE_BYTES): String {
        require(entropyBytes >= 16) { "CSRF state entropy must be at least 16 bytes" }
        val bytes = ByteArray(entropyBytes)
        secureRandom.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    fun computeS256CodeChallenge(codeVerifier: String): String {
        require(codeVerifier.length in 43..128) {
            "RFC 7636 code_verifier length must be 43..128 characters"
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
        return base64UrlNoPad(digest)
    }

    fun createSession(providerSlug: String): OidcPkceSession {
        val cleanSlug = providerSlug.trim()
        require(cleanSlug.isNotEmpty() && SAFE_SLUG_REGEX.matches(cleanSlug)) {
            "Invalid OIDC provider slug"
        }
        val verifier = generateCodeVerifier()
        val challenge = computeS256CodeChallenge(verifier)
        val state = generateState()
        return OidcPkceSession(
            providerSlug = cleanSlug,
            state = state,
            codeVerifier = verifier,
            codeChallenge = challenge,
            codeChallengeMethod = "S256",
            createdAtEpochMs = clockEpochMs(),
        )
    }

    fun buildAuthorizationUrl(
        serverOrigin: String,
        redirectUri: String,
        session: OidcPkceSession,
        allowDebugLoopbackHttp: Boolean = false,
    ): String {
        val originValidation = PairCodeUriValidator.validateOrigin(
            rawOrigin = serverOrigin,
            allowDebugLoopbackHttp = allowDebugLoopbackHttp,
        )
        val normalizedOrigin = when (originValidation) {
            is OriginValidationResult.Valid -> originValidation.normalizedOrigin
            is OriginValidationResult.Invalid -> throw IllegalArgumentException(
                "Invalid OIDC server origin: ${originValidation.reason}",
            )
        }
        val encodedRedirect = urlEncode(redirectUri)
        val encodedState = urlEncode(session.state)
        val encodedChallenge = urlEncode(session.codeChallenge)
        val encodedMethod = urlEncode(session.codeChallengeMethod)
        return "$normalizedOrigin/api/v1/auth/oidc/${session.providerSlug}/login" +
            "?redirect_uri=$encodedRedirect" +
            "&state=$encodedState" +
            "&code_challenge=$encodedChallenge" +
            "&code_challenge_method=$encodedMethod"
    }

    fun buildCustomTabsIntent(toolbarColorArgb: Int? = null): CustomTabsIntent {
        val builder = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .setUrlBarHidingEnabled(false)
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
        if (toolbarColorArgb != null) {
            builder.setDefaultColorSchemeParams(
                CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(toolbarColorArgb)
                    .build(),
            )
        }
        return builder.build()
    }

    fun verifyCallback(
        expectedSession: OidcPkceSession,
        callbackUri: String,
        maxSessionAgeMs: Long = DEFAULT_MAX_SESSION_AGE_MS,
    ): OidcCallbackVerification {
        val now = clockEpochMs()
        if (now - expectedSession.createdAtEpochMs > maxSessionAgeMs) {
            return OidcCallbackVerification.SessionExpired
        }
        val parsed = runCatching { URI(callbackUri) }.getOrNull()
            ?: return OidcCallbackVerification.StateMismatch
        val params = parseQueryParameters(parsed.rawQuery)
            ?: return OidcCallbackVerification.StateMismatch

        val returnedState = params["state"]
        if (returnedState == null || !constantTimeEquals(expectedSession.state, returnedState)) {
            return OidcCallbackVerification.StateMismatch
        }

        val error = params["error"]
        if (!error.isNullOrBlank()) {
            return OidcCallbackVerification.ProviderError(
                error = error,
                description = params["error_description"],
            )
        }

        val code = params["code"]?.trim()
        if (code.isNullOrEmpty()) {
            return OidcCallbackVerification.MissingAuthorizationCode
        }

        return OidcCallbackVerification.Verified(
            code = code,
            codeVerifier = expectedSession.codeVerifier,
            providerSlug = expectedSession.providerSlug,
        )
    }

    private fun base64UrlNoPad(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8),
        )

    private fun parseQueryParameters(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = runCatching {
                URLDecoder.decode(key, StandardCharsets.UTF_8.name())
            }.getOrNull() ?: return null
            val decodedValue = runCatching {
                URLDecoder.decode(value, StandardCharsets.UTF_8.name())
            }.getOrNull() ?: return null
            result[decodedKey] = decodedValue
        }
        return result
    }

    companion object {
        const val DEFAULT_VERIFIER_BYTES = 64
        const val DEFAULT_STATE_BYTES = 32
        const val DEFAULT_MAX_SESSION_AGE_MS = 10L * 60L * 1000L
        private val SAFE_SLUG_REGEX = Regex("""^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$""")
    }
}
