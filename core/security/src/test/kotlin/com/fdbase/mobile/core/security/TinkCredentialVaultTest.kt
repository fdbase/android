package com.fdbase.mobile.core.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class TinkCredentialVaultTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun registerTink() {
            AeadConfig.register()
        }

        private fun newAead(): Aead =
            KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

        private suspend fun CoroutineScope.closeAndWait() {
            coroutineContext[Job]?.cancelAndJoin() ?: cancel()
        }
    }

    @Test
    fun `encrypts and decrypts full ServerCredentials round-trip without leaking plaintext`(@TempDir tempDir: Path) =
        runTest {
            val aead = newAead()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { aead },
                    scope = scope,
                )
                val creds = ServerCredentials(
                    bearerToken = "fdb_super_secret_token_999",
                    sessionCookie = "sess_cookie_xyz_888",
                    refreshHint = "refresh_hint_777",
                    sessionId = "sid_123456",
                    tokenExpiresAt = "2027-01-01T00:00:00Z",
                    spkiPins = setOf("sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="),
                )

                vault.saveCredentials("srv-prod", creds)
                val restored = vault.readCredentials("srv-prod")

                assertEquals(creds, restored)
                assertEquals("fdb_super_secret_token_999", vault.readBearerToken("srv-prod"))
                assertEquals("sess_cookie_xyz_888", vault.readSessionCookie("srv-prod"))
                assertEquals(creds.spkiPins, vault.readSpkiPins("srv-prod"))

                // Verify ciphertext on disk contains no plaintext secrets
                val rawOnDisk = vault.vaultFileFor("srv-prod").readText(Charsets.ISO_8859_1)
                assertFalse(rawOnDisk.contains("fdb_super_secret_token_999"))
                assertFalse(rawOnDisk.contains("sess_cookie_xyz_888"))

                // Verify toString() redacts all secrets
                val redacted = creds.toString()
                assertFalse(redacted.contains("fdb_super_secret_token_999"))
                assertFalse(redacted.contains("sess_cookie_xyz_888"))
                assertFalse(redacted.contains("refresh_hint_777"))
                assertFalse(redacted.contains("sid_123456"))
                assertTrue(redacted.contains("[REDACTED]"))
            } finally {
                scope.closeAndWait()
            }
        }

    @Test
    fun `detects tampered ciphertext, wipes vault cleanly, and returns null without crashing`(@TempDir tempDir: Path) =
        runTest {
            val aead = newAead()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val vaultFile: File
            try {
                val vault1 = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { aead },
                    scope = scope1,
                )
                vault1.saveBearerToken("srv-tamper", "fdb_original_secret_123")
                vaultFile = vault1.vaultFileFor("srv-tamper")
                assertTrue(vaultFile.exists())
            } finally {
                scope1.closeAndWait()
            }

            // Flip a byte in the ciphertext on disk to trigger AEADBadTagException
            val bytes = vaultFile.readBytes()
            bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
            vaultFile.writeBytes(bytes)

            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault2 = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { aead },
                    scope = scope2,
                )
                assertNull(vault2.readCredentials("srv-tamper"))

                // Vault remains usable after recovery
                vault2.saveBearerToken("srv-tamper", "fdb_recovered_secret_456")
                assertEquals("fdb_recovered_secret_456", vault2.readBearerToken("srv-tamper"))
            } finally {
                scope2.closeAndWait()
            }
        }

    @Test
    fun `recovers cleanly when keyset is invalidated after OEM upgrade`(@TempDir tempDir: Path) =
        runTest {
            val oldAead = newAead()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault1 = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { oldAead },
                    scope = scope1,
                )
                vault1.saveBearerToken("srv-oem", "fdb_before_upgrade_001")
            } finally {
                scope1.closeAndWait()
            }

            // Simulate invalidated Android Keystore master key by switching to a brand new keyset
            val rotatedAead = newAead()
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault2 = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { rotatedAead },
                    scope = scope2,
                )
                assertNull(vault2.readCredentials("srv-oem"))

                vault2.saveBearerToken("srv-oem", "fdb_after_re_pair_002")
                assertEquals("fdb_after_re_pair_002", vault2.readBearerToken("srv-oem"))
            } finally {
                scope2.closeAndWait()
            }
        }

    @Test
    fun `default vault directory resides inside datastore backup-excluded path`(@TempDir tempDir: Path) {
        val fakeFilesDir = tempDir.toFile()
        val vaultDir = TinkCredentialVault.defaultVaultDirectory(fakeFilesDir)
        val relativePath = vaultDir.relativeTo(fakeFilesDir).invariantSeparatorsPath

        assertTrue(
            relativePath.startsWith("datastore/"),
            "Vault directory ($relativePath) MUST reside under datastore/ to match data_extraction_rules.xml exclusion",
        )
        assertEquals(TinkCredentialVault.DEFAULT_VAULT_SUBPATH, relativePath)
    }

    @Test
    fun `enforces strict multi-server isolation and AAD binding across serverIds`(@TempDir tempDir: Path) =
        runTest {
            val aead = newAead()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val fileA: File
            val fileB: File
            try {
                val vault = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { aead },
                    scope = scope1,
                )
                vault.saveBearerToken("srv-alpha", "fdb_alpha_token")
                vault.saveBearerToken("srv-beta", "fdb_beta_token")

                assertEquals("fdb_alpha_token", vault.readBearerToken("srv-alpha"))
                assertEquals("fdb_beta_token", vault.readBearerToken("srv-beta"))

                vault.clearServer("srv-alpha")
                assertNull(vault.readCredentials("srv-alpha"))
                assertEquals("fdb_beta_token", vault.readBearerToken("srv-beta"))

                // Re-save alpha so we can test cross-server ciphertext swap attack
                vault.saveBearerToken("srv-alpha", "fdb_alpha_rebound")
                fileA = vault.vaultFileFor("srv-alpha")
                fileB = vault.vaultFileFor("srv-beta")
            } finally {
                scope1.closeAndWait()
            }

            // Copy srv-alpha ciphertext into srv-beta's file slot -> AAD ("fdbase:vault:v1:srv-beta") MUST fail!
            fileA.copyTo(fileB, overwrite = true)

            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val vault2 = TinkCredentialVault(
                    vaultDirectory = tempDir.toFile(),
                    aeadProvider = AeadProvider { aead },
                    scope = scope2,
                )
                assertNotNull(vault2.readCredentials("srv-alpha"))
                assertNull(vault2.readCredentials("srv-beta"))
            } finally {
                scope2.closeAndWait()
            }
        }
}
