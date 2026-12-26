package com.fdbase.mobile.feature.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fdbase.mobile.core.model.CalendarBusyInterval
import com.fdbase.mobile.core.model.CalendarFreeBusyResult
import com.fdbase.mobile.core.model.WorkspaceCalendarEvent
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneChip
import com.fdbase.mobile.core.tone.ToneDivider
import com.fdbase.mobile.core.tone.ToneEmptyState
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneSpinner
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.ToneTopBar
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import kotlinx.coroutines.flow.collectLatest
import java.time.Duration
import java.time.Instant

@Composable
fun CalendarRoute(
    spaceSlug: String?,
    viewModel: CalendarViewModel,
    onBack: () -> Unit,
    onSessionExpired: () -> Unit,
    onOpenDeepLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(spaceSlug) {
        viewModel.load(spaceSlug = spaceSlug)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                CalendarEffect.SessionExpired -> onSessionExpired()
                is CalendarEffect.OpenDeepLink -> onOpenDeepLink(effect.uri)
            }
        }
    }

    CalendarScreen(
        state = state,
        onBack = onBack,
        onRefresh = { viewModel.load(spaceSlug = spaceSlug, rangeMode = state.rangeMode) },
        onSelectRange = viewModel::selectRange,
        onSelectCalendar = viewModel::selectCalendarFilter,
        onSelectEvent = viewModel::openEventDetail,
        onDismissEvent = viewModel::closeEventDetail,
        onOpenSpace = viewModel::openSpaceDeepLink,
        modifier = modifier,
    )
}

@Composable
fun CalendarScreen(
    state: CalendarUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectRange: (CalendarRangeMode) -> Unit,
    onSelectCalendar: (String?) -> Unit,
    onSelectEvent: (WorkspaceCalendarEvent) -> Unit,
    onDismissEvent: () -> Unit,
    onOpenSpace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        ToneTopBar(
            title = "日程",
            subtitle = state.spaceSlug?.let { "空间 $it" } ?: "个人与协作日程",
            navigationIcon = {
                ToneButton(
                    label = "返回",
                    onClick = onBack,
                    variant = ToneButtonVariant.Ghost,
                )
            },
            actions = {
                ToneButton(
                    label = "刷新",
                    onClick = onRefresh,
                    variant = ToneButtonVariant.Ghost,
                )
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
            item(key = "range_controls") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CalendarRangeMode.entries.forEach { mode ->
                        ToneChip(
                            label = mode.label,
                            selected = state.rangeMode == mode,
                            onClick = { onSelectRange(mode) },
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (!state.spaceSlug.isNullOrBlank()) {
                        ToneButton(
                            label = "返回空间",
                            onClick = onOpenSpace,
                            variant = ToneButtonVariant.Ghost,
                        )
                    }
                }
            }

            if (state.isLoading && state.events.isEmpty() && !state.isPluginUnavailable) {
                item(key = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = spacing.space8),
                        contentAlignment = Alignment.Center,
                    ) {
                        ToneSpinner(contentDescription = "正在加载日程")
                    }
                }
            } else if (state.isPluginUnavailable) {
                item(key = "plugin_unavailable") {
                    ToneEmptyState(
                        title = "当前工作区尚未启用日程服务",
                        description = "请联系空间管理员开启日程扩展，启用后可在这里查看议程与忙闲时段。",
                        actionLabel = "重新检测",
                        onAction = onRefresh,
                    )
                }
            } else if (state.error != null && state.events.isEmpty()) {
                item(key = "error") {
                    ToneHumanErrorView(
                        error = state.error,
                        onAction = onRefresh,
                    )
                }
            } else {
                if (state.calendars.size > 1) {
                    item(key = "calendar_filters") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            item(key = "all_calendars") {
                                ToneChip(
                                    label = "全部日历",
                                    selected = state.selectedCalendarId == null,
                                    onClick = { onSelectCalendar(null) },
                                )
                            }
                            items(state.calendars, key = { it.id }) { cal ->
                                ToneChip(
                                    label = cal.name.ifBlank { "未命名日历" },
                                    selected = state.selectedCalendarId == cal.id,
                                    onClick = { onSelectCalendar(cal.id) },
                                )
                            }
                        }
                    }
                }

                state.freeBusy?.let { fb ->
                    item(key = "free_busy_timeline") {
                        FreeBusySummaryCard(
                            freeBusy = fb,
                            windowStartIso = state.windowStartIso,
                            windowEndIso = state.windowEndIso,
                            rangeLabel = state.rangeMode.label,
                        )
                    }
                }

                val sections = state.groupedSections
                if (sections.isEmpty()) {
                    item(key = "empty_events") {
                        ToneEmptyState(
                            title = "${state.rangeMode.label}暂无日程安排",
                            description = "这段时间没有已确认的会议或事项，可以切换时间范围查看。",
                            actionLabel = if (state.rangeMode == CalendarRangeMode.TODAY) "查看本周" else "刷新",
                            onAction = {
                                if (state.rangeMode == CalendarRangeMode.TODAY) {
                                    onSelectRange(CalendarRangeMode.WEEK)
                                } else {
                                    onRefresh()
                                }
                            },
                        )
                    }
                } else {
                    sections.forEach { section ->
                        item(key = "day_header_${section.dateKey}") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = spacing.space1),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ToneText(
                                    text = section.dateKey,
                                    style = typography.base.tabularNums(),
                                    color = colors.ink,
                                )
                                ToneBadge(
                                    label = "${section.events.size} 项",
                                    tone = ToneSemanticTone.Neutral,
                                    tabular = true,
                                )
                            }
                        }
                        items(
                            items = section.events,
                            key = { it.stableKey },
                        ) { event ->
                            CalendarEventRowCard(
                                event = event,
                                onClick = { onSelectEvent(event) },
                            )
                        }
                    }
                }
            }
        }
    }

    val selected = state.selectedEvent
    ToneBottomSheet(
        visible = selected != null,
        onDismissRequest = onDismissEvent,
        title = selected?.title?.ifBlank { "日程详情" }.orEmpty(),
    ) {
        if (selected != null) {
            EventDetailSheetContent(
                event = selected,
                onDismiss = onDismissEvent,
            )
        }
    }
}

@Composable
private fun FreeBusySummaryCard(
    freeBusy: CalendarFreeBusyResult,
    windowStartIso: String,
    windowEndIso: String,
    rangeLabel: String,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography
    val busyBlocks = freeBusy.mergedBusy

    ToneCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneText(
                    text = "${rangeLabel}忙闲概览",
                    style = typography.base,
                    color = colors.ink,
                )
                ToneBadge(
                    label = if (busyBlocks.isEmpty()) "全时段空闲" else "${busyBlocks.size} 个忙碌段",
                    tone = if (busyBlocks.isEmpty()) ToneSemanticTone.Success else ToneSemanticTone.Warning,
                    tabular = true,
                )
            }

            FreeBusyTimelineBar(
                windowStartIso = freeBusy.start.ifBlank { windowStartIso },
                windowEndIso = freeBusy.end.ifBlank { windowEndIso },
                intervals = busyBlocks,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ToneText(
                    text = "空闲",
                    style = typography.xs,
                    color = colors.inkMuted,
                )
                ToneText(
                    text = "已占用时段以高亮显示",
                    style = typography.xs,
                    color = colors.inkMuted,
                )
            }
        }
    }
}

@Composable
private fun FreeBusyTimelineBar(
    windowStartIso: String,
    windowEndIso: String,
    intervals: List<CalendarBusyInterval>,
) {
    val colors = ToneTheme.colors
    val shapes = ToneTheme.shapes
    val segments = computeNormalizedBusySegments(windowStartIso, windowEndIso, intervals)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(shapes.pill)
            .background(colors.bgSubtle),
    ) {
        if (segments.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxSize()) {
                var cursor = 0f
                segments.forEach { (startFrac, endFrac) ->
                    val gap = (startFrac - cursor).coerceAtLeast(0f)
                    if (gap > 0.001f) {
                        Spacer(modifier = Modifier.weight(gap))
                    }
                    val width = (endFrac - startFrac).coerceAtLeast(0.02f)
                    Box(
                        modifier = Modifier
                            .weight(width)
                            .fillMaxHeight()
                            .background(colors.primary),
                    )
                    cursor = (startFrac + width).coerceAtMost(1f)
                }
                val tail = (1f - cursor).coerceAtLeast(0f)
                if (tail > 0.001f) {
                    Spacer(modifier = Modifier.weight(tail))
                }
            }
        }
    }
}

@Composable
private fun CalendarEventRowCard(
    event: WorkspaceCalendarEvent,
    onClick: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography

    ToneCard(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = spacing.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.space3),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(44.dp)
                    .clip(ToneTheme.shapes.pill)
                    .background(
                        if (event.status.equals("cancelled", ignoreCase = true)) {
                            colors.inkMuted
                        } else {
                            colors.primary
                        },
                    ),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing.space1),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToneText(
                        text = event.title.ifBlank { "未命名日程" },
                        style = typography.base,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (event.isAllDay) {
                        ToneBadge(label = "全天", tone = ToneSemanticTone.Info)
                    }
                }
                ToneText(
                    text = formatTimeRange(event),
                    style = typography.caption.tabularNums(),
                    color = colors.inkSecondary,
                )
                val meta = listOfNotNull(
                    event.calendarName.takeIf { it.isNotBlank() },
                    event.location.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    ToneText(
                        text = meta,
                        style = typography.xs,
                        color = colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EventDetailSheetContent(
    event: WorkspaceCalendarEvent,
    onDismiss: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing.space2),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToneBadge(
                label = formatStatusLabel(event.status),
                tone = when (event.status.lowercase()) {
                    "confirmed" -> ToneSemanticTone.Success
                    "cancelled" -> ToneSemanticTone.Danger
                    else -> ToneSemanticTone.Warning
                },
            )
            if (event.isRecurring) {
                ToneBadge(label = "重复日程", tone = ToneSemanticTone.Neutral)
            }
        }

        ToneText(
            text = formatTimeRange(event),
            style = typography.base.tabularNums(),
            color = colors.ink,
        )

        if (event.calendarName.isNotBlank()) {
            DetailFieldRow(label = "所属日历", value = event.calendarName)
        }
        if (event.location.isNotBlank()) {
            DetailFieldRow(label = "地点", value = event.location)
        }
        if (event.conferenceUrl.isNotBlank()) {
            DetailFieldRow(label = "会议链接", value = event.conferenceUrl)
        }

        if (event.attendees.isNotEmpty()) {
            ToneDivider(subtle = true)
            ToneText(
                text = "参与人 (${event.attendees.size})",
                style = typography.sm,
                color = colors.inkSecondary,
            )
            event.attendees.take(8).forEach { attendee ->
                val display = attendee.name.ifBlank { attendee.email }
                if (display.isNotBlank()) {
                    ToneText(
                        text = display,
                        style = typography.caption,
                        color = colors.ink,
                    )
                }
            }
        }

        if (event.description.isNotBlank()) {
            ToneDivider(subtle = true)
            ToneText(
                text = event.description,
                style = typography.caption,
                color = colors.inkSecondary,
            )
        }

        Spacer(modifier = Modifier.height(spacing.space2))
        ToneButton(
            label = "关闭",
            onClick = onDismiss,
            variant = ToneButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DetailFieldRow(label: String, value: String) {
    val colors = ToneTheme.colors
    val typography = ToneTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        ToneText(
            text = label,
            style = typography.xs,
            color = colors.inkMuted,
        )
        ToneText(
            text = value,
            style = typography.sm,
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun formatTimeRange(event: WorkspaceCalendarEvent): String {
    if (event.isAllDay) {
        return "${event.dateKey} 全天"
    }
    val startRaw = event.startLocal.ifBlank { event.startUtc }
    val endRaw = event.endLocal.ifBlank { event.endUtc }
    val startClock = extractClock(startRaw)
    val endClock = extractClock(endRaw)
    return if (startClock.isNotBlank() && endClock.isNotBlank()) {
        "$startClock - $endClock"
    } else {
        startRaw.ifBlank { "时间待定" }
    }
}

private fun extractClock(iso: String): String {
    val tIdx = iso.indexOf('T')
    if (tIdx < 0 || tIdx + 6 > iso.length) return ""
    return iso.substring(tIdx + 1, tIdx + 6)
}

private fun formatStatusLabel(status: String): String = when (status.lowercase()) {
    "confirmed" -> "已确认"
    "tentative" -> "待定"
    "cancelled" -> "已取消"
    else -> "正常"
}

internal fun computeNormalizedBusySegments(
    windowStartIso: String,
    windowEndIso: String,
    intervals: List<CalendarBusyInterval>,
): List<Pair<Float, Float>> {
    val winStart = runCatching { Instant.parse(windowStartIso) }.getOrNull() ?: return emptyList()
    val winEnd = runCatching { Instant.parse(windowEndIso) }.getOrNull() ?: return emptyList()
    val totalMs = Duration.between(winStart, winEnd).toMillis().toFloat()
    if (totalMs <= 0f) return emptyList()

    return intervals.mapNotNull { iv ->
        val s = runCatching { Instant.parse(iv.startUtc) }.getOrNull() ?: return@mapNotNull null
        val e = runCatching { Instant.parse(iv.endUtc) }.getOrNull() ?: return@mapNotNull null
        val startFrac = (Duration.between(winStart, s).toMillis().toFloat() / totalMs).coerceIn(0f, 1f)
        val endFrac = (Duration.between(winStart, e).toMillis().toFloat() / totalMs).coerceIn(0f, 1f)
        if (endFrac <= startFrac) null else startFrac to endFrac
    }.sortedBy { it.first }
}
