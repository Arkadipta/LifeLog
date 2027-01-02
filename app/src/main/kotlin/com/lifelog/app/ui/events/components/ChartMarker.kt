package com.lifelog.app.ui.events.components

import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lifelog.app.domain.ChartCaptions
import com.lifelog.app.domain.model.ChartData
import com.patrykandpatrick.vico.compose.cartesian.marker.rememberDefaultCartesianMarker
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.compose.common.dimensions
import com.patrykandpatrick.vico.core.cartesian.CartesianDrawingContext
import com.patrykandpatrick.vico.core.cartesian.marker.CartesianMarker
import com.patrykandpatrick.vico.core.cartesian.marker.CartesianMarkerValueFormatter
import com.patrykandpatrick.vico.core.cartesian.marker.DefaultCartesianMarker
import com.patrykandpatrick.vico.core.common.shape.CorneredShape
import com.patrykandpatrick.vico.core.common.shape.MarkerCorneredShape
import java.text.DecimalFormat
import kotlin.math.roundToInt

/**
 * Tap-to-inspect tooltip in the style of an M3 plain tooltip: what the bucket
 * covers and how many entries it combined on the first line, exact per-series
 * values (color-coded, with units) on the second, plus a guideline through the
 * touched bucket.
 */
@Composable
internal fun rememberChartMarker(
    data: ChartData.Cartesian,
    seriesColors: List<Color>
): CartesianMarker {
    val label = rememberTextComponent(
        color = MaterialTheme.colorScheme.inverseOnSurface,
        textSize = 11.sp,
        textAlignment = Layout.Alignment.ALIGN_CENTER,
        // Two lines, plus one for a long date range that has to wrap.
        lineCount = 3,
        padding = dimensions(horizontal = 10.dp, vertical = 5.dp),
        background = rememberShapeComponent(
            color = MaterialTheme.colorScheme.inverseSurface,
            shape = MarkerCorneredShape(CorneredShape.rounded(8f))
        )
    )
    val guideline = rememberLineComponent(
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
        thickness = 1.dp
    )
    val formatter = remember(data, seriesColors) {
        ChartMarkerValueFormatter(data, seriesColors.map { it.toArgb() })
    }
    return rememberDefaultCartesianMarker(
        label = label,
        valueFormatter = formatter,
        // AroundPoint keeps the bubble inside the plot, so no vertical space
        // is permanently reserved above the chart for it.
        labelPosition = DefaultCartesianMarker.LabelPosition.AroundPoint,
        guideline = guideline
    )
}

/**
 * Reads values straight from [ChartData] for the touched bucket: Vico's
 * grouped-column targeting passes only the nearest column, but inspection
 * should read the whole bucket across every series.
 */
private class ChartMarkerValueFormatter(
    private val data: ChartData.Cartesian,
    private val seriesColorsArgb: List<Int>
) : CartesianMarkerValueFormatter {

    private val decimalFormat = DecimalFormat("#,##0.##;−#,##0.##")

    /** Set when every series shares one unit — appended once after the values. */
    private val sharedUnit = data.series.map { it.unit }.distinct().singleOrNull()
        ?.takeIf { it.isNotBlank() }

    private val withYear = ChartCaptions.spansOverAYear(data.bucketEdges)

    override fun format(
        context: CartesianDrawingContext,
        targets: List<CartesianMarker.Target>
    ): CharSequence {
        val builder = SpannableStringBuilder()
        val bucketIndex = targets.first().x.roundToInt()

        val rows = data.series.mapIndexedNotNull { i, series ->
            val point = series.points.firstOrNull { it.bucketIndex == bucketIndex }
                ?: return@mapIndexedNotNull null
            Triple(point, seriesColorsArgb.getOrNull(i), series.unit)
        }

        val start = data.bucketEdges.getOrNull(bucketIndex)
        val end = data.bucketEdges.getOrNull(bucketIndex + 1)
        if (start != null && end != null) {
            builder.append(
                ChartCaptions.bucketLabel(data.aggregation.unit, start, end, withYear = withYear)
            )
            ChartCaptions.entryCountLabel(rows.map { (point) -> point.entryCount })
                ?.let { builder.append(" · $it") }
            builder.append("\n")
        }

        rows.forEachIndexed { i, (point, color, unit) ->
            val suffix = if (sharedUnit == null && unit.isNotBlank()) " $unit" else ""
            val text = decimalFormat.format(point.value) + suffix
            if (color != null) {
                builder.append(text, ForegroundColorSpan(color), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                builder.append(text)
            }
            if (i != rows.lastIndex) builder.append(", ")
        }
        sharedUnit?.let { builder.append(" $it") }
        return builder
    }
}
