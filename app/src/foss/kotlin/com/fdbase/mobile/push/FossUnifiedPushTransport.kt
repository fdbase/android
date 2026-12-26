package com.fdbase.mobile.push

import com.fdbase.mobile.BuildConfig
import com.fdbase.mobile.core.common.FdbLogger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure open-source (`foss`) flavor push transport adapter implementing UnifiedPush wake-up
 * semantics with 100% zero Google Play Services (GMS) and zero Firebase dependencies.
 *
 * Accepts HTTPS UnifiedPush distributor endpoints (e.g., ntfy / NextPush / Sunup) and routes all
 * incoming wake-up frames through [handleIncomingWakeup] so only allowlisted opaque wake-up
 * routing metadata reaches the app.
 */
@Singleton
class FossUnifiedPushTransport @Inject constructor() : PushTransport {
    private val endpointRef = AtomicReference<String?>(null)

    override val distributionChannel: String = BuildConfig.DISTRIBUTION_CHANNEL
    override val transportName: String = BuildConfig.PUSH_TRANSPORT
    override val requiresGooglePlayServices: Boolean = false

    override fun currentEndpoint(): String? = endpointRef.get()

    override fun registerEndpoint(endpoint: String) {
        val normalized = endpoint.trim()
        if (!normalized.startsWith("https://", ignoreCase = true)) {
            FdbLogger.w(TAG, "Rejected non-HTTPS UnifiedPush endpoint")
            return
        }
        endpointRef.set(normalized)
        FdbLogger.i(TAG, "Registered FOSS UnifiedPush wake-up endpoint (redacted)")
    }

    override fun unregisterEndpoint() {
        endpointRef.set(null)
        FdbLogger.i(TAG, "Cleared FOSS UnifiedPush wake-up endpoint")
    }

    companion object {
        private const val TAG = "FossUnifiedPushTransport"
    }
}
