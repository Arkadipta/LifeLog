package com.lifelog.app.ui.events.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lifelog.app.domain.ChartTickGenerator
import com.lifelog.app.domain.LineChartAxisScale
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.model.ChartType
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.point
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.core.cartesian.Zoom
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.compose.common.fill
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.columnSeries
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.patrykandpatrick.vico.core.cartesian.layer.ColumnCartesianLayer
import com.patrykandpatrick.vico.core.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.core.common.data.ExtraStore
import com.patrykandpatrick.vico.core.common.shape.CorneredShape
import com.patrykandpatrick.vico.core.common.shape.Shape
import java.util.Locale
import kotlin.math.roundToInt

/** A series with more points than this is drawn as a bare line: its markers would run together. */
private const val RAW_POINT_MARKER_LIMIT = 60

/**
 * The most buckets automatic grouping makes. The chart is scaled to fit its card,
 * and with Vico's default gaps (32 dp between buckets, 8 dp inside one) bars get a
 * sixth of the width: past this many, a hairline. Denser charts close the gaps,
 * and draw plain rectangles: 120 rounded bars made dragging the marker slower.
 */
private const val MAX_AUTOMATIC_BUCKETS = 27

@Composable
fun CartesianChartContent(data: ChartData.Cartesian, eventAccentColor: Color, modifier: Modifier = Modifier) {
    val modelProducer = remember { CartesianChartModelProducer() }

    LaunchedEffect(data) {
        modelProducer.runTransaction {
            when (data.type) {
                ChartType.BAR -> columnSeries {
                    data.series.forEach { s ->
                        series(s.points.map { it.bucketIndex }, s.points.map { it.value })
                    }
                }
                else -> lineSeries {
                    data.series.forEach { s ->
                        series(s.points.map { it.bucketIndex }, s.points.map { it.value })
                    }
                }
            }
        }
    }

    val onSurface = MaterialTheme.colorScheme.onSurface
    val outlineColor = MaterialTheme.colorScheme.outline
    val guidelineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    val axisLabel = rememberTextComponent(color = onSurface)
    val axisLine = rememberLineComponent(color = outlineColor, thickness = 1.dp)
    val axisTick = rememberLineComponent(color = outlineColor, thickness = 1.dp)
    val guideline = rememberLineComponent(color = guidelineColor, thickness = 0.5.dp)

    val seriesColors = resolveSeriesColors(data.series, eventAccentColor)
    val bucketCount = data.bucketTimestamps.size
    val denseBars = bucketCount > MAX_AUTOMATIC_BUCKETS
    // Line charts fit the y-axis to the data (across all series) so variation
    // is visible; bar charts keep auto scaling, which anchors them at zero.
    val yScale = remember(data) {
        if (data.type == ChartType.BAR) null
        else {
            val values = data.series.flatMap { s -> s.points.map { it.value } }
            val lo = values.minOrNull()
            val hi = values.maxOrNull()
            if (lo == null || hi == null) null else LineChartAxisScale.compute(lo, hi)
        }
    }
    // The x-range always spans every bucket in the selected window, so the
    // axis stays meaningful even when only a few buckets contain data.
    val rangeProvider = remember(bucketCount, yScale) { fullSpanRangeProvider(bucketCount, yScale) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxTicks = (maxWidth / 56.dp).toInt().coerceIn(3, 6)
        val ticks = remember(data.bucketTimestamps, maxTicks) {
            ChartTickGenerator.generate(data.bucketTimestamps, maxTicks)
        }
        val tickValues = remember(ticks) { ticks.map { it.bucketIndex.toDouble() } }
        val tickLabels = remember(ticks) { ticks.associate { it.bucketIndex to it.label } }

        val layer = when (data.type) {
            ChartType.BAR -> rememberColumnCartesianLayer(
                columnProvider = ColumnCartesianLayer.ColumnProvider.series(
                    seriesColors.map { color ->
                        rememberLineComponent(
                            color = color,
                            thickness = columnThickness(bucketCount, data.series.size),
                            shape = if (denseBars) Shape.Rectangle else CorneredShape.rounded(25)
                        )
                    }
                ),
                columnCollectionSpacing = if (denseBars) 3.dp else 32.dp,
                mergeMode = remember(denseBars) {
                    { ColumnCartesianLayer.MergeMode.Grouped(columnSpacingDp = if (denseBars) 1f else 8f) }
                },
                rangeProvider = rangeProvider
            )
            else -> rememberLineCartesianLayer(
                lineProvider = LineCartesianLayer.LineProvider.series(
                    seriesColors.mapIndexed { i, color ->
                        LineCartesianLayer.rememberLine(
                            fill = LineCartesianLayer.LineFill.single(fill(color)),
                            pointProvider = if (data.series[i].points.size > RAW_POINT_MARKER_LIMIT) null
                            else LineCartesianLayer.PointProvider.single(
                                LineCartesianLayer.point(
                                    rememberShapeComponent(color = color, shape = CorneredShape.rounded(50)),
                                    4.dp
                                )
                            )
                        )
                    }
                ),
                rangeProvider = rangeProvider
            )
        }

        CartesianChartHost(
            chart = rememberCartesianChart(
                layer,
                startAxis = VerticalAxis.rememberStart(
                    label = axisLabel, line = axisLine, tick = axisTick, guideline = guideline,
                    itemPlacer = if (yScale != null) {
                        remember(yScale.ticks) { ExplicitYTickItemPlacer(yScale.ticks) }
                    } else {
                        RobustCountItemPlacer
                    },
                    valueFormatter = if (yScale != null) {
                        remember(yScale.decimals) {
                            CartesianValueFormatter { _, value, _ ->
                                String.format(Locale.US, "%.${yScale.decimals}f", value)
                            }
                        }
                    } else {
                        CartesianValueFormatter.decimal()
                    }
                ),
                bottomAxis = HorizontalAxis.rememberBottom(
                    label = axisLabel, line = axisLine, tick = axisTick, guideline = null,
                    itemPlacer = remember(tickValues) { ExplicitTickItemPlacer(tickValues) },
                    valueFormatter = { _, value, _ -> tickLabels[value.roundToInt()] ?: "" }
                ),
                marker = rememberChartMarker(data, seriesColors)
            ),
            modelProducer = modelProducer,
            // Scroll stays enabled with zoom pinned to Content: the chart then
            // has zero scrollable extent, so horizontal drags bubble up to the
            // carousel instead of being claimed by Vico's marker scrubber,
            // while tap-and-hold still shows the marker.
            scrollState = rememberVicoScrollState(scrollEnabled = true),
            zoomState = rememberVicoZoomState(
                zoomEnabled = false,
                initialZoom = Zoom.Content,
                minZoom = Zoom.Content,
                maxZoom = Zoom.Content
            ),
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Bars thin out as buckets multiply so dense windows never overlap. */
private fun columnThickness(bucketCount: Int, seriesCount: Int): Dp {
    val perBucket = when {
        bucketCount <= 8 -> 20.dp
        bucketCount <= 16 -> 12.dp
        else -> 6.dp
    }
    return (perBucket / seriesCount.coerceAtLeast(1)).coerceAtLeast(3.dp)
}

/**
 * Fixed x-range covering all buckets. When [yScale] is non-null (line charts),
 * the y-range is fit to the data; otherwise (bar charts) it stays on Vico's auto
 * scaling, which anchors the axis at zero.
 */
private fun fullSpanRangeProvider(
    bucketCount: Int,
    yScale: LineChartAxisScale.Scale?,
): CartesianLayerRangeProvider =
    object : CartesianLayerRangeProvider {
        private val autoY = CartesianLayerRangeProvider.auto()
        private val padHalf = bucketCount <= 1

        override fun getMinX(minX: Double, maxX: Double, extraStore: ExtraStore) =
            if (padHalf) -0.5 else 0.0

        override fun getMaxX(minX: Double, maxX: Double, extraStore: ExtraStore) =
            if (padHalf) 0.5 else (bucketCount - 1).toDouble()

        override fun getMinY(minY: Double, maxY: Double, extraStore: ExtraStore) =
            yScale?.min ?: autoY.getMinY(minY, maxY, extraStore)

        override fun getMaxY(minY: Double, maxY: Double, extraStore: ExtraStore) =
            yScale?.max ?: autoY.getMaxY(minY, maxY, extraStore)
    }
