package com.fdbase.mobile.core.tone

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.tone.tokens.ToneColorPalette
import com.fdbase.mobile.core.tone.tokens.ToneTokens

val LocalToneColors = staticCompositionLocalOf<ToneColorPalette> {
    ToneTokens.LightColors
}

object ToneTheme {
    val colors: ToneColorPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalToneColors.current
}

@Composable
fun ToneTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette = if (darkTheme) ToneTokens.DarkColors else ToneTokens.LightColors
    CompositionLocalProvider(
        LocalToneColors provides palette,
        content = content,
    )
}
