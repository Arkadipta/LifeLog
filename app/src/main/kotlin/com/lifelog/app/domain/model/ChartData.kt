package com.lifelog.app.domain.model

import kotlinx.serialization.Serializable

/**
 * The time unit a chart's buckets cover. Stored charts name these constants
 * ([ChartConfig.bucketUnit]), so they must not be renamed.
 */
@Serializable
enum class BucketUnit {
    HOUR,
    DAY,
    WEEK,
    DAYS_30,
    CALENDAR_MONTH,

    /** Equal shares of a very long history; [AggregationInfo.bucketMillis] says how long each is. */
    EVEN
}

/**
 * What was done to the entries to produce a chart. The processor reports it and
 * the UI only words it ([com.lifelog.app.domain.ChartCaptions]), so a caption
 * cannot drift from what is drawn.
 */
data class AggregationInfo(
    /** True when entries were combined into buckets, days or categories. */
    val grouped: Boolean,
    /** Null for pie charts, and for a history logged at a single instant. */
    val unit: BucketUnit?,
    /** Nominal bucket length; null when there is none (no [unit], or calendar months). */
    val bucketMillis: Long?,
    val strategy: AggregationStrategy?,
    /** Entries with a plotted value inside the window. */
    val entryCount: Int,
    /** Points drawn in the largest series (days for a heatmap, slices for a pie). */
    val pointCount: Int
)

sealed class ChartData {

    data class Cartesian(
        val type: ChartType,
        val series: List<Series>,
        /** Bucket midpoints, which label the x-axis. */
        val bucketTimestamps: List<Long>,
        /** Bucket boundaries, oldest first: bucket i covers `[i, i + 1)`, so one more than the buckets. */
        val bucketEdges: List<Long>,
        val aggregation: AggregationInfo,
        /** Non-null when the window ends at the latest entry instead of now. */
        val anchoredEndMs: Long? = null
    ) : ChartData() {
        /** colorArgb == null means "use the event accent color" */
        data class Series(
            val fieldName: String,
            val colorArgb: Int?,
            val points: List<Point>,
            val unit: String = ""
        )
        data class Point(
            val bucketIndex: Int,
            val value: Double,
            /** Entries of this series combined into [value]. */
            val entryCount: Int
        )
    }

    data class Pie(
        val slices: List<Slice>,
        val aggregation: AggregationInfo,
        /** Name of the field whose options are the slices. */
        val groupFieldName: String,
        /** Non-null when the window ends at the latest entry instead of now. */
        val anchoredEndMs: Long? = null,
        /** Unit of the summed numeric field, shown with the donut total. */
        val unit: String = ""
    ) : ChartData() {
        data class Slice(val label: String, val value: Double, val colorArgb: Int)
    }

    /**
     * GitHub-style contribution heatmap. Entries are aggregated into one value
     * per calendar day, then laid out into week columns (GitHub layout: each
     * column is a week, each row a day of the week). The grid is built here so
     * the renderer stays presentation-only; cell color is derived at draw time
     * from [minValue]/[maxValue]/[diverging] against the Material 3 palette.
     */
    data class Heatmap(
        /** Week columns, oldest first. Each holds exactly 7 day slots (row 0 = first weekday). */
        val columns: List<Week>,
        /** Month names to print above the grid, keyed by the column they start over. */
        val monthLabels: List<MonthLabel>,
        /** Day-of-week label for each of the 7 rows (e.g. "Mon"), in row order. */
        val weekdayLabels: List<String>,
        val minValue: Double,
        val maxValue: Double,
        /** True when any day aggregates to a negative value → use a diverging scale. */
        val diverging: Boolean,
        /** Number of days that actually have data, for accessibility/summary. */
        val daysWithData: Int,
        val aggregation: AggregationInfo,
        /** True for a Yes/No field, plotted as Yes = 1 and No = 0. */
        val isBoolean: Boolean,
        val unit: String = "",
        val fieldName: String = "",
        /** Non-null when the window ends at the latest entry instead of now. */
        val anchoredEndMs: Long? = null
    ) : ChartData() {
        /** One week column. A null slot is padding outside the grid range (e.g. future days). */
        data class Week(val days: List<Day?>)

        /**
         * A single day cell. [value] is null when no entry exists that day (a
         * "missing" cell, rendered neutrally and distinctly from a zero value).
         */
        data class Day(
            val dateMs: Long,
            val value: Double?,
            val entryCount: Int
        )

        data class MonthLabel(val columnIndex: Int, val label: String)
    }

    data object Empty : ChartData()
    data object InsufficientData : ChartData()

    /**
     * The chart's configuration references a field that no longer fits its role —
     * e.g. a plotted field whose type was changed away from Number, or a pie
     * group-by field that is no longer a choice/multi-select. The card stays
     * visible so the user can edit or delete the now-unusable chart.
     */
    data object StaleConfig : ChartData()
}
