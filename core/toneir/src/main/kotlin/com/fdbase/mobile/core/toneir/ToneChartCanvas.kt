package com.fdbase.mobile.core.toneir

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.model.ToneIrChartKind
import com.fdbase.mobile.core.model.ToneIrChartPoint
import com.fdbase.mobile.core.model.ToneIrChartSpec
import com.fdbase.mobile.core.tone.ToneText
import com.fdbase.mobile.core.tone.ToneTheme
import com.fdbase.mobile.core.tone.tabularNums
import com.fdbase.mobile.core.tone.tokens.ToneColorPalette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Jetpack Compose `Canvas` renderer for all 9 canonical L1 Tone IR chart kinds
 * (ZERO WebView, ZERO third-party chart libraries).
 *
 * Enforces:
 * - Tone UI `chart1..8`, `chartSeq1..5`, `chartDivNeg/Mid/Pos` tokens
 * - Neutral `borderControl` outline on `chart6` (#FFC53D) in Light mode for WCAG legibility
 * - Calm neutral empty-state fallback when data is empty
 * - TalkBack accessible summary semantics + `tabular-nums` values
 */
@Composable
fun ToneChartCanvas(
    spec: ToneIrChartSpec,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val isDark = ToneTheme.isDark
    val kind = spec.kind

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.space3),
    ) {
        if (!title.isNullOrBlank()) {
            ToneText(
                text = title,
                color = colors.ink,
                style = ToneTheme.typography.sm,
            )
        }

        if (kind == null || spec.data.isEmpty()) {
            ChartEmptyState()
            return
        }

        val summaryDescription = remember(title, kind, spec.data) {
            buildChartSemanticsSummary(title, kind, spec.data)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = false) {
                    contentDescription = summaryDescription
                },
        ) {
            when (kind) {
                ToneIrChartKind.LineArea -> LineAreaChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.Bar -> BarChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.Combo -> ComboChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.Donut -> DonutChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.Funnel -> FunnelChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.Heatmap -> HeatmapChart(data = spec.data, colors = colors)
                ToneIrChartKind.MatrixHeatmap -> MatrixHeatmapChart(data = spec.data, colors = colors)
                ToneIrChartKind.RadialGauge -> RadialGaugeChart(data = spec.data, colors = colors, isDark = isDark)
                ToneIrChartKind.BreakdownBar -> BreakdownBarChart(data = spec.data, colors = colors, isDark = isDark)
            }
        }
    }
}

@Composable
private fun ChartEmptyState() {
    val colors = ToneTheme.colors
    val spacing = ToneTheme.spacing
    val shape = ToneTheme.shapes.md
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(140.dp)
            .clip(shape)
            .background(colors.bgSubtle, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val stroke = Stroke(
                width = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
            )
            drawRoundRect(
                color = colors.borderStrong,
                cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                style = stroke,
            )
        }
        ToneText(
            text = "暂无可展示的图表数据",
            color = colors.inkMuted,
            style = ToneTheme.typography.sm,
            modifier = Modifier.padding(spacing.space4),
        )
    }
}

@Composable
private fun LineAreaChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    var selectedIdx by remember(data) { mutableIntStateOf(data.lastIndex.coerceAtLeast(0)) }
    val selected = data.getOrNull(selectedIdx)
    val maxVal = max(data.maxOf { it.value }, 1.0)
    val minVal = min(data.minOf { it.value }, 0.0)
    val span = max(maxVal - minVal, 1.0)

    Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2)) {
        if (selected != null) {
            SelectedDatumReadout(label = selected.label, value = formatCompactNumber(selected.value))
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp)
                .pointerInput(data) {
                    detectTapGestures { offset ->
                        if (data.size > 1 && size.width > 0) {
                            val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            selectedIdx = (ratio * data.lastIndex).roundToInt().coerceIn(0, data.lastIndex)
                        }
                    }
                },
        ) {
            val padX = 12.dp.toPx()
            val padY = 14.dp.toPx()
            val plotW = (size.width - padX * 2).coerceAtLeast(1f)
            val plotH = (size.height - padY * 2).coerceAtLeast(1f)

            // Subtle horizontal grid hairlines
            for (g in 0..2) {
                val y = padY + plotH * (g / 2f)
                drawLine(
                    color = colors.borderSubtle,
                    start = Offset(padX, y),
                    end = Offset(size.width - padX, y),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            val points = data.mapIndexed { idx, pt ->
                val x = if (data.size == 1) {
                    padX + plotW / 2f
                } else {
                    padX + plotW * (idx.toFloat() / data.lastIndex.toFloat())
                }
                val norm = ((pt.value - minVal) / span).toFloat().coerceIn(0f, 1f)
                val y = padY + plotH * (1f - norm)
                Offset(x, y)
            }

            if (points.size >= 2) {
                val areaPath = Path().apply {
                    moveTo(points.first().x, padY + plotH)
                    points.forEach { lineTo(it.x, it.y) }
                    lineTo(points.last().x, padY + plotH)
                    close()
                }
                drawPath(path = areaPath, color = colors.chart1.copy(alpha = 0.14f))

                val linePath = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (i in 1 until points.size) {
                        lineTo(points[i].x, points[i].y)
                    }
                }
                drawPath(
                    path = linePath,
                    color = colors.chart1,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            val activeOffset = points.getOrNull(selectedIdx)
            if (activeOffset != null) {
                drawLine(
                    color = colors.borderStrong,
                    start = Offset(activeOffset.x, padY),
                    end = Offset(activeOffset.x, padY + plotH),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f),
                )
            }

            points.forEachIndexed { idx, pt ->
                val isSelected = idx == selectedIdx
                val dotRadius = if (isSelected) 4.5.dp.toPx() else 3.dp.toPx()
                drawCircle(color = colors.bgCard, radius = dotRadius + 1.5.dp.toPx(), center = pt)
                drawCircle(color = colors.chart1, radius = dotRadius, center = pt)
                if (!isDark && colors.chart1 == colors.chart6) {
                    drawCircle(
                        color = colors.borderControl,
                        radius = dotRadius,
                        center = pt,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }
        AxisLabelsRow(labels = data.map { it.label })
    }
}

@Composable
private fun BarChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    var selectedIdx by remember(data) { mutableIntStateOf(0) }
    val selected = data.getOrNull(selectedIdx)
    val maxVal = max(data.maxOf { abs(it.value) }, 1.0)
    val palette = categoricalPalette(colors)
    val needsHorizontalScroll = data.size > 6
    val canvasModifier = if (needsHorizontalScroll) {
        Modifier
            .width((data.size * 56).dp)
            .height(168.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .height(168.dp)
    }

    Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2)) {
        if (selected != null) {
            SelectedDatumReadout(label = selected.label, value = formatCompactNumber(selected.value))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (needsHorizontalScroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        ) {
            Canvas(
                modifier = canvasModifier.pointerInput(data) {
                    detectTapGestures { offset ->
                        if (data.isNotEmpty() && size.width > 0) {
                            val slotW = size.width.toFloat() / data.size
                            selectedIdx = (offset.x / slotW).toInt().coerceIn(0, data.lastIndex)
                        }
                    }
                },
            ) {
                val padY = 12.dp.toPx()
                val plotH = (size.height - padY * 2).coerceAtLeast(1f)
                val slotW = size.width / data.size
                val barW = (slotW * 0.56f).coerceIn(8.dp.toPx(), 38.dp.toPx())
                val cornerPx = 4.dp.toPx()

                drawLine(
                    color = colors.border,
                    start = Offset(0f, padY + plotH),
                    end = Offset(size.width, padY + plotH),
                    strokeWidth = 1.dp.toPx(),
                )

                data.forEachIndexed { idx, pt ->
                    val frac = (abs(pt.value) / maxVal).toFloat().coerceIn(0.02f, 1f)
                    val barH = plotH * frac
                    val left = idx * slotW + (slotW - barW) / 2f
                    val top = padY + (plotH - barH)
                    val fill = palette[idx % palette.size]
                    drawRoundRect(
                        color = fill,
                        topLeft = Offset(left, top),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(cornerPx, cornerPx),
                    )
                    if (needsLightOutline(fill, colors, isDark) || idx == selectedIdx) {
                        drawRoundRect(
                            color = if (idx == selectedIdx) colors.ink else colors.borderControl,
                            topLeft = Offset(left, top),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    }
                }
            }
        }
        AxisLabelsRow(labels = data.map { it.label })
    }
}

@Composable
private fun ComboChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    var selectedIdx by remember(data) { mutableIntStateOf(data.lastIndex.coerceAtLeast(0)) }
    val selected = data.getOrNull(selectedIdx)
    val maxPrimary = max(data.maxOf { abs(it.value) }, 1.0)
    val secondaryValues = data.mapNotNull { it.secondary }
    val maxSecondary = max(secondaryValues.maxOrNull() ?: 1.0, 0.0001)

    Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null) {
                val secText = selected.secondary?.let { " / ${formatPercent(it)}" }.orEmpty()
                SelectedDatumReadout(
                    label = selected.label,
                    value = "${formatCompactNumber(selected.value)}$secText",
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space3)) {
                LegendSwatch(label = "主量", color = colors.chart2, outline = false)
                LegendSwatch(label = "比率", color = colors.chart4, outline = false)
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(172.dp)
                .pointerInput(data) {
                    detectTapGestures { offset ->
                        if (data.isNotEmpty() && size.width > 0) {
                            val slotW = size.width.toFloat() / data.size
                            selectedIdx = (offset.x / slotW).toInt().coerceIn(0, data.lastIndex)
                        }
                    }
                },
        ) {
            val padY = 14.dp.toPx()
            val plotH = (size.height - padY * 2).coerceAtLeast(1f)
            val slotW = size.width / data.size
            val barW = (slotW * 0.48f).coerceIn(8.dp.toPx(), 36.dp.toPx())
            val cornerPx = 4.dp.toPx()

            drawLine(
                color = colors.border,
                start = Offset(0f, padY + plotH),
                end = Offset(size.width, padY + plotH),
                strokeWidth = 1.dp.toPx(),
            )

            val linePoints = mutableListOf<Offset>()
            data.forEachIndexed { idx, pt ->
                val frac = (abs(pt.value) / maxPrimary).toFloat().coerceIn(0.02f, 1f)
                val barH = plotH * frac
                val centerX = idx * slotW + slotW / 2f
                val left = centerX - barW / 2f
                val top = padY + (plotH - barH)
                drawRoundRect(
                    color = colors.chart2,
                    topLeft = Offset(left, top),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                )

                val sec = pt.secondary
                if (sec != null) {
                    val secFrac = (sec / maxSecondary).toFloat().coerceIn(0f, 1f)
                    linePoints.add(Offset(centerX, padY + plotH * (1f - secFrac)))
                }
            }

            if (linePoints.size >= 2) {
                val path = Path().apply {
                    moveTo(linePoints.first().x, linePoints.first().y)
                    for (i in 1 until linePoints.size) {
                        lineTo(linePoints[i].x, linePoints[i].y)
                    }
                }
                drawPath(
                    path = path,
                    color = colors.chart4,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            linePoints.forEach { pt ->
                drawCircle(color = colors.bgCard, radius = 4.5.dp.toPx(), center = pt)
                drawCircle(color = colors.chart4, radius = 3.dp.toPx(), center = pt)
                if (!isDark && colors.chart4 == colors.chart6) {
                    drawCircle(
                        color = colors.borderControl,
                        radius = 3.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }
        AxisLabelsRow(labels = data.map { it.label })
    }
}

@Composable
private fun DonutChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    val total = max(data.sumOf { max(it.value, 0.0) }, 1.0)
    val palette = categoricalPalette(colors)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space3),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(164.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val strokeW = size.minDimension * 0.19f
                val inset = strokeW / 2f + 2.dp.toPx()
                val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                val topLeft = Offset(inset, inset)
                var startAngle = -90f
                val gapDeg = if (data.size > 1) 2f else 0f

                data.forEachIndexed { idx, pt ->
                    val sweep = ((max(pt.value, 0.0) / total) * 360.0).toFloat()
                    val effectiveSweep = (sweep - gapDeg).coerceAtLeast(1f)
                    val sliceColor = palette[idx % palette.size]
                    drawArc(
                        color = sliceColor,
                        startAngle = startAngle,
                        sweepAngle = effectiveSweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Butt),
                    )
                    if (needsLightOutline(sliceColor, colors, isDark)) {
                        drawArc(
                            color = colors.borderControl,
                            startAngle = startAngle,
                            sweepAngle = effectiveSweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    }
                    startAngle += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ToneText(
                    text = formatCompactNumber(total),
                    color = colors.ink,
                    style = ToneTheme.typography.xl.tabularNums(),
                )
                ToneText(
                    text = "总计",
                    color = colors.inkMuted,
                    style = ToneTheme.typography.xs,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
        ) {
            data.forEachIndexed { idx, pt ->
                val sliceColor = palette[idx % palette.size]
                val pct = max(pt.value, 0.0) / total
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LegendSwatch(
                        label = pt.label,
                        color = sliceColor,
                        outline = needsLightOutline(sliceColor, colors, isDark),
                    )
                    ToneText(
                        text = "${formatCompactNumber(pt.value)} (${formatPercent(pct)})",
                        color = colors.inkSecondary,
                        style = ToneTheme.typography.xs.tabularNums(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FunnelChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    val topValue = max(data.firstOrNull()?.value ?: 1.0, 1.0)
    val palette = categoricalPalette(colors)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height((data.size * 38).coerceAtLeast(110).dp),
        ) {
            val rowGap = 6.dp.toPx()
            val rowH = ((size.height - rowGap * (data.size - 1)) / data.size).coerceAtLeast(14.dp.toPx())
            val centerX = size.width / 2f

            data.forEachIndexed { idx, pt ->
                val topFrac = (max(pt.value, 0.0) / topValue).toFloat().coerceIn(0.16f, 1f)
                val nextVal = data.getOrNull(idx + 1)?.value ?: (pt.value * 0.78)
                val botFrac = (max(nextVal, 0.0) / topValue).toFloat().coerceIn(0.14f, topFrac)
                val topHalf = (size.width * topFrac) / 2f
                val botHalf = (size.width * botFrac) / 2f
                val yTop = idx * (rowH + rowGap)
                val yBot = yTop + rowH

                val trapPath = Path().apply {
                    moveTo(centerX - topHalf, yTop)
                    lineTo(centerX + topHalf, yTop)
                    lineTo(centerX + botHalf, yBot)
                    lineTo(centerX - botHalf, yBot)
                    close()
                }
                val fill = palette[idx % palette.size]
                drawPath(path = trapPath, color = fill)
                if (needsLightOutline(fill, colors, isDark)) {
                    drawPath(
                        path = trapPath,
                        color = colors.borderControl,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1)) {
            data.forEachIndexed { idx, pt ->
                val fill = palette[idx % palette.size]
                val conv = max(pt.value, 0.0) / topValue
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LegendSwatch(
                        label = pt.label,
                        color = fill,
                        outline = needsLightOutline(fill, colors, isDark),
                    )
                    ToneText(
                        text = "${formatCompactNumber(pt.value)} · ${formatPercent(conv)}",
                        color = colors.inkSecondary,
                        style = ToneTheme.typography.xs.tabularNums(),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeatmapChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
) {
    var selectedIdx by remember(data) { mutableIntStateOf(data.lastIndex.coerceAtLeast(0)) }
    val selected = data.getOrNull(selectedIdx)
    val minVal = data.minOf { it.value }
    val maxVal = max(data.maxOf { it.value }, minVal + 1.0)
    val seqColors = sequentialPalette(colors)

    Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2)) {
        if (selected != null) {
            SelectedDatumReadout(label = selected.label, value = formatCompactNumber(selected.value))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
        ) {
            data.forEachIndexed { idx, pt ->
                val norm = ((pt.value - minVal) / (maxVal - minVal)).coerceIn(0.0, 1.0)
                val bucket = (norm * (seqColors.lastIndex)).roundToInt().coerceIn(0, seqColors.lastIndex)
                val tileColor = seqColors[bucket]
                val isSelected = idx == selectedIdx
                Column(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(ToneTheme.shapes.sm)
                        .clickable { selectedIdx = idx }
                        .padding(ToneTheme.spacing.space1),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(ToneTheme.shapes.sm)
                            .background(tileColor, ToneTheme.shapes.sm)
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) colors.ink else colors.border,
                                shape = ToneTheme.shapes.sm,
                            ),
                    )
                    ToneText(
                        text = pt.label.takeLast(5),
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs.tabularNums(),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun MatrixHeatmapChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
) {
    val rows = remember(data) { data.map { it.row ?: it.label.substringBefore("·").trim() }.distinct() }
    val cols = remember(data) { data.map { it.col ?: it.label.substringAfter("·", it.label).trim() }.distinct() }
    val cellMap = remember(data) {
        data.associateBy {
            (it.row ?: it.label.substringBefore("·").trim()) to
                (it.col ?: it.label.substringAfter("·", it.label).trim())
        }
    }
    val minVal = data.minOf { it.value }
    val maxVal = max(data.maxOf { it.value }, minVal + 1.0)
    val seqColors = sequentialPalette(colors)
    var selectedCell by remember(data) { mutableIntStateOf(0) }
    val activePoint = data.getOrNull(selectedCell)

    Column(verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2)) {
        if (activePoint != null) {
            SelectedDatumReadout(label = activePoint.label, value = formatCompactNumber(activePoint.value))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
        ) {
            // Column headers
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
            ) {
                Spacer(modifier = Modifier.width(64.dp))
                cols.forEach { col ->
                    ToneText(
                        text = col,
                        color = colors.inkMuted,
                        style = ToneTheme.typography.xs,
                        modifier = Modifier.width(68.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            rows.forEachIndexed { rIdx, rowName ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
                ) {
                    ToneText(
                        text = rowName,
                        color = colors.inkSecondary,
                        style = ToneTheme.typography.xs,
                        modifier = Modifier.width(64.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    cols.forEachIndexed { cIdx, colName ->
                        val point = cellMap[rowName to colName]
                        val norm = if (point != null) {
                            ((point.value - minVal) / (maxVal - minVal)).coerceIn(0.0, 1.0)
                        } else {
                            0.0
                        }
                        val bucket = (norm * seqColors.lastIndex).roundToInt().coerceIn(0, seqColors.lastIndex)
                        val fill = if (point != null) seqColors[bucket] else colors.bgRecessed
                        val flatIdx = rIdx * cols.size + cIdx
                        Box(
                            modifier = Modifier
                                .size(width = 68.dp, height = 48.dp)
                                .clip(ToneTheme.shapes.sm)
                                .background(fill, ToneTheme.shapes.sm)
                                .border(1.dp, colors.border, ToneTheme.shapes.sm)
                                .clickable {
                                    val found = data.indexOfFirst { it == point }
                                    if (found >= 0) selectedCell = found else selectedCell = flatIdx.coerceIn(0, data.lastIndex)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ToneText(
                                text = point?.let { formatCompactNumber(it.value) } ?: "—",
                                color = if (bucket >= 3) colors.inkOnDanger else colors.ink,
                                style = ToneTheme.typography.xs.tabularNums(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadialGaugeChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    val primary = data.first()
    val total = data.sumOf { max(it.value, 0.0) }
    val ratio = when {
        total > 0.0 && data.size >= 2 -> (max(primary.value, 0.0) / total).coerceIn(0.0, 1.0)
        primary.value <= 1.0 -> max(primary.value, 0.0).coerceIn(0.0, 1.0)
        else -> (primary.value / 100.0).coerceIn(0.0, 1.0)
    }
    val gaugeColor = when {
        ratio >= 0.85 -> colors.chartDivNeg
        ratio >= 0.65 -> colors.chart6
        else -> colors.chartDivPos
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2),
    ) {
        Box(
            modifier = Modifier.size(168.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val strokeW = 14.dp.toPx()
                val inset = strokeW / 2f + 4.dp.toPx()
                val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                val topLeft = Offset(inset, inset)
                val startAngle = 135f
                val totalSweep = 270f

                drawArc(
                    color = colors.chartDivMid,
                    startAngle = startAngle,
                    sweepAngle = totalSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
                drawArc(
                    color = gaugeColor,
                    startAngle = startAngle,
                    sweepAngle = (totalSweep * ratio).toFloat(),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
                if (needsLightOutline(gaugeColor, colors, isDark)) {
                    drawArc(
                        color = colors.borderControl,
                        startAngle = startAngle,
                        sweepAngle = (totalSweep * ratio).toFloat(),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ToneText(
                    text = formatPercent(ratio),
                    color = colors.ink,
                    style = ToneTheme.typography.display2xl.tabularNums(),
                )
                ToneText(
                    text = primary.label,
                    color = colors.inkMuted,
                    style = ToneTheme.typography.xs,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BreakdownBarChart(
    data: List<ToneIrChartPoint>,
    colors: ToneColorPalette,
    isDark: Boolean,
) {
    val total = max(data.sumOf { max(it.value, 0.0) }, 1.0)
    val palette = categoricalPalette(colors)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space3),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp),
        ) {
            val gapPx = 2.dp.toPx()
            val totalGap = gapPx * (data.size - 1).coerceAtLeast(0)
            val usableW = (size.width - totalGap).coerceAtLeast(1f)
            val barH = 10.dp.toPx()
            val topY = (size.height - barH) / 2f
            val pillCorner = CornerRadius(barH / 2f, barH / 2f)
            var x = 0f

            data.forEachIndexed { idx, pt ->
                val segW = (usableW * (max(pt.value, 0.0) / total).toFloat()).coerceAtLeast(4.dp.toPx())
                val fill = palette[idx % palette.size]
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(x, topY),
                    size = Size(min(segW, size.width - x).coerceAtLeast(0f), barH),
                    cornerRadius = pillCorner,
                )
                if (needsLightOutline(fill, colors, isDark)) {
                    drawRoundRect(
                        color = colors.borderControl,
                        topLeft = Offset(x, topY),
                        size = Size(min(segW, size.width - x).coerceAtLeast(0f), barH),
                        cornerRadius = pillCorner,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                x += segW + gapPx
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space4),
            verticalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
        ) {
            data.forEachIndexed { idx, pt ->
                val fill = palette[idx % palette.size]
                val pct = max(pt.value, 0.0) / total
                LegendSwatch(
                    label = "${pt.label} ${formatPercent(pct)}",
                    color = fill,
                    outline = needsLightOutline(fill, colors, isDark),
                    tabular = true,
                )
            }
        }
    }
}

@Composable
private fun SelectedDatumReadout(
    label: String,
    value: String,
) {
    val colors = ToneTheme.colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToneText(
            text = label,
            color = colors.inkMuted,
            style = ToneTheme.typography.xs,
        )
        ToneText(
            text = value,
            color = colors.ink,
            style = ToneTheme.typography.sm.tabularNums(),
        )
    }
}

@Composable
private fun AxisLabelsRow(labels: List<String>) {
    val colors = ToneTheme.colors
    val sampled = if (labels.size <= 5) {
        labels
    } else {
        listOf(labels.first(), labels[labels.size / 2], labels.last())
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        sampled.forEach { label ->
            ToneText(
                text = label,
                color = colors.inkFaint,
                style = ToneTheme.typography.xs.tabularNums(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LegendSwatch(
    label: String,
    color: Color,
    outline: Boolean,
    tabular: Boolean = false,
) {
    val colors = ToneTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ToneTheme.spacing.space1_5),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(ToneTheme.shapes.pill)
                .background(color, ToneTheme.shapes.pill)
                .then(
                    if (outline) {
                        Modifier.border(1.dp, colors.borderControl, ToneTheme.shapes.pill)
                    } else {
                        Modifier
                    },
                ),
        )
        ToneText(
            text = label,
            color = colors.inkSecondary,
            style = if (tabular) ToneTheme.typography.xs.tabularNums() else ToneTheme.typography.xs,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun categoricalPalette(colors: ToneColorPalette): List<Color> = listOf(
    colors.chart1,
    colors.chart2,
    colors.chart3,
    colors.chart4,
    colors.chart5,
    colors.chart6,
    colors.chart7,
    colors.chart8,
)

private fun sequentialPalette(colors: ToneColorPalette): List<Color> = listOf(
    colors.chartSeq1,
    colors.chartSeq2,
    colors.chartSeq3,
    colors.chartSeq4,
    colors.chartSeq5,
)

private fun needsLightOutline(
    color: Color,
    colors: ToneColorPalette,
    isDark: Boolean,
): Boolean = !isDark && color == colors.chart6

private fun formatCompactNumber(value: Double): String {
    val absVal = abs(value)
    return when {
        absVal >= 1_000_000.0 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        absVal >= 10_000.0 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        value == value.toLong().toDouble() -> value.toLong().toString()
        else -> String.format(Locale.US, "%.1f", value)
    }
}

private fun formatPercent(ratio: Double): String =
    String.format(Locale.US, "%.0f%%", (ratio * 100.0).coerceIn(0.0, 100.0))

private fun buildChartSemanticsSummary(
    title: String?,
    kind: ToneIrChartKind,
    data: List<ToneIrChartPoint>,
): String {
    val heading = title?.takeIf { it.isNotBlank() } ?: kind.wireName
    val maxPoint = data.maxByOrNull { it.value }
    val minPoint = data.minByOrNull { it.value }
    return buildString {
        append(heading)
        append(", ")
        append(kind.wireName)
        append(", ")
        append(data.size)
        append(" points")
        if (maxPoint != null && minPoint != null) {
            append(", range ")
            append(formatCompactNumber(minPoint.value))
            append(" to ")
            append(formatCompactNumber(maxPoint.value))
        }
    }
}
