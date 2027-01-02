package com.lifelog.app.domain

import com.lifelog.app.domain.model.AggregationInfo
import com.lifelog.app.domain.model.AggregationStrategy
import com.lifelog.app.domain.model.BucketUnit
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.model.ChartType
import com.lifelog.app.domain.model.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.Locale

/** Wording of the chart caption, marker label and editor explanation (AGG-01). */
class ChartCaptionsTest {

    private val DAY = 86_400_000L

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month, day, hour, 0, 0)
        }.timeInMillis

    private fun info(
        unit: BucketUnit?,
        strategy: AggregationStrategy = AggregationStrategy.MEAN,
        bucketMillis: Long? = null
    ) = AggregationInfo(true, unit, bucketMillis, strategy, entryCount = 1, pointCount = 1)

    private fun cartesian(info: AggregationInfo) = ChartData.Cartesian(
        type = ChartType.LINE,
        series = emptyList(),
        bucketTimestamps = emptyList(),
        bucketEdges = emptyList(),
        aggregation = info
    )

    private fun heatmap(strategy: AggregationStrategy, isBoolean: Boolean) = ChartData.Heatmap(
        columns = emptyList(),
        monthLabels = emptyList(),
        weekdayLabels = emptyList(),
        minValue = 0.0,
        maxValue = 1.0,
        diverging = false,
        daysWithData = 1,
        aggregation = info(BucketUnit.DAY, strategy),
        isBoolean = isBoolean
    )

    private fun label(unit: BucketUnit?, start: Long, end: Long) =
        ChartCaptions.bucketLabel(unit, start, end, Locale.US)

    // ── Captions ──────────────────────────────────────────────────────────────

    @Test
    fun `cartesian caption names the bucket and the strategy`() {
        fun caption(unit: BucketUnit?, strategy: AggregationStrategy) =
            ChartCaptions.caption(cartesian(info(unit, strategy)))

        assertEquals("Hourly sum", caption(BucketUnit.HOUR, AggregationStrategy.SUM))
        assertEquals("Daily max", caption(BucketUnit.DAY, AggregationStrategy.MAX))
        assertEquals("Weekly average", caption(BucketUnit.WEEK, AggregationStrategy.MEAN))
        assertEquals("30-day latest", caption(BucketUnit.DAYS_30, AggregationStrategy.LATEST))
        assertEquals("Monthly median", caption(BucketUnit.CALENDAR_MONTH, AggregationStrategy.MEDIAN))
        assertEquals("All entries · min", caption(null, AggregationStrategy.MIN))
    }

    @Test
    fun `even buckets are captioned by their rounded length in days`() {
        val length = 36 * DAY + DAY * 6 / 10
        assertEquals(
            "≈37-day average",
            ChartCaptions.caption(cartesian(info(BucketUnit.EVEN, bucketMillis = length)))
        )
    }

    @Test
    fun `heatmap caption explains yes-no values`() {
        assertEquals("Daily sum", ChartCaptions.caption(heatmap(AggregationStrategy.SUM, false)))
        assertEquals(
            "Daily average (Yes = 1)",
            ChartCaptions.caption(heatmap(AggregationStrategy.MEAN, true))
        )
    }

    @Test
    fun `pie caption names the group field`() {
        val pie = ChartData.Pie(
            slices = emptyList(),
            aggregation = info(null, AggregationStrategy.SUM),
            groupFieldName = "Meal"
        )
        assertEquals("Total by Meal", ChartCaptions.caption(pie))
    }

    @Test
    fun `charts without data have no caption`() {
        listOf(ChartData.Empty, ChartData.InsufficientData, ChartData.StaleConfig).forEach {
            assertNull(ChartCaptions.caption(it))
        }
    }

    // ── Bucket labels ─────────────────────────────────────────────────────────

    @Test
    fun `hour day and month buckets are named directly`() {
        assertEquals(
            "May 4, 14:00",
            label(BucketUnit.HOUR, at(2026, Calendar.MAY, 4, 14), at(2026, Calendar.MAY, 4, 15))
        )
        assertEquals(
            "Mon, May 4",
            label(BucketUnit.DAY, at(2026, Calendar.MAY, 4), at(2026, Calendar.MAY, 5))
        )
        assertEquals(
            "May 2026",
            label(BucketUnit.CALENDAR_MONTH, at(2026, Calendar.MAY, 1), at(2026, Calendar.JUNE, 1))
        )
    }

    @Test
    fun `multi-day buckets show the dates they cover`() {
        assertEquals(
            "May 4 – May 10",
            label(BucketUnit.WEEK, at(2026, Calendar.MAY, 4), at(2026, Calendar.MAY, 11))
        )
        assertEquals(
            "Apr 27 – May 3",
            label(BucketUnit.WEEK, at(2026, Calendar.APRIL, 27), at(2026, Calendar.MAY, 4))
        )
        assertEquals(
            "Dec 28, 2025 – Jan 3, 2026",
            label(BucketUnit.WEEK, at(2025, Calendar.DECEMBER, 28), at(2026, Calendar.JANUARY, 4))
        )
    }

    @Test
    fun `long histories name the year`() {
        val start = at(2026, Calendar.MAY, 4)
        assertEquals(
            "May 4 – Jun 2, 2026", label(BucketUnit.DAYS_30, start, at(2026, Calendar.JUNE, 3))
        )
        assertEquals(
            "May 4 – Jun 12, 2026", label(BucketUnit.EVEN, start, at(2026, Calendar.JUNE, 13))
        )
    }

    @Test
    fun `a day bucket that does not start at midnight names both dates`() {
        assertEquals(
            "May 4 – May 5",
            label(BucketUnit.DAY, at(2026, Calendar.MAY, 4, 18), at(2026, Calendar.MAY, 5, 18))
        )
    }

    @Test
    fun `a single instant is named by its date`() {
        val instant = at(2026, Calendar.MAY, 4, 14)
        assertEquals("May 4, 2026", label(null, instant, instant + 1))
    }

    @Test
    fun `entry count is stated only when a value combines several`() {
        assertNull(ChartCaptions.entryCountLabel(emptyList()))
        assertNull(ChartCaptions.entryCountLabel(listOf(1, 1)))
        assertEquals("5 entries", ChartCaptions.entryCountLabel(listOf(5)))
        assertEquals("5 entries", ChartCaptions.entryCountLabel(listOf(5, 5)))
        assertEquals("1–5 entries", ChartCaptions.entryCountLabel(listOf(5, 1)))
    }

    // ── Editor explanation ────────────────────────────────────────────────────

    @Test
    fun `editor explains line and bar settings for each range`() {
        fun explain(range: TimeRange) =
            ChartCaptions.editorExplanation(ChartType.LINE, range, AggregationStrategy.MEAN)

        mapOf(
            TimeRange.DAY to "hourly",
            TimeRange.WEEK to "daily",
            TimeRange.MONTH to "weekly",
            TimeRange.YEAR to "monthly"
        ).forEach { (range, unit) ->
            assertEquals(
                "Entries are grouped into $unit buckets for this range; " +
                    "each point is the average of its bucket.",
                explain(range)
            )
        }
        assertEquals(
            "Entries are grouped by a bucket size that depends on how much history there is; " +
                "each point is the average of its bucket.",
            explain(TimeRange.ALL)
        )
        assertEquals(
            "Entries are grouped into weekly buckets for this range; " +
                "each bar is the latest value of its bucket.",
            ChartCaptions.editorExplanation(
                ChartType.BAR, TimeRange.MONTH, AggregationStrategy.LATEST
            )
        )
    }

    @Test
    fun `editor explains heatmap and pie`() {
        assertEquals(
            "Each day shows the maximum of that day's entries.",
            ChartCaptions.editorExplanation(
                ChartType.HEATMAP, TimeRange.YEAR, AggregationStrategy.MAX
            )
        )
        assertEquals(
            "Each slice is the total of the number field for that category.",
            ChartCaptions.editorExplanation(ChartType.PIE, TimeRange.ALL, AggregationStrategy.MEAN)
        )
    }

    // ── Chosen bucket size (AGG-04) ───────────────────────────────────────────

    @Test
    fun `editor explains a chosen bucket size`() {
        fun explain(range: TimeRange, unit: BucketUnit?) = ChartCaptions.editorExplanation(
            ChartType.LINE, range, AggregationStrategy.MEAN, unit
        )

        assertEquals(
            "Entries are grouped into daily buckets; each point is the average of its bucket.",
            explain(TimeRange.MONTH, BucketUnit.DAY)
        )
        assertEquals(
            "Entries are grouped into weekly buckets, or longer ones if there is too much " +
                "history; each point is the average of its bucket.",
            explain(TimeRange.ALL, BucketUnit.WEEK)
        )
        assertEquals(
            ChartCaptions.editorExplanation(ChartType.LINE, TimeRange.YEAR, AggregationStrategy.MEAN),
            explain(TimeRange.YEAR, null)
        )
    }

    @Test
    fun `labels name the year on request`() {
        fun midnight(year: Int, month: Int, day: Int) =
            Calendar.getInstance().apply { clear(); set(year, month, day) }.timeInMillis
        val start = midnight(2026, Calendar.MAY, 4)

        assertEquals(
            "Mon, May 4, 2026",
            ChartCaptions.bucketLabel(
                BucketUnit.DAY, start, midnight(2026, Calendar.MAY, 5), Locale.US, withYear = true
            )
        )
        assertEquals(
            "May 4 – May 10, 2026",
            ChartCaptions.bucketLabel(
                BucketUnit.WEEK, start, midnight(2026, Calendar.MAY, 11), Locale.US, withYear = true
            )
        )
        assertEquals(false, ChartCaptions.spansOverAYear(listOf(start, midnight(2027, Calendar.MAY, 4))))
        assertEquals(true, ChartCaptions.spansOverAYear(listOf(start, midnight(2027, Calendar.MAY, 5))))
    }

    @Test
    fun `bucket size choices are named`() {
        val offered = listOf(null) + ChartDataProcessor.bucketUnitOptions(ChartType.LINE, TimeRange.ALL)
        assertEquals(
            listOf("Automatic", "Day", "Week", "Month"),
            offered.map(ChartCaptions::bucketUnitName)
        )
    }
}
