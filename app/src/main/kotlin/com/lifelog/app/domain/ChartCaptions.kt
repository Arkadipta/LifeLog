package com.lifelog.app.domain

import com.lifelog.app.domain.model.AggregationInfo
import com.lifelog.app.domain.model.AggregationStrategy
import com.lifelog.app.domain.model.BucketUnit
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.model.ChartType
import com.lifelog.app.domain.model.TimeRange
import java.text.SimpleDateFormat
import java.util.Calendar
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
     * The year is spelled out where the chart may show the same dates twice:
     * always for the units only long histories get, and [withYear] for the rest.
     */
    fun bucketLabel(
        unit: BucketUnit?,
        startMs: Long,
        endMs: Long,
        locale: Locale = Locale.getDefault(),
        withYear: Boolean = false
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
                val longHistory =
                    withYear || unit == BucketUnit.DAYS_30 || unit == BucketUnit.EVEN
                when {
                    sameDay && withYear -> format("EEE, MMM d, yyyy", startMs)
                    sameDay -> format("EEE, MMM d", startMs)
                    !sameYear -> "${format("MMM d, yyyy", startMs)} – ${format("MMM d, yyyy", lastMs)}"
                    longHistory -> "${format("MMM d", startMs)} – ${format("MMM d, yyyy", lastMs)}"
                    else -> "${format("MMM d", startMs)} – ${format("MMM d", lastMs)}"
                }
            }
        }
    }

    /** True when buckets bounded by [edges] run past a year, so a date alone names two of them. */
    fun spansOverAYear(edges: List<Long>): Boolean {
        val oneYearOn = Calendar.getInstance().apply {
            timeInMillis = edges.first()
            add(Calendar.YEAR, 1)
        }.timeInMillis
        return edges.last() > oneYearOn
    }

    /** What a "Group by" choice is called; null is the automatic one. */
    fun bucketUnitName(unit: BucketUnit?): String = when (unit) {
        null -> "Automatic"
        BucketUnit.HOUR -> "Hour"
        BucketUnit.DAY -> "Day"
        BucketUnit.WEEK -> "Week"
        BucketUnit.CALENDAR_MONTH -> "Month"
        // Never offered as a choice.
        BucketUnit.DAYS_30 -> "30 days"
        BucketUnit.EVEN -> "Even"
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

    /**
     * One sentence on what a chart with these settings does to its entries.
     * [bucketUnit] is the chosen bucket size, null for the automatic one.
     */
    fun editorExplanation(
        type: ChartType,
        range: TimeRange,
        strategy: AggregationStrategy,
        bucketUnit: BucketUnit? = null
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
        val size = when (bucketUnit ?: ChartDataProcessor.bucketUnitFor(range)) {
            BucketUnit.HOUR -> "hourly"
            BucketUnit.DAY -> "daily"
            BucketUnit.WEEK -> "weekly"
            BucketUnit.CALENDAR_MONTH -> "monthly"
            BucketUnit.DAYS_30, BucketUnit.EVEN, null -> null
        }
        val grouping = when {
            size == null -> "by a bucket size that depends on how much history there is"
            bucketUnit == null -> "into $size buckets for this range"
            // Only here can a chosen unit run into the bucket ceiling.
            range == TimeRange.ALL -> "into $size buckets, or longer ones if there is too much history"
            else -> "into $size buckets"
        }
        return "Entries are grouped $grouping; each $mark is the $combined of its bucket."
    }
}
