package com.fdbase.mobile.core.voicecapture

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.model.AudioRouteKind

data class AudioInputDevice(
    val id: Int,
    val kind: AudioRouteKind,
    val label: String,
)

/**
 * Layer 3 audio input route monitor enabling hot-swap between built-in mic,
 * Bluetooth SCO / BLE headsets, wired headsets, and USB audio interfaces without losing segments.
 */
interface AudioRouteMonitor {
    fun currentInputDevice(): AudioInputDevice
    fun startMonitoring(onRouteChanged: (AudioInputDevice) -> Unit)
    fun stopMonitoring()
}

class AndroidAudioRouteMonitor(
    context: Context,
) : AudioRouteMonitor {
    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var callback: AudioDeviceCallback? = null

    @Volatile
    private var lastReported: AudioInputDevice? = null

    override fun currentInputDevice(): AudioInputDevice {
        val manager = audioManager ?: return DEFAULT_BUILTIN_DEVICE
        val inputs = runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        }.getOrDefault(emptyList())

        val candidates = inputs.map { info ->
            AudioInputDevice(
                id = info.id,
                kind = classifyDeviceType(info.type),
                label = info.productName?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
                    ?: defaultLabelForKind(classifyDeviceType(info.type)),
            )
        }
        return selectPreferredInput(candidates)
    }

    override fun startMonitoring(onRouteChanged: (AudioInputDevice) -> Unit) {
        val manager = audioManager ?: return
        stopMonitoring()
        lastReported = currentInputDevice()

        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                evaluateRouteChange(onRouteChanged)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                evaluateRouteChange(onRouteChanged)
            }
        }
        callback = deviceCallback
        runCatching { manager.registerAudioDeviceCallback(deviceCallback, null) }
    }

    override fun stopMonitoring() {
        val manager = audioManager ?: return
        val active = callback ?: return
        callback = null
        runCatching { manager.unregisterAudioDeviceCallback(active) }
    }

    private fun evaluateRouteChange(onRouteChanged: (AudioInputDevice) -> Unit) {
        val next = currentInputDevice()
        val prev = lastReported
        if (prev == null || prev.kind != next.kind || prev.id != next.id) {
            lastReported = next
            FdbLogger.i(TAG, "Audio route hot-swap detected: ${prev?.kind} -> ${next.kind}")
            onRouteChanged(next)
        }
    }

    companion object {
        private const val TAG = "AudioRouteMonitor"

        val DEFAULT_BUILTIN_DEVICE = AudioInputDevice(
            id = 0,
            kind = AudioRouteKind.BUILTIN_MIC,
            label = "Built-in Mic",
        )

        fun classifyDeviceType(deviceType: Int): AudioRouteKind {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER
                ) {
                    return AudioRouteKind.BLUETOOTH_BLE
                }
            }
            return when (deviceType) {
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioRouteKind.BLUETOOTH_SCO
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioRouteKind.WIRED_HEADSET
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET -> AudioRouteKind.USB_AUDIO
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioRouteKind.BUILTIN_MIC
                else -> AudioRouteKind.UNKNOWN
            }
        }

        fun selectPreferredInput(devices: List<AudioInputDevice>): AudioInputDevice {
            if (devices.isEmpty()) return DEFAULT_BUILTIN_DEVICE
            return devices.maxByOrNull { priorityOf(it.kind) } ?: DEFAULT_BUILTIN_DEVICE
        }

        fun priorityOf(kind: AudioRouteKind): Int = when (kind) {
            AudioRouteKind.BLUETOOTH_BLE -> 50
            AudioRouteKind.BLUETOOTH_SCO -> 40
            AudioRouteKind.USB_AUDIO -> 35
            AudioRouteKind.WIRED_HEADSET -> 30
            AudioRouteKind.BUILTIN_MIC -> 10
            AudioRouteKind.UNKNOWN -> 0
        }

        fun defaultLabelForKind(kind: AudioRouteKind): String = when (kind) {
            AudioRouteKind.BUILTIN_MIC -> "Built-in Mic"
            AudioRouteKind.BLUETOOTH_SCO -> "Bluetooth SCO"
            AudioRouteKind.BLUETOOTH_BLE -> "Bluetooth BLE"
            AudioRouteKind.WIRED_HEADSET -> "Wired Headset"
            AudioRouteKind.USB_AUDIO -> "USB Microphone"
            AudioRouteKind.UNKNOWN -> "External Input"
        }
    }
}
