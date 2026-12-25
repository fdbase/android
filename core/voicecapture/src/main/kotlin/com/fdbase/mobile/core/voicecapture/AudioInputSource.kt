package com.fdbase.mobile.core.voicecapture

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.fdbase.mobile.core.common.FdbLogger

/**
 * Pure-native PCM audio source abstraction allowing deterministic JVM simulation alongside
 * production `AudioRecord` capture.
 */
interface AudioInputSource {
    val audioSessionId: Int
    val isCapturing: Boolean

    fun start(
        sampleRateHz: Int,
        preferredDevice: AudioInputDevice?,
        onPcmFrame: (ByteArray) -> Unit,
    ): Boolean

    fun rebind(preferredDevice: AudioInputDevice): Boolean
    fun stop()
}

/**
 * Production Android `AudioRecord` implementation using `VOICE_COMMUNICATION` source
 * for optimal hardware AEC/NS/AGC support and 16kHz mono PCM16 LE output.
 */
class AndroidAudioRecordInputSource : AudioInputSource {
    @Volatile
    private var recorder: AudioRecord? = null

    @Volatile
    private var capturing: Boolean = false

    private var readerThread: Thread? = null
    private var activeSampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    private var activeCallback: ((ByteArray) -> Unit)? = null

    override val audioSessionId: Int
        get() = recorder?.audioSessionId ?: 0

    override val isCapturing: Boolean
        get() = capturing

    @SuppressLint("MissingPermission")
    override fun start(
        sampleRateHz: Int,
        preferredDevice: AudioInputDevice?,
        onPcmFrame: (ByteArray) -> Unit,
    ): Boolean {
        stop()
        activeSampleRateHz = sampleRateHz
        activeCallback = onPcmFrame

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            FdbLogger.w(TAG, "AudioRecord.getMinBufferSize failed: $minBuf")
            return false
        }

        val bufferSize = maxOf(minBuf * 2, sampleRateHz / 5 * 2) // >= 200ms PCM16 mono
        val audioRecord = runCatching {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
        }.getOrElse { ex ->
            FdbLogger.e(TAG, "Failed to initialize AudioRecord", ex)
            return false
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            return false
        }

        recorder = audioRecord
        return runCatching {
            audioRecord.startRecording()
            capturing = true
            val readFrameBytes = (sampleRateHz / 50) * 2 // 20ms frame
            val thread = Thread(
                {
                    val buf = ByteArray(readFrameBytes)
                    while (capturing) {
                        val read = audioRecord.read(buf, 0, buf.size)
                        if (read > 0) {
                            onPcmFrame(buf.copyOf(read))
                        }
                    }
                },
                "fdbase-audio-capture",
            )
            readerThread = thread
            thread.start()
            true
        }.getOrElse { ex ->
            FdbLogger.e(TAG, "Failed to start AudioRecord", ex)
            stop()
            false
        }
    }

    override fun rebind(preferredDevice: AudioInputDevice): Boolean {
        val cb = activeCallback ?: return false
        return start(
            sampleRateHz = activeSampleRateHz,
            preferredDevice = preferredDevice,
            onPcmFrame = cb,
        )
    }

    override fun stop() {
        capturing = false
        val thread = readerThread
        readerThread = null
        val rec = recorder
        recorder = null
        runCatching { rec?.stop() }
        runCatching { thread?.join(300L) }
        runCatching { rec?.release() }
    }

    companion object {
        private const val TAG = "AndroidAudioRecord"
        const val DEFAULT_SAMPLE_RATE_HZ = 16_000
    }
}
