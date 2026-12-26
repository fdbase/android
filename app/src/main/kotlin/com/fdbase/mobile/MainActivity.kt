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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fdbase.mobile.core.common.FdbLogger
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.security.BiometricAuthResult
import com.fdbase.mobile.core.security.BiometricCapability
import com.fdbase.mobile.core.security.BiometricPromptHelper
import com.fdbase.mobile.core.security.OidcPkceCoordinator
import com.fdbase.mobile.feature.settings.ThemePreferenceStore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var shellDependencies: FdbShellDependencies

    @Inject
    lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject
    lateinit var oidcCoordinator: OidcPkceCoordinator

    private val pendingDeepLink = MutableStateFlow<String?>(null)
    private var keepSplashScreen by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { keepSplashScreen }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Only consume launch intent on fresh creation so configuration changes do not replay deep links.
        if (savedInstanceState == null) {
            captureDeepLink(intent)
        }

        val initialThemeMode = themePreferenceStore.readCachedThemeModeSync()

        setContent {
            val themeMode by themePreferenceStore.themeMode
                .collectAsStateWithLifecycle(initialValue = initialThemeMode)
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
                deps = shellDependencies,
                themeMode = themeMode,
                pendingDeepLinkFlow = pendingDeepLink,
                onConsumeDeepLink = { pendingDeepLink.value = null },
                onInitialRestoreComplete = { keepSplashScreen = false },
                onLaunchCustomTab = { authUrl -> launchCustomTab(authUrl) },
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
                                result.capability == BiometricCapability.NOT_ENROLLED ||
                                    result.capability == BiometricCapability.NO_HARDWARE,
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

    private fun launchCustomTab(authorizationUrl: String) {
        runCatching {
            val customTabsIntent = oidcCoordinator.buildCustomTabsIntent()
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
