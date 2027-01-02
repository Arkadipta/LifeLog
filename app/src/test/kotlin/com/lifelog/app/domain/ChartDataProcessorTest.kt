package com.lifelog.app.domain

import com.lifelog.app.domain.model.AggregationInfo
import com.lifelog.app.domain.model.AggregationStrategy
import com.lifelog.app.domain.model.BucketUnit
import com.lifelog.app.domain.model.ChartConfig
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.model.ChartType
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import com.lifelog.app.domain.model.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ChartDataProcessorTest {

    // ── Helpers ───────────────────────────────────────────────────────────────

    private val WEIGHT = 1L
    private val MISSING = 2L
    private val MEAL = 9L

    private val HOUR = 3_600_000L
    private val DAY = 86_400_000L

    /** Deterministic "now": local-time noon, May 20 2026. */
    private val NOW = Calendar.getInstance().apply {
        set(2026, Calendar.MAY, 20, 12, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val fields = listOf(
        EventField(id = WEIGHT, name = "Weight", type = FieldType.NUMERIC),
        EventField(id = MEAL, name = "Meal", type = FieldType.CHOICE)
    )

    private fun config(
        type: ChartType = ChartType.LINE,
        days: Int? = 7,
        fieldIds: List<Long> = listOf(WEIGHT),
        groupBy: Long? = null
    ) = ChartConfig(
        id = "c1",
        eventTypeId = 1L,
        type = type,
        numericFieldIds = fieldIds,
        groupByFieldId = groupBy,
        timeRangeDays = days
    )

    private fun entry(
        createdAt: Long,
        value: Double? = null,
        meal: String? = null
    ): EventEntry {
        val values = buildMap<Long, FieldValue> {
            value?.let { put(WEIGHT, FieldValue.Numeric(it)) }
            meal?.let { put(MEAL, FieldValue.Choice(it)) }
        }
        return EventEntry(
            id = createdAt,
            eventTypeId = 1L,
            fieldValues = values,
            createdAt = createdAt,
            updatedAt = createdAt
        )
    }

    private fun cartesian(data: ChartData): ChartData.Cartesian {
        assertTrue("expected Cartesian, was $data", data is ChartData.Cartesian)
        return data as ChartData.Cartesian
    }

    // ── Anchoring ─────────────────────────────────────────────────────────────

    @Test
    fun `recent data keeps window anchored to now`() {
        val entries = listOf(entry(NOW - DAY, 70.0), entry(NOW - 2 * DAY, 71.0))
        val data = cartesian(ChartDataProcessor.process(config(), entries, fields, NOW))

        assertNull(data.anchoredEndMs)
        assertEquals(7, data.bucketTimestamps.size)
        assertEquals(2, data.series.single().points.size)
    }

    @Test
    fun `stale data anchors window to latest entry`() {
        val latest = NOW - 10 * DAY
        val entries = listOf(entry(latest, 70.0), entry(latest - 2 * DAY, 71.0))
        val data = cartesian(ChartDataProcessor.process(config(), entries, fields, NOW))

        assertEquals(latest, data.anchoredEndMs)
        assertEquals(7, data.bucketTimestamps.size)
        // Both entries fall inside the anchored week (latest and latest-2d).
        assertEquals(2, data.series.single().points.size)
    }

    @Test
    fun `entries without chartable values do not affect anchoring`() {
        val chartable = NOW - 20 * DAY
        val entries = listOf(
            entry(NOW - 2 * DAY),          // recent but has no Weight value
            entry(chartable, 70.0)
        )
        val data = cartesian(ChartDataProcessor.process(config(), entries, fields, NOW))

        assertEquals(chartable, data.anchoredEndMs)
        assertEquals(1, data.series.single().points.size)
    }

    @Test
    fun `no chartable entries gives insufficient data`() {
        val entries = listOf(entry(NOW - DAY), entry(NOW - 2 * DAY))
        val data = ChartDataProcessor.process(config(), entries, fields, NOW)

        assertEquals(ChartData.InsufficientData, data)
    }

    // ── Stale configurations ──────────────────────────────────────────────────

    @Test
    fun `field retyped away from numeric makes the chart stale`() {
        val entries = listOf(entry(NOW - DAY, 70.0), entry(NOW - 2 * DAY, 71.0))
        val retyped = listOf(
            EventField(id = WEIGHT, name = "Weight", type = FieldType.TEXT),
            EventField(id = MEAL, name = "Meal", type = FieldType.CHOICE)
        )
        // Legacy numeric values still exist, but the field is no longer numeric —
        // staleness takes precedence over rendering the deprecated data.
        val data = ChartDataProcessor.process(config(), entries, retyped, NOW)

        assertEquals(ChartData.StaleConfig, data)
    }

    @Test
    fun `chart referencing a missing field is stale`() {
        val entries = listOf(entry(NOW - DAY, 70.0))
        val data = ChartDataProcessor.process(config(fieldIds = listOf(999L)), entries, fields, NOW)

        assertEquals(ChartData.StaleConfig, data)
    }

    @Test
    fun `pie chart with a non-categorical group field is stale`() {
        val entries = listOf(entry(NOW - DAY, 70.0, meal = "Lunch"))
        // group-by points at the numeric Weight field, not a choice/multi-select.
        val data = ChartDataProcessor.process(
            config(type = ChartType.PIE, fieldIds = listOf(WEIGHT), groupBy = WEIGHT),
            entries, fields, NOW
        )

        assertEquals(ChartData.StaleConfig, data)
    }

    @Test
    fun `valid numeric config is not stale`() {
        val entries = listOf(entry(NOW - DAY, 70.0))
        val data = ChartDataProcessor.process(config(), entries, fields, NOW)

        assertTrue("expected a rendered chart, was $data", data is ChartData.Cartesian)
    }

    @Test
    fun `year view anchors to latest entry month`() {
        val latest = Calendar.getInstance().apply {
            timeInMillis = NOW
            add(Calendar.MONTH, -14)
        }.timeInMillis
        val entries = listOf(entry(latest, 70.0))
        val data = cartesian(ChartDataProcessor.process(config(days = 365), entries, fields, NOW))

        assertEquals(latest, data.anchoredEndMs)
        assertEquals(12, data.bucketTimestamps.size)
        // The anchor month is the final bucket of the anchored year.
        assertEquals(11, data.series.single().points.single().bucketIndex)
    }

    @Test
    fun `pie anchors to latest entry`() {
        val latest = NOW - 30 * DAY
        val entries = listOf(entry(latest, 5.0, meal = "Lunch"))
        val cfg = config(type = ChartType.PIE, days = 7, groupBy = MEAL)
        val data = ChartDataProcessor.process(cfg, entries, fields, NOW)

        assertTrue(data is ChartData.Pie)
        data as ChartData.Pie
        assertEquals(latest, data.anchoredEndMs)
        assertEquals(listOf("Lunch"), data.slices.map { it.label })
    }

    @Test
    fun `pie within window is not anchored`() {
        val entries = listOf(entry(NOW - DAY, 5.0, meal = "Lunch"))
        val cfg = config(type = ChartType.PIE, days = 7, groupBy = MEAL)
        val data = ChartDataProcessor.process(cfg, entries, fields, NOW) as ChartData.Pie

        assertNull(data.anchoredEndMs)
    }

    // ── ALL-range binning ─────────────────────────────────────────────────────

    @Test
    fun `all range with single entry yields one bucket`() {
        val entries = listOf(entry(NOW - 100 * DAY, 70.0))
        val data = cartesian(ChartDataProcessor.process(config(days = null), entries, fields, NOW))

        assertNull(data.anchoredEndMs)
        assertEquals(1, data.bucketTimestamps.size)
        assertEquals(0, data.series.single().points.single().bucketIndex)
    }

    @Test
    fun `all range bins daily for short histories`() {
        val entries = (0..5).map { entry(NOW - it * DAY, 70.0 + it) }
        val data = cartesian(ChartDataProcessor.process(config(days = null), entries, fields, NOW))

        assertEquals(6, data.bucketTimestamps.size)
        assertEquals(6, data.series.single().points.size)
    }

    @Test
    fun `all range bins monthly for long histories`() {
        val entries = listOf(entry(NOW - 300 * DAY, 70.0), entry(NOW, 75.0))
        val data = cartesian(ChartDataProcessor.process(config(days = null), entries, fields, NOW))

        assertEquals(11, data.bucketTimestamps.size)
    }

    // ── Bucket fill ───────────────────────────────────────────────────────────
    // Buckets are filled by one walk over the sorted entries instead of by
    // re-filtering the whole list once per bucket (P4), so the half-open
    // boundaries, the entries no bucket covers, and unordered input all have to
    // keep behaving exactly as they did.

    @Test
    fun `an entry on a bucket boundary belongs to the later bucket`() {
        // Midnight opening the column two days before the anchor day.
        val boundary = midnight(NOW - 2 * DAY)
        val entries = listOf(entry(boundary - 1, 10.0), entry(boundary, 20.0))
        val data = cartesian(ChartDataProcessor.process(config(days = 7), entries, fields, NOW))

        val points = data.series.single().points
        assertEquals(listOf(3, 4), points.map { it.bucketIndex })
        assertEquals(10.0, points.first().value, 0.001)
        assertEquals(20.0, points.last().value, 0.001)
    }

    @Test
    fun `an entry dated past the last bucket lands in none of them`() {
        val entries = listOf(entry(NOW - DAY, 10.0), entry(NOW + 2 * DAY, 99.0))
        val data = cartesian(ChartDataProcessor.process(config(days = 7), entries, fields, NOW))

        // A future-dated entry passes the window filter but no bucket covers it:
        // it is dropped, never folded into the anchor day's column.
        val points = data.series.single().points
        assertEquals(listOf(5), points.map { it.bucketIndex })
        assertEquals(10.0, points.single().value, 0.001)
    }

    @Test
    fun `entries bucket the same whatever order they arrive in`() {
        val chronological = (6 downTo 0).map { entry(NOW - it * DAY, 10.0 + it) }
        val shuffled = listOf(3, 0, 6, 1, 5, 2, 4).map { chronological[it] }

        val sorted = cartesian(ChartDataProcessor.process(config(days = 7), chronological, fields, NOW))
        val unsorted = cartesian(ChartDataProcessor.process(config(days = 7), shuffled, fields, NOW))

        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), sorted.series.single().points.map { it.bucketIndex })
        assertEquals(sorted.series.single().points, unsorted.series.single().points)
    }

    @Test
    fun `every windowed entry lands in exactly one bucket`() {
        // Summing entries worth 1.0 each: the total comes to the entry count
        // only if no entry is dropped between buckets or counted in two.
        val summed = config().copy(aggregation = AggregationStrategy.SUM)
        val cases = mapOf<Int?, List<Long>>(
            1 to (0..5).map { NOW - it * HOUR },        // hourly buckets, today
            7 to (0..6).map { NOW - it * DAY },         // daily buckets
            30 to (0..8).map { NOW - it * 3 * DAY },    // weekly buckets
            365 to (0..10).map { NOW - it * 30 * DAY }, // monthly buckets
            null to (0..10).map { NOW - it * 30 * DAY } // ALL: span-based bins
        )
        for ((days, timestamps) in cases) {
            val entries = timestamps.map { entry(it, 1.0) }
            val data = cartesian(
                ChartDataProcessor.process(summed.copy(timeRangeDays = days), entries, fields, NOW)
            )
            val total = data.series.single().points.sumOf { it.value }
            assertEquals("timeRangeDays=$days", timestamps.size.toDouble(), total, 0.001)
        }
    }

    // ── Existing behavior kept ────────────────────────────────────────────────

    @Test
    fun `bucket values aggregate with mean by default`() {
        val entries = listOf(entry(NOW - HOUR, 10.0), entry(NOW - 2 * HOUR, 20.0))
        val data = cartesian(ChartDataProcessor.process(config(), entries, fields, NOW))

        assertEquals(15.0, data.series.single().points.single().value, 0.001)
    }

    @Test
    fun `field missing from event definition is stale`() {
        val entries = listOf(entry(NOW - DAY).copy(fieldValues = mapOf(MISSING to FieldValue.Numeric(1.0))))
        val data = ChartDataProcessor.process(config(fieldIds = listOf(MISSING)), entries, fields, NOW)

        // A config pointing at a field that no longer exists is a stale config,
        // surfaced so the user can edit/delete it (previously a silent Empty).
        assertEquals(ChartData.StaleConfig, data)
    }

    @Test
    fun `series and pie carry the field unit`() {
        val unitFields = listOf(
            EventField(id = WEIGHT, name = "Weight", type = FieldType.NUMERIC, unit = "kg"),
            EventField(id = MEAL, name = "Meal", type = FieldType.CHOICE)
        )
        val entries = listOf(entry(NOW - DAY, 70.0, meal = "Lunch"))

        val line = cartesian(ChartDataProcessor.process(config(), entries, unitFields, NOW))
        assertEquals("kg", line.series.single().unit)

        val pie = ChartDataProcessor.process(
            config(type = ChartType.PIE, groupBy = MEAL), entries, unitFields, NOW
        ) as ChartData.Pie
        assertEquals("kg", pie.unit)
    }

    @Test
    fun `show units off blanks series and pie units`() {
        val unitFields = listOf(
            EventField(id = WEIGHT, name = "Weight", type = FieldType.NUMERIC, unit = "kg"),
            EventField(id = MEAL, name = "Meal", type = FieldType.CHOICE)
        )
        val entries = listOf(entry(NOW - DAY, 70.0, meal = "Lunch"))

        val line = cartesian(
            ChartDataProcessor.process(config().copy(showUnits = false), entries, unitFields, NOW)
        )
        assertEquals("", line.series.single().unit)

        val pie = ChartDataProcessor.process(
            config(type = ChartType.PIE, groupBy = MEAL).copy(showUnits = false),
            entries, unitFields, NOW
        ) as ChartData.Pie
        assertEquals("", pie.unit)
    }

    @Test
    fun `empty entry list gives insufficient data`() {
        val data = ChartDataProcessor.process(config(), emptyList(), fields, NOW)
        assertEquals(ChartData.InsufficientData, data)
    }

    @Test
    fun `anchored timestamps cover the latest entry`() {
        val latest = NOW - 10 * DAY
        val data = cartesian(
            ChartDataProcessor.process(config(), listOf(entry(latest, 70.0)), fields, NOW)
        )
        assertNotNull(data.bucketTimestamps.find { it in (latest - DAY)..(latest + DAY) })
    }

    // ── Heatmap ────────────────────────────────────────────────────────────────

    private val HABIT = 3L

    private val heatmapFields = listOf(
        EventField(id = WEIGHT, name = "Weight", type = FieldType.NUMERIC, unit = "kg"),
        EventField(id = HABIT, name = "Exercised", type = FieldType.BOOLEAN),
        EventField(id = MEAL, name = "Meal", type = FieldType.CHOICE)
    )

    private fun heatmapConfig(
        fieldIds: List<Long> = listOf(WEIGHT),
        days: Int? = 365,
        agg: AggregationStrategy = AggregationStrategy.MEAN,
        showUnits: Boolean = true
    ) = ChartConfig(
        id = "h1",
        eventTypeId = 1L,
        type = ChartType.HEATMAP,
        numericFieldIds = fieldIds,
        timeRangeDays = days,
        aggregation = agg,
        showUnits = showUnits
    )

    private fun boolEntry(createdAt: Long, value: Boolean) = EventEntry(
        id = createdAt,
        eventTypeId = 1L,
        fieldValues = mapOf(HABIT to FieldValue.Bool(value)),
        createdAt = createdAt,
        updatedAt = createdAt
    )

    private fun heatmap(data: ChartData): ChartData.Heatmap {
        assertTrue("expected Heatmap, was $data", data is ChartData.Heatmap)
        return data as ChartData.Heatmap
    }

    private fun midnight(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun ChartData.Heatmap.dayAt(ms: Long): ChartData.Heatmap.Day? {
        val target = midnight(ms)
        return columns.flatMap { it.days }.firstOrNull { it != null && it.dateMs == target }
    }

    @Test
    fun `heatmap aggregates a day with the chosen strategy`() {
        val entries = listOf(entry(NOW, 20.0), entry(NOW - 3 * HOUR, 10.0))

        val mean = heatmap(ChartDataProcessor.process(heatmapConfig(), entries, heatmapFields, NOW))
        assertEquals(15.0, mean.dayAt(NOW)!!.value!!, 0.001)

        val sum = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(agg = AggregationStrategy.SUM), entries, heatmapFields, NOW
            )
        )
        assertEquals(30.0, sum.dayAt(NOW)!!.value!!, 0.001)
    }

    @Test
    fun `heatmap latest picks the last entry of the day`() {
        // Earlier value 10 at 09:00, later value 20 at noon — LATEST is 20.
        val entries = listOf(entry(NOW, 20.0), entry(NOW - 3 * HOUR, 10.0))
        val data = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(agg = AggregationStrategy.LATEST), entries, heatmapFields, NOW
            )
        )
        assertEquals(20.0, data.dayAt(NOW)!!.value!!, 0.001)
    }

    @Test
    fun `heatmap groups by day whatever order entries arrive in`() {
        // Two days interleaved: the day cursor that replaced the per-entry
        // midnight lookup (P5) has to put each entry on its own day, and LATEST
        // still has to see each day's values in chronological order.
        val entries = listOf(
            entry(NOW - DAY, 1.0),            // yesterday noon
            entry(NOW, 3.0),                  // today noon
            entry(NOW - DAY - 3 * HOUR, 2.0), // yesterday 09:00
            entry(NOW - 3 * HOUR, 4.0)        // today 09:00
        )
        val data = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(agg = AggregationStrategy.LATEST), entries, heatmapFields, NOW
            )
        )

        assertEquals(2, data.daysWithData)
        assertEquals(3.0, data.dayAt(NOW)!!.value!!, 0.001)
        assertEquals(1.0, data.dayAt(NOW - DAY)!!.value!!, 0.001)
        assertEquals(2, data.dayAt(NOW)!!.entryCount)
        assertEquals(2, data.dayAt(NOW - DAY)!!.entryCount)
    }

    @Test
    fun `heatmap counts contributing entries per day`() {
        val entries = listOf(entry(NOW, 20.0), entry(NOW - 2 * HOUR, 10.0), entry(NOW - 4 * HOUR, 30.0))
        val data = heatmap(ChartDataProcessor.process(heatmapConfig(), entries, heatmapFields, NOW))
        assertEquals(3, data.dayAt(NOW)!!.entryCount)
    }

    @Test
    fun `heatmap converts yes-no to one and zero before aggregating`() {
        val entries = listOf(
            boolEntry(NOW, true), boolEntry(NOW - HOUR, true), boolEntry(NOW - 2 * HOUR, false)
        )
        val sum = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(fieldIds = listOf(HABIT), agg = AggregationStrategy.SUM),
                entries, heatmapFields, NOW
            )
        )
        assertEquals(2.0, sum.dayAt(NOW)!!.value!!, 0.001)
        assertEquals(3, sum.dayAt(NOW)!!.entryCount)
    }

    @Test
    fun `heatmap distinguishes a zero value from a missing day`() {
        // One entry today with value 0; yesterday has no entry at all.
        val data = heatmap(
            ChartDataProcessor.process(heatmapConfig(), listOf(entry(NOW, 0.0)), heatmapFields, NOW)
        )
        assertEquals(0.0, data.dayAt(NOW)!!.value!!, 0.001) // zero is a real value
        assertNull(data.dayAt(NOW - DAY)!!.value)           // missing day is null, and in-grid
    }

    @Test
    fun `heatmap flags diverging scale only when a day is negative`() {
        val positive = heatmap(
            ChartDataProcessor.process(heatmapConfig(), listOf(entry(NOW, 5.0)), heatmapFields, NOW)
        )
        assertTrue(!positive.diverging)

        val negative = heatmap(
            ChartDataProcessor.process(heatmapConfig(), listOf(entry(NOW, -5.0)), heatmapFields, NOW)
        )
        assertTrue(negative.diverging)
    }

    @Test
    fun `heatmap reports min and max over day values`() {
        val entries = listOf(entry(NOW, 5.0), entry(NOW - 2 * DAY, -3.0), entry(NOW - 4 * DAY, 9.0))
        val data = heatmap(ChartDataProcessor.process(heatmapConfig(), entries, heatmapFields, NOW))
        assertEquals(-3.0, data.minValue, 0.001)
        assertEquals(9.0, data.maxValue, 0.001)
        assertEquals(3, data.daysWithData)
    }

    @Test
    fun `heatmap columns are always full weeks ending at the anchor day`() {
        val data = heatmap(
            ChartDataProcessor.process(heatmapConfig(days = 365), listOf(entry(NOW, 70.0)), heatmapFields, NOW)
        )
        // Every column is a 7-slot week.
        assertTrue(data.columns.all { it.days.size == 7 })
        // A year of weeks.
        assertTrue("columns=${data.columns.size}", data.columns.size in 52..54)
        // The latest in-grid day is the anchor day (today).
        val lastDay = data.columns.flatMap { it.days }.filterNotNull().maxOf { it.dateMs }
        assertEquals(midnight(NOW), lastDay)
        assertEquals(7, data.weekdayLabels.size)
        assertTrue(data.monthLabels.isNotEmpty())
    }

    @Test
    fun `heatmap all-range ends at the latest entry not today`() {
        val latest = NOW - 100 * DAY
        val entries = listOf(entry(NOW - 300 * DAY, 70.0), entry(latest, 72.0))
        val data = heatmap(
            ChartDataProcessor.process(heatmapConfig(days = null), entries, heatmapFields, NOW)
        )
        val lastDay = data.columns.flatMap { it.days }.filterNotNull().maxOf { it.dateMs }
        assertEquals(midnight(latest), lastDay)
        assertNotNull(data.dayAt(NOW - 300 * DAY)!!.value)
        assertNull(data.anchoredEndMs) // ALL spans the data, no "as of" caption
    }

    @Test
    fun `heatmap honors the field unit and the show-units toggle`() {
        val withUnit = heatmap(
            ChartDataProcessor.process(heatmapConfig(), listOf(entry(NOW, 70.0)), heatmapFields, NOW)
        )
        assertEquals("kg", withUnit.unit)

        val hidden = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(showUnits = false), listOf(entry(NOW, 70.0)), heatmapFields, NOW
            )
        )
        assertEquals("", hidden.unit)

        // Yes/No fields have no unit even when units are shown.
        val boolean = heatmap(
            ChartDataProcessor.process(
                heatmapConfig(fieldIds = listOf(HABIT)), listOf(boolEntry(NOW, true)), heatmapFields, NOW
            )
        )
        assertEquals("", boolean.unit)
    }

    @Test
    fun `heatmap is valid for numeric and yes-no fields`() {
        assertTrue(
            ChartDataProcessor.process(heatmapConfig(), listOf(entry(NOW, 70.0)), heatmapFields, NOW)
                is ChartData.Heatmap
        )
        assertTrue(
            ChartDataProcessor.process(
                heatmapConfig(fieldIds = listOf(HABIT)), listOf(boolEntry(NOW, true)), heatmapFields, NOW
            ) is ChartData.Heatmap
        )
    }

    @Test
    fun `heatmap on a text or choice field is stale`() {
        val choice = ChartDataProcessor.process(
            heatmapConfig(fieldIds = listOf(MEAL)), listOf(entry(NOW, 70.0, meal = "Lunch")), heatmapFields, NOW
        )
        assertEquals(ChartData.StaleConfig, choice)
    }

    // ── Window ↔ display alignment ────────────────────────────────────────────
    // The entry filter must admit exactly the span the chart lays out, no more
    // (invisible entries holding the anchor / skewing heatmap scales) and no
    // less (entries clipped out of the oldest bucket).

    @Test
    fun `month window admits exactly the bucketed four weeks plus today`() {
        val windowStart = midnight(NOW) - 4 * 7 * DAY // oldest bucket start
        val entries = listOf(
            entry(windowStart, 10.0),     // first instant of the oldest bucket
            entry(windowStart - 1, 99.0), // 1ms earlier: belongs to no bucket
            entry(NOW - DAY, 5.0)
        )
        val data = cartesian(ChartDataProcessor.process(config(days = 30), entries, fields, NOW))

        assertNull(data.anchoredEndMs)
        val points = data.series.single().points
        assertEquals(listOf(0, 3), points.map { it.bucketIndex })
        // The out-of-window entry aggregates into nothing (bucket 0 holds 10.0
        // alone, not a 10/99 mean).
        assertEquals(10.0, points.first().value, 0.001)
    }

    @Test
    fun `week window starts at the oldest daily bucket`() {
        val windowStart = midnight(NOW) - 6 * DAY
        val entries = listOf(
            entry(windowStart, 10.0),
            entry(windowStart - 1, 99.0),
            entry(NOW - HOUR, 5.0)
        )
        val data = cartesian(ChartDataProcessor.process(config(days = 7), entries, fields, NOW))

        val points = data.series.single().points
        assertEquals(listOf(0, 6), points.map { it.bucketIndex })
        assertEquals(10.0, points.first().value, 0.001)
    }

    @Test
    fun `year window admits exactly the twelve bucketed months`() {
        // NOW is May 20 2026, so the oldest bucket is June 2025.
        val june1 = Calendar.getInstance().apply {
            set(2025, Calendar.JUNE, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val entries = listOf(
            entry(june1, 10.0),
            entry(june1 - 1, 99.0), // May 31 2025: within 365*24h of NOW, unbucketed
            entry(NOW - DAY, 5.0)
        )
        val data = cartesian(ChartDataProcessor.process(config(days = 365), entries, fields, NOW))

        assertNull(data.anchoredEndMs)
        val points = data.series.single().points
        assertEquals(listOf(0, 11), points.map { it.bucketIndex })
        assertEquals(10.0, points.first().value, 0.001)
    }

    @Test
    fun `data just outside the month buckets slides the window back`() {
        // 29d1h ago: inside the old 30*24h filter but before the oldest bucket,
        // which used to hold the anchor at now and render an empty chart.
        val only = NOW - 29 * DAY - HOUR
        val data = cartesian(
            ChartDataProcessor.process(config(days = 30), listOf(entry(only, 70.0)), fields, NOW)
        )

        assertEquals(only, data.anchoredEndMs)
        assertEquals(70.0, data.series.single().points.single().value, 0.001)
    }

    @Test
    fun `year data older than the bucketed months slides the window back`() {
        // ~360 days ago (May 25 2025): within 365*24h of NOW but before the
        // June 2025 start of the bucketed year.
        val only = NOW - 360 * DAY
        val data = cartesian(
            ChartDataProcessor.process(config(days = 365), listOf(entry(only, 70.0)), fields, NOW)
        )

        assertEquals(only, data.anchoredEndMs)
        assertEquals(11, data.series.single().points.single().bucketIndex)
    }

    @Test
    fun `day chart slides back to the most recent active day`() {
        // Only entry is yesterday 22:00 — inside the old 24h filter but before
        // today's hourly buckets.
        val only = NOW - 14 * HOUR
        val data = cartesian(
            ChartDataProcessor.process(config(days = 1), listOf(entry(only, 70.0)), fields, NOW)
        )

        assertEquals(only, data.anchoredEndMs)
        assertEquals(24, data.bucketTimestamps.size)
        assertEquals(70.0, data.series.single().points.single().value, 0.001)
    }

    @Test
    fun `leap year window keeps the first day of the oldest month`() {
        // Mar 31 2024 buckets Apr 2023..Mar 2024 — 366 days across the leap
        // February, one more than the old 365*24h filter admitted, so entries
        // on Apr 1 2023 were clipped out of the bucket they belong to.
        val anchor = Calendar.getInstance().apply {
            set(2024, Calendar.MARCH, 31, 23, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val aprilNoon = Calendar.getInstance().apply {
            set(2023, Calendar.APRIL, 1, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val entries = listOf(entry(aprilNoon, 10.0), entry(anchor - DAY, 5.0))
        val data = cartesian(ChartDataProcessor.process(config(days = 365), entries, fields, anchor))

        assertEquals(listOf(0, 11), data.series.single().points.map { it.bucketIndex })
        assertEquals(10.0, data.series.single().points.first().value, 0.001)
    }

    @Test
    fun `heatmap scale ignores entries older than its day grid`() {
        // 29d18h ago falls on the 30th day back — outside a 30-day grid ending
        // today — but inside the old 30*24h filter, where it inflated max and
        // the day count without a legitimate cell.
        val outside = NOW - 29 * DAY - 18 * HOUR
        val entries = listOf(entry(outside, 100.0), entry(NOW, 5.0), entry(NOW - 2 * DAY, 9.0))
        val data = heatmap(
            ChartDataProcessor.process(heatmapConfig(days = 30), entries, heatmapFields, NOW)
        )

        assertEquals(9.0, data.maxValue, 0.001)
        assertEquals(5.0, data.minValue, 0.001)
        assertEquals(2, data.daysWithData)
    }

    @Test
    fun `pie covers the last calendar days of its range`() {
        val edgeDay = Calendar.getInstance().apply {
            timeInMillis = midnight(NOW)
            add(Calendar.DAY_OF_YEAR, -29)
        }.timeInMillis
        val entries = listOf(
            entry(edgeDay, 3.0, meal = "Edge"),                     // first admitted instant
            entry(NOW - 29 * DAY - 18 * HOUR, 100.0, meal = "Old"), // 30th day back: out
            entry(NOW - DAY, 5.0, meal = "Lunch")
        )
        val cfg = config(type = ChartType.PIE, days = 30, groupBy = MEAL)
        val data = ChartDataProcessor.process(cfg, entries, fields, NOW) as ChartData.Pie

        assertEquals(setOf("Edge", "Lunch"), data.slices.map { it.label }.toSet())
    }

    // ── Aggregation disclosure (AGG-01) ───────────────────────────────────────

    private fun aggregationFor(days: Int?, entries: List<EventEntry>) =
        cartesian(ChartDataProcessor.process(config(days = days), entries, fields, NOW)).aggregation

    @Test
    fun `each fixed range reports its bucket unit`() {
        val entries = listOf(entry(NOW, 70.0))
        val expected = mapOf(
            TimeRange.DAY to BucketUnit.HOUR,
            TimeRange.WEEK to BucketUnit.DAY,
            TimeRange.MONTH to BucketUnit.WEEK,
            TimeRange.YEAR to BucketUnit.CALENDAR_MONTH
        )
        expected.forEach { (range, unit) ->
            val info = aggregationFor(range.days, entries)
            assertEquals("$range", unit, info.unit)
            assertEquals("$range", unit, ChartDataProcessor.bucketUnitFor(range))
            assertTrue(info.grouped)
            assertEquals(AggregationStrategy.MEAN, info.strategy)
        }
        assertNull(ChartDataProcessor.bucketUnitFor(TimeRange.ALL))
    }

    @Test
    fun `all range reports the unit of each span tier`() {
        // Each tier at the longest span it still covers.
        val tiers = listOf(
            26 * HOUR to (BucketUnit.HOUR to HOUR),
            20 * DAY to (BucketUnit.DAY to DAY),
            140 * DAY to (BucketUnit.WEEK to 7 * DAY),
            600 * DAY to (BucketUnit.DAYS_30 to 30 * DAY),
            800 * DAY to (BucketUnit.EVEN to 40 * DAY)
        )
        tiers.forEach { (span, expected) ->
            val info = aggregationFor(null, listOf(entry(NOW - span, 1.0), entry(NOW, 2.0)))
            assertEquals("span $span", expected, info.unit to info.bucketMillis)
        }
    }

    @Test
    fun `a single instant history reports no unit and one bucket holding it`() {
        val data = cartesian(
            ChartDataProcessor.process(config(days = null), listOf(entry(NOW, 70.0)), fields, NOW)
        )

        assertNull(data.aggregation.unit)
        assertNull(data.aggregation.bucketMillis)
        assertEquals(1, data.aggregation.entryCount)
        assertEquals(listOf(NOW), data.bucketTimestamps)
        assertEquals(2, data.bucketEdges.size)
        assertTrue(NOW >= data.bucketEdges[0] && NOW < data.bucketEdges[1])
    }

    @Test
    fun `bucket edges bound the buckets the midpoints label`() {
        listOf(1, 7, 30, 365, null).forEach { days ->
            val entries = listOf(entry(NOW - 3 * DAY, 1.0), entry(NOW, 2.0))
            val data = cartesian(ChartDataProcessor.process(config(days = days), entries, fields, NOW))

            assertEquals(data.bucketTimestamps.size + 1, data.bucketEdges.size)
            data.bucketTimestamps.forEachIndexed { i, mid ->
                assertTrue(mid > data.bucketEdges[i] && mid < data.bucketEdges[i + 1])
            }
        }
    }

    @Test
    fun `counts cover plotted entries per point and per chart`() {
        val height = 3L
        val twoFields = fields + EventField(id = height, name = "Height", type = FieldType.NUMERIC)
        val both = entry(NOW - 2 * HOUR, 70.0).let {
            it.copy(fieldValues = it.fieldValues + (height to FieldValue.Numeric(180.0)))
        }
        val entries = listOf(
            both,
            entry(NOW - HOUR, 72.0),
            entry(NOW - 2 * DAY, 71.0),
            entry(NOW - DAY),            // nothing plotted
            entry(NOW + 5 * DAY, 99.0)   // past the last bucket, so not drawn
        )
        val data = cartesian(
            ChartDataProcessor.process(
                config(fieldIds = listOf(WEIGHT, height)), entries, twoFields, NOW
            )
        )

        assertEquals(listOf(1, 2), data.series[0].points.map { it.entryCount })
        assertEquals(listOf(1), data.series[1].points.map { it.entryCount })
        assertEquals(3, data.aggregation.entryCount)
        assertEquals(2, data.aggregation.pointCount)
    }

    @Test
    fun `pie reports a total by its group field whatever strategy is stored`() {
        val cfg = config(type = ChartType.PIE, days = null, groupBy = MEAL)
            .copy(aggregation = AggregationStrategy.MAX)
        val entries = listOf(
            entry(NOW, 10.0, "Lunch"), entry(NOW - HOUR, 5.0, "Lunch"),
            entry(NOW - DAY, 7.0, "Dinner"), entry(NOW - DAY, 7.0)
        )
        val data = ChartDataProcessor.process(cfg, entries, fields, NOW) as ChartData.Pie

        assertEquals("Meal", data.groupFieldName)
        assertEquals(
            AggregationInfo(true, null, null, AggregationStrategy.SUM, entryCount = 3, pointCount = 2),
            data.aggregation
        )
    }

    @Test
    fun `heatmap reports daily cells and whether its field is yes-no`() {
        val cfg = heatmapConfig(agg = AggregationStrategy.MAX)
        val entries = listOf(entry(NOW, 1.0), entry(NOW - HOUR, 2.0), entry(NOW - DAY, 3.0))
        val data = heatmap(ChartDataProcessor.process(cfg, entries, fields, NOW))

        assertEquals(false, data.isBoolean)
        assertEquals(
            AggregationInfo(
                true, BucketUnit.DAY, DAY, AggregationStrategy.MAX, entryCount = 3, pointCount = 2
            ),
            data.aggregation
        )
    }

    // ── Chosen bucket size (AGG-04) ───────────────────────────────────────────

    /** Local midnight on the given date. */
    private fun day(year: Int, month: Int, dayOfMonth: Int): Long = Calendar.getInstance().apply {
        clear()
        set(year, month, dayOfMonth)
    }.timeInMillis

    private fun plusDays(ms: Long, days: Int): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        add(Calendar.DAY_OF_YEAR, days)
    }.timeInMillis

    private fun grouped(
        unit: BucketUnit?,
        days: Int?,
        entries: List<EventEntry>,
        type: ChartType = ChartType.LINE,
        now: Long = NOW
    ): ChartData.Cartesian {
        val data = cartesian(
            ChartDataProcessor.process(
                config(type = type, days = days).copy(bucketUnit = unit), entries, fields, now
            )
        )
        data.bucketEdges.zipWithNext { a, b -> assertTrue("edges must ascend", a < b) }
        assertEquals(data.bucketEdges.size - 1, data.bucketTimestamps.size)
        return data
    }

    /** The window's first instant for a fixed range, taken from the automatic grid. */
    private fun automaticStart(days: Int, entries: List<EventEntry>, now: Long = NOW): Long =
        grouped(null, days, entries, now = now).bucketEdges.first()

    private val TOMORROW get() = plusDays(midnight(NOW), 1)

    @Test
    fun `bucket unit options follow the range and the chart type`() {
        fun options(type: ChartType, range: TimeRange) =
            ChartDataProcessor.bucketUnitOptions(type, range)

        val all = listOf(BucketUnit.DAY, BucketUnit.WEEK, BucketUnit.CALENDAR_MONTH)
        assertEquals(emptyList<BucketUnit>(), options(ChartType.LINE, TimeRange.DAY))
        assertEquals(listOf(BucketUnit.HOUR), options(ChartType.LINE, TimeRange.WEEK))
        assertEquals(listOf(BucketUnit.DAY), options(ChartType.LINE, TimeRange.MONTH))
        assertEquals(
            listOf(BucketUnit.DAY, BucketUnit.WEEK), options(ChartType.LINE, TimeRange.YEAR)
        )
        assertEquals(all, options(ChartType.LINE, TimeRange.ALL))

        assertEquals(emptyList<BucketUnit>(), options(ChartType.BAR, TimeRange.DAY))
        assertEquals(emptyList<BucketUnit>(), options(ChartType.BAR, TimeRange.WEEK))
        assertEquals(listOf(BucketUnit.DAY), options(ChartType.BAR, TimeRange.MONTH))
        assertEquals(listOf(BucketUnit.WEEK), options(ChartType.BAR, TimeRange.YEAR))
        assertEquals(all, options(ChartType.BAR, TimeRange.ALL))

        TimeRange.entries.forEach { range ->
            assertEquals(emptyList<BucketUnit>(), options(ChartType.PIE, range))
            assertEquals(emptyList<BucketUnit>(), options(ChartType.HEATMAP, range))
        }
    }

    @Test
    fun `month by day lays out twenty-nine local days over the same window`() {
        val entries = listOf(entry(NOW - 3 * DAY, 1.0), entry(NOW, 2.0))
        listOf(ChartType.LINE, ChartType.BAR).forEach { type ->
            val data = grouped(BucketUnit.DAY, 30, entries, type)

            assertEquals((-28..1).map { plusDays(midnight(NOW), it) }, data.bucketEdges)
            assertEquals(automaticStart(30, entries), data.bucketEdges.first())
            assertEquals(BucketUnit.DAY, data.aggregation.unit)
            assertEquals(DAY, data.aggregation.bucketMillis)
            assertEquals(listOf(25, 28), data.series.single().points.map { it.bucketIndex })
        }
    }

    @Test
    fun `week by hour tiles each of the seven days`() {
        val entries = listOf(entry(NOW - 6 * DAY, 1.0), entry(NOW, 2.0))
        val data = grouped(BucketUnit.HOUR, 7, entries)

        assertEquals(automaticStart(7, entries), data.bucketEdges.first())
        assertEquals(TOMORROW, data.bucketEdges.last())
        // Every local midnight in the window is an edge.
        assertTrue(data.bucketEdges.containsAll((-6..1).map { plusDays(midnight(NOW), it) }))
        assertEquals(BucketUnit.HOUR, data.aggregation.unit)
        assertEquals(2, data.aggregation.entryCount)
    }

    @Test
    fun `year by day covers every day of the twelve months`() {
        val entries = listOf(entry(NOW, 2.0))
        val data = grouped(BucketUnit.DAY, 365, entries)

        val start = day(2025, Calendar.JUNE, 1)
        assertEquals(start, data.bucketEdges.first())
        assertEquals(TOMORROW, data.bucketEdges.last())
        assertEquals(354, data.bucketTimestamps.size) // Jun 1 2025 .. May 20 2026
        assertEquals(data.bucketEdges.indices.map { plusDays(start, it) }, data.bucketEdges)
    }

    @Test
    fun `year by week clips only the oldest block to the window`() {
        val windowStart = day(2025, Calendar.JUNE, 1)
        val entries = listOf(
            entry(windowStart - 1, 99.0),
            entry(windowStart, 1.0),
            entry(NOW, 2.0)
        )
        listOf(ChartType.LINE, ChartType.BAR).forEach { type ->
            val data = grouped(BucketUnit.WEEK, 365, entries, type)
            val edges = data.bucketEdges

            assertEquals(windowStart, edges.first())
            assertEquals(TOMORROW, edges.last())
            // 354 days = 50 whole weeks and 4 days.
            assertEquals(51, data.bucketTimestamps.size)
            assertEquals(plusDays(windowStart, 4), edges[1])
            edges.drop(1).zipWithNext { a, b -> assertEquals(plusDays(a, 7), b) }
            assertEquals(listOf(0, 50), data.series.single().points.map { it.bucketIndex })
            assertEquals(1.0, data.series.single().points.first().value, 0.0)
        }
    }

    @Test
    fun `year by week needs no short block when the window is whole weeks`() {
        // Jun 1 2025 .. May 23 2026 is 357 days, 51 weeks exactly.
        val now = day(2026, Calendar.MAY, 23) + 12 * HOUR
        val edges = grouped(BucketUnit.WEEK, 365, listOf(entry(now, 1.0)), now = now).bucketEdges

        assertEquals(day(2025, Calendar.JUNE, 1), edges.first())
        assertEquals(52, edges.size)
        edges.zipWithNext { a, b -> assertEquals(plusDays(a, 7), b) }
    }

    @Test
    fun `a chosen unit keeps a slid window on the latest entry`() {
        val old = day(2025, Calendar.MARCH, 10) + 9 * HOUR
        val data = grouped(BucketUnit.DAY, 30, listOf(entry(old, 1.0)))

        assertEquals(old, data.anchoredEndMs)
        assertEquals(day(2025, Calendar.MARCH, 11), data.bucketEdges.last())
        assertEquals(29, data.bucketTimestamps.size)
    }

    @Test
    fun `all range aligns a chosen unit to the calendar and drops nothing`() {
        val oldest = day(2026, Calendar.JANUARY, 14) + 15 * HOUR
        val newest = day(2026, Calendar.APRIL, 7) + 8 * HOUR
        val entries = (0..40).map { entry(oldest + it * (newest - oldest) / 40, it.toDouble()) }
        val end = day(2026, Calendar.APRIL, 8)

        val expected = mapOf(
            BucketUnit.DAY to (0..84).map { plusDays(day(2026, Calendar.JANUARY, 14), it) },
            // Blocks counted back from Apr 8; the one holding Jan 14 is Jan 14..20.
            BucketUnit.WEEK to (12 downTo 0).map { plusDays(end, -7 * it) },
            BucketUnit.CALENDAR_MONTH to listOf(
                Calendar.JANUARY, Calendar.FEBRUARY, Calendar.MARCH, Calendar.APRIL, Calendar.MAY
            ).map { day(2026, it, 1) }
        )
        expected.forEach { (unit, edges) ->
            val data = grouped(unit, null, entries)
            assertEquals("$unit", edges, data.bucketEdges)
            assertEquals("$unit", unit, data.aggregation.unit)
            assertTrue(edges.first() <= oldest && edges.last() > newest)
            assertEquals(entries.size, data.series.single().points.sumOf { it.entryCount })
            assertEquals(entries.size, data.aggregation.entryCount)
        }
    }

    @Test
    fun `all range by week keeps its oldest block whole`() {
        val oldest = NOW - 10 * DAY
        val data = grouped(BucketUnit.WEEK, null, listOf(entry(oldest, 1.0), entry(NOW, 2.0)))

        assertEquals(listOf(-13, -6, 1).map { plusDays(midnight(NOW), it) }, data.bucketEdges)
    }

    @Test
    fun `all range over a single instant is one bucket of the chosen unit`() {
        val expected = mapOf(
            BucketUnit.DAY to listOf(midnight(NOW), TOMORROW),
            BucketUnit.WEEK to listOf(plusDays(TOMORROW, -7), TOMORROW),
            BucketUnit.CALENDAR_MONTH to
                listOf(day(2026, Calendar.MAY, 1), day(2026, Calendar.JUNE, 1))
        )
        expected.forEach { (unit, edges) ->
            val data = grouped(unit, null, listOf(entry(NOW, 70.0)))
            assertEquals(edges, data.bucketEdges)
            assertEquals(unit, data.aggregation.unit)
        }
    }

    @Test
    fun `a unit that needs too many buckets gives way to the next coarser one`() {
        fun history(daysBack: Int) =
            listOf(entry(plusDays(midnight(NOW), -daysBack), 1.0), entry(NOW, 2.0))

        fun check(type: ChartType, asked: BucketUnit, daysBack: Int, used: BucketUnit?, buckets: Int) {
            val data = grouped(asked, null, history(daysBack), type)
            assertEquals("$type $asked $daysBack", used, data.aggregation.unit)
            assertEquals("$type $asked $daysBack", buckets, data.bucketTimestamps.size)
            assertEquals(2, data.aggregation.entryCount)
        }
        // Exactly at each ceiling, then one bucket past it.
        check(ChartType.LINE, BucketUnit.DAY, 399, BucketUnit.DAY, 400)
        check(ChartType.LINE, BucketUnit.DAY, 400, BucketUnit.WEEK, 58)
        check(ChartType.LINE, BucketUnit.WEEK, 400 * 7 - 1, BucketUnit.WEEK, 400)
        check(ChartType.LINE, BucketUnit.WEEK, 400 * 7, BucketUnit.CALENDAR_MONTH, 93)
        check(ChartType.LINE, BucketUnit.DAY, 400 * 7, BucketUnit.CALENDAR_MONTH, 93)
        check(ChartType.BAR, BucketUnit.DAY, 119, BucketUnit.DAY, 120)
        check(ChartType.BAR, BucketUnit.DAY, 120, BucketUnit.WEEK, 18)
        check(ChartType.BAR, BucketUnit.WEEK, 120 * 7, BucketUnit.CALENDAR_MONTH, 29)
        // Past even monthly, the automatic grid takes over.
        val decades = history(365 * 20)
        assertEquals(
            grouped(null, null, decades, ChartType.BAR),
            grouped(BucketUnit.CALENDAR_MONTH, null, decades, ChartType.BAR)
        )
    }

    @Test
    fun `a unit the range or chart does not offer groups automatically`() {
        val entries = listOf(entry(NOW - 3 * DAY, 1.0), entry(NOW - HOUR, 3.0), entry(NOW, 2.0))
        listOf(ChartType.LINE, ChartType.BAR).forEach { type ->
            TimeRange.entries.forEach { range ->
                val offered = ChartDataProcessor.bucketUnitOptions(type, range)
                val automatic = grouped(null, range.days, entries, type)
                (BucketUnit.entries - offered.toSet()).forEach { unit ->
                    assertEquals(
                        "$type $range $unit", automatic, grouped(unit, range.days, entries, type)
                    )
                }
            }
        }
    }

    @Test
    fun `heatmap and pie ignore a stored bucket unit`() {
        val entries = listOf(entry(NOW - 3 * DAY, 1.0, "Lunch"), entry(NOW, 2.0, "Dinner"))
        listOf(heatmapConfig(), config(type = ChartType.PIE, days = null, groupBy = MEAL)).forEach {
            assertEquals(
                ChartDataProcessor.process(it, entries, fields, NOW),
                ChartDataProcessor.process(it.copy(bucketUnit = BucketUnit.WEEK), entries, fields, NOW)
            )
        }
    }
}
