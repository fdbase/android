package com.fdbase.mobile.push

import com.fdbase.mobile.core.model.PushPayloadSanitizer
import com.fdbase.mobile.core.model.PushSanitizationResult
import com.fdbase.mobile.core.model.ZeroLeakPushPayload

/**
 * Flavor-pluggable push wake-up transport abstraction.
 *
 * - `play` flavor binds [PlayPushTransport] (FCM transport rail).
 * - `foss` flavor binds [FossUnifiedPushTransport] (100% open-source UnifiedPush rail, zero GMS).
 */
interface PushTransport {
    /** Stable flavor distribution channel identifier (`"play"` or `"foss"`). */
    val distributionChannel: String

    /** Push transport protocol identifier (`"fcm"` or `"unifiedpush"`). */
    val transportName: String

    /** Whether this transport requires Google Play Services (always `false` on `foss`). */
    val requiresGooglePlayServices: Boolean

    /** Current registered push endpoint/token, if available. */
    fun currentEndpoint(): String?

    /** Registers or updates the transport wake-up endpoint for server delivery. */
    fun registerEndpoint(endpoint: String)

    /** Clears the registered wake-up endpoint on sign-out or server unbind. */
    fun unregisterEndpoint()

    /**
     * Parses and sanitizes an incoming push wake-up map through [PushPayloadSanitizer],
     * stripping all business content and credentials before emitting a [ZeroLeakPushPayload].
     */
    fun handleIncomingWakeup(rawData: Map<String, String?>): PushSanitizationResult? =
        PushPayloadSanitizer.sanitize(rawData)
}
