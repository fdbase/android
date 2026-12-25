package com.fdbase.mobile.core.voicecapture

import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.common.ErrorCause
import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.common.HumanErrorPresenter
import com.fdbase.mobile.core.model.CaptureAudioSegmentInfo
import com.fdbase.mobile.core.model.CaptureSessionInfo
import com.fdbase.mobile.core.model.PromotedMeetingInfo
import com.fdbase.mobile.core.model.SegmentDedupStatus
import com.fdbase.mobile.core.network.CaptureSessionSyncClient
import com.fdbase.mobile.core.network.CreateCaptureSessionRequest
import com.fdbase.mobile.core.network.FinalizeCaptureSessionRequest
import com.fdbase.mobile.core.network.PromoteMeetingRequest
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.network.UploadCaptureSegmentRequest
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

class RollingSegmentAndQueueTest {

    private fun pcm16Frame(durationMs: Int, sampleRateHz: Int = 16_000, amplitude: Short = 4000): ByteArray {
        val sampleCount = (sampleRateHz * durationMs) / 1000
        val buf = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            buf.putShort(if (i % 2 == 0) amplitude else (-amplitude).toShort())
        }
        return buf.array()
    }

    @Test
    fun `RollingSegmentWriter atomically writes WAV with valid RIFF header, 64-hex SHA-256, and env32 v1 fingerprint`(@TempDir tempDir: File) {
        val writer = RollingSegmentWriter(
            segmentsDir = tempDir,
            sessionId = "sess-1",
            config = SegmentWriterConfig(
                sampleRateHz = 16_000,
                minSegmentDurationMs = 30_000L,
                maxSegmentDurationMs = 60_000L,
                minFreeStorageBytes = 1024L,
            ),
            storageSpaceProvider = object : StorageSpaceProvider {
                override fun usableBytes(directory: File): Long = 100L * 1024L * 1024L
            },
        )

        // Append 29 seconds of speech -> should not roll yet
        repeat(29) {
            assertNull(writer.appendPcm16Le(pcm16Frame(1_000), isSpeechFrame = true))
        }
        // 30th second is silence -> rolls cleanly at 30s silence boundary
        val sealed = writer.appendPcm16Le(pcm16Frame(1_000, amplitude = 0), isSpeechFrame = false)
        assertNotNull(sealed)
        val seg = sealed!!
        assertEquals(1, seg.seqNo)
        assertEquals(0L, seg.startMs)
        assertEquals(30_000L, seg.endMs)
        assertEquals(30_000L, seg.durationMs)
        assertEquals(64, seg.sha256.length)
        assertTrue(seg.sha256.matches(Regex("[0-9a-f]{64}")))
        assertNotNull(AudioFingerprint.parseEnv32V1(seg.audioFingerprint))

        // Verify atomic WAV file on disk and zero residual .tmp files
        val wavFile = File(seg.filePath)
        assertTrue(wavFile.isFile)
        val raw = wavFile.readBytes()
        assertEquals("RIFF", String(raw, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(raw, 8, 4, Charsets.US_ASCII))
        assertEquals(seg.sha256, RollingSegmentWriter.sha256Hex(raw))
        val leftoverTmp = tempDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue(leftoverTmp.isEmpty(), "Expected zero leftover .tmp files after atomic rename")
    }

    @Test
    fun `RollingSegmentWriter hard-rolls at 60s continuous speech and protects against low storage`(@TempDir tempDir: File) {
        var usable = 200L * 1024L * 1024L
        val writer = RollingSegmentWriter(
            segmentsDir = tempDir,
            sessionId = "sess-2",
            config = SegmentWriterConfig(
                sampleRateHz = 16_000,
                minSegmentDurationMs = 30_000L,
                maxSegmentDurationMs = 60_000L,
                minFreeStorageBytes = 50L * 1024L * 1024L,
            ),
            storageSpaceProvider = object : StorageSpaceProvider {
                override fun usableBytes(directory: File): Long = usable
            },
        )

        var sealedAtSecond = -1
        for (sec in 1..60) {
            val res = writer.appendPcm16Le(pcm16Frame(1_000), isSpeechFrame = true)
            if (res != null) {
                sealedAtSecond = sec
                assertEquals(60_000L, res.durationMs)
            }
        }
        assertEquals(60, sealedAtSecond, "Continuous speech must hard-roll at 60s")

        // Simulate low storage -> throws LowStorageException
        usable = 10L * 1024L * 1024L
        assertThrows(LowStorageException::class.java) {
            writer.appendPcm16Le(pcm16Frame(1_000), isSpeechFrame = true)
        }
    }

    @Test
    fun `PersistentSegmentUploadQueue survives restart, applies exponential backoff, and handles dup_exact idempotently`(@TempDir tempDir: File) =
        runTest {
            val clock = AtomicLong(1_000_000L)
            val queueDir = File(tempDir, "queue")

            val wav1 = File(tempDir, "seg_00001.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val wav2 = File(tempDir, "seg_00002.wav").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

            val seg1 = SealedAudioSegment(
                sessionId = "local-1",
                seqNo = 1,
                startMs = 0L,
                endMs = 30_000L,
                durationMs = 30_000L,
                sizeBytes = 960_044L,
                sha256 = "b".repeat(64),
                audioFingerprint = AudioFingerprint.ALL_ZERO_ENV32_V1,
                filePath = wav1.absolutePath,
                speechRatio = 0.8,
            )
            val seg2 = seg1.copy(
                seqNo = 2,
                startMs = 30_000L,
                endMs = 60_000L,
                sha256 = "c".repeat(64),
                filePath = wav2.absolutePath,
            )

            // Enqueue offline (remoteSessionId = null)
            val queue1 = PersistentSegmentUploadQueue(queueDir, clockMs = { clock.get() })
            queue1.enqueue(seg1, remoteSessionId = null)
            queue1.enqueue(seg2, remoteSessionId = null)
            queue1.enqueue(seg1, remoteSessionId = null) // idempotent duplicate
            assertEquals(2, queue1.pendingCount())

            // Simulate process restart by re-instantiating from disk
            val queue2 = PersistentSegmentUploadQueue(
                queueDir = queueDir,
                baseBackoffMs = 2_000L,
                maxBackoffMs = 30_000L,
                clockMs = { clock.get() },
            )
            assertEquals(2, queue2.pendingCount())
            queue2.bindRemoteSessionId("local-1", "remote-cs-9")

            var failCalls = true
            val fakeClient = object : CaptureSessionSyncClient {
                override suspend fun createCaptureSession(
                    endpoint: ServerEndpoint,
                    request: CreateCaptureSessionRequest,
                ): AppResult<CaptureSessionInfo> = AppResult.Success(CaptureSessionInfo(id = "remote-cs-9"))

                override suspend fun uploadCaptureSegment(
                    endpoint: ServerEndpoint,
                    sessionId: String,
                    request: UploadCaptureSegmentRequest,
                    idempotencyKey: String?,
                ): AppResult<CaptureAudioSegmentInfo> {
                    if (failCalls) {
                        return AppResult.Failure(
                            HumanErrorPresenter.present(ErrorCause.NetworkUnavailable("offline"), ErrorLocale.ZH),
                        )
                    }
                    val isDup = request.seqNo == 2
                    return AppResult.Success(
                        CaptureAudioSegmentInfo(
                            id = "srv-seg-${request.seqNo}",
                            sessionId = sessionId,
                            seqNo = request.seqNo,
                            startMs = request.startMs,
                            endMs = request.endMs,
                            sha256 = request.sha256,
                            dedupStatus = if (isDup) SegmentDedupStatus.DUP_EXACT else SegmentDedupStatus.UNIQUE,
                            duplicateOfSegmentId = if (isDup) "srv-seg-existing" else null,
                            isDuplicate = isDup,
                        ),
                    )
                }

                override suspend fun finalizeCaptureSession(
                    endpoint: ServerEndpoint,
                    sessionId: String,
                    request: FinalizeCaptureSessionRequest,
                ): AppResult<CaptureSessionInfo> = AppResult.Success(CaptureSessionInfo(id = sessionId))

                override suspend fun fetchCaptureSession(
                    endpoint: ServerEndpoint,
                    sessionId: String,
                ): AppResult<CaptureSessionInfo> = AppResult.Success(CaptureSessionInfo(id = sessionId))

                override suspend fun promoteMeeting(
                    endpoint: ServerEndpoint,
                    meetingId: String,
                    request: PromoteMeetingRequest,
                    idempotencyKey: String?,
                ): AppResult<PromotedMeetingInfo> = AppResult.Success(PromotedMeetingInfo(id = "mtg-2"))
            }

            val endpoint = ServerEndpoint("srv-1", "https://box.example.com")

            // Attempt 1 fails -> backoff 2_000ms scheduled
            val r1 = queue2.flushDue(endpoint, fakeClient)
            assertEquals(2, r1.failedCount)
            assertEquals(2, r1.remainingCount)

            // Before backoff elapses -> 0 attempts made
            failCalls = false
            clock.addAndGet(1_000L)
            val rNotDue = queue2.flushDue(endpoint, fakeClient)
            assertEquals(0, rNotDue.uploadedCount)
            assertEquals(2, rNotDue.remainingCount)

            // After backoff elapses -> seq 1 unique + seq 2 dup_exact both cleared from queue and disk
            clock.addAndGet(1_500L)
            val r2 = queue2.flushDue(endpoint, fakeClient)
            assertEquals(1, r2.uploadedCount)
            assertEquals(1, r2.deduplicatedCount)
            assertEquals(0, r2.failedCount)
            assertEquals(0, r2.remainingCount)
            assertFalse(wav1.exists(), "ACKed UNIQUE segment WAV file must be deleted from disk")
            assertFalse(wav2.exists(), "ACKed DUP_EXACT segment WAV file must be deleted from disk")
        }

    @Test
    fun `PersistentSegmentUploadQueue clearAllAndDeleteFiles wipes queued WAV files and manifest`(@TempDir tempDir: File) {
        val queueDir = File(tempDir, "queue")
        val wavFile = File(tempDir, "pending_seg.wav").apply { writeBytes(byteArrayOf(9, 8, 7, 6)) }
        val seg = SealedAudioSegment(
            sessionId = "local-purge",
            seqNo = 1,
            startMs = 0L,
            endMs = 15_000L,
            durationMs = 15_000L,
            sizeBytes = 4L,
            sha256 = "d".repeat(64),
            audioFingerprint = AudioFingerprint.ALL_ZERO_ENV32_V1,
            filePath = wavFile.absolutePath,
            speechRatio = 0.5,
        )

        val queue = PersistentSegmentUploadQueue(queueDir)
        queue.enqueue(seg, remoteSessionId = "cs-1")
        assertTrue(wavFile.exists())
        assertTrue(File(queueDir, PersistentSegmentUploadQueue.MANIFEST_FILE_NAME).exists())

        queue.clearAllAndDeleteFiles()
        assertEquals(0, queue.pendingCount())
        assertFalse(wavFile.exists(), "Purged WAV file must be removed from disk")
        assertFalse(File(queueDir, PersistentSegmentUploadQueue.MANIFEST_FILE_NAME).exists())
    }
}
