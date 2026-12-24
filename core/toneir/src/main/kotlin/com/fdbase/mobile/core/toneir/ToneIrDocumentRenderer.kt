package com.fdbase.mobile.core.toneir

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.fdbase.mobile.core.common.ErrorLocale
import com.fdbase.mobile.core.common.ErrorRecoveryAction
import com.fdbase.mobile.core.common.HumanError
import com.fdbase.mobile.core.model.MobileFallbackPolicy
import com.fdbase.mobile.core.model.ToneIrDocument
import com.fdbase.mobile.core.model.ToneIrValidationResult
import com.fdbase.mobile.core.model.UiManifestSlot
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTheme

/**
 * Top-level entry point for rendering a validated L1 Tone IR document natively in Jetpack Compose.
 *
 * Always validates [document] via [validator] first; any invalid payload renders a calm
 * [ToneHumanErrorView] using [HumanError] and NEVER exposes raw exceptions or untrusted markup in L0.
 */
@Composable
fun ToneIrDocumentRenderer(
    document: ToneIrDocument,
    modifier: Modifier = Modifier,
    validator: ToneIrValidator = DefaultToneIrValidator,
    callbacks: ToneIrCallbacks = ToneIrCallbacks(),
    locale: ErrorLocale = ErrorLocale.ZH,
    onRetry: (() -> Unit)? = null,
) {
    val validation = remember(document, validator) { validator.validate(document) }
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    when (validation) {
        is ToneIrValidationResult.Invalid -> {
            val diagnosticSummary = validation.issues.joinToString("\n") { issue ->
                "${issue.code} @ ${issue.path}"
            }
            val humanError = HumanError(
                title = if (locale == ErrorLocale.ZH) "此视图暂时无法展示" else "Unable to display this view",
                message = if (locale == ErrorLocale.ZH) {
                    "视图内容未通过安全校验，已自动保护拦截。请稍后刷新或联系管理员。"
                } else {
                    "This view did not pass safety validation and was blocked. Refresh or contact your administrator."
                },
                recoveryAction = ErrorRecoveryAction.RETRY,
                diagnostic = diagnosticSummary,
            )
            ToneHumanErrorView(
                error = humanError,
                modifier = modifier,
                locale = locale,
                onAction = onRetry,
            )
        }

        is ToneIrValidationResult.Valid -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.sectionGap),
            ) {
                val rootBlock = document.root
                if (rootBlock != null) {
                    ToneIrBlockRenderer(block = rootBlock, callbacks = callbacks)
                } else {
                    if (!document.title.isNullOrBlank() || !document.description.isNullOrBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(spacing.space1_5)) {
                            if (!document.title.isNullOrBlank()) {
                                ToneText(
                                    text = document.title.orEmpty(),
                                    color = colors.ink,
                                    style = ToneTheme.typography.xlPlus,
                                )
                            }
                            if (!document.description.isNullOrBlank()) {
                                ToneText(
                                    text = document.description.orEmpty(),
                                    color = colors.inkMuted,
                                    style = ToneTheme.typography.base,
                                )
                            }
                        }
                    }
                    document.blocks.forEach { block ->
                        ToneIrBlockRenderer(block = block, callbacks = callbacks)
                    }
                }
            }
        }
    }
}

/**
 * Native Tone summary card for desktop-only L2/L3 `ui-manifest` slots declaring
 * `mobile_fallback.mode == "summary_card"`.
 *
 * Never embeds a WebView; offers a validated external open callback when [safeEntryUrl] is present.
 */
@Composable
fun UiManifestSlotFallbackCard(
    slot: UiManifestSlot,
    fallback: MobileFallbackPolicy,
    safeEntryUrl: String?,
    onOpenExternalUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    locale: ErrorLocale = ErrorLocale.ZH,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    val heading = if (locale == ErrorLocale.ZH) {
        fallback.titleZh ?: slot.titleZh ?: fallback.titleEn ?: slot.title
    } else {
        fallback.titleEn ?: slot.title
    }
    val hint = if (locale == ErrorLocale.ZH) {
        fallback.hintZh ?: fallback.hintEn ?: "当前功能需在桌面端或浏览器中使用。"
    } else {
        fallback.hintEn ?: fallback.hintZh ?: "This view is available on Desktop or Web."
    }
    val actionLabel = if (locale == ErrorLocale.ZH) {
        fallback.actionLabelZh ?: "在浏览器中打开"
    } else {
        fallback.actionLabelEn ?: "Open in Browser"
    }

    ToneCard(modifier = modifier.fillMaxWidth()) {
        ToneText(
            text = heading,
            color = colors.ink,
            style = ToneTheme.typography.lg,
        )
        Spacer(modifier = Modifier.height(spacing.space2))
        ToneText(
            text = hint,
            color = colors.inkSecondary,
            style = ToneTheme.typography.base,
        )
        if (!safeEntryUrl.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(spacing.space4))
            ToneButton(
                label = actionLabel,
                onClick = { onOpenExternalUrl(safeEntryUrl) },
                variant = ToneButtonVariant.Secondary,
            )
        }
    }
}
