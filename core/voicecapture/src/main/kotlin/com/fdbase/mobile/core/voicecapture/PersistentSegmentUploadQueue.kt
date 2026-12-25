package com.fdbase.mobile.core.voicecapture

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.model.SegmentDedupStatus
import com.fdbase.mobile.core.network.CaptureSessionSyncClient
import com.fdbase.mobile.core.network.FdbNetworkJson
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.UploadCaptureSegmentRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@Serializable
data class PendingUploadSegment(
    val localId: String,
    val localSessionId: String,
    val remoteSessionId: String?,
    val seqNo: Int,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val sha256: String,
    val audioFingerprint: String,
    val filePath: String,
    val attemptCount: Int = 0,
    val nextRetryAtMs: Long = 0L,
    val lastErrorCode: String? = null,
)

@Serializable
private data class UploadQueueManifest(
    val version: Int = 1,
    val items: List<PendingUploadSegment> = emptyList(),
)

data class SegmentUploadFlushReport(
    val uploadedCount: Int,
    val deduplicatedCount: Int,
    val failedCount: Int,
    val remainingCount: Int,
)

/**
 * Layer 5 persistent offline segment upload queue with atomic manifest persistence,
 * idempotent deduplication (`unique` / `dup_exact`), and bounded exponential backoff.
 */
class PersistentSegmentUploadQueue(
    private val queueDir: File,
    private val json: Json = FdbNetworkJson.instance,
    private val baseBackoffMs: Long = 2_000L,
    private val maxBackoffMs: Long = 60_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val manifestFile = File(queueDir, MANIFEST_FILE_NAME)
    private val entries = mutableListOf<PendingUploadSegment>()

    init {
        loadFromDisk()
    }

    fun pendingItems(): List<PendingUploadSegment> = synchronized(lock) { entries.toList() }

    fun pendingCount(): Int = synchronized(lock) { entries.size }

    fun pendingCountForSession(localSessionId: String): Int = synchronized(lock) {
        entries.count { it.localSessionId == localSessionId }
    }

    /**
     * Enqueues a sealed audio segment idempotently by `(localSessionId, seqNo)` and atomically
     * persists the queue manifest to disk so crashes/restarts never lose unuploaded audio.
     */
    fun enqueue(
        segment: SealedAudioSegment,
        remoteSessionId: String?,
    ): PendingUploadSegment = synchronized(lock) {
        val existing = entries.firstOrNull {
            it.localSessionId == segment.sessionId && it.seqNo == segment.seqNo
        }
        if (existing != null) return existing

        val item = PendingUploadSegment(
            localId = "${segment.sessionId}:${segment.seqNo}",
            localSessionId = segment.sessionId,
            remoteSessionId = remoteSessionId,
            seqNo = segment.seqNo,
            startMs = segment.startMs,
            endMs = segment.endMs,
            durationMs = segment.durationMs,
            sizeBytes = segment.sizeBytes,
            sha256 = segment.sha256,
            audioFingerprint = segment.audioFingerprint,
            filePath = segment.filePath,
            attemptCount = 0,
            nextRetryAtMs = 0L,
        )
        entries.add(item)
        persistLocked()
        item
    }

    /**
     * Backfills a newly obtained `remoteSessionId` for offline-captured segments belonging
     * to `localSessionId` once connectivity returns.
     */
    fun bindRemoteSessionId(localSessionId: String, remoteSessionId: String) = synchronized(lock) {
        var changed = false
        for (i in entries.indices) {
            val item = entries[i]
            if (item.localSessionId == localSessionId && item.remoteSessionId.isNullOrBlank()) {
                entries[i] = item.copy(remoteSessionId = remoteSessionId, nextRetryAtMs = 0L)
                changed = true
            }
        }
        if (changed) {
            persistLocked()
        }
    }

    /**
     * Attempts to upload all due pending segments (`nextRetryAtMs <= nowMs`).
     * Both `UNIQUE` and `DUP_EXACT` responses mark the segment as cleanly synced.
     */
    suspend fun flushDue(
        endpoint: ServerEndpoint,
        syncClient: CaptureSessionSyncClient,
        forceAll: Boolean = false,
    ): SegmentUploadFlushReport {
        val now = clockMs()
        val snapshot = synchronized(lock) {
            entries.filter { item ->
                !item.remoteSessionId.isNullOrBlank() && (forceAll || item.nextRetryAtMs <= now)
            }
        }

        var uploaded = 0
        var deduplicated = 0
        var failed = 0

        for (item in snapshot) {
            val remoteId = item.remoteSessionId ?: continue
            val req = UploadCaptureSegmentRequest(
                seqNo = item.seqNo,
                startMs = item.startMs,
                endMs = item.endMs,
                sha256 = item.sha256,
                audioFingerprint = item.audioFingerprint,
                durationMs = item.durationMs,
                sizeBytes = item.sizeBytes,
            )
            val idempotencyKey = "seg-${remoteId}-${item.seqNo}-${item.sha256.take(12)}"
            when (val res = syncClient.uploadCaptureSegment(endpoint, remoteId, req, idempotencyKey)) {
                is AppResult.Success -> {
                    val ack = res.value
                    if (ack.isDuplicate || ack.dedupStatus == SegmentDedupStatus.DUP_EXACT) {
                        deduplicated++
                    } else {
                        uploaded++
                    }
                    removeById(item.localId)
                    deleteSegmentFileSafely(item.filePath)
                }
                is AppResult.Failure -> {
                    failed++
                    val nextAttempt = item.attemptCount + 1
                    val backoff = computeBackoffMs(nextAttempt)
                    val retryAt = clockMs() + backoff
                    recordRetryFailure(
                        localId = item.localId,
                        attemptCount = nextAttempt,
                        nextRetryAtMs = retryAt,
                        errorCode = res.error.recoveryAction.name,
                    )
                    FdbLogger.w(
                        TAG,
                        "Segment seq=${item.seqNo} upload failed (attempt=$nextAttempt, backoffMs=$backoff)",
                    )
                }
            }
        }

        return SegmentUploadFlushReport(
            uploadedCount = uploaded,
            deduplicatedCount = deduplicated,
            failedCount = failed,
            remainingCount = pendingCount(),
        )
    }

    fun computeBackoffMs(attempt: Int): Long {
        if (attempt <= 1) return baseBackoffMs
        val shift = minOf(attempt - 1, 16)
        val raw = baseBackoffMs shl shift
        return minOf(raw, maxBackoffMs)
    }

    /**
     * Clears all pending entries, removes the persisted queue manifest, and deletes all
     * referenced local WAV files on disk (used on logout / session invalidation purge).
     */
    fun clearAllAndDeleteFiles() = synchronized(lock) {
        val filePaths = entries.map { it.filePath }
        entries.clear()
        for (path in filePaths) {
            deleteSegmentFileSafely(path)
        }
        runCatching {
            if (manifestFile.exists()) {
                manifestFile.delete()
            }
            queueDir.listFiles()?.forEach { child ->
                if (child.name.endsWith(".tmp")) {
                    child.delete()
                }
            }
        }
    }

    private fun deleteSegmentFileSafely(filePath: String) {
        val trimmed = filePath.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            val file = File(trimmed)
            if (file.isFile) {
                file.delete()
            }
        }
    }

    private fun removeById(localId: String) = synchronized(lock) {
        if (entries.removeAll { it.localId == localId }) {
            persistLocked()
        }
    }

    private fun recordRetryFailure(
        localId: String,
        attemptCount: Int,
        nextRetryAtMs: Long,
        errorCode: String?,
    ) = synchronized(lock) {
        val idx = entries.indexOfFirst { it.localId == localId }
        if (idx >= 0) {
            entries[idx] = entries[idx].copy(
                attemptCount = attemptCount,
                nextRetryAtMs = nextRetryAtMs,
                lastErrorCode = errorCode,
            )
            persistLocked()
        }
    }

    private fun loadFromDisk() = synchronized(lock) {
        entries.clear()
        if (!manifestFile.isFile) return
        val parsed = runCatching {
            val raw = manifestFile.readText(Charsets.UTF_8)
            json.decodeFromString(UploadQueueManifest.serializer(), raw)
        }.getOrNull()
        if (parsed != null) {
            entries.addAll(parsed.items)
        }
    }

    private fun persistLocked() {
        if (!queueDir.exists()) {
            queueDir.mkdirs()
        }
        val payload = json.encodeToString(
            UploadQueueManifest.serializer(),
            UploadQueueManifest(items = entries.toList()),
        ).toByteArray(Charsets.UTF_8)
        val tmpFile = File(queueDir, ".queue_${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            RollingSegmentWriter.atomicMove(tmpFile, manifestFile)
        } catch (ex: Exception) {
            runCatching { tmpFile.delete() }
            FdbLogger.e(TAG, "Failed to persist offline segment upload queue", ex)
        }
    }

    companion object {
        private const val TAG = "SegmentUploadQueue"
        const val MANIFEST_FILE_NAME = "upload_queue.json"
    }
}
