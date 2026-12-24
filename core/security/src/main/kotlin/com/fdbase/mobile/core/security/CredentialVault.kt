package com.fdbase.mobile.core.security

/**
 * Contract for hardware-backed per-server credential storage (Android Keystore + Google Tink + DataStore).
 */
interface CredentialVault {
    suspend fun saveBearerToken(serverId: String, token: String)
    suspend fun readBearerToken(serverId: String): String?
    suspend fun clearServer(serverId: String)
}
