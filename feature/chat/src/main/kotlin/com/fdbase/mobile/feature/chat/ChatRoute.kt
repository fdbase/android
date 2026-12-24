package com.fdbase.mobile.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.tokens.ToneTokens

@Composable
fun ChatRoute(
    conversationId: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = conversationId ?: "Chat",
            style = TextStyle(
                color = colors.ink,
                fontSize = ToneTokens.Typography.lg.fontSize,
            ),
        )
    }
}
