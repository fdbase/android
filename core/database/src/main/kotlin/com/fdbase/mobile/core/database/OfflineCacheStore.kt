package com.fdbase.mobile.core.database

/**
 * Contract for per-server offline read cache and idempotent outbox storage (Room SQLite WAL).
 */
interface OfflineCacheStore {
    suspend fun clearServerCache(serverId: String)
}
