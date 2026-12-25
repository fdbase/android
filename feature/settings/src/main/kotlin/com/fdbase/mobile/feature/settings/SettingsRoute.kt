package com.fdbase.mobile.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.fdbase.mobile.core.diagnostics.FeedbackCategory
import com.fdbase.mobile.core.model.ServerProfile
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneChip
import com.fdbase.mobile.core.tone.ToneDivider
import com.fdbase.mobile.core.tone.ToneInlineBanner
import com.fdbase.mobile.core.tone.ToneL2Disclosure
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneSpinner
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.ToneTopBar
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.toneir.ToneHumanErrorView

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onLoggedOut: () -> Unit,
    onServerSwitched: (ServerProfile) -> Unit,
    onAddServerRequested: () -> Unit,
    onCopyDiagnostic: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(viewModel) {
        viewModel.load()
    }

    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.effects.collect { effect ->
                when (effect) {
                    SettingsEffect.LoggedOut -> onLoggedOut()
                    is SettingsEffect.ServerSwitched -> onServerSwitched(effect.server)
                    SettingsEffect.AddServerRequested -> onAddServerRequested()
                    is SettingsEffect.CopyDiagnostic -> onCopyDiagnostic(effect.summary)
                }
            }
        }
    }

    SettingsScreen(
        state = state,
        onSelectThemeMode = viewModel::selectThemeMode,
        onSwitchServer = viewModel::switchServer,
        onAddServer = viewModel::requestAddServer,
        onRevokeSession = viewModel::revokeSession,
        onLogout = viewModel::logout,
        onCopyDiagnostic = viewModel::copyDiagnosticSummary,
        onRefresh = viewModel::load,
        onCrashReportingChanged = viewModel::onCrashReportingChanged,
        onTelemetryChanged = viewModel::onTelemetryChanged,
        onResetInstallId = viewModel::resetAnonymousInstallId,
        onFeedbackCategorySelected = viewModel::onFeedbackCategorySelected,
        onFeedbackDescriptionChanged = viewModel::onFeedbackDescriptionChanged,
        onFeedbackContactChanged = viewModel::onFeedbackContactChanged,
        onFeedbackIncludeDiagnosticsChanged = viewModel::onFeedbackIncludeDiagnosticsChanged,
        onSubmitFeedback = viewModel::submitFeedback,
        onClearError = viewModel::clearError,
        modifier = modifier,
    )
}

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSwitchServer: (String) -> Unit,
    onAddServer: () -> Unit,
    onRevokeSession: (String) -> Unit,
    onLogout: () -> Unit,
    onCopyDiagnostic: () -> Unit,
    onRefresh: () -> Unit,
    onCrashReportingChanged: (Boolean) -> Unit = {},
    onTelemetryChanged: (Boolean) -> Unit = {},
    onResetInstallId: () -> Unit = {},
    onFeedbackCategorySelected: (FeedbackCategory) -> Unit = {},
    onFeedbackDescriptionChanged: (String) -> Unit = {},
    onFeedbackContactChanged: (String) -> Unit = {},
    onFeedbackIncludeDiagnosticsChanged: (Boolean) -> Unit = {},
    onSubmitFeedback: () -> Unit = {},
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        ToneTopBar(title = "设置")

        state.feedbackMessage?.let { msg ->
            ToneInlineBanner(
                title = msg,
                tone = ToneSemanticTone.Success,
                modifier = Modifier.padding(horizontal = spacing.space4, vertical = spacing.space2),
            )
        }

        state.error?.let { humanError ->
            ToneHumanErrorView(
                error = humanError,
                onAction = onClearError,
                modifier = Modifier.padding(horizontal = spacing.space4, vertical = spacing.space2),
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = spacing.space4, vertical = spacing.space4),
            verticalArrangement = Arrangement.spacedBy(spacing.space4),
        ) {
            // Active server & multi-server switcher (L0)
            item(key = "server_section") {
                ToneCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
                        ToneText(
                            text = "当前工作区",
                            color = colors.ink,
                            style = ToneTheme.typography.lg,
                        )
                        state.activeServer?.let { server ->
                            Column(verticalArrangement = Arrangement.spacedBy(spacing.space1)) {
                                ToneText(
                                    text = server.name,
                                    color = colors.ink,
                                    style = ToneTheme.typography.base,
                                )
                                ToneText(
                                    text = server.baseUrl,
                                    color = colors.inkMuted,
                                    style = ToneTheme.typography.caption,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (state.servers.size > 1) {
                            ToneDivider(subtle = true)
                            ToneText(
                                text = "切换工作区",
                                color = colors.inkMuted,
                                style = ToneTheme.typography.xs,
                            )
                            state.servers.forEach { srv ->
                                val isCurrent = srv.id == state.activeServer?.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = spacing.minTouchTarget)
                                        .clickable(
                                            enabled = !isCurrent,
                                            role = Role.Button,
                                            onClick = { onSwitchServer(srv.id) },
                                        )
                                        .padding(vertical = spacing.space2),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    ToneText(
                                        text = srv.name,
                                        color = if (isCurrent) colors.ink else colors.inkSecondary,
                                        style = ToneTheme.typography.sm,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isCurrent) {
                                        ToneBadge(label = "当前", tone = ToneSemanticTone.Neutral)
                                    }
                                }
                            }
                        }

                        ToneButton(
                            label = "添加工作区",
                            onClick = onAddServer,
                            variant = ToneButtonVariant.Secondary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { testTag = "settings_add_server_btn" },
                        )
                    }
                }
            }

            // Appearance selector (L0)
            item(key = "theme_section") {
                ToneCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
                        ToneText(
                            text = "外观模式",
                            color = colors.ink,
                            style = ToneTheme.typography.lg,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                        ) {
                            ToneChip(
                                label = "浅色",
                                selected = state.themeMode == ThemeMode.LIGHT,
                                onClick = { onSelectThemeMode(ThemeMode.LIGHT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { testTag = "theme_light_btn" },
                            )
                            ToneChip(
                                label = "深色",
                                selected = state.themeMode == ThemeMode.DARK,
                                onClick = { onSelectThemeMode(ThemeMode.DARK) },
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { testTag = "theme_dark_btn" },
                            )
                            ToneChip(
                                label = "跟随系统",
                                selected = state.themeMode == ThemeMode.SYSTEM,
                                onClick = { onSelectThemeMode(ThemeMode.SYSTEM) },
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { testTag = "theme_system_btn" },
                            )
                        }
                    }
                }
            }

            // Active sessions list (L0)
            item(key = "sessions_section") {
                ToneCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToneText(
                                text = "已登录设备",
                                color = colors.ink,
                                style = ToneTheme.typography.lg,
                            )
                            if (state.isLoadingSessions) {
                                ToneSpinner(size = spacing.space4, contentDescription = "正在加载会话")
                            }
                        }

                        if (state.sessions.isEmpty() && !state.isLoadingSessions) {
                            ToneText(
                                text = "暂无活跃设备记录",
                                color = colors.inkMuted,
                                style = ToneTheme.typography.caption,
                            )
                        } else {
                            state.sessions.forEachIndexed { idx, session ->
                                if (idx > 0) ToneDivider(subtle = true)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = spacing.minTouchTarget),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(spacing.space1),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                                        ) {
                                            ToneText(
                                                text = session.deviceName?.takeIf { it.isNotBlank() } ?: "已认证设备",
                                                color = colors.ink,
                                                style = ToneTheme.typography.sm,
                                            )
                                            if (session.isCurrent) {
                                                ToneBadge(label = "本机", tone = ToneSemanticTone.Info)
                                            }
                                        }
                                        session.lastSeenAt?.takeIf { it.isNotBlank() }?.let { seen ->
                                            ToneText(
                                                text = "最近活跃：${seen.take(16).replace("T", " ")}",
                                                color = colors.inkMuted,
                                                style = ToneTheme.typography.xs.tabularNums(),
                                            )
                                        }
                                    }
                                    if (!session.isCurrent) {
                                        Spacer(modifier = Modifier.width(spacing.space2))
                                        ToneButton(
                                            label = "下线",
                                            onClick = { onRevokeSession(session.id) },
                                            variant = ToneButtonVariant.Ghost,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }


            // Help & Feedback (L0 <= 4 fields)
            item(key = "help_feedback_section") {
                ToneCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
                        ToneText(
                            text = "帮助与问题反馈",
                            color = colors.ink,
                            style = ToneTheme.typography.lg,
                        )
                        state.lastFeedbackTicketCode?.takeIf { it.isNotBlank() }?.let { ticket ->
                            ToneInlineBanner(
                                title = "反馈已提交（工单编号：$ticket）",
                                message = "感谢您的反馈，我们会尽快核查处理。",
                                tone = ToneSemanticTone.Success,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                        ) {
                            FeedbackCategory.entries.forEach { category ->
                                ToneChip(
                                    label = category.displayName,
                                    selected = state.feedbackCategory == category,
                                    onClick = { onFeedbackCategorySelected(category) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        ToneTextField(
                            value = state.feedbackDescription,
                            onValueChange = onFeedbackDescriptionChanged,
                            label = "问题描述",
                            placeholder = "请描述您遇到的问题或改进建议",
                            singleLine = false,
                            modifier = Modifier.semantics { testTag = "settings_feedback_description" },
                        )
                        ToneTextField(
                            value = state.feedbackContact,
                            onValueChange = onFeedbackContactChanged,
                            label = "联系方式（可选）",
                            placeholder = "邮箱或企业账号，方便我们回复",
                            singleLine = true,
                            modifier = Modifier.semantics { testTag = "settings_feedback_contact" },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = spacing.minTouchTarget)
                                .clickable(
                                    role = Role.Checkbox,
                                    onClick = {
                                        onFeedbackIncludeDiagnosticsChanged(!state.feedbackIncludeDiagnostics)
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                        ) {
                            ToneText(
                                text = if (state.feedbackIncludeDiagnostics) "☑" else "☐",
                                color = if (state.feedbackIncludeDiagnostics) colors.primary else colors.inkMuted,
                                style = ToneTheme.typography.lg,
                            )
                            ToneText(
                                text = "附带脱敏后的版本与诊断信息",
                                color = colors.inkSecondary,
                                style = ToneTheme.typography.sm,
                            )
                        }
                        ToneButton(
                            label = "提交反馈",
                            onClick = onSubmitFeedback,
                            variant = ToneButtonVariant.Primary,
                            enabled = !state.isSubmittingFeedback,
                            loading = state.isSubmittingFeedback,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { testTag = "settings_feedback_submit_btn" },
                        )
                    }
                }
            }

            // Diagnostics & Telemetry dual toggles + Reset anonymous ID
            item(key = "telemetry_controls_section") {
                ToneCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space3)) {
                        ToneText(
                            text = "诊断与遥测",
                            color = colors.ink,
                            style = ToneTheme.typography.lg,
                        )
                        TelemetryToggleRow(
                            title = "匿名崩溃报告",
                            subtitle = "异常退出时本地保存脱敏报告，供您确认后发送。",
                            enabled = state.crashReportingEnabled,
                            testTagName = "settings_crash_reporting_toggle",
                            onToggle = { onCrashReportingChanged(!state.crashReportingEnabled) },
                        )
                        ToneDivider(subtle = true)
                        TelemetryToggleRow(
                            title = "基础匿名遥测",
                            subtitle = "每 24 小时最多发送一次匿名版本信息，离线时自动跳过。",
                            enabled = state.telemetryEnabled,
                            testTagName = "settings_telemetry_toggle",
                            onToggle = { onTelemetryChanged(!state.telemetryEnabled) },
                        )
                        ToneDivider(subtle = true)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(spacing.space1),
                            ) {
                                ToneText(
                                    text = "匿名标识",
                                    color = colors.ink,
                                    style = ToneTheme.typography.sm,
                                )
                                if (state.installIdPreview.isNotBlank()) {
                                    ToneText(
                                        text = "当前前缀：${state.installIdPreview}",
                                        color = colors.inkMuted,
                                        style = ToneTheme.typography.xs.tabularNums(),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(spacing.space2))
                            ToneButton(
                                label = "重置匿名 ID",
                                onClick = onResetInstallId,
                                variant = ToneButtonVariant.Secondary,
                                modifier = Modifier.semantics { testTag = "settings_reset_install_id_btn" },
                            )
                        }
                    }
                }
            }

            // Collapsible L2 engineering diagnostics
            item(key = "diagnostics_l2") {
                ToneL2Disclosure(title = "工程诊断信息") {
                    DiagnosticRow(label = "应用版本", value = state.appVersion)
                    DiagnosticRow(
                        label = "服务端版本",
                        value = state.serverVersion.ifBlank { "未知" },
                    )
                    DiagnosticRow(label = "接口版本", value = state.apiVersion)
                    if (state.diagnosticSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(spacing.space2))
                        ToneText(
                            text = state.diagnosticSummary,
                            color = colors.inkMuted,
                            style = ToneTheme.typography.code,
                        )
                        Spacer(modifier = Modifier.height(spacing.space2))
                        Row(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            ToneButton(
                                label = "复制诊断摘要",
                                onClick = onCopyDiagnostic,
                                variant = ToneButtonVariant.Secondary,
                            )
                            ToneButton(
                                label = "刷新状态",
                                onClick = onRefresh,
                                variant = ToneButtonVariant.Ghost,
                            )
                        }
                    }
                }
            }

            // Clean logout button
            item(key = "logout_section") {
                ToneButton(
                    label = "退出登录",
                    onClick = onLogout,
                    variant = ToneButtonVariant.Danger,
                    enabled = !state.isLoggingOut,
                    loading = state.isLoggingOut,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { testTag = "settings_logout_btn" },
                )
            }

            item(key = "settings_bottom_spacer") {
                Spacer(modifier = Modifier.height(spacing.space4))
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
) {
    val colors = ToneTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        ToneText(
            text = label,
            color = colors.inkMuted,
            style = ToneTheme.typography.xs,
        )
        ToneText(
            text = value,
            color = colors.inkSecondary,
            style = ToneTheme.typography.xs.tabularNums(),
        )
    }
}


@Composable
private fun TelemetryToggleRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    testTagName: String,
    onToggle: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = spacing.minTouchTarget)
            .clickable(role = Role.Switch, onClick = onToggle)
            .semantics { testTag = testTagName },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.space1),
        ) {
            ToneText(
                text = title,
                color = colors.ink,
                style = ToneTheme.typography.sm,
            )
            ToneText(
                text = subtitle,
                color = colors.inkMuted,
                style = ToneTheme.typography.xs,
            )
        }
        Spacer(modifier = Modifier.width(spacing.space2))
        ToneBadge(
            label = if (enabled) "已开启" else "已关闭",
            tone = if (enabled) ToneSemanticTone.Success else ToneSemanticTone.Neutral,
        )
    }
}
