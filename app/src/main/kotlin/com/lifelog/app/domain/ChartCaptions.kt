package com.lifelog.app.domain

import com.lifelog.app.domain.model.AggregationInfo
import com.lifelog.app.domain.model.AggregationStrategy
import com.lifelog.app.domain.model.BucketUnit
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.model.ChartType
import com.lifelog.app.domain.model.TimeRange
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Words what [ChartDataProcessor] did to the entries behind a chart: the card's
 * caption, the inspect marker's first line, and the chart editor's explanation.
 */
object ChartCaptions {

    private const val MS_PER_DAY = 86_400_000L

    /** How the chart's data was grouped and combined; null when nothing is drawn. */
    fun caption(data: ChartData): String? = when (data) {
        is ChartData.Cartesian -> groupedCaption(data.aggregation)
        is ChartData.Heatmap ->
            groupedCaption(data.aggregation) + if (data.isBoolean) " (Yes = 1)" else ""
        is ChartData.Pie -> "Total by ${data.groupFieldName}"
        ChartData.Empty, ChartData.InsufficientData, ChartData.StaleConfig -> null
    }

    private fun groupedCaption(info: AggregationInfo): String {
        val bucket = when (info.unit) {
            BucketUnit.HOUR -> "Hourly"
            BucketUnit.DAY -> "Daily"
            BucketUnit.WEEK -> "Weekly"
            BucketUnit.DAYS_30 -> "30-day"
            BucketUnit.CALENDAR_MONTH -> "Monthly"
            BucketUnit.EVEN -> {
                val days = (info.bucketMillis ?: 0L).toDouble() / MS_PER_DAY
                "≈${days.roundToLong()}-day"
            }
            null -> "All entries ·"
        }
        val strategy = info.strategy?.displayName?.lowercase(Locale.ROOT).orEmpty()
        return "$bucket $strategy".trim()
    }

    /**
     * What the bucket `[startMs, endMs)` covers.
     *
     * The *All* range starts its buckets at the oldest entry rather than at
     * midnight, so a "day" there can touch two dates; it is then named by both.
     * The year is spelled out where the chart may show the same dates twice.
     */
    fun bucketLabel(
        unit: BucketUnit?,
        startMs: Long,
        endMs: Long,
        locale: Locale = Locale.getDefault()
    ): String {
        fun format(pattern: String, ms: Long) = SimpleDateFormat(pattern, locale).format(Date(ms))
        // The end is exclusive: a bucket ending at midnight does not cover that day.
        val lastMs = maxOf(startMs, endMs - 1)

        return when (unit) {
            null -> format("MMM d, yyyy", startMs)
            BucketUnit.HOUR -> format("MMM d, HH:mm", startMs)
            BucketUnit.CALENDAR_MONTH -> format("MMM yyyy", startMs)
            BucketUnit.DAY, BucketUnit.WEEK, BucketUnit.DAYS_30, BucketUnit.EVEN -> {
                val sameYear = format("yyyy", startMs) == format("yyyy", lastMs)
                val sameDay = sameYear && format("D", startMs) == format("D", lastMs)
                val longHistory = unit == BucketUnit.DAYS_30 || unit == BucketUnit.EVEN
                when {
                    sameDay -> format("EEE, MMM d", startMs)
                    !sameYear -> "${format("MMM d, yyyy", startMs)} – ${format("MMM d, yyyy", lastMs)}"
                    longHistory -> "${format("MMM d", startMs)} – ${format("MMM d, yyyy", lastMs)}"
                    else -> "${format("MMM d", startMs)} – ${format("MMM d", lastMs)}"
                }
            }
        }
    }

    /**
     * "5 entries" for a bucket whose series combined [counts] entries each, or
     * "2–5 entries" when they differ (not every entry fills every field). Null
     * when no value combines more than one.
     */
    fun entryCountLabel(counts: List<Int>): String? {
        val most = counts.maxOrNull() ?: return null
        val fewest = counts.min()
        return when {
            most <= 1 -> null
            fewest == most -> "$most entries"
            else -> "$fewest–$most entries"
        }
    }

    /** One sentence on what a chart with these settings does to its entries. */
    fun editorExplanation(
        type: ChartType,
        range: TimeRange,
        strategy: AggregationStrategy
    ): String {
        val combined = when (strategy) {
            AggregationStrategy.MEAN -> "average"
            AggregationStrategy.SUM -> "sum"
            AggregationStrategy.MIN -> "minimum"
            AggregationStrategy.MAX -> "maximum"
            AggregationStrategy.MEDIAN -> "median"
            AggregationStrategy.LATEST -> "latest value"
        }
        val mark = when (type) {
            ChartType.HEATMAP -> return "Each day shows the $combined of that day's entries."
            ChartType.PIE -> return "Each slice is the total of the number field for that category."
            ChartType.LINE -> "point"
            ChartType.BAR -> "bar"
        }
        val grouping = when (ChartDataProcessor.bucketUnitFor(range)) {
            BucketUnit.HOUR -> "into hourly buckets for this range"
            BucketUnit.DAY -> "into daily buckets for this range"
            BucketUnit.WEEK -> "into weekly buckets for this range"
            BucketUnit.CALENDAR_MONTH -> "into monthly buckets for this range"
            BucketUnit.DAYS_30, BucketUnit.EVEN, null ->
                "by a bucket size that depends on how much history there is"
        }
        return "Entries are grouped $grouping; each $mark is the $combined of its bucket."
    }
}
