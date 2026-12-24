package com.fdbase.mobile.core.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

enum class BiometricCapability {
    AVAILABLE,
    NOT_ENROLLED,
    NO_HARDWARE,
    HARDWARE_UNAVAILABLE,
    UNSUPPORTED,
}

sealed interface BiometricAuthResult {
    data object Succeeded : BiometricAuthResult
    data object Cancelled : BiometricAuthResult
    data class Unavailable(val capability: BiometricCapability) : BiometricAuthResult
    data class Failed(val errorCode: Int) : BiometricAuthResult
}

/**
 * Wrapper around [BiometricManager] (`BIOMETRIC_STRONG or DEVICE_CREDENTIAL`) with graceful
 * fallback on devices without screen lock or biometric hardware.
 */
object BiometricPromptHelper {
    val DEFAULT_AUTHENTICATORS: Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

    fun checkCapability(
        context: Context,
        authenticators: Int = DEFAULT_AUTHENTICATORS,
    ): BiometricCapability {
        val manager = BiometricManager.from(context)
        return mapBiometricStatus(manager.canAuthenticate(authenticators))
    }

    internal fun mapBiometricStatus(status: Int): BiometricCapability = when (status) {
        BiometricManager.BIOMETRIC_SUCCESS -> BiometricCapability.AVAILABLE
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricCapability.NOT_ENROLLED
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricCapability.NO_HARDWARE
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricCapability.HARDWARE_UNAVAILABLE
        else -> BiometricCapability.UNSUPPORTED
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String? = null,
        authenticators: Int = DEFAULT_AUTHENTICATORS,
        onResult: (BiometricAuthResult) -> Unit,
    ) {
        val capability = checkCapability(activity, authenticators)
        if (capability != BiometricCapability.AVAILABLE) {
            onResult(BiometricAuthResult.Unavailable(capability))
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(BiometricAuthResult.Succeeded)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                when (errorCode) {
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                    BiometricPrompt.ERROR_CANCELED -> onResult(BiometricAuthResult.Cancelled)
                    BiometricPrompt.ERROR_NO_BIOMETRICS,
                    BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                    BiometricPrompt.ERROR_HW_NOT_PRESENT,
                    BiometricPrompt.ERROR_HW_UNAVAILABLE -> onResult(
                        BiometricAuthResult.Unavailable(checkCapability(activity, authenticators)),
                    )
                    else -> onResult(BiometricAuthResult.Failed(errorCode))
                }
            }
        }

        val promptInfoBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(authenticators)
        if (!subtitle.isNullOrBlank()) {
            promptInfoBuilder.setSubtitle(subtitle)
        }

        BiometricPrompt(activity, executor, callback).authenticate(promptInfoBuilder.build())
    }
}
