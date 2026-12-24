package com.fdbase.mobile.core.tone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Pure Foundation [BasicTextField] primitive enforcing P1-11:
 * - Input text strictly `>= 16.sp` ([ToneTypography.input])
 * - Solid `bgInput` fill and `borderControl` (`>= 3:1` WCAG 1.4.11)
 * - Minimum `48.dp` touch target height
 * - **IME composition-safe submit**: never fires [onSubmit] while CJK/IME `composition != null`
 */
@Composable
fun ToneTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    errorText: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onSubmit: (() -> Unit)? = null,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val shape = ToneTheme.shapes.md
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val hasError = !errorText.isNullOrBlank()

    val borderColor = when {
        !enabled -> colors.border
        hasError -> colors.danger
        isFocused -> colors.primary
        else -> colors.borderControl
    }
    val borderWidth = if (isFocused || hasError) 1.5.dp else 1.dp
    val containerColor = if (enabled) colors.bgInput else colors.bgDisabled
    val textColor = if (enabled) colors.ink else colors.inkDisabled

    val triggerSafeSubmit: () -> Unit = {
        if (onSubmit != null && value.composition == null) {
            onSubmit()
        }
    }

    val effectiveKeyboardOptions = if (onSubmit != null && keyboardOptions.imeAction == ImeAction.Default && singleLine) {
        keyboardOptions.copy(imeAction = ImeAction.Done)
    } else {
        keyboardOptions
    }

    val keyboardActions = KeyboardActions(
        onDone = { triggerSafeSubmit() },
        onGo = { triggerSafeSubmit() },
        onSearch = { triggerSafeSubmit() },
        onSend = { triggerSafeSubmit() },
    )

    Column(modifier = modifier.fillMaxWidth()) {
        if (!label.isNullOrBlank()) {
            ToneText(
                text = label,
                color = if (hasError) colors.dangerInk else colors.inkSecondary,
                style = ToneTheme.typography.sm,
            )
            Spacer(modifier = Modifier.height(spacing.inlineGap))
        }

        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = spacing.minTouchTarget)
                .onPreviewKeyEvent { event ->
                    if (
                        singleLine &&
                        onSubmit != null &&
                        event.type == KeyEventType.KeyDown &&
                        (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                        value.composition == null
                    ) {
                        onSubmit()
                        true
                    } else {
                        false
                    }
                },
            enabled = enabled,
            readOnly = readOnly,
            textStyle = ToneTheme.typography.input.copy(color = textColor),
            keyboardOptions = effectiveKeyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            visualTransformation = visualTransformation,
            interactionSource = interactionSource,
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = spacing.minTouchTarget)
                        .clip(shape)
                        .background(containerColor, shape)
                        .border(borderWidth, borderColor, shape)
                        .padding(horizontal = spacing.space3, vertical = spacing.space3),
                    contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                ) {
                    if (value.text.isEmpty() && !placeholder.isNullOrBlank()) {
                        ToneText(
                            text = placeholder,
                            color = colors.inkFaint,
                            style = ToneTheme.typography.input,
                        )
                    }
                    innerTextField()
                }
            },
        )

        if (hasError) {
            Spacer(modifier = Modifier.height(spacing.space1))
            ToneText(
                text = errorText.orEmpty(),
                color = colors.dangerInk,
                style = ToneTheme.typography.xs,
            )
        } else if (!supportingText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(spacing.space1))
            ToneText(
                text = supportingText,
                color = colors.inkMuted,
                style = ToneTheme.typography.xs,
            )
        }
    }
}

/**
 * Convenience [String]-backed [ToneTextField] that preserves internal [TextFieldValue.composition]
 * so CJK IME composition protection remains active.
 */
@Composable
fun ToneTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    errorText: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    onSubmit: (() -> Unit)? = null,
) {
    var internalState by remember {
        mutableStateOf(TextFieldValue(text = value, selection = TextRange(value.length)))
    }
    val syncedValue = if (internalState.text == value) {
        internalState
    } else {
        TextFieldValue(text = value, selection = TextRange(value.length))
    }

    ToneTextField(
        value = syncedValue,
        onValueChange = { next ->
            internalState = next
            if (next.text != value) {
                onValueChange(next.text)
            }
        },
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        errorText = errorText,
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        onSubmit = onSubmit,
    )
}
