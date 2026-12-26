package com.fdbase.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.security.BiometricAuthResult
import com.fdbase.mobile.core.security.BiometricPromptHelper
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : FragmentActivity() {
    private val pendingDeepLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        captureDeepLink(intent)

        val container = (application as FDBaseApplication).container

        setContent {
            val themeMode by container.themePreferenceStore.themeMode
                .collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            DisposableEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                onDispose {}
            }

            FdbShellApp(
                container = container,
                themeMode = themeMode,
                pendingDeepLinkFlow = pendingDeepLink,
                onConsumeDeepLink = { pendingDeepLink.value = null },
                onLaunchCustomTab = { authUrl -> launchCustomTab(container, authUrl) },
                onOpenExternalUrl = { url -> openExternalBrowser(url) },
                onCopyText = { text -> copyToClipboard(text) },
                onRequestBiometric = { title, subtitle, onResult ->
                    BiometricPromptHelper.authenticate(
                        activity = this@MainActivity,
                        title = title,
                        subtitle = subtitle,
                    ) { result ->
                        when (result) {
                            BiometricAuthResult.Succeeded,
                            is BiometricAuthResult.NoCredentialsEnrolled -> onResult(true)
                            is BiometricAuthResult.Unavailable -> onResult(
                                result.capability == com.fdbase.mobile.core.security.BiometricCapability.NOT_ENROLLED ||
                                    result.capability == com.fdbase.mobile.core.security.BiometricCapability.NO_HARDWARE,
                            )
                            BiometricAuthResult.Cancelled,
                            is BiometricAuthResult.HardwareUnavailable,
                            is BiometricAuthResult.Failed -> onResult(false)
                        }
                    }
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
    }

    private fun captureDeepLink(intent: Intent?) {
        val raw = intent?.dataString?.trim()
        if (!raw.isNullOrEmpty() && raw.startsWith("fdb://", ignoreCase = true)) {
            pendingDeepLink.value = raw
        }
    }

    private fun launchCustomTab(container: FdbAppContainer, authorizationUrl: String) {
        runCatching {
            val customTabsIntent = container.oidcCoordinator.buildCustomTabsIntent()
            customTabsIntent.launchUrl(this, Uri.parse(authorizationUrl))
        }.onFailure { err ->
            FdbLogger.w(TAG, "Unable to open Chrome Custom Tabs; falling back to external browser", err)
            openExternalBrowser(authorizationUrl)
        }
    }

    private fun openExternalBrowser(url: String) {
        runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(viewIntent)
        }.onFailure { err ->
            FdbLogger.w(TAG, "Failed to launch external URL", err)
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("FDBase", text))
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
