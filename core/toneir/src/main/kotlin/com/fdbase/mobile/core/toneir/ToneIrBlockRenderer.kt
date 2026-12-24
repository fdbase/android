package com.fdbase.mobile.core.toneir

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.model.ToneIrBlock
import com.fdbase.mobile.core.model.ToneIrBlockKind
import com.fdbase.mobile.core.model.ToneIrFormField
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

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

    Column(
        modifier = modifier.fillMaxWidth(),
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
        val isExpanded = maxWidth >= 600.dp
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
                        ToneIrBlockRenderer(block = detail, callbacks = callbacks)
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

@Composable
private fun RenderMetricStrip(
    block: ToneIrBlock,
    modifier: Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing

    val metricCards = remember(block.items, block.binding?.metrics) {
        if (block.items.isNotEmpty()) {
            block.items.map { item ->
                Triple(
                    item.stringField("label") ?: item.stringField("field_key") ?: "指标",
                    item.stringField("value") ?: "—",
                    item.stringField("delta"),
                )
            }
        } else {
            block.binding?.metrics.orEmpty().map { spec ->
                Triple(spec.label, "—", null)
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
            metricCards.forEach { (label, value, delta) ->
                ToneCard(modifier = Modifier.width(176.dp)) {
                    ToneText(
                        text = label,
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(spacing.space1_5))
                    ToneText(
                        text = value,
                        color = colors.ink,
                        style = ToneTheme.typography.xlPlus.tabularNums(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!delta.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(spacing.space1_5))
                        val deltaTone = when {
                            delta.startsWith("+") -> ToneSemanticTone.Success
                            delta.startsWith("-") -> ToneSemanticTone.Danger
                            else -> ToneSemanticTone.Neutral
                        }
                        ToneBadge(label = delta, tone = deltaTone, tabular = true)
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

        if (block.rows.isEmpty()) {
            ToneEmptyState(title = "暂无记录")
            return
        }

        if (!tableMode) {
            // Mobile-first compact record cards
            Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
                block.rows.forEach { row ->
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
            // Horizontally scrollable table mode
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
                        modifier = Modifier.padding(bottom = spacing.space2),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space4),
                    ) {
                        block.columns.forEach { col ->
                            ToneText(
                                text = col.label,
                                color = colors.inkSecondary,
                                style = ToneTheme.typography.xs,
                                modifier = Modifier.width(120.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ToneDivider()
                    block.rows.forEachIndexed { rIdx, row ->
                        Row(
                            modifier = Modifier.padding(vertical = spacing.rowPaddingY),
                            horizontalArrangement = Arrangement.spacedBy(spacing.space4),
                        ) {
                            block.columns.indices.forEach { cIdx ->
                                ToneText(
                                    text = row.getOrNull(cIdx)?.asDisplayText().orEmpty(),
                                    color = colors.ink,
                                    style = ToneTheme.typography.sm.tabularNums(),
                                    modifier = Modifier.width(120.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (rIdx < block.rows.lastIndex) {
                            ToneDivider(subtle = true)
                        }
                    }
                }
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
    val lanes = block.columns
    if (lanes.isEmpty()) {
        ToneEmptyState(title = "暂无泳道")
        return
    }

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
                    onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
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
                val laneKey = item.stringField("lane") ?: item.stringField("status") ?: item.stringField("field_key")
                laneKey == lane.fieldKey || laneKey == lane.label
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

@Composable
private fun RenderFilterBarBlock(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val spacing = ToneTheme.spacing
    val activeFilters = remember(block.id) { mutableStateMapOf<String, String>() }

    val filterEntries = remember(block.items, block.binding?.filterFields) {
        if (block.items.isNotEmpty()) {
            block.items.mapIndexed { idx, item ->
                val key = item.stringField("field_key") ?: "filter_$idx"
                val label = item.stringField("label") ?: key
                key to label
            }
        } else {
            block.binding?.filterFields.orEmpty().map { key -> key to key }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filterEntries.forEach { (key, label) ->
            val isSelected = activeFilters.containsKey(key)
            ToneChip(
                label = label,
                selected = isSelected,
                onClick = {
                    if (isSelected) {
                        activeFilters.remove(key)
                    } else {
                        activeFilters[key] = label
                    }
                    callbacks.onFilterChange(block.id.orEmpty(), activeFilters.toMap())
                },
            )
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

    val primaryFields = fields.take(4)
    val advancedFields = fields.drop(4)

    val submit: () -> Unit = {
        errors.clear()
        fields.forEach { field ->
            if (field.required && values[field.fieldKey].isNullOrBlank()) {
                errors[field.fieldKey] = "请填写${field.label}"
            }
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
                ToneL2Disclosure(title = "展开更多选项 (${advancedFields.size})") {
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

    when (field.type.lowercase()) {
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = spacing.minTouchTarget)
                    .clip(ToneTheme.shapes.md)
                    .clickable(role = Role.Checkbox) { onChange((!checked).toString()) }
                    .padding(vertical = spacing.space2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.space3),
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(ToneTheme.shapes.sm)
                        .background(if (checked) colors.primary else colors.bgInput, ToneTheme.shapes.sm)
                        .border(1.5.dp, if (checked) colors.primary else colors.borderControl, ToneTheme.shapes.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) {
                        ToneText(
                            text = "✓",
                            color = colors.inkOnPrimary,
                            style = ToneTheme.typography.xs,
                        )
                    }
                }
                ToneText(text = label, color = colors.ink, style = ToneTheme.typography.base)
            }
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
                            text = "→",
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
    val riskLevel = block.riskLevel?.uppercase()
    val riskTone = when (riskLevel) {
        "L3" -> ToneSemanticTone.Danger
        "L2" -> ToneSemanticTone.Warning
        "L1" -> ToneSemanticTone.Info
        else -> ToneSemanticTone.Neutral
    }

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
                if (!riskLevel.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(spacing.space2))
                    ToneBadge(label = riskLevel, tone = riskTone)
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

            if (allowNote) {
                ToneTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = "审批备注（可选）",
                    placeholder = "填写批准或拒绝原因",
                    singleLine = false,
                    maxLines = 3,
                )
            }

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
                    variant = ToneButtonVariant.Danger,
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

@Composable
private fun RenderExportDocButton(
    block: ToneIrBlock,
    callbacks: ToneIrCallbacks,
    modifier: Modifier,
) {
    val format = block.action?.format?.uppercase()?.takeIf { it.isNotBlank() } ?: "PDF"
    val paperSize = block.action?.paperSize?.takeIf { it.isNotBlank() } ?: "A4"
    val label = block.title?.takeIf { it.isNotBlank() } ?: "导出文档"

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space3),
    ) {
        ToneButton(
            label = label,
            onClick = { callbacks.onExport(block.id.orEmpty(), format.lowercase(), paperSize) },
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
    var running by remember(block.id) { mutableStateOf(false) }
    val label = block.title?.takeIf { it.isNotBlank() } ?: "运行任务"
    val actionUri = block.action?.actionUri ?: block.action?.target

    val paramsMap = remember(block.action?.params) {
        block.action?.params?.entries?.associate { (k, v) -> k to v.asDisplayText() }.orEmpty()
    }

    ToneButton(
        label = label,
        onClick = {
            if (actionUri != null) {
                running = true
                callbacks.onAction(actionUri, paramsMap)
                running = false
            }
        },
        modifier = modifier,
        variant = ToneButtonVariant.Primary,
        loading = running,
        enabled = actionUri != null,
    )
}

private fun JsonObject.stringField(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonElement.asDisplayText(): String = when (this) {
    is JsonPrimitive -> contentOrNull.orEmpty()
    else -> toString()
}
