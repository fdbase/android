package com.fdbase.mobile.core.security

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.fdbase.mobile.core.common.FdbLogger
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * Provides a Google Tink [Aead] primitive for encrypting per-server vault files.
 *
 * Production code uses [AndroidKeystoreAeadProvider]; JVM unit tests can inject a deterministic
 * in-memory Tink keyset without requiring Android Keystore hardware.
 */
fun interface AeadProvider {
    fun getAead(): Aead
}

/**
 * Hardware-backed Android Keystore + Google Tink [AeadProvider] (`AES256_GCM`).
 */
class AndroidKeystoreAeadProvider(
    private val context: Context,
    private val keysetName: String = DEFAULT_KEYSET_NAME,
    private val prefFileName: String = DEFAULT_PREF_FILE_NAME,
    private val masterKeyUri: String = DEFAULT_MASTER_KEY_URI,
) : AeadProvider {
    private val lock = Any()

    @Volatile
    private var cachedAead: Aead? = null

    override fun getAead(): Aead {
        cachedAead?.let { return it }
        return synchronized(lock) {
            cachedAead?.let { return@synchronized it }
            AeadConfig.register()
            val handle = AndroidKeysetManager.Builder()
                .withSharedPref(context.applicationContext, keysetName, prefFileName)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(masterKeyUri)
                .build()
                .keysetHandle
            val aead = handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            cachedAead = aead
            aead
        }
    }

    companion object {
        const val DEFAULT_KEYSET_NAME = "fdbase_vault_keyset"
        const val DEFAULT_PREF_FILE_NAME = "fdbase_vault_keyset_prefs"
        const val DEFAULT_MASTER_KEY_URI = "android-keystore://fdbase_master_key"
    }
}

internal class ServerCredentialsEncryptedSerializer(
    private val serverId: String,
    private val aeadProvider: AeadProvider,
    private val json: Json,
) : Serializer<ServerCredentials?> {
    override val defaultValue: ServerCredentials? = null

    override suspend fun readFrom(input: InputStream): ServerCredentials? {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) return null
        return try {
            val plaintext = aeadProvider.getAead().decrypt(
                ciphertext,
                associatedDataFor(serverId),
            )
            if (plaintext.isEmpty()) {
                null
            } else {
                json.decodeFromString(ServerCredentials.serializer(), plaintext.decodeToString())
            }
        } catch (e: GeneralSecurityException) {
            throw CorruptionException("Failed to decrypt credential vault for server", e)
        } catch (e: SerializationException) {
            throw CorruptionException("Corrupted credential payload for server", e)
        } catch (e: IllegalArgumentException) {
            throw CorruptionException("Invalid credential payload for server", e)
        }
    }

    override suspend fun writeTo(t: ServerCredentials?, output: OutputStream) {
        if (t == null) {
            return
        }
        val plaintext = json.encodeToString(ServerCredentials.serializer(), t).encodeToByteArray()
        val ciphertext = aeadProvider.getAead().encrypt(
            plaintext,
            associatedDataFor(serverId),
        )
        output.write(ciphertext)
    }

    companion object {
        fun associatedDataFor(serverId: String): ByteArray =
            "fdbase:vault:v1:$serverId".encodeToByteArray()
    }
}

/**
 * Per-server encrypted credential vault backed by Jetpack DataStore and Google Tink AEAD.
 *
 * Each `serverId` is stored in an isolated file and authenticated with associated data
 * `"fdbase:vault:v1:$serverId"`. Corrupted ciphertext or invalidated Keystore keysets
 * are safely wiped so the app never enters a crash loop.
 */
class TinkCredentialVault(
    private val vaultDirectory: File,
    private val aeadProvider: AeadProvider,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val json: Json = defaultVaultJson,
) : CredentialVault {

    constructor(
        context: Context,
        aeadProvider: AeadProvider = AndroidKeystoreAeadProvider(context),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        vaultDirectory = defaultVaultDirectory(context.applicationContext.filesDir),
        aeadProvider = aeadProvider,
        scope = scope,
    )

    private val mutex = Mutex()
    private val stores = mutableMapOf<String, DataStore<ServerCredentials?>>()

    override suspend fun saveCredentials(serverId: String, credentials: ServerCredentials) {
        val normalizedId = requireServerId(serverId)
        mutex.withLock {
            val store = getOrCreateStoreLocked(normalizedId)
            store.updateData { credentials }
        }
    }

    override suspend fun readCredentials(serverId: String): ServerCredentials? {
        val normalizedId = requireServerId(serverId)
        return mutex.withLock {
            readCredentialsLocked(normalizedId)
        }
    }

    override suspend fun saveBearerToken(serverId: String, token: String) {
        val normalizedId = requireServerId(serverId)
        mutex.withLock {
            val current = readCredentialsLocked(normalizedId) ?: ServerCredentials()
            val updated = current.copy(bearerToken = token)
            getOrCreateStoreLocked(normalizedId).updateData { updated }
        }
    }

    override suspend fun readBearerToken(serverId: String): String? =
        readCredentials(serverId)?.bearerToken

    override suspend fun saveSessionCookie(serverId: String, cookie: String) {
        val normalizedId = requireServerId(serverId)
        mutex.withLock {
            val current = readCredentialsLocked(normalizedId) ?: ServerCredentials()
            val updated = current.copy(sessionCookie = cookie)
            getOrCreateStoreLocked(normalizedId).updateData { updated }
        }
    }

    override suspend fun readSessionCookie(serverId: String): String? =
        readCredentials(serverId)?.sessionCookie

    override suspend fun saveSpkiPins(serverId: String, pins: Set<String>) {
        val normalizedId = requireServerId(serverId)
        val cleanPins = pins.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        mutex.withLock {
            val current = readCredentialsLocked(normalizedId) ?: ServerCredentials()
            val updated = current.copy(spkiPins = cleanPins)
            getOrCreateStoreLocked(normalizedId).updateData { updated }
        }
    }

    override suspend fun readSpkiPins(serverId: String): Set<String> =
        readCredentials(serverId)?.spkiPins.orEmpty()

    override suspend fun clearServer(serverId: String) {
        val normalizedId = requireServerId(serverId)
        mutex.withLock {
            val existing = stores[normalizedId]
            if (existing != null) {
                runCatching { existing.updateData { null } }
            } else {
                deleteVaultFile(normalizedId)
            }
        }
    }

    internal fun vaultFileFor(serverId: String): File {
        val normalizedId = requireServerId(serverId)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedId.encodeToByteArray())
            .joinToString(separator = "") { b -> "%02x".format(b) }
        return File(vaultDirectory, "vault_${digest.take(32)}.enc")
    }

    private suspend fun readCredentialsLocked(serverId: String): ServerCredentials? {
        val store = getOrCreateStoreLocked(serverId)
        return try {
            store.data.first()
        } catch (e: GeneralSecurityException) {
            FdbLogger.w(TAG, "Security error reading credential vault; wiping corrupted entry", e)
            wipeCorruptedLocked(serverId)
            null
        } catch (e: CorruptionException) {
            FdbLogger.w(TAG, "Corrupted credential vault detected; wiping corrupted entry", e)
            wipeCorruptedLocked(serverId)
            null
        } catch (e: IOException) {
            FdbLogger.w(TAG, "I/O error reading credential vault; returning null", e)
            null
        }
    }

    private suspend fun wipeCorruptedLocked(serverId: String) {
        val existing = stores[serverId]
        if (existing != null) {
            runCatching { existing.updateData { null } }
        } else {
            deleteVaultFile(serverId)
        }
    }

    private suspend fun deleteVaultFile(serverId: String) {
        withContext(Dispatchers.IO) {
            val file = vaultFileFor(serverId)
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun getOrCreateStoreLocked(serverId: String): DataStore<ServerCredentials?> {
        stores[serverId]?.let { return it }
        if (!vaultDirectory.exists()) {
            vaultDirectory.mkdirs()
        }
        val targetFile = vaultFileFor(serverId)
        val created = DataStoreFactory.create(
            serializer = ServerCredentialsEncryptedSerializer(
                serverId = serverId,
                aeadProvider = aeadProvider,
                json = json,
            ),
            corruptionHandler = ReplaceFileCorruptionHandler { ex ->
                FdbLogger.w(TAG, "Vault ciphertext corrupted or keyset invalidated; wiping entry", ex)
                null
            },
            scope = scope,
            produceFile = { targetFile },
        )
        stores[serverId] = created
        return created
    }

    private fun requireServerId(serverId: String): String {
        val trimmed = serverId.trim()
        require(trimmed.isNotEmpty()) { "serverId must not be blank" }
        return trimmed
    }

    companion object {
        private const val TAG = "TinkCredentialVault"

        /**
         * Stored inside `datastore/` so Android 12+ `data_extraction_rules.xml`
         * (`<exclude domain="file" path="datastore/" />`) excludes vault files from both
         * cloud-backup and device-transfer.
         */
        const val DEFAULT_VAULT_SUBPATH = "datastore/fdbase_vault"

        fun defaultVaultDirectory(filesDir: File): File = File(filesDir, DEFAULT_VAULT_SUBPATH)

        private val defaultVaultJson = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            coerceInputValues = true
        }
    }
}
