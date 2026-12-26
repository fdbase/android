package com.fdbase.mobile.core.toneir

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.model.ToneIrBlock
import com.fdbase.mobile.core.model.ToneIrBlockKind
import com.fdbase.mobile.core.model.ToneIrColumn
import com.fdbase.mobile.core.model.ToneIrFormField
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneCheckbox
import com.fdbase.mobile.core.tone.ToneChip
import com.fdbase.mobile.core.tone.ToneDivider
import com.fdbase.mobile.core.tone.ToneEmptyState
import com.fdbase.mobile.core.tone.ToneL2Disclosure
import com.fdbase.mobile.core.tone.TonePressIndication
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneSurface
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.tabularNums
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

private const val DATA_GRID_PAGE_SIZE: Int = 20
private val DATA_GRID_CARD_VIEWPORT_MAX_HEIGHT = 440.dp
private val DATA_GRID_TABLE_VIEWPORT_MAX_HEIGHT = 360.dp
private val DATA_GRID_TABLE_COL_WIDTH = 120.dp
private val SPLIT_MASTER_DETAIL_BREAKPOINT = 768.dp

internal fun matchKanbanItemToLane(
    item: JsonObject,
    lane: ToneIrColumn,
    groupByFieldKey: String?,
): Boolean {
    val candidates = listOfNotNull(
        groupByFieldKey?.let { item.stringField(it) },
        item.stringField("lane"),
        item.stringField("status"),
        item.stringField("field_key"),
    )
    return candidates.any { value ->
        value.equals(lane.fieldKey, ignoreCase = true) ||
            value.equals(lane.label, ignoreCase = true)
    }
}

internal fun resolveMetricDeltaTone(
    delta: String,
    polarity: String?,
): ToneSemanticTone {
    val normalizedPolarity = polarity?.trim()?.lowercase(Locale.ROOT)
    if (normalizedPolarity == "neutral") return ToneSemanticTone.Neutral
    val inverse = normalizedPolarity in setOf("inverse", "lower_is_better", "negative_is_good")
    return when {
        delta.startsWith("+") -> if (inverse) ToneSemanticTone.Danger else ToneSemanticTone.Success
        delta.startsWith("-") -> if (inverse) ToneSemanticTone.Success else ToneSemanticTone.Danger
        else -> ToneSemanticTone.Neutral
    }
}

internal fun mapApprovalRiskDisplay(rawRisk: String?): Pair<String, ToneSemanticTone>? {
    val trimmed = rawRisk?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when (trimmed.lowercase(Locale.ROOT)) {
        "l1", "low" -> "低风险" to ToneSemanticTone.Info
        "l2", "medium" -> "中风险" to ToneSemanticTone.Warning
        "l3", "high", "critical" -> "高风险" to ToneSemanticTone.Danger
        else -> trimmed to ToneSemanticTone.Neutral
    }
}

internal fun mapApprovalStatusDisplay(rawStatus: String?): Pair<String, ToneSemanticTone>? {
    val normalized = rawStatus?.trim()?.lowercase(Locale.ROOT) ?: return null
    return when (normalized) {
        "approved" -> "已批准" to ToneSemanticTone.Success
        "rejected" -> "已拒绝" to ToneSemanticTone.Danger
        "expired", "cancelled", "canceled" -> "已结束" to ToneSemanticTone.Neutral
        else -> null
    }
}

internal fun validateFormFieldValues(
    fields: List<ToneIrFormField>,
    values: Map<String, String>,
): Map<String, String> {
    val errors = linkedMapOf<String, String>()
    fields.forEach { field ->
        val raw = values[field.fieldKey]?.trim().orEmpty()
        if (field.required && raw.isEmpty()) {
            errors[field.fieldKey] = "请填写${field.label}"
        } else if (field.type.equals("number", ignoreCase = true) && raw.isNotEmpty()) {
            val parsed = raw.toDoubleOrNull()
            if (parsed == null || !parsed.isFinite()) {
                errors[field.fieldKey] = "${field.label}需填写有效数字"
            }
        }
    }
    return errors
}

/**
 * Pure native Jetpack Compose renderer covering all 14 canonical L1 Tone IR block kinds
 * (ZERO WebView, ZERO Material 3 bleed).
 */
@Composable
fun ToneIrBlockRenderer(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks = ToneIrCallbacks(),
    modifier: Modifier = Modifier,
) {
    when (block.kind) {
        ToneIrBlockKind.AppPage -> RenderAppPage(block, callbacks, modifier)
        ToneIrBlockKind.SplitMasterDetail -> RenderSplitMasterDetail(block, callbacks, modifier)
        ToneIrBlockKind.TabsContainer -> RenderTabsContainer(block, callbacks, modifier)
        ToneIrBlockKind.PropertyDrawer -> RenderPropertyDrawer(block, callbacks, modifier)
        ToneIrBlockKind.MetricStrip -> RenderMetricStrip(block, modifier)
        ToneIrBlockKind.ChartBlock -> RenderChartBlock(block, modifier)
        ToneIrBlockKind.DataGridBlock -> RenderDataGridBlock(block, modifier)
        ToneIrBlockKind.KanbanBlock -> RenderKanbanBlock(block, modifier)
        ToneIrBlockKind.FilterBarBlock -> RenderFilterBarBlock(block, callbacks, modifier)
        ToneIrBlockKind.FormBlock -> RenderFormBlock(block, callbacks, modifier)
        ToneIrBlockKind.DiffReviewBlock -> RenderDiffReviewBlock(block, modifier)
        ToneIrBlockKind.ApprovalActionCard -> RenderApprovalActionCard(block, callbacks, modifier)
        ToneIrBlockKind.ExportDocButton -> RenderExportDocButton(block, callbacks, modifier)
        ToneIrBlockKind.RunAgentButton -> RenderRunAgentButton(block, callbacks, modifier)
        null -> Unit
    }
}

@Composable
private fun RenderAppPage(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val scrollModifier = if (constraints.hasBoundedHeight) {
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.space4, vertical = spacing.space3)
        } else {
            Modifier
                .fillMaxWidth()
                .padding(vertical = spacing.space1)
        }
        Column(
            modifier = scrollModifier,
            verticalArrangement = Arrangement.spacedBy(spacing.sectionGap),
        ) {
            if (!block.title.isNullOrBlank() || !block.description.isNullOrBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.space1_5)) {
                    if (!block.title.isNullOrBlank()) {
                        ToneText(
                            text = block.title.orEmpty(),
                            color = colors.ink,
                            style = ToneTheme.typography.xlPlus,
                        )
                    }
                    if (!block.description.isNullOrBlank()) {
                        ToneText(
                            text = block.description.orEmpty(),
                            color = colors.inkMuted,
                            style = ToneTheme.typography.base,
                        )
                    }
                }
            }
            block.children.forEach { child ->
                ToneIrBlockRenderer(block = child, callbacks = callbacks)
            }
        }
    }
}

@Composable
private fun RenderSplitMasterDetail(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val spacing = ToneTheme.spacing
    val master = block.children.getOrNull(0)
    val detail = block.children.getOrNull(1)
    var showDetailSheet by remember(block.id) { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isExpanded = maxWidth >= SPLIT_MASTER_DETAIL_BREAKPOINT
        if (isExpanded && master != null && detail != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.gridGutter),
                verticalAlignment = Alignment.Top,
            ) {
                Box(modifier = Modifier.weight(7f)) {
                    ToneIrBlockRenderer(block = master, callbacks = callbacks)
                }
                Box(modifier = Modifier.weight(5f)) {
                    ToneIrBlockRenderer(block = detail, callbacks = callbacks)
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.space3),
            ) {
                if (master != null) {
                    ToneIrBlockRenderer(block = master, callbacks = callbacks)
                }
                if (detail != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        ToneButton(
                            label = detail.title?.takeIf { it.isNotBlank() }?.let { "查看$it" } ?: "查看详情",
                            onClick = { showDetailSheet = true },
                            variant = ToneButtonVariant.Secondary,
                        )
                    }
                    ToneBottomSheet(
                        visible = showDetailSheet,
                        onDismissRequest = { showDetailSheet = false },
                        title = detail.title ?: "详情",
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            ToneIrBlockRenderer(block = detail, callbacks = callbacks)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderTabsContainer(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val children = block.children
    if (children.isEmpty()) return

    val defaultIdx = ((block.props?.get("defaultActiveTab") as? JsonPrimitive)?.intOrNull ?: 0)
        .coerceIn(0, children.lastIndex)
    var activeTab by remember(block.id, children.size) { mutableIntStateOf(defaultIdx) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        // Floating borderless segmented tabs with fixed height (zero layout shift)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacing.space1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            children.forEachIndexed { idx, child ->
                val isSelected = idx == activeTab
                val interactionSource = remember(idx) { MutableInteractionSource() }
                val label = child.title?.takeIf { it.isNotBlank() } ?: "视图 ${idx + 1}"
                Box(
                    modifier = Modifier
                        .defaultMinSize(
                            minWidth = spacing.minTouchTarget,
                            minHeight = spacing.minTouchTarget,
                        )
                        .clip(ToneTheme.shapes.md)
                        .background(if (isSelected) colors.bgSelected else colors.bg.copy(alpha = 0f))
                        .semantics { selected = isSelected }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = TonePressIndication,
                            role = Role.Tab,
                            onClick = { activeTab = idx },
                        )
                        .padding(horizontal = spacing.space3, vertical = spacing.space2),
                    contentAlignment = Alignment.Center,
                ) {
                    ToneText(
                        text = label,
                        color = if (isSelected) colors.ink else colors.inkMuted,
                        style = ToneTheme.typography.sm,
                        maxLines = 1,
                    )
                }
            }
        }
        ToneDivider(subtle = true)
        ToneIrBlockRenderer(block = children[activeTab], callbacks = callbacks)
    }
}

@Composable
private fun RenderPropertyDrawer(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space4),
    ) {
        ToneSurface(
            modifier = Modifier.fillMaxWidth(),
            color = colors.bgElevated,
            contentColor = colors.ink,
            shape = ToneTheme.shapes.lg,
            border = BorderStroke(1.dp, colors.border),
            topHighlightInDark = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(spacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(spacing.space3),
            ) {
                if (!block.title.isNullOrBlank()) {
                    ToneText(
                        text = block.title.orEmpty(),
                        color = colors.ink,
                        style = ToneTheme.typography.lg,
                    )
                }
                if (block.items.isEmpty()) {
                    ToneText(
                        text = "暂无属性记录",
                        color = colors.inkMuted,
                        style = ToneTheme.typography.sm,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
                        block.items.forEachIndexed { idx, item ->
                            val label = item.stringField("label") ?: item.stringField("field_key") ?: "字段"
                            val rawVal = item.stringField("value") ?: "—"
                            val isMasked = rawVal.contains("••••") || rawVal.startsWith("***")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = spacing.space1),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ToneText(
                                    text = label,
                                    color = colors.inkMuted,
                                    style = ToneTheme.typography.sm,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(spacing.space3))
                                ToneText(
                                    text = if (isMasked) "••••" else rawVal,
                                    color = if (isMasked) colors.inkMuted else colors.ink,
                                    style = ToneTheme.typography.sm.tabularNums(),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (idx < block.items.lastIndex) {
                                ToneDivider(subtle = true)
                            }
                        }
                    }
                }
            }
        }

        block.children.forEach { child ->
            ToneIrBlockRenderer(block = child, callbacks = callbacks)
        }
    }
}

private data class MetricCardModel(
    val label: String,
    val value: String,
    val delta: String?,
    val deltaPolarity: String?,
)

@Composable
private fun RenderMetricStrip(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val cardMinWidth = (176f * fontScale).dp
    val cardMaxWidth = (240f * fontScale).dp
    val defaultPolarity = block.props?.stringField("deltaPolarity")
        ?: block.props?.stringField("delta_polarity")

    val metricCards = remember(block.items, block.binding?.metrics, defaultPolarity) {
        if (block.items.isNotEmpty()) {
            block.items.map { item ->
                MetricCardModel(
                    label = item.stringField("label") ?: item.stringField("field_key") ?: "指标",
                    value = item.stringField("value") ?: "—",
                    delta = item.stringField("delta"),
                    deltaPolarity = item.stringField("deltaPolarity")
                        ?: item.stringField("delta_polarity")
                        ?: defaultPolarity,
                )
            }
        } else {
            block.binding?.metrics.orEmpty().map { spec ->
                MetricCardModel(
                    label = spec.label,
                    value = "—",
                    delta = null,
                    deltaPolarity = defaultPolarity,
                )
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space2),
    ) {
        if (!block.title.isNullOrBlank()) {
            ToneText(
                text = block.title.orEmpty(),
                color = colors.inkSecondary,
                style = ToneTheme.typography.sm,
            )
        }
        if (metricCards.isEmpty()) {
            ToneEmptyState(title = "暂无指标数据")
            return
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacing.space3),
        ) {
            metricCards.forEach { card ->
                ToneCard(modifier = Modifier.widthIn(min = cardMinWidth, max = cardMaxWidth)) {
                    ToneText(
                        text = card.label,
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(spacing.space1_5))
                    ToneText(
                        text = card.value,
                        color = colors.ink,
                        style = ToneTheme.typography.xlPlus.tabularNums(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!card.delta.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(spacing.space1_5))
                        val deltaTone = resolveMetricDeltaTone(card.delta, card.deltaPolarity)
                        ToneBadge(label = card.delta, tone = deltaTone, tabular = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderChartBlock(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val spec = block.chart
    ToneCard(modifier = modifier.fillMaxWidth()) {
        if (spec != null) {
            ToneChartCanvas(spec = spec, title = block.title)
        } else {
            ToneEmptyState(title = "暂无可展示的图表数据")
        }
    }
}

@Composable
private fun RenderDataGridBlock(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    var tableMode by remember(block.id) { mutableStateOf(false) }
    var searchQuery by remember(block.id) { mutableStateOf("") }
    var currentPage by remember(block.id, searchQuery) { mutableIntStateOf(0) }

    val filteredRows = remember(block.rows, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            block.rows
        } else {
            block.rows.filter { row ->
                row.any { cell -> cell.asDisplayText().contains(q, ignoreCase = true) }
            }
        }
    }
    val totalPages = ((filteredRows.size + DATA_GRID_PAGE_SIZE - 1) / DATA_GRID_PAGE_SIZE).coerceAtLeast(1)
    val safePage = currentPage.coerceIn(0, totalPages - 1)
    val pageStart = safePage * DATA_GRID_PAGE_SIZE
    val pageEnd = (pageStart + DATA_GRID_PAGE_SIZE).coerceAtMost(filteredRows.size)
    val visibleRows = if (pageStart < pageEnd) filteredRows.subList(pageStart, pageEnd) else emptyList()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToneText(
                text = block.title ?: "明细列表",
                color = colors.ink,
                style = ToneTheme.typography.lg,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.space1_5)) {
                ToneChip(label = "卡片", selected = !tableMode, onClick = { tableMode = false })
                ToneChip(label = "表格", selected = tableMode, onClick = { tableMode = true })
            }
        }

        if (block.rows.isNotEmpty()) {
            ToneTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "搜索记录…",
                singleLine = true,
            )
        }

        if (block.rows.isEmpty()) {
            ToneEmptyState(title = "暂无记录")
            return
        }

        if (filteredRows.isEmpty()) {
            ToneEmptyState(
                title = "未找到匹配的记录",
                actionLabel = "清除搜索",
                onAction = { searchQuery = "" },
            )
            return
        }

        if (!tableMode) {
            // Mobile-first compact record cards with bounded-height LazyColumn virtualization
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = DATA_GRID_CARD_VIEWPORT_MAX_HEIGHT),
                verticalArrangement = Arrangement.spacedBy(spacing.space2),
            ) {
                itemsIndexed(
                    items = visibleRows,
                    key = { rIdx, _ -> "${block.id.orEmpty()}_card_${pageStart + rIdx}" },
                ) { _, row ->
                    ToneCard {
                        val headline = row.firstOrNull()?.asDisplayText().orEmpty()
                        if (headline.isNotBlank()) {
                            ToneText(
                                text = headline,
                                color = colors.ink,
                                style = ToneTheme.typography.base.tabularNums(),
                            )
                            Spacer(modifier = Modifier.height(spacing.space2))
                        }
                        block.columns.drop(1).forEachIndexed { idx, col ->
                            val cellVal = row.getOrNull(idx + 1)?.asDisplayText().orEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = spacing.space0_5),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                ToneText(
                                    text = col.label,
                                    color = colors.inkMuted,
                                    style = ToneTheme.typography.xs,
                                )
                                ToneText(
                                    text = cellVal,
                                    color = colors.inkSecondary,
                                    style = ToneTheme.typography.xs.tabularNums(),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Horizontally scrollable table mode with bounded-height LazyColumn virtualization
            val colCount = block.columns.size.coerceAtLeast(1)
            val tableWidth = DATA_GRID_TABLE_COL_WIDTH * colCount +
                spacing.space4 * (colCount - 1).coerceAtLeast(0)
            ToneSurface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.bgSurface,
                shape = ToneTheme.shapes.md,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(spacing.space3),
                ) {
                    Row(
                        modifier = Modifier
                            .width(tableWidth)
                            .padding(bottom = spacing.space2),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space4),
                    ) {
                        block.columns.forEach { col ->
                            ToneText(
                                text = col.label,
                                color = colors.inkSecondary,
                                style = ToneTheme.typography.xs,
                                modifier = Modifier.width(DATA_GRID_TABLE_COL_WIDTH),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ToneDivider(modifier = Modifier.width(tableWidth))
                    LazyColumn(
                        modifier = Modifier
                            .width(tableWidth)
                            .heightIn(max = DATA_GRID_TABLE_VIEWPORT_MAX_HEIGHT),
                    ) {
                        itemsIndexed(
                            items = visibleRows,
                            key = { rIdx, _ -> "${block.id.orEmpty()}_row_${pageStart + rIdx}" },
                        ) { rIdx, row ->
                            Row(
                                modifier = Modifier.padding(vertical = spacing.rowPaddingY),
                                horizontalArrangement = Arrangement.spacedBy(spacing.space4),
                            ) {
                                block.columns.indices.forEach { cIdx ->
                                    ToneText(
                                        text = row.getOrNull(cIdx)?.asDisplayText().orEmpty(),
                                        color = colors.ink,
                                        style = ToneTheme.typography.sm.tabularNums(),
                                        modifier = Modifier.width(DATA_GRID_TABLE_COL_WIDTH),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (rIdx < visibleRows.lastIndex) {
                                ToneDivider(subtle = true)
                            }
                        }
                    }
                }
            }
        }

        if (totalPages > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneButton(
                    label = "上一页",
                    onClick = { currentPage = (safePage - 1).coerceAtLeast(0) },
                    variant = ToneButtonVariant.Secondary,
                    enabled = safePage > 0,
                )
                ToneText(
                    text = "第 ${safePage + 1} / $totalPages 页 · 共 ${filteredRows.size} 条",
                    color = colors.inkMuted,
                    style = ToneTheme.typography.xs.tabularNums(),
                )
                ToneButton(
                    label = "下一页",
                    onClick = { currentPage = (safePage + 1).coerceAtMost(totalPages - 1) },
                    variant = ToneButtonVariant.Secondary,
                    enabled = safePage < totalPages - 1,
                )
            }
        }
    }
}

@Composable
private fun RenderKanbanBlock(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val reducedMotion = ToneTheme.reducedMotion
    val lanes = block.columns
    if (lanes.isEmpty()) {
        ToneEmptyState(title = "暂无泳道")
        return
    }

    val groupByFieldKey = block.binding?.groupByFieldKey
    val pagerState = rememberPagerState(pageCount = { lanes.size })
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        if (!block.title.isNullOrBlank()) {
            ToneText(
                text = block.title.orEmpty(),
                color = colors.ink,
                style = ToneTheme.typography.lg,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
        ) {
            lanes.forEachIndexed { idx, lane ->
                ToneChip(
                    label = lane.label,
                    selected = pagerState.currentPage == idx,
                    onClick = {
                        scope.launch {
                            if (reducedMotion) {
                                pagerState.scrollToPage(idx)
                            } else {
                                pagerState.animateScrollToPage(idx)
                            }
                        }
                    },
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth(),
            pageSpacing = spacing.space3,
        ) { pageIdx ->
            val lane = lanes[pageIdx]
            val laneItems = block.items.filter { item ->
                matchKanbanItemToLane(item = item, lane = lane, groupByFieldKey = groupByFieldKey)
            }
            ToneCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToneText(
                        text = lane.label,
                        color = colors.ink,
                        style = ToneTheme.typography.base,
                    )
                    if (laneItems.size > 1) {
                        ToneBadge(label = laneItems.size.toString(), tabular = true)
                    }
                }
                Spacer(modifier = Modifier.height(spacing.space3))
                if (laneItems.isEmpty()) {
                    ToneText(
                        text = "当前泳道暂无事项",
                        color = colors.inkMuted,
                        style = ToneTheme.typography.sm,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
                        laneItems.forEachIndexed { idx, item ->
                            ToneSurface(
                                modifier = Modifier.fillMaxWidth(),
                                color = colors.bgSubtle,
                                shape = ToneTheme.shapes.md,
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Column(modifier = Modifier.padding(spacing.space3)) {
                                    ToneText(
                                        text = item.stringField("title") ?: item.stringField("label") ?: "事项 ${idx + 1}",
                                        color = colors.ink,
                                        style = ToneTheme.typography.sm,
                                    )
                                    val sub = item.stringField("subtitle") ?: item.stringField("value")
                                    if (!sub.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(spacing.space1))
                                        ToneText(
                                            text = sub,
                                            color = colors.inkMuted,
                                            style = ToneTheme.typography.xs.tabularNums(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class FilterOptionItem(
    val value: String,
    val label: String,
)

private data class FilterEntrySpec(
    val key: String,
    val label: String,
    val options: List<FilterOptionItem>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenderFilterBarBlock(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val spacing = ToneTheme.spacing
    val activeFilters = remember(block.id) { mutableStateMapOf<String, String>() }
    var activeSheetEntry by remember(block.id) { mutableStateOf<FilterEntrySpec?>(null) }
    var customInput by remember(block.id) { mutableStateOf("") }

    val filterEntries = remember(block.items, block.binding?.filterFields) {
        if (block.items.isNotEmpty()) {
            block.items.mapIndexed { idx, item ->
                val key = item.stringField("field_key") ?: "filter_$idx"
                val label = item.stringField("label") ?: key
                val rawOptions = item["options"] as? JsonArray
                val options = rawOptions?.mapNotNull { opt ->
                    when (opt) {
                        is JsonPrimitive -> opt.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                            FilterOptionItem(value = it, label = it)
                        }

                        is JsonObject -> {
                            val v = opt.stringField("value") ?: opt.stringField("label")
                            val l = opt.stringField("label") ?: v
                            if (!v.isNullOrBlank() && !l.isNullOrBlank()) FilterOptionItem(v, l) else null
                        }

                        else -> null
                    }
                }.orEmpty()
                FilterEntrySpec(key = key, label = label, options = options)
            }
        } else {
            block.binding?.filterFields.orEmpty().map { key ->
                FilterEntrySpec(key = key, label = key, options = emptyList())
            }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filterEntries.forEach { entry ->
            val selectedVal = activeFilters[entry.key]
            val selectedLabel = entry.options.firstOrNull { it.value == selectedVal }?.label ?: selectedVal
            val chipLabel = if (!selectedLabel.isNullOrBlank()) {
                "${entry.label}: $selectedLabel"
            } else {
                entry.label
            }
            ToneChip(
                label = chipLabel,
                selected = selectedVal != null,
                onClick = {
                    customInput = selectedVal.orEmpty()
                    activeSheetEntry = entry
                },
            )
        }
    }

    val sheetEntry = activeSheetEntry
    ToneBottomSheet(
        visible = sheetEntry != null,
        onDismissRequest = { activeSheetEntry = null },
        title = sheetEntry?.let { "筛选 · ${it.label}" },
    ) {
        if (sheetEntry != null) {
            val currentVal = activeFilters[sheetEntry.key]
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.space3),
            ) {
                if (sheetEntry.options.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                        verticalArrangement = Arrangement.spacedBy(spacing.space2),
                    ) {
                        ToneChip(
                            label = "全部",
                            selected = currentVal == null,
                            onClick = {
                                activeFilters.remove(sheetEntry.key)
                                callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                                activeSheetEntry = null
                            },
                        )
                        sheetEntry.options.forEach { opt ->
                            ToneChip(
                                label = opt.label,
                                selected = currentVal == opt.value,
                                onClick = {
                                    activeFilters[sheetEntry.key] = opt.value
                                    callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                                    activeSheetEntry = null
                                },
                            )
                        }
                    }
                } else {
                    ToneTextField(
                        value = customInput,
                        onValueChange = { customInput = it },
                        label = sheetEntry.label,
                        placeholder = "输入筛选条件",
                        onSubmit = {
                            val trimmed = customInput.trim()
                            if (trimmed.isEmpty()) {
                                activeFilters.remove(sheetEntry.key)
                            } else {
                                activeFilters[sheetEntry.key] = trimmed
                            }
                            callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                            activeSheetEntry = null
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    ) {
                        ToneButton(
                            label = "清除筛选",
                            onClick = {
                                activeFilters.remove(sheetEntry.key)
                                callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                                activeSheetEntry = null
                            },
                            variant = ToneButtonVariant.Secondary,
                            modifier = Modifier.weight(1f),
                        )
                        ToneButton(
                            label = "应用筛选",
                            onClick = {
                                val trimmed = customInput.trim()
                                if (trimmed.isEmpty()) {
                                    activeFilters.remove(sheetEntry.key)
                                } else {
                                    activeFilters[sheetEntry.key] = trimmed
                                }
                                callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                                activeSheetEntry = null
                            },
                            variant = ToneButtonVariant.Primary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderFormBlock(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val fields = block.binding?.formFields.orEmpty()
    val values = remember(block.id, fields) {
        mutableStateMapOf<String, String>().apply {
            fields.forEach { field ->
                val defaultText = field.default?.asDisplayText().orEmpty()
                if (defaultText.isNotEmpty()) {
                    put(field.fieldKey, defaultText)
                }
            }
        }
    }
    val errors = remember(block.id) { mutableStateMapOf<String, String>() }
    var advancedExpanded by remember(block.id) { mutableStateOf(false) }
    var scrollTrigger by remember(block.id) { mutableIntStateOf(0) }
    val advancedBringIntoView = remember { BringIntoViewRequester() }

    val primaryFields = fields.take(4)
    val advancedFields = fields.drop(4)
    val advancedFieldKeys = remember(advancedFields) { advancedFields.map { it.fieldKey }.toSet() }

    LaunchedEffect(scrollTrigger) {
        if (scrollTrigger > 0) {
            advancedBringIntoView.bringIntoView()
        }
    }

    val submit: () -> Unit = {
        errors.clear()
        val validationErrors = validateFormFieldValues(fields = fields, values = values)
        errors.putAll(validationErrors)
        val hasAdvancedError = validationErrors.keys.any { it in advancedFieldKeys }
        if (hasAdvancedError) {
            advancedExpanded = true
            scrollTrigger += 1
        }
        if (errors.isEmpty()) {
            callbacks.onFormSubmit(block.id.orEmpty(), block.action?.actionUri, values.toMap())
        }
    }

    ToneCard(modifier = modifier.fillMaxWidth()) {
        if (!block.title.isNullOrBlank()) {
            ToneText(
                text = block.title.orEmpty(),
                color = colors.ink,
                style = ToneTheme.typography.lg,
            )
            Spacer(modifier = Modifier.height(spacing.space3))
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.fieldGap)) {
            primaryFields.forEach { field ->
                RenderFormField(
                    field = field,
                    value = values[field.fieldKey].orEmpty(),
                    error = errors[field.fieldKey],
                    onChange = { next ->
                        values[field.fieldKey] = next
                        errors.remove(field.fieldKey)
                    },
                    onSubmit = submit,
                )
            }

            if (advancedFields.isNotEmpty()) {
                val advancedErrorCount = advancedFields.count { errors.containsKey(it.fieldKey) }
                val disclosureTitle = if (advancedErrorCount > 0) {
                    "更多选项 (${advancedFields.size}) · $advancedErrorCount 项待修正"
                } else {
                    "展开更多选项 (${advancedFields.size})"
                }
                ToneL2Disclosure(
                    title = disclosureTitle,
                    modifier = Modifier.bringIntoViewRequester(advancedBringIntoView),
                    expanded = advancedExpanded,
                    onExpandedChange = { advancedExpanded = it },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.fieldGap)) {
                        advancedFields.forEach { field ->
                            RenderFormField(
                                field = field,
                                value = values[field.fieldKey].orEmpty(),
                                error = errors[field.fieldKey],
                                onChange = { next ->
                                    values[field.fieldKey] = next
                                    errors.remove(field.fieldKey)
                                },
                                onSubmit = submit,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(spacing.space1))
            ToneButton(
                label = block.action?.submitLabel?.takeIf { it.isNotBlank() } ?: "提交表单",
                onClick = submit,
                variant = ToneButtonVariant.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenderFormField(
    field: ToneIrFormField,
    value: String,
    error: String?,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val label = if (field.required) "${field.label} *" else field.label

    when (field.type.lowercase(Locale.ROOT)) {
        "select" -> {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.space1_5)) {
                ToneText(
                    text = label,
                    color = if (error != null) colors.dangerInk else colors.inkSecondary,
                    style = ToneTheme.typography.sm,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    verticalArrangement = Arrangement.spacedBy(spacing.space1),
                ) {
                    field.options.forEach { opt ->
                        ToneChip(
                            label = opt.label,
                            selected = value == opt.value,
                            onClick = { onChange(opt.value) },
                        )
                    }
                }
                if (!error.isNullOrBlank()) {
                    ToneText(text = error, color = colors.dangerInk, style = ToneTheme.typography.xs)
                }
            }
        }

        "checkbox" -> {
            val checked = value.equals("true", ignoreCase = true)
            ToneCheckbox(
                checked = checked,
                onCheckedChange = { next -> onChange(next.toString()) },
                label = label,
                errorText = error,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        "textarea" -> {
            ToneTextField(
                value = value,
                onValueChange = onChange,
                label = label,
                placeholder = field.placeholder,
                errorText = error,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
            )
        }

        "number" -> {
            ToneTextField(
                value = value,
                onValueChange = onChange,
                label = label,
                placeholder = field.placeholder,
                errorText = error,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                onSubmit = onSubmit,
            )
        }

        else -> {
            ToneTextField(
                value = value,
                onValueChange = onChange,
                label = label,
                placeholder = field.placeholder ?: if (field.type.equals("date", true)) "YYYY-MM-DD" else null,
                errorText = error,
                singleLine = true,
                onSubmit = onSubmit,
            )
        }
    }
}

@Composable
private fun RenderDiffReviewBlock(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val arrow = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "←" else "→"

    ToneSurface(
        modifier = modifier.fillMaxWidth(),
        color = colors.bgElevated,
        contentColor = colors.ink,
        shape = ToneTheme.shapes.lg,
        border = BorderStroke(1.dp, colors.border),
        topHighlightInDark = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(spacing.space3),
        ) {
            if (!block.title.isNullOrBlank()) {
                ToneText(
                    text = block.title.orEmpty(),
                    color = colors.ink,
                    style = ToneTheme.typography.base,
                )
            }
            block.items.forEachIndexed { idx, item ->
                val label = item.stringField("label") ?: item.stringField("field_key") ?: "变更项"
                val before = item.stringField("before") ?: "—"
                val after = item.stringField("after") ?: "—"
                Column(verticalArrangement = Arrangement.spacedBy(spacing.space1)) {
                    ToneText(
                        text = label,
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                    ) {
                        ToneText(
                            text = before,
                            color = colors.inkMuted,
                            style = ToneTheme.typography.sm.tabularNums(),
                            textDecoration = TextDecoration.LineThrough,
                        )
                        ToneText(
                            text = arrow,
                            color = colors.inkFaint,
                            style = ToneTheme.typography.sm,
                        )
                        ToneText(
                            text = after,
                            color = colors.ink,
                            style = ToneTheme.typography.sm.tabularNums(),
                        )
                    }
                }
                if (idx < block.items.lastIndex) {
                    ToneDivider(subtle = true)
                }
            }
        }
    }
}

@Composable
private fun RenderApprovalActionCard(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val allowNote = (block.props?.get("allow_note") as? JsonPrimitive)?.booleanOrNull ?: true
    var note by remember(block.id) { mutableStateOf("") }
    val riskDisplay = remember(block.riskLevel) { mapApprovalRiskDisplay(block.riskLevel) }
    val rawStatus = block.props?.stringField("status")
    val decidedStatus = remember(rawStatus) { mapApprovalStatusDisplay(rawStatus) }
    val isDecided = decidedStatus != null

    ToneSurface(
        modifier = modifier.fillMaxWidth(),
        color = colors.bgElevated,
        contentColor = colors.ink,
        shape = ToneTheme.shapes.lg,
        border = BorderStroke(1.dp, colors.borderStrong),
        topHighlightInDark = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(spacing.space3),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneText(
                    text = block.title ?: "审批确认",
                    color = colors.ink,
                    style = ToneTheme.typography.lg,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacing.space1_5),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (decidedStatus != null) {
                        ToneBadge(label = decidedStatus.first, tone = decidedStatus.second)
                    }
                    if (riskDisplay != null) {
                        ToneBadge(label = riskDisplay.first, tone = riskDisplay.second)
                    }
                }
            }

            if (block.parameters.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.space1_5)) {
                    block.parameters.forEach { param ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            ToneText(
                                text = param.label,
                                color = colors.inkMuted,
                                style = ToneTheme.typography.sm,
                            )
                            ToneText(
                                text = param.value,
                                color = colors.ink,
                                style = ToneTheme.typography.sm.tabularNums(),
                            )
                        }
                    }
                }
            }

            if (block.scope.isNotEmpty()) {
                ToneL2Disclosure(title = "查看涉及权限范围") {
                    block.scope.forEach { scopeEntry ->
                        ToneText(
                            text = scopeEntry,
                            color = colors.inkMuted,
                            style = ToneTheme.typography.code,
                        )
                    }
                }
            }

            if (allowNote && !isDecided) {
                ToneTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = "审批备注（可选）",
                    placeholder = "填写批准或拒绝原因",
                    singleLine = false,
                    maxLines = 3,
                )
            }

            if (decidedStatus != null) {
                ToneText(
                    text = "该审批已处理（${decidedStatus.first}），不可重复操作。",
                    color = colors.inkMuted,
                    style = ToneTheme.typography.sm,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.space3),
                ) {
                    ToneButton(
                        label = "拒绝",
                        onClick = {
                            callbacks.onReject(
                                block.id.orEmpty(),
                                block.action?.actionUri,
                                note.trim().takeIf { it.isNotEmpty() },
                            )
                        },
                        variant = ToneButtonVariant.DangerOutline,
                        modifier = Modifier.weight(1f),
                    )
                    ToneButton(
                        label = "批准",
                        onClick = {
                            callbacks.onApprove(
                                block.id.orEmpty(),
                                block.action?.actionUri,
                                note.trim().takeIf { it.isNotEmpty() },
                            )
                        },
                        variant = ToneButtonVariant.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun RenderExportDocButton(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val format = block.action?.format?.uppercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: "PDF"
    val paperSize = block.action?.paperSize?.takeIf { it.isNotBlank() } ?: "A4"
    val label = block.title?.takeIf { it.isNotBlank() } ?: "导出文档"

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space3),
    ) {
        ToneButton(
            label = label,
            onClick = { callbacks.onExport(block.id.orEmpty(), format.lowercase(Locale.ROOT), paperSize) },
            variant = ToneButtonVariant.Secondary,
        )
        ToneBadge(label = "$format · $paperSize", tone = ToneSemanticTone.Neutral)
    }
}

@Composable
private fun RenderRunAgentButton(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val spacing = ToneTheme.spacing
    val scope = rememberCoroutineScope()
    var localStatus by remember(block.id) { mutableStateOf<ToneIrActionStatus>(ToneIrActionStatus.Idle) }
    val externalStatus = block.id?.let { callbacks.actionStatusByBlockId[it] }
    val effectiveStatus = externalStatus ?: localStatus
    val isRunning = effectiveStatus is ToneIrActionStatus.Running

    val label = block.title?.takeIf { it.isNotBlank() } ?: "运行任务"
    val actionUri = block.action?.actionUri ?: block.action?.target

    val paramsMap = remember(block.action?.params) {
        block.action?.params?.entries?.associate { (k, v) -> k to v.asDisplayText() }.orEmpty()
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(spacing.space2),
    ) {
        ToneButton(
            label = label,
            onClick = {
                if (actionUri == null || isRunning) return@ToneButton
                val suspendHandler = callbacks.onActionSuspend
                if (suspendHandler != null) {
                    scope.launch {
                        localStatus = ToneIrActionStatus.Running
                        localStatus = suspendHandler(actionUri, paramsMap)
                    }
                } else {
                    callbacks.onAction(actionUri, paramsMap)
                }
            },
            variant = ToneButtonVariant.Primary,
            loading = isRunning,
            enabled = actionUri != null && !isRunning,
        )

        if (effectiveStatus != ToneIrActionStatus.Idle && effectiveStatus !is ToneIrActionStatus.Running) {
            ToneIrActionStatusBanner(
                status = effectiveStatus,
                onOpenApproval = { approvalId ->
                    val targetUri = if (!approvalId.isNullOrBlank()) {
                        "fdb://default/approvals/approval/$approvalId"
                    } else {
                        "fdb://default/approvals"
                    }
                    callbacks.onOpenDeepLink(targetUri)
                },
                onDismiss = if (externalStatus == null) {
                    { localStatus = ToneIrActionStatus.Idle }
                } else {
                    null
                },
            )
        }
    }
}

private fun JsonObject.stringField(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonElement.asDisplayText(): String = when (this) {
    is JsonPrimitive -> contentOrNull.orEmpty()
    else -> toString()
}
