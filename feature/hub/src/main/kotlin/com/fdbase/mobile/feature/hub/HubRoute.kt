package com.fdbase.mobile.feature.hub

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
import androidx.compose.foundation.lazy.items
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
import com.fdbase.mobile.core.model.BrandConfig
import com.fdbase.mobile.core.model.ConversationSummary
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneEmptyState
import com.fdbase.mobile.core.tone.ToneIconButton
import com.fdbase.mobile.core.tone.ToneInlineBanner
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneSpinner
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.ToneTopBar
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import com.fdbase.mobile.core.toneir.ToneIrCallbacks
import com.fdbase.mobile.core.toneir.ToneIrDocumentRenderer
import com.fdbase.mobile.core.toneir.UiManifestSlotFallbackCard

@Composable
fun HubRoute(
    viewModel: HubViewModel,
    onOpenConversation: (String) -> Unit,
    onOpenApprovals: () -> Unit,
    onOpenSpace: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    onBrandUpdated: (BrandConfig) -> Unit,
    onPendingApprovalsCountChanged: (Int) -> Unit,
    onSessionExpired: () -> Unit,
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
                    is HubEffect.OpenConversation -> onOpenConversation(effect.conversationId)
                    HubEffect.OpenApprovals -> onOpenApprovals()
                    is HubEffect.OpenSpace -> onOpenSpace(effect.slug)
                    is HubEffect.OpenExternalUrl -> onOpenExternalUrl(effect.url)
                    is HubEffect.OpenDeepLink -> onOpenDeepLink(effect.uri)
                    is HubEffect.BrandUpdated -> onBrandUpdated(effect.brand)
                    is HubEffect.PendingApprovalsCountChanged -> onPendingApprovalsCountChanged(effect.count)
                    HubEffect.SessionExpired -> onSessionExpired()
                }
            }
        }
    }

    HubScreen(
        state = state,
        onRefresh = viewModel::load,
        onCreateConversation = { viewModel.createNewConversation() },
        onConversationClick = viewModel::onConversationClicked,
        onApprovalsClick = viewModel::onApprovalsClicked,
        onOpenExternalUrl = viewModel::onOpenExternalUrl,
        onOpenDeepLink = viewModel::onOpenDeepLink,
        modifier = modifier,
    )
}

@Composable
fun HubScreen(
    state: HubUiState,
    onRefresh: () -> Unit,
    onCreateConversation: () -> Unit,
    onConversationClick: (String) -> Unit,
    onApprovalsClick: () -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        ToneTopBar(
            title = state.workspaceName.ifBlank { "指挥中心" },
            subtitle = state.userDisplayName.takeIf { it.isNotBlank() },
            actions = {
                ToneIconButton(
                    onClick = onRefresh,
                    contentDescription = "刷新指挥中心",
                    enabled = !state.isLoading,
                ) {
                    if (state.isLoading) {
                        ToneSpinner(size = spacing.space4, contentDescription = "正在加载")
                    } else {
                        ToneText(text = "↻", style = ToneTheme.typography.lg)
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = spacing.space4,
                vertical = spacing.space4,
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.space4),
        ) {
            // Gentle offline banner ONLY when offline (zero permanent "online" green badge!)
            if (state.isOffline) {
                item(key = "offline_banner", contentType = "banner") {
                    ToneInlineBanner(
                        title = "当前处于离线模式",
                        message = "正在展示最近一次同步的本地缓存内容，恢复网络后点击重试即可同步。",
                        tone = ToneSemanticTone.Neutral,
                        actionLabel = "重试",
                        onAction = onRefresh,
                    )
                }
            }

            state.error?.let { humanError ->
                item(key = "error_view", contentType = "error") {
                    ToneHumanErrorView(
                        error = humanError,
                        onAction = onRefresh,
                    )
                }
            }

            // Single Primary CTA for AI Command Center (hidden when hub-chat plugin is not installed)
            if (state.isChatAvailable) {
                item(key = "new_chat_cta", contentType = "primary_cta") {
                    ToneButton(
                        label = "新建对话",
                        onClick = onCreateConversation,
                        variant = ToneButtonVariant.Primary,
                        enabled = !state.isOffline && !state.isCreatingConversation,
                        loading = state.isCreatingConversation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { testTag = "hub_new_chat_btn" },
                    )
                }
            } else {
                item(key = "chat_unavailable_banner", contentType = "banner") {
                    ToneInlineBanner(
                        title = "协作对话未在此工作区启用",
                        message = "当前工作区未安装协作对话组件，您仍可正常处理审批、查阅空间与使用工作台。",
                        tone = ToneSemanticTone.Neutral,
                        modifier = Modifier.semantics { testTag = "hub_chat_unavailable_banner" },
                    )
                }
            }

            // Pending approvals summary card
            item(key = "approvals_summary", contentType = "approvals_summary") {
                ToneCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = spacing.minTouchTarget)
                        .semantics(mergeDescendants = true) { testTag = "hub_approvals_card" }
                        .clickable(role = Role.Button, onClick = onApprovalsClick),
                ) {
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
                                text = "待审批事项",
                                color = colors.ink,
                                style = ToneTheme.typography.lg,
                            )
                            ToneText(
                                text = if (state.pendingApprovalsCount > 0) {
                                    "有需要您确认的操作请求"
                                } else {
                                    "当前暂无待处理审批"
                                },
                                color = colors.inkMuted,
                                style = ToneTheme.typography.caption,
                            )
                        }
                        Spacer(modifier = Modifier.width(spacing.space3))
                        ToneBadge(
                            label = state.pendingApprovalsCount.toString(),
                            tone = if (state.pendingApprovalsCount > 0) {
                                ToneSemanticTone.Warning
                            } else {
                                ToneSemanticTone.Neutral
                            },
                            tabular = true,
                        )
                    }
                }
            }

            // Native L1 Tone IR workspace widgets
            if (state.nativeWidgets.isNotEmpty()) {
                items(
                    items = state.nativeWidgets,
                    key = { "l1_${it.slot.id}" },
                    contentType = { "l1_widget" },
                ) { widget ->
                    ToneIrDocumentRenderer(
                        document = widget.document,
                        callbacks = ToneIrCallbacks(
                            onOpenDeepLink = onOpenDeepLink,
                        ),
                        onRetry = onRefresh,
                    )
                }
            }

            // Desktop-only ui-manifest fallback summary cards
            if (state.fallbackCards.isNotEmpty()) {
                items(
                    items = state.fallbackCards,
                    key = { "fb_${it.slot.id}" },
                    contentType = { "fallback_card" },
                ) { card ->
                    UiManifestSlotFallbackCard(
                        slot = card.slot,
                        fallback = card.fallback,
                        safeEntryUrl = card.safeEntryUrl,
                        onOpenExternalUrl = onOpenExternalUrl,
                    )
                }
            }

            // Recent conversations section (gracefully hidden when hub-chat plugin is absent)
            if (state.isChatAvailable) {
                item(key = "conversations_header", contentType = "section_header") {
                    ToneText(
                        text = "最近对话",
                        color = colors.inkSecondary,
                        style = ToneTheme.typography.sm,
                        modifier = Modifier.padding(top = spacing.space2),
                    )
                }

                if (state.conversations.isEmpty() && !state.isLoading) {
                    item(key = "conversations_empty", contentType = "empty") {
                        ToneEmptyState(
                            title = "还没有对话记录",
                            description = "点击上方「新建对话」，即可向工作区智能助手提问或发起协作。",
                        )
                    }
                } else {
                    items(
                        items = state.conversations,
                        key = { it.id },
                        contentType = { "conversation_row" },
                    ) { conv ->
                        ConversationRowCard(
                            conversation = conv,
                            onClick = { onConversationClick(conv.id) },
                        )
                    }
                }
            }

            item(key = "bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(spacing.space4))
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationSummary,
    onClick: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    ToneCard(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = spacing.minTouchTarget)
            .semantics(mergeDescendants = true) { testTag = "hub_conv_${conversation.id}" }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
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
                    text = conversation.title.ifBlank { "未命名对话" },
                    color = colors.ink,
                    style = ToneTheme.typography.base,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val preview = conversation.lastMessagePreview?.takeIf { it.isNotBlank() }
                if (preview != null) {
                    ToneText(
                        text = preview,
                        color = colors.inkMuted,
                        style = ToneTheme.typography.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (conversation.unreadCount > 0) {
                Spacer(modifier = Modifier.width(spacing.space3))
                ToneBadge(
                    label = conversation.unreadCount.toString(),
                    tone = ToneSemanticTone.Info,
                    tabular = true,
                )
            } else if (!conversation.updatedAt.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(spacing.space3))
                ToneText(
                    text = conversation.updatedAt.orEmpty().take(10),
                    color = colors.inkFaint,
                    style = ToneTheme.typography.xs.tabularNums(),
                    maxLines = 1,
                )
            }
        }
    }
}
