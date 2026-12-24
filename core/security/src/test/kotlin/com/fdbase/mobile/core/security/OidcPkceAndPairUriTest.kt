package com.fdbase.mobile.core.security

import androidx.biometric.BiometricManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OidcPkceAndPairUriTest {

    @Test
    fun `matches RFC 7636 Appendix B S256 code challenge test vector`() {
        val coordinator = OidcPkceCoordinator()
        // Official RFC 7636 Appendix B test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

        assertEquals(expectedChallenge, coordinator.computeS256CodeChallenge(verifier))
    }

    @Test
    fun `creates high-entropy PKCE session, builds login URL, and verifies callback state strictly`() {
        var now = 1_000_000L
        val coordinator = OidcPkceCoordinator(clockEpochMs = { now })

        val session1 = coordinator.createSession("okta-corp")
        val session2 = coordinator.createSession("okta-corp")

        assertEquals(86, session1.codeVerifier.length) // 64 bytes Base64URL without padding
        assertFalse(session1.codeVerifier.contains("="))
        assertNotEquals(session1.codeVerifier, session2.codeVerifier)
        assertNotEquals(session1.state, session2.state)
        assertEquals(
            coordinator.computeS256CodeChallenge(session1.codeVerifier),
            session1.codeChallenge,
        )
        assertFalse(session1.toString().contains(session1.codeVerifier))
        assertFalse(session1.toString().contains(session1.state))

        val authUrl = coordinator.buildAuthorizationUrl(
            serverOrigin = "https://fdbase.corp.example",
            redirectUri = "fdb://auth/callback",
            session = session1,
        )
        assertTrue(authUrl.startsWith("https://fdbase.corp.example/api/v1/auth/oidc/okta-corp/login?"))
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        assertTrue(authUrl.contains("code_challenge=${session1.codeChallenge}"))

        // Valid callback
        val ok = coordinator.verifyCallback(
            expectedSession = session1,
            callbackUri = "fdb://auth/callback?code=auth_code_42&state=${session1.state}",
        )
        assertEquals(
            OidcCallbackVerification.Verified(
                code = "auth_code_42",
                codeVerifier = session1.codeVerifier,
                providerSlug = "okta-corp",
            ),
            ok,
        )

        // CSRF state mismatch
        val badState = coordinator.verifyCallback(
            expectedSession = session1,
            callbackUri = "fdb://auth/callback?code=auth_code_42&state=tampered_state",
        )
        assertEquals(OidcCallbackVerification.StateMismatch, badState)

        // Malformed percent-encoding in untrusted callback intent MUST NOT throw uncaught exception
        assertEquals(
            OidcCallbackVerification.StateMismatch,
            coordinator.verifyCallback(
                expectedSession = session1,
                callbackUri = "fdb://auth/callback?state=%ZZ&code=123",
            ),
        )
        assertEquals(
            OidcCallbackVerification.StateMismatch,
            coordinator.verifyCallback(
                expectedSession = session1,
                callbackUri = "fdb://auth/callback?state=${session1.state}&code=%GG",
            ),
        )

        // Provider error
        val providerErr = coordinator.verifyCallback(
            expectedSession = session1,
            callbackUri = "fdb://auth/callback?error=access_denied&error_description=User+cancelled&state=${session1.state}",
        )
        assertEquals(
            OidcCallbackVerification.ProviderError("access_denied", "User cancelled"),
            providerErr,
        )

        // Session expired
        now += OidcPkceCoordinator.DEFAULT_MAX_SESSION_AGE_MS + 1L
        val expired = coordinator.verifyCallback(
            expectedSession = session1,
            callbackUri = "fdb://auth/callback?code=auth_code_42&state=${session1.state}",
        )
        assertEquals(OidcCallbackVerification.SessionExpired, expired)
    }

    @Test
    fun `PairCodeUriValidator accepts valid HTTPS and debug loopback URIs and rejects hostile inputs`() {
        val validHttps = PairCodeUriValidator.validate(
            "fdb://pair?origin=https%3A%2F%2Ffdbase.corp.example%3A443&code=PAIR_abc-123",
        )
        assertEquals(
            PairUriValidationResult.Valid(
                ParsedPairUri(origin = "https://fdbase.corp.example", code = "PAIR_abc-123"),
            ),
            validHttps,
        )
        assertFalse((validHttps as PairUriValidationResult.Valid).parsed.toString().contains("PAIR_abc-123"))

        // Custom HTTPS port preserved
        val validPort = PairCodeUriValidator.validate(
            "fdb://pair?origin=https%3A%2F%2Flan.fdbase.local%3A8443&code=PAIR_port_99",
        )
        assertEquals(
            PairUriValidationResult.Valid(
                ParsedPairUri(origin = "https://lan.fdbase.local:8443", code = "PAIR_port_99"),
            ),
            validPort,
        )

        // Cleartext HTTP rejected by default
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.INSECURE_ORIGIN_SCHEME),
            PairCodeUriValidator.validate(
                "fdb://pair?origin=http%3A%2F%2F127.0.0.1%3A18080&code=PAIR_local_01",
                allowDebugLoopbackHttp = false,
            ),
        )

        // Cleartext HTTP allowed for loopback when debug flag enabled
        assertEquals(
            PairUriValidationResult.Valid(
                ParsedPairUri(origin = "http://10.0.2.2:18080", code = "PAIR_local_02"),
            ),
            PairCodeUriValidator.validate(
                "fdb://pair?origin=http%3A%2F%2F10.0.2.2%3A18080&code=PAIR_local_02",
                allowDebugLoopbackHttp = true,
            ),
        )

        // Non-loopback HTTP STILL rejected even in debug mode
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.INSECURE_ORIGIN_SCHEME),
            PairCodeUriValidator.validate(
                "fdb://pair?origin=http%3A%2F%2Fevil.example.com&code=PAIR_evil_01",
                allowDebugLoopbackHttp = true,
            ),
        )

        // Reject javascript:, data:, userinfo injection, and path traversal
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.UNSUPPORTED_SCHEME),
            PairCodeUriValidator.validate("javascript:alert(1)"),
        )
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.INSECURE_ORIGIN_SCHEME),
            PairCodeUriValidator.validate("fdb://pair?origin=javascript%3Aalert(1)&code=PAIR_123456"),
        )
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.INSECURE_ORIGIN_SCHEME),
            PairCodeUriValidator.validate("fdb://pair?origin=data%3Atext%2Fhtml%2C%3Cscript%3E&code=PAIR_123456"),
        )
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.USERINFO_NOT_ALLOWED),
            PairCodeUriValidator.validate(
                "fdb://pair?origin=https%3A%2F%2Fattacker%3Apass%40fdbase.corp.example&code=PAIR_123456",
            ),
        )
        assertEquals(
            PairUriValidationResult.Invalid(PairUriRejectionReason.ORIGIN_HAS_PATH_OR_QUERY),
            PairCodeUriValidator.validate(
                "fdb://pair?origin=https%3A%2F%2Ffdbase.corp.example%2F..%2Fadmin&code=PAIR_123456",
            ),
        )
    }

    @Test
    fun `BiometricPromptHelper maps BiometricManager status codes gracefully`() {
        assertEquals(
            BiometricCapability.AVAILABLE,
            BiometricPromptHelper.mapBiometricStatus(BiometricManager.BIOMETRIC_SUCCESS),
        )
        assertEquals(
            BiometricCapability.NOT_ENROLLED,
            BiometricPromptHelper.mapBiometricStatus(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED),
        )
        assertEquals(
            BiometricCapability.NO_HARDWARE,
            BiometricPromptHelper.mapBiometricStatus(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE),
        )
        assertEquals(
            BiometricCapability.HARDWARE_UNAVAILABLE,
            BiometricPromptHelper.mapBiometricStatus(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE),
        )
        assertEquals(
            BiometricCapability.UNSUPPORTED,
            BiometricPromptHelper.mapBiometricStatus(BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED),
        )
    }
}
