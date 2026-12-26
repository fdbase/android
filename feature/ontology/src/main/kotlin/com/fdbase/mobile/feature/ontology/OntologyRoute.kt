package com.fdbase.mobile.feature.ontology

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
import com.fdbase.mobile.core.model.OntologyActionOutcome
import com.fdbase.mobile.core.model.OntologyActionTypeDef
import com.fdbase.mobile.core.model.OntologyObjectInstance
import com.fdbase.mobile.core.tone.ToneBadge
import com.fdbase.mobile.core.tone.ToneBottomSheet
import com.fdbase.mobile.core.tone.ToneButton
import com.fdbase.mobile.core.tone.ToneButtonVariant
import com.fdbase.mobile.core.tone.ToneCard
import com.fdbase.mobile.core.tone.ToneChip
import com.fdbase.mobile.core.tone.ToneDivider
import com.fdbase.mobile.core.tone.ToneEmptyState
import com.fdbase.mobile.core.tone.ToneInlineBanner
import com.fdbase.mobile.core.tone.ToneL2Disclosure
import com.fdbase.mobile.core.tone.ToneSemanticTone
import com.fdbase.mobile.core.tone.ToneSpinner
import com.fdbase.mobile.core.tone.ToneSwitch
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTextField
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.ToneTopBar
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.toneir.ToneHumanErrorView
import kotlinx.coroutines.flow.collectLatest

@Composable
fun OntologyRoute(
    spaceSlug: String,
    initialNamespace: String?,
    viewModel: OntologyViewModel,
    onBack: () -> Unit,
    onSessionExpired: () -> Unit,
    onOpenApprovalDetail: (String) -> Unit,
    onOpenDeepLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(spaceSlug, initialNamespace) {
        viewModel.load(spaceSlug = spaceSlug, initialNamespace = initialNamespace)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collectLatest { effect ->
            when (effect) {
                OntologyEffect.SessionExpired -> onSessionExpired()
                is OntologyEffect.OpenApprovalDetail -> onOpenApprovalDetail(effect.approvalId)
                is OntologyEffect.OpenDeepLink -> onOpenDeepLink(effect.uri)
            }
        }
    }

    OntologyScreen(
        state = state,
        onBack = onBack,
        onRefresh = { viewModel.load(spaceSlug, state.selectedNamespace) },
        onSelectNamespace = viewModel::selectNamespace,
        onSelectObjectType = viewModel::selectObjectType,
        onSearchQueryChanged = viewModel::onSearchQueryChanged,
        onInspectObject = viewModel::inspectObject,
        onCloseInspector = viewModel::closeInspector,
        onOpenAction = { action, obj -> viewModel.openActionRunner(action, obj) },
        onCloseAction = viewModel::closeActionRunner,
        onActionParamChanged = viewModel::onActionParamChanged,
        onDryRunChanged = viewModel::onDryRunChanged,
        onRequestExecute = viewModel::requestExecuteAction,
        onConfirmHighRisk = viewModel::confirmHighRiskAction,
        onCancelHighRisk = viewModel::cancelHighRiskConfirmation,
        onOpenApproval = viewModel::openApproval,
        onOpenSpace = viewModel::openSpaceDeepLink,
        modifier = modifier,
    )
}

@Composable
fun OntologyScreen(
    state: OntologyUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectNamespace: (String) -> Unit,
    onSelectObjectType: (String) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onInspectObject: (OntologyObjectInstance) -> Unit,
    onCloseInspector: () -> Unit,
    onOpenAction: (OntologyActionTypeDef, OntologyObjectInstance?) -> Unit,
    onCloseAction: () -> Unit,
    onActionParamChanged: (String, String) -> Unit,
    onDryRunChanged: (Boolean) -> Unit,
    onRequestExecute: () -> Unit,
    onConfirmHighRisk: () -> Unit,
    onCancelHighRisk: () -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenSpace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography
    val activeSchema = state.activeSchema

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        ToneTopBar(
            title = "本体对象",
            subtitle = state.spaceSlug.ifBlank { "空间本体" },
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
            if (state.isLoading && state.schemas.isEmpty()) {
                item(key = "loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = spacing.space8),
                        contentAlignment = Alignment.Center,
                    ) {
                        ToneSpinner(contentDescription = "正在加载本体模型")
                    }
                }
            } else if (state.error != null && state.schemas.isEmpty()) {
                item(key = "error") {
                    ToneHumanErrorView(
                        error = state.error,
                        onAction = onRefresh,
                    )
                }
            } else if (state.schemas.isEmpty()) {
                item(key = "empty_schemas") {
                    ToneEmptyState(
                        title = "当前空间尚未配置本体模型",
                        description = "定义对象类型与受控动作后，可在这里浏览业务对象并安全触发动作。",
                        actionLabel = "返回空间",
                        onAction = onOpenSpace,
                    )
                }
            } else {
                if (state.schemas.size > 1) {
                    item(key = "namespaces") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            items(state.schemas, key = { it.namespace }) { schema ->
                                ToneChip(
                                    label = schema.namespace,
                                    selected = state.selectedNamespace == schema.namespace,
                                    onClick = { onSelectNamespace(schema.namespace) },
                                )
                            }
                        }
                    }
                }

                if (activeSchema != null && activeSchema.objectTypes.isNotEmpty()) {
                    item(key = "object_types") {
                        Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            ToneText(
                                text = "对象类型",
                                style = typography.sm,
                                color = colors.inkSecondary,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                                items(activeSchema.objectTypes, key = { it.name }) { objType ->
                                    ToneChip(
                                        label = objType.displayName.ifBlank { objType.name },
                                        selected = state.selectedObjectType == objType.name,
                                        onClick = { onSelectObjectType(objType.name) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (activeSchema != null && activeSchema.actionTypes.isNotEmpty()) {
                    item(key = "actions_section") {
                        Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
                            ToneText(
                                text = "可执行动作",
                                style = typography.sm,
                                color = colors.inkSecondary,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(spacing.space2)) {
                                items(activeSchema.actionTypes, key = { it.name }) { action ->
                                    ToneCard(
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = spacing.minTouchTarget)
                                            .clickable(role = Role.Button) { onOpenAction(action, null) },
                                        contentPadding = PaddingValues(
                                            horizontal = spacing.space3,
                                            vertical = spacing.space2,
                                        ),
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ToneText(
                                                text = action.displayName.ifBlank { action.name },
                                                style = typography.sm,
                                                color = colors.ink,
                                            )
                                            ToneBadge(
                                                label = if (action.isHighRisk) "高风险" else "常规",
                                                tone = if (action.isHighRisk) ToneSemanticTone.Warning else ToneSemanticTone.Info,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "search_bar") {
                    ToneTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChanged,
                        placeholder = "按对象名称、编号或属性值筛选",
                        singleLine = true,
                    )
                }

                if (state.error != null) {
                    item(key = "inline_error") {
                        ToneHumanErrorView(
                            error = state.error,
                            onAction = onRefresh,
                        )
                    }
                }

                if (state.isQueryingObjects && state.objects.isEmpty()) {
                    item(key = "querying_objects") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = spacing.space6),
                            contentAlignment = Alignment.Center,
                        ) {
                            ToneSpinner(contentDescription = "正在查询对象实例")
                        }
                    }
                } else {
                    val visibleObjects = state.filteredObjects
                    item(key = "objects_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToneText(
                                text = "对象实例",
                                style = typography.lg,
                                color = colors.ink,
                            )
                            ToneBadge(
                                label = "${visibleObjects.size} / ${state.totalObjects.coerceAtLeast(visibleObjects.size)}",
                                tone = ToneSemanticTone.Neutral,
                                tabular = true,
                            )
                        }
                    }

                    if (visibleObjects.isEmpty()) {
                        item(key = "empty_objects") {
                            ToneEmptyState(
                                title = "未找到匹配的对象实例",
                                description = "可以切换对象类型或清空筛选关键词。",
                            )
                        }
                    } else {
                        items(visibleObjects, key = { it.id }) { instance ->
                            ObjectInstanceCard(
                                instance = instance,
                                onClick = { onInspectObject(instance) },
                            )
                        }
                    }
                }
            }
        }
    }

    val inspected = state.inspectedObject
    ToneBottomSheet(
        visible = inspected != null,
        onDismissRequest = onCloseInspector,
        title = inspected?.title?.ifBlank { inspected.id }.orEmpty(),
    ) {
        if (inspected != null) {
            val boundActions = activeSchema?.actionTypes
                ?.filter { it.targetObjectType.isNullOrBlank() || it.targetObjectType == inspected.objectType }
                .orEmpty()
            ObjectInspectorSheetContent(
                instance = inspected,
                isLoadingDetail = state.isLoadingDetail,
                boundActions = boundActions,
                onTriggerAction = { action ->
                    onCloseInspector()
                    onOpenAction(action, inspected)
                },
                onDismiss = onCloseInspector,
            )
        }
    }

    val activeAction = state.activeAction
    ToneBottomSheet(
        visible = activeAction != null,
        onDismissRequest = onCloseAction,
        title = activeAction?.displayName?.ifBlank { activeAction.name }.orEmpty(),
    ) {
        if (activeAction != null) {
            ActionRunnerSheetContent(
                action = activeAction,
                params = state.actionParams,
                dryRun = state.dryRun,
                isExecuting = state.isExecutingAction,
                pendingHighRiskConfirmation = state.pendingHighRiskConfirmation,
                outcome = state.lastActionOutcome,
                onParamChanged = onActionParamChanged,
                onDryRunChanged = onDryRunChanged,
                onRequestExecute = onRequestExecute,
                onConfirmHighRisk = onConfirmHighRisk,
                onCancelHighRisk = onCancelHighRisk,
                onOpenApproval = onOpenApproval,
                onDismiss = onCloseAction,
            )
        }
    }
}

@Composable
private fun ObjectInstanceCard(
    instance: OntologyObjectInstance,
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
        Column(verticalArrangement = Arrangement.spacedBy(spacing.space2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToneText(
                    text = instance.title.ifBlank { instance.id },
                    style = typography.base,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (instance.backingKind.isNotBlank()) {
                    ToneBadge(
                        label = instance.backingKind,
                        tone = ToneSemanticTone.Neutral,
                    )
                }
            }
            val previewEntries = instance.properties.entries.take(3)
            previewEntries.forEach { (k, v) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ToneText(
                        text = k,
                        style = typography.xs,
                        color = colors.inkMuted,
                    )
                    ToneText(
                        text = v.ifBlank { "-" },
                        style = typography.sm.tabularNums(),
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ObjectInspectorSheetContent(
    instance: OntologyObjectInstance,
    isLoadingDetail: Boolean,
    boundActions: List<OntologyActionTypeDef>,
    onTriggerAction: (OntologyActionTypeDef) -> Unit,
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
        if (isLoadingDetail) {
            ToneSpinner(contentDescription = "正在加载对象详情")
        }

        if (instance.objectType.isNotBlank()) {
            ToneBadge(label = instance.objectType, tone = ToneSemanticTone.Info)
        }

        if (instance.properties.isNotEmpty()) {
            ToneText(
                text = "属性详情",
                style = typography.sm,
                color = colors.inkSecondary,
            )
            instance.properties.entries.take(12).forEach { (k, v) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ToneText(
                        text = k,
                        style = typography.xs,
                        color = colors.inkMuted,
                    )
                    ToneText(
                        text = v.ifBlank { "-" },
                        style = typography.sm.tabularNums(),
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        instance.lineage?.let { lineage ->
            ToneDivider(subtle = true)
            ToneText(
                text = "数据血缘",
                style = typography.sm,
                color = colors.inkSecondary,
            )
            val sourceLine = listOfNotNull(
                lineage.sourceSystem.takeIf { it.isNotBlank() },
                lineage.sourceTable.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (sourceLine.isNotBlank()) {
                ToneText(
                    text = "来源：$sourceLine",
                    style = typography.caption,
                    color = colors.ink,
                )
            }
            if (lineage.syncedAt.isNotBlank()) {
                ToneText(
                    text = "最近同步：${lineage.syncedAt.take(16).replace('T', ' ')}",
                    style = typography.xs.tabularNums(),
                    color = colors.inkMuted,
                )
            }
        }

        if (boundActions.isNotEmpty()) {
            ToneDivider(subtle = true)
            ToneText(
                text = "关联动作",
                style = typography.sm,
                color = colors.inkSecondary,
            )
            boundActions.take(4).forEach { action ->
                ToneButton(
                    label = action.displayName.ifBlank { action.name },
                    onClick = { onTriggerAction(action) },
                    variant = if (action.isHighRisk) ToneButtonVariant.Secondary else ToneButtonVariant.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(modifier = Modifier.height(spacing.space2))
        ToneButton(
            label = "关闭",
            onClick = onDismiss,
            variant = ToneButtonVariant.Ghost,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ActionRunnerSheetContent(
    action: OntologyActionTypeDef,
    params: Map<String, String>,
    dryRun: Boolean,
    isExecuting: Boolean,
    pendingHighRiskConfirmation: Boolean,
    outcome: OntologyActionOutcome?,
    onParamChanged: (String, String) -> Unit,
    onDryRunChanged: (Boolean) -> Unit,
    onRequestExecute: () -> Unit,
    onConfirmHighRisk: () -> Unit,
    onCancelHighRisk: () -> Unit,
    onOpenApproval: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacing.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToneBadge(
                label = if (action.isHighRisk) "高风险动作" else "常规动作",
                tone = if (action.isHighRisk) ToneSemanticTone.Warning else ToneSemanticTone.Info,
            )
            if (dryRun) {
                ToneBadge(label = "仅预演", tone = ToneSemanticTone.Neutral)
            }
        }

        if (action.description.isNotBlank()) {
            ToneText(
                text = action.description,
                style = typography.caption,
                color = colors.inkSecondary,
            )
        }

        action.parameters.forEach { param ->
            ToneTextField(
                value = params[param.name].orEmpty(),
                onValueChange = { onParamChanged(param.name, it) },
                label = if (param.required) "${param.name} *" else param.name,
                placeholder = param.description.ifBlank { "请输入 ${param.name}" },
                singleLine = true,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                ToneText(
                    text = "预演模式",
                    style = typography.base,
                    color = colors.ink,
                )
                ToneText(
                    text = "开启后仅检查变更影响，不真正写入数据",
                    style = typography.xs,
                    color = colors.inkMuted,
                )
            }
            ToneSwitch(
                checked = dryRun,
                onCheckedChange = onDryRunChanged,
            )
        }

        if (pendingHighRiskConfirmation) {
            ToneInlineBanner(
                title = "高风险正式执行二次确认",
                message = "关闭预演后将真实修改业务数据或提交审批流程，请确认参数无误。",
                tone = ToneSemanticTone.Warning,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.space2),
            ) {
                ToneButton(
                    label = "取消",
                    onClick = onCancelHighRisk,
                    variant = ToneButtonVariant.Secondary,
                    modifier = Modifier.weight(1f),
                )
                ToneButton(
                    label = "确认执行",
                    onClick = onConfirmHighRisk,
                    variant = ToneButtonVariant.Danger,
                    loading = isExecuting,
                    enabled = !isExecuting,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            ToneButton(
                label = if (dryRun) "运行预演" else "执行动作",
                onClick = onRequestExecute,
                variant = if (action.isHighRisk && !dryRun) ToneButtonVariant.Danger else ToneButtonVariant.Primary,
                loading = isExecuting,
                enabled = !isExecuting,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        outcome?.let { res ->
            ToneDivider(subtle = true)
            ActionOutcomeSection(
                outcome = res,
                onOpenApproval = onOpenApproval,
            )
        }

        ToneButton(
            label = "关闭",
            onClick = onDismiss,
            variant = ToneButtonVariant.Ghost,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ActionOutcomeSection(
    outcome: OntologyActionOutcome,
    onOpenApproval: (String) -> Unit,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val typography = ToneTheme.typography

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space2),
    ) {
        when {
            outcome.isPendingApproval -> {
                ToneInlineBanner(
                    title = "已提交审批等待确认",
                    message = "该动作需要审批通过后才会生效。",
                    tone = ToneSemanticTone.Warning,
                )
                val approvalId = outcome.approvalId
                if (!approvalId.isNullOrBlank()) {
                    ToneButton(
                        label = "查看审批详情",
                        onClick = { onOpenApproval(approvalId) },
                        variant = ToneButtonVariant.Primary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            !outcome.error.isNullOrBlank() || outcome.validationErrors.isNotEmpty() -> {
                val msg = outcome.validationErrors.firstOrNull()?.message
                    ?: "参数校验未通过，请检查输入后重试。"
                ToneInlineBanner(
                    title = "执行未通过",
                    message = msg,
                    tone = ToneSemanticTone.Danger,
                )
                val rawError = outcome.error?.takeIf { it.isNotBlank() }
                if (rawError != null) {
                    ToneL2Disclosure(title = "技术详情") {
                        ToneText(
                            text = rawError,
                            style = ToneTheme.typography.code,
                            color = ToneTheme.colors.inkSecondary,
                        )
                    }
                }
            }
            else -> {
                ToneInlineBanner(
                    title = if (outcome.status.equals("dry_run", ignoreCase = true)) {
                        "预演完成"
                    } else {
                        "执行成功"
                    },
                    message = "共影响 ${outcome.stagingDiff.size + outcome.effectsResult.size} 项变更。",
                    tone = ToneSemanticTone.Success,
                )
            }
        }

        if (outcome.stagingDiff.isNotEmpty()) {
            outcome.stagingDiff.take(5).forEach { diff ->
                ToneText(
                    text = "${diff.operation.ifBlank { diff.kind }}：${diff.objectType} ${diff.objectId}",
                    style = typography.xs.tabularNums(),
                    color = colors.inkSecondary,
                )
            }
        }
    }
}
