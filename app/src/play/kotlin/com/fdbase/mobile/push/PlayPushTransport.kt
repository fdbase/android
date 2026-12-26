package com.fdbase.mobile.push

import com.fdbase.mobile.BuildConfig
import com.fdbase.mobile.core.common.FdbLogger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Google Play (`play`) flavor push transport adapter for FCM wake-up signals.
 *
 * Designed as a pluggable Hilt-bound adapter so CI and local builds compile cleanly without
 * requiring a committed `google-services.json` credential file. When deployed with Play release
 * configuration, FCM token callbacks invoke [registerEndpoint] and incoming data messages pass
 * through [handleIncomingWakeup] to enforce zero-content-leak sanitization.
 */
@Singleton
class PlayPushTransport @Inject constructor() : PushTransport {
    private val endpointRef = AtomicReference<String?>(null)

    override val distributionChannel: String = BuildConfig.DISTRIBUTION_CHANNEL
    override val transportName: String = BuildConfig.PUSH_TRANSPORT
    override val requiresGooglePlayServices: Boolean = true

    override fun currentEndpoint(): String? = endpointRef.get()

    override fun registerEndpoint(endpoint: String) {
        val normalized = endpoint.trim()
        if (normalized.isEmpty()) return
        endpointRef.set(normalized)
        FdbLogger.i(TAG, "Registered Play FCM wake-up token (redacted)")
    }

    override fun unregisterEndpoint() {
        endpointRef.set(null)
        FdbLogger.i(TAG, "Cleared Play FCM wake-up token")
    }

    companion object {
        private const val TAG = "PlayPushTransport"
    }
}
