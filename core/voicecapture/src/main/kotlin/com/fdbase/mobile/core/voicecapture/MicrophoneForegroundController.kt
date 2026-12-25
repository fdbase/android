package com.fdbase.mobile.core.voicecapture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.fdbase.mobile.core.common.FdbLogger

data class ForegroundCaptureNotification(
    val title: String,
    val detail: String,
    val isInterrupted: Boolean = false,
    val pendingSegments: Int = 0,
)

/**
 * Layer 1 abstraction over Android `FOREGROUND_SERVICE_MICROPHONE` lifecycle.
 */
interface MicrophoneForegroundController {
    val isRunning: Boolean
    fun startForegroundCapture(notification: ForegroundCaptureNotification): Boolean
    fun updateNotification(notification: ForegroundCaptureNotification)
    fun stopForegroundCapture()
}

class AndroidMicrophoneForegroundController(
    private val context: Context,
) : MicrophoneForegroundController {
    @Volatile
    private var running: Boolean = false

    override val isRunning: Boolean
        get() = running

    override fun startForegroundCapture(notification: ForegroundCaptureNotification): Boolean {
        val intent = Intent(context.applicationContext, AndroidMicrophoneForegroundService::class.java).apply {
            action = AndroidMicrophoneForegroundService.ACTION_START
            putExtra(AndroidMicrophoneForegroundService.EXTRA_TITLE, notification.title)
            putExtra(AndroidMicrophoneForegroundService.EXTRA_DETAIL, notification.detail)
        }
        val started = runCatching {
            context.applicationContext.startForegroundService(intent)
            true
        }.getOrElse { ex ->
            FdbLogger.w(TAG, "Failed to start microphone foreground service", ex)
            false
        }
        running = started
        return started
    }

    override fun updateNotification(notification: ForegroundCaptureNotification) {
        if (!running) return
        val intent = Intent(context.applicationContext, AndroidMicrophoneForegroundService::class.java).apply {
            action = AndroidMicrophoneForegroundService.ACTION_UPDATE
            putExtra(AndroidMicrophoneForegroundService.EXTRA_TITLE, notification.title)
            putExtra(AndroidMicrophoneForegroundService.EXTRA_DETAIL, notification.detail)
        }
        runCatching { context.applicationContext.startService(intent) }
    }

    override fun stopForegroundCapture() {
        if (!running) return
        running = false
        val intent = Intent(context.applicationContext, AndroidMicrophoneForegroundService::class.java).apply {
            action = AndroidMicrophoneForegroundService.ACTION_STOP
        }
        runCatching { context.applicationContext.stopService(intent) }
    }

    companion object {
        private const val TAG = "MicForegroundCtrl"
    }
}

/**
 * Pure-native Android `FOREGROUND_SERVICE_MICROPHONE` service keeping audio capture alive
 * when the screen locks or the user switches apps.
 */
class AndroidMicrophoneForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE, null -> {
                val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_TITLE
                val detail = intent?.getStringExtra(EXTRA_DETAIL)?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_DETAIL
                ensureNotificationChannel()
                val notification = buildNotification(title, detail)
                val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
                FdbLogger.i(TAG, "Microphone foreground service active")
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, detail: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(detail)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        private const val TAG = "MicForegroundService"
        const val CHANNEL_ID = "fdbase_voice_capture"
        const val CHANNEL_NAME = "Voice Capture"
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.fdbase.mobile.voicecapture.ACTION_START"
        const val ACTION_UPDATE = "com.fdbase.mobile.voicecapture.ACTION_UPDATE"
        const val ACTION_STOP = "com.fdbase.mobile.voicecapture.ACTION_STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        private const val DEFAULT_TITLE = "Recording in progress"
        private const val DEFAULT_DETAIL = "Audio segments are saved safely on device"
    }
}
