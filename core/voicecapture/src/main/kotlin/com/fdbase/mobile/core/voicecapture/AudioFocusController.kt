package com.fdbase.mobile.core.voicecapture

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.fdbase.mobile.core.common.FdbLogger

/**
 * Layer 1 & 2 AudioFocus lifecycle events decoupled from Android framework constants for JVM tests.
 */
enum class AudioFocusEvent {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK,
}

interface AudioFocusController {
    fun requestFocus(listener: (AudioFocusEvent) -> Unit): Boolean
    fun abandonFocus()
}

interface PhoneCallStateObserver {
    fun startObserving(listener: (inCall: Boolean) -> Unit)
    fun stopObserving()
}

object NoOpPhoneCallStateObserver : PhoneCallStateObserver {
    override fun startObserving(listener: (inCall: Boolean) -> Unit) = Unit
    override fun stopObserving() = Unit
}

/**
 * Production Android AudioFocus controller targeting API 26+ (`AudioFocusRequest`).
 */
class AndroidAudioFocusController(
    context: Context,
) : AudioFocusController {
    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var activeRequest: AudioFocusRequest? = null

    override fun requestFocus(listener: (AudioFocusEvent) -> Unit): Boolean {
        val manager = audioManager ?: return false
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            val mapped = mapAndroidFocusChange(change)
            if (mapped != null) {
                FdbLogger.i(TAG, "AudioFocus event received: $mapped")
                listener(mapped)
            }
        }

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()

        val granted = runCatching {
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)

        if (granted) {
            activeRequest = request
        }
        return granted
    }

    override fun abandonFocus() {
        val manager = audioManager ?: return
        val req = activeRequest ?: return
        activeRequest = null
        runCatching { manager.abandonAudioFocusRequest(req) }
    }

    companion object {
        private const val TAG = "AudioFocusController"

        fun mapAndroidFocusChange(focusChange: Int): AudioFocusEvent? = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> AudioFocusEvent.GAIN
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusEvent.LOSS_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusEvent.LOSS_TRANSIENT_CAN_DUCK
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusEvent.LOSS
            else -> null
        }
    }
}
