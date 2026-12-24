package com.fdbase.mobile.core.security

import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Metadata extracted from an X.509 server certificate for L2 TOFU confirmation UI.
 */
data class CertificateInspection(
    val subjectDn: String,
    val issuerDn: String,
    val spkiSha256: String,
    val validFromEpochMs: Long,
    val validUntilEpochMs: Long,
)

/**
 * Thrown when a server presents a certificate untrusted by the OS trust store and no SPKI pin
 * has been approved yet for that server (TOFU prompt candidate).
 */
class UntrustedCertificateException(
    val host: String,
    val subjectDn: String,
    val spkiSha256: String,
    val validUntil: Long,
    cause: Throwable? = null,
) : CertificateException(
    "Server certificate for $host is not trusted by system trust store ($spkiSha256)",
    cause,
)

/**
 * Thrown when a server with existing user-approved SPKI pins presents a certificate chain
 * whose public keys do not match any approved pin. Hard-blocks to prevent MITM attacks.
 */
class SpkiPinMismatchException(
    val host: String,
    val subjectDn: String,
    val expectedPins: Set<String>,
    val actualSpkiSha256: String,
    val validUntil: Long,
    cause: Throwable? = null,
) : CertificateException(
    "SPKI pin mismatch for $host: actual=$actualSpkiSha256",
    cause,
)

/**
 * Computes canonical `sha256/<base64(SHA-256(SubjectPublicKeyInfo))>` pins from X.509 certificates.
 */
object SpkiCertificateInspector {
    private const val PIN_PREFIX = "sha256/"
    private val validBase64Sha256Regex = Regex("""^sha256/[A-Za-z0-9+/]{43}=$""")

    fun computeSpkiSha256Pin(certificate: X509Certificate): String {
        val encodedSpki = certificate.publicKey.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(encodedSpki)
        val b64 = Base64.getEncoder().encodeToString(digest)
        return "$PIN_PREFIX$b64"
    }

    fun inspect(certificate: X509Certificate): CertificateInspection =
        CertificateInspection(
            subjectDn = certificate.subjectX500Principal.name,
            issuerDn = certificate.issuerX500Principal.name,
            spkiSha256 = computeSpkiSha256Pin(certificate),
            validFromEpochMs = certificate.notBefore.time,
            validUntilEpochMs = certificate.notAfter.time,
        )

    fun isValidSpkiPin(pin: String): Boolean = validBase64Sha256Regex.matches(pin.trim())
}

/**
 * TLS trust manager combining system CA validation with per-server TOFU SPKI SHA-256 pinning.
 *
 * Security invariants:
 * - Never trusts arbitrary certificates.
 * - If per-server SPKI pins exist, the presented chain MUST match an approved pin (and pass validity
 *   window checks), or [SpkiPinMismatchException] is thrown immediately.
 * - If no SPKI pins exist, validates against the platform default [X509TrustManager]; if untrusted,
 *   throws [UntrustedCertificateException] carrying leaf metadata for L2 TOFU user confirmation.
 */
class SpkiPinningTrustManager(
    private val host: String,
    private val approvedPinsProvider: () -> Set<String>,
    private val systemTrustManager: X509TrustManager = defaultSystemTrustManager(),
) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        systemTrustManager.checkClientTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain == null || chain.isEmpty()) {
            throw CertificateException("Server presented an empty certificate chain for $host")
        }
        val leaf = chain[0]
        val leafPin = SpkiCertificateInspector.computeSpkiSha256Pin(leaf)
        val subjectDn = leaf.subjectX500Principal.name
        val validUntil = leaf.notAfter.time

        val approvedPins = approvedPinsProvider()
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        if (approvedPins.isNotEmpty()) {
            // Exact leaf SPKI pin match (TLS handshake CertificateVerify proves leaf key possession)
            if (leafPin in approvedPins) {
                leaf.checkValidity()
                return
            }

            // Non-leaf (CA) pin match: MUST verify full cryptographic chain & system trust store
            // so a MITM cannot smuggle [attackerLeaf, victimPinnedCert] past pinning.
            val hasNonLeafPinMatch = chain.drop(1).any { cert ->
                SpkiCertificateInspector.computeSpkiSha256Pin(cert) in approvedPins
            }
            if (hasNonLeafPinMatch) {
                try {
                    verifyChainLinksAndCaConstraints(chain)
                    systemTrustManager.checkServerTrusted(chain, authType)
                    return
                } catch (ex: Exception) {
                    throw SpkiPinMismatchException(
                        host = host,
                        subjectDn = subjectDn,
                        expectedPins = approvedPins,
                        actualSpkiSha256 = leafPin,
                        validUntil = validUntil,
                        cause = ex,
                    )
                }
            }

            throw SpkiPinMismatchException(
                host = host,
                subjectDn = subjectDn,
                expectedPins = approvedPins,
                actualSpkiSha256 = leafPin,
                validUntil = validUntil,
            )
        }

        try {
            systemTrustManager.checkServerTrusted(chain, authType)
        } catch (ex: CertificateException) {
            throw UntrustedCertificateException(
                host = host,
                subjectDn = subjectDn,
                spkiSha256 = leafPin,
                validUntil = validUntil,
                cause = ex,
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        systemTrustManager.acceptedIssuers

    private fun verifyChainLinksAndCaConstraints(chain: Array<out X509Certificate>) {
        for (i in 0 until chain.lastIndex) {
            val subjectCert = chain[i]
            val issuerCert = chain[i + 1]
            subjectCert.checkValidity()
            issuerCert.checkValidity()
            if (issuerCert.basicConstraints < 0) {
                throw CertificateException("Non-CA certificate cannot vouch for leaf certificate")
            }
            subjectCert.verify(issuerCert.publicKey)
        }
    }

    companion object {
        fun defaultSystemTrustManager(): X509TrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            return factory.trustManagers
                .filterIsInstance<X509TrustManager>()
                .firstOrNull()
                ?: throw IllegalStateException("No default system X509TrustManager available")
        }
    }
}

/**
 * Encapsulates a configured [SSLSocketFactory] and [X509TrustManager] created inside `:core:security`
 * so `:core:network` never directly touches `X509TrustManager` APIs.
 */
data class ServerTlsConfig(
    val sslSocketFactory: SSLSocketFactory,
    val trustManager: X509TrustManager,
)

object ServerTlsConfigFactory {
    fun create(
        host: String,
        approvedPinsProvider: () -> Set<String>,
        systemTrustManager: X509TrustManager = SpkiPinningTrustManager.defaultSystemTrustManager(),
    ): ServerTlsConfig {
        val trustManager = SpkiPinningTrustManager(
            host = host,
            approvedPinsProvider = approvedPinsProvider,
            systemTrustManager = systemTrustManager,
        )
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), SecureRandom())
        return ServerTlsConfig(
            sslSocketFactory = sslContext.socketFactory,
            trustManager = trustManager,
        )
    }
}
