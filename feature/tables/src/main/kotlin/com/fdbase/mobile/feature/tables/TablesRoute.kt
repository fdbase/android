package com.fdbase.mobile.feature.tables

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fdbase.mobile.core.model.WorkspaceTableField
import com.fdbase.mobile.core.model.WorkspaceTableRecord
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
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.ToneTopBar
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import kotlinx.coroutines.flow.collectLatest

@Composable
fun TablesRoute(
    spaceSlug: String,
    initialTableId: String?,
    viewModel: TablesViewModel,
    onBack: () -> Unit,
    onSessionExpired: () -> Unit,
    onOpenDeepLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(spaceSlug, initialTableId) {
        viewModel.load(spaceSlug, initialTableId)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                TablesEffect.SessionExpired -> onSessionExpired()
                is TablesEffect.OpenDeepLink -> onOpenDeepLink(effect.uri)
            }
        }
    }

    TablesScreen(
        state = state,
        onBack = onBack,
        onRefresh = { viewModel.load(spaceSlug, state.selectedTableId) },
        onSelectTable = viewModel::selectTable,
        onSelectView = viewModel::selectView,
        onSearchQueryChanged = viewModel::onSearchQueryChanged,
        onSubmitSearch = viewModel::submitSearch,
        onSelectRecord = viewModel::inspectRecord,
        onCloseRecord = viewModel::closeRecordInspector,
        onOpenSpace = viewModel::openSpaceDeepLink,
        modifier = modifier,
    )
}

@Composable
fun TablesScreen(
    state: TablesUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectTable: (String) -> Unit,
    onSelectView: (String) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onSelectRecord: (WorkspaceTableRecord) -> Unit,
    onCloseRecord: () -> Unit,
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
            title = "多维表",
            subtitle = state.spaceSlug.ifBlank { "结构化数据" },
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
            if (state.isLoading && state.tables.isEmpty()) {
                item(key = "loading_tables") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = spacing.space8),
                        contentAlignment = Alignment.Center,
                    ) {
                        ToneSpinner(contentDescription = "正在加载数据表")
                    }
                }
            } else if (state.error != null && state.tables.isEmpty()) {
                item(key = "error_tables") {
                    ToneHumanErrorView(
                        error = state.error,
                        onAction = onRefresh,
                    )
                }
            } else if (state.tables.isEmpty()) {
                item(key = "empty_tables") {
                    ToneEmptyState(
                        title = "当前空间还没有数据表",
                        description = "在桌面端创建多维表后，可在这里随时查阅与筛选记录。",
                        actionLabel = "返回空间",
                        onAction = onOpenSpace,
                    )
                }
            } else {
                item(key = "table_selector") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                        items(state.tables, key = { it.id }) { tbl ->
                            ToneChip(
                                label = tbl.name.ifBlank { tbl.slug },
                                selected = state.selectedTableId == tbl.id,
                                onClick = { onSelectTable(tbl.id) },
                            )
                        }
                    }
                }

                if (state.views.size > 1) {
                    item(key = "view_selector") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            items(state.views, key = { it.id }) { view ->
                                ToneChip(
                                    label = view.name.ifBlank { "默认视图" },
                                    selected = state.selectedViewId == view.id,
                                    onClick = { onSelectView(view.id) },
                                )
                            }
                        }
                    }
                }

                item(key = "record_search") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToneTextField(
                            value = state.searchQuery,
                            onValueChange = onSearchQueryChanged,
                            placeholder = "筛选表内记录关键词",
                            singleLine = true,
                            onSubmit = onSubmitSearch,
                            modifier = Modifier.weight(1f),
                        )
                        ToneButton(
                            label = "筛选",
                            onClick = onSubmitSearch,
                            variant = ToneButtonVariant.Primary,
                            loading = state.isLoadingRecords,
                            enabled = !state.isLoadingRecords,
                        )
                    }
                }

                if (state.error != null) {
                    item(key = "inline_error") {
                        ToneHumanErrorView(
                            error = state.error,
                            onAction = onRefresh,
                        )
                    }
                }

                if (state.isLoadingRecords && state.records.isEmpty()) {
                    item(key = "loading_records") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = spacing.space6),
                            contentAlignment = Alignment.Center,
                        ) {
                            ToneSpinner(contentDescription = "正在加载记录")
                        }
                    }
                } else if (state.records.isEmpty()) {
                    item(key = "empty_records") {
                        ToneEmptyState(
                            title = "暂无匹配记录",
                            description = "可以清空筛选词或切换其他数据表查看。",
                        )
                    }
                } else {
                    item(key = "records_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToneText(
                                text = state.selectedTable?.name?.ifBlank { "记录列表" } ?: "记录列表",
                                style = typography.lg,
                                color = colors.ink,
                            )
                            ToneBadge(
                                label = "共 ${state.totalRecords.coerceAtLeast(state.records.size)} 条",
                                tone = ToneSemanticTone.Neutral,
                                tabular = true,
                            )
                        }
                    }

                    val displayFields = state.fields.sortedBy { it.position }
                    items(state.records, key = { it.id }) { record ->
                        TableRecordCard(
                            record = record,
                            fields = displayFields,
                            primaryFieldId = state.selectedTable?.primaryFieldId,
                            onClick = { onSelectRecord(record) },
                        )
                    }
                }
            }
        }
    }

    val detailRecord = state.selectedRecord
    ToneBottomSheet(
        visible = detailRecord != null,
        onDismissRequest = onCloseRecord,
        title = detailRecord?.let { rec ->
            resolveRecordTitle(rec, state.fields, state.selectedTable?.primaryFieldId)
        }.orEmpty(),
    ) {
        if (detailRecord != null) {
            val orderedFields = state.fields.sortedBy { it.position }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.space2),
            ) {
                if (detailRecord.autoNumber > 0) {
                    ToneBadge(
                        label = "#${detailRecord.autoNumber}",
                        tone = ToneSemanticTone.Neutral,
                        tabular = true,
                    )
                }
                if (orderedFields.isNotEmpty()) {
                    orderedFields.forEach { field ->
                        val rawVal = detailRecord.valueFor(field)
                        val displayVal = if (field.sensitive && rawVal.isNotBlank()) "已脱敏" else rawVal.ifBlank { "-" }
                        FieldValueRow(
                            label = field.name.ifBlank { field.fieldKey },
                            value = displayVal,
                            numeric = field.isNumeric,
                        )
                        ToneDivider(subtle = true)
                    }
                } else {
                    detailRecord.cells.entries.forEach { (k, v) ->
                        FieldValueRow(label = k, value = v.ifBlank { "-" }, numeric = false)
                        ToneDivider(subtle = true)
                    }
                }
                Spacer(modifier = Modifier.height(spacing.space2))
                ToneButton(
                    label = "关闭",
                    onClick = onCloseRecord,
                    variant = ToneButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun TableRecordCard(
    record: WorkspaceTableRecord,
    fields: List<WorkspaceTableField>,
    primaryFieldId: String?,
    onClick: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography
    val title = resolveRecordTitle(record, fields, primaryFieldId)
    val secondaryFields = fields.filterNot { it.id == primaryFieldId }.take(3)

    ToneCard(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = spacing.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneText(
                    text = title,
                    style = typography.base,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (record.autoNumber > 0) {
                    ToneBadge(
                        label = "#${record.autoNumber}",
                        tone = ToneSemanticTone.Neutral,
                        tabular = true,
                    )
                }
            }
            secondaryFields.forEach { field ->
                val raw = record.valueFor(field)
                val value = if (field.sensitive && raw.isNotBlank()) "已脱敏" else raw.ifBlank { "-" }
                FieldValueRow(
                    label = field.name.ifBlank { field.fieldKey },
                    value = value,
                    numeric = field.isNumeric,
                )
            }
        }
    }
}

@Composable
private fun FieldValueRow(
    label: String,
    value: String,
    numeric: Boolean,
) {
    val colors = ToneTheme.colors
    val typography = ToneTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToneText(
            text = label,
            style = typography.xs,
            color = colors.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ToneText(
            text = value,
            style = if (numeric) typography.sm.tabularNums() else typography.sm,
            color = colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun resolveRecordTitle(
    record: WorkspaceTableRecord,
    fields: List<WorkspaceTableField>,
    primaryFieldId: String?,
): String {
    val primaryField = fields.firstOrNull { it.id == primaryFieldId } ?: fields.firstOrNull()
    val fromPrimary = primaryField?.let { record.valueFor(it) }?.takeIf { it.isNotBlank() }
    if (fromPrimary != null) return fromPrimary
    val firstCell = record.cells.values.firstOrNull { it.isNotBlank() }
    if (firstCell != null) return firstCell
    return if (record.autoNumber > 0) "记录 #${record.autoNumber}" else "记录 ${record.id.take(8)}"
}
