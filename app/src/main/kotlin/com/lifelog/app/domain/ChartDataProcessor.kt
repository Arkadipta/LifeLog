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
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object ChartDataProcessor {

    private const val MS_PER_HOUR = 3_600_000L
    private const val MS_PER_DAY = 86_400_000L

    /** Most buckets a chosen unit may lay out, so a long history stays quick to draw and legible. */
    const val MAX_LINE_BUCKETS = 400
    const val MAX_BAR_BUCKETS = 120

    /** The units a chart can be set to, finest first: each falls back to the next. */
    private val SELECTABLE_UNITS =
        listOf(BucketUnit.HOUR, BucketUnit.DAY, BucketUnit.WEEK, BucketUnit.CALENDAR_MONTH)

    private val PALETTE = listOf(
        0xFF6750A4, 0xFF409CFF, 0xFF4CAF50, 0xFFFF9800, 0xFFF44336,
        0xFF9C27B0, 0xFF00BCD4, 0xFFFFEB3B, 0xFF795548, 0xFF607D8B
    ).map { it.toInt() }

    fun process(
        config: ChartConfig,
        entries: List<EventEntry>,
        fields: List<EventField>,
        nowMs: Long = System.currentTimeMillis()
    ): ChartData {
        // A config that points at fields no longer suited to it (e.g. a plotted
        // field retyped away from Number) can't be rendered meaningfully. Flag it
        // so the card prompts an edit/delete instead of silently vanishing.
        if (isStaleConfig(config, fields)) return ChartData.StaleConfig

        val relevant = entries.filter { hasChartableValue(it, config) }
        if (relevant.isEmpty()) return ChartData.InsufficientData

        // One scratch calendar for the whole call — every day boundary below
        // borrows it instead of allocating its own. See [DayMath].
        val dayMath = DayMath()

        val anchorMs = resolveAnchor(relevant, config, nowMs, dayMath)
        val windowed = applyTimeRange(relevant, config, anchorMs, dayMath)
        if (windowed.isEmpty()) return ChartData.InsufficientData
        val anchoredEndMs = anchorMs.takeIf { it != nowMs }

        return when (config.type) {
            ChartType.LINE, ChartType.BAR ->
                buildCartesianData(config, windowed, fields, anchorMs, anchoredEndMs, dayMath)
            ChartType.PIE -> buildPieData(config, windowed, fields, anchoredEndMs)
            ChartType.HEATMAP ->
                buildHeatmapData(config, windowed, fields, anchorMs, anchoredEndMs, dayMath)
        }
    }

    // ── Windowing ─────────────────────────────────────────────────────────────

    /** True when the entry holds a value this chart can plot. */
    private fun hasChartableValue(entry: EventEntry, config: ChartConfig): Boolean =
        when (config.type) {
            ChartType.PIE -> {
                val numericId = config.numericFieldIds.firstOrNull() ?: return false
                val groupId = config.groupByFieldId ?: return false
                val numeric = (entry.fieldValues[numericId] as? FieldValue.Numeric)?.value
                val group = entry.fieldValues[groupId]
                numeric != null && numeric > 0 &&
                    (group is FieldValue.Choice || group is FieldValue.MultiSelect)
            }
            // Heatmaps accept a single Numeric or Yes/No field (Yes=1, No=0).
            ChartType.HEATMAP -> {
                val id = config.numericFieldIds.firstOrNull() ?: return false
                val v = entry.fieldValues[id]
                v is FieldValue.Numeric || v is FieldValue.Bool
            }
            else -> config.numericFieldIds.any { entry.fieldValues[it] is FieldValue.Numeric }
        }

    /**
     * Timestamp the window ends at. Normally now, but when the now-anchored
     * window would show nothing, the window slides back to end at the most
     * recent chartable entry so sparse histories still produce a chart.
     */
    private fun resolveAnchor(
        relevant: List<EventEntry>,
        config: ChartConfig,
        nowMs: Long,
        dayMath: DayMath
    ): Long {
        val days = config.timeRangeDays ?: return nowMs
        val windowStart = windowStartMs(config, days, nowMs, dayMath)
        return if (relevant.any { it.createdAt >= windowStart }) nowMs
               else relevant.maxOf { it.createdAt }
    }

    private fun applyTimeRange(
        entries: List<EventEntry>,
        config: ChartConfig,
        anchorMs: Long,
        dayMath: DayMath
    ): List<EventEntry> {
        val days = config.timeRangeDays ?: return entries
        val windowStart = windowStartMs(config, days, anchorMs, dayMath)
        return entries.filter { it.createdAt >= windowStart }
    }

    /**
     * First instant the chart displays when its window ends at [anchorMs] —
     * the entry filter must admit exactly what the chart lays out. Cartesian
     * ranges start at the oldest bucket of [buildBuckets] (same calendar-day
     * arithmetic); heatmaps start at their day grid, a last-N-calendar-days
     * convention pie charts share. A looser filter admits entries that render
     * nowhere yet hold the anchor at now (blank chart instead of sliding back)
     * and skew heatmap min/max/day counts; a tighter one clips the oldest year
     * bucket when the window spans a leap February.
     *
     * Every bound steps in calendar days, never in fixed 24-hour blocks: a DST
     * day is 23 or 25 hours long, so counting days in milliseconds slides the
     * boundary off local midnight for the whole window past the transition.
     */
    private fun windowStartMs(
        config: ChartConfig,
        days: Int,
        anchorMs: Long,
        dayMath: DayMath
    ): Long = with(dayMath) {
        when (config.type) {
            ChartType.LINE, ChartType.BAR -> when (TimeRange.fromDays(days)) {
                TimeRange.DAY -> midnightOf(anchorMs)                     // today
                TimeRange.WEEK -> addDays(midnightOf(anchorMs), -6)       // 6 days + today
                TimeRange.MONTH -> addDays(midnightOf(anchorMs), -4 * 7)  // 4 weeks + today
                TimeRange.YEAR -> firstOfMonth(anchorMs, monthsAgo = 11)  // 12 calendar months
                // A day count with no bucket layout bins like ALL — spanning
                // whatever data exists — so it takes no lower bound either.
                TimeRange.ALL -> Long.MIN_VALUE
            }
            // Last [days] calendar days ending on the anchor's day.
            ChartType.PIE, ChartType.HEATMAP -> addDays(midnightOf(anchorMs), -(days - 1))
        }
    }

    // ── Bucketing ─────────────────────────────────────────────────────────────

    /**
     * n + 1 [edges], oldest first, bounding n contiguous half-open buckets, and
     * what each bucket is: see [AggregationInfo.unit] and [AggregationInfo.bucketMillis].
     */
    private class BucketGrid(
        val edges: List<Long>,
        val unit: BucketUnit?,
        val bucketMillis: Long?
    )

    /** The unit [range] is automatically grouped by, or null for *All*, where it follows the data's span. */
    fun bucketUnitFor(range: TimeRange): BucketUnit? = when (range) {
        TimeRange.DAY -> BucketUnit.HOUR
        TimeRange.WEEK -> BucketUnit.DAY
        TimeRange.MONTH -> BucketUnit.WEEK
        TimeRange.YEAR -> BucketUnit.CALENDAR_MONTH
        TimeRange.ALL -> null
    }

    /**
     * The units a chart of [type] over [range] can be set to instead of its
     * automatic one, finest first. Empty when there is no choice.
     */
    fun bucketUnitOptions(type: ChartType, range: TimeRange): List<BucketUnit> {
        if (type != ChartType.LINE && type != ChartType.BAR) return emptyList()
        // Hours of a week and days of a year are more columns than a bar chart can show.
        val line = type == ChartType.LINE
        return when (range) {
            TimeRange.DAY -> emptyList()
            TimeRange.WEEK -> if (line) listOf(BucketUnit.HOUR) else emptyList()
            TimeRange.MONTH -> listOf(BucketUnit.DAY)
            TimeRange.YEAR ->
                if (line) listOf(BucketUnit.DAY, BucketUnit.WEEK) else listOf(BucketUnit.WEEK)
            TimeRange.ALL ->
                listOf(BucketUnit.DAY, BucketUnit.WEEK, BucketUnit.CALENDAR_MONTH)
        }
    }

    private fun nominalMillis(unit: BucketUnit?): Long? = when (unit) {
        BucketUnit.HOUR -> MS_PER_HOUR
        BucketUnit.DAY -> MS_PER_DAY
        BucketUnit.WEEK -> 7 * MS_PER_DAY
        BucketUnit.DAYS_30 -> 30 * MS_PER_DAY
        BucketUnit.CALENDAR_MONTH, BucketUnit.EVEN, null -> null
    }

    /**
     * The grid for the unit [config] asks for, or null when the automatic one
     * applies: no unit is set, the range does not offer it, or the history is
     * too long for even the coarsest unit.
     *
     * A fixed range keeps its window. The grid is laid back from the end of the
     * anchor's day, and a bucket that would begin before the window is clipped to
     * its start, which only the oldest week of a year ever is. *All* has no
     * window: its grid runs from the start of the unit holding the oldest entry
     * to the end of the unit holding the newest, so no bucket is cut short.
     */
    private fun chosenGrid(
        config: ChartConfig,
        sortedEntries: List<EventEntry>,
        timeRange: TimeRange,
        anchorMs: Long,
        dayMath: DayMath
    ): BucketGrid? {
        val chosen = config.bucketUnit
            ?.takeIf { it in bucketUnitOptions(config.type, timeRange) } ?: return null
        val maxBuckets =
            if (config.type == ChartType.BAR) MAX_BAR_BUCKETS else MAX_LINE_BUCKETS
        val windowStart = config.timeRangeDays?.takeIf { timeRange != TimeRange.ALL }
            ?.let { windowStartMs(config, it, anchorMs, dayMath) }
        val firstMs = windowStart ?: sortedEntries.first().createdAt
        val lastMs = if (windowStart != null) anchorMs else sortedEntries.last().createdAt

        for (unit in SELECTABLE_UNITS.dropWhile { it != chosen }) {
            val edges = calendarEdges(firstMs, lastMs, unit, maxBuckets, dayMath) ?: continue
            return BucketGrid(
                if (windowStart != null) listOf(windowStart) + edges.drop(1) else edges,
                unit,
                nominalMillis(unit)
            )
        }
        return null
    }

    /**
     * Edges of whole calendar [unit]s, oldest first, from the one holding
     * [firstMs] to the one holding [lastMs]; null when that takes more than
     * [maxBuckets]. Weeks are 7-day blocks counted back from the end of
     * [lastMs]'s day.
     */
    private fun calendarEdges(
        firstMs: Long,
        lastMs: Long,
        unit: BucketUnit,
        maxBuckets: Int,
        dayMath: DayMath
    ): List<Long>? = with(dayMath) {
        if (unit == BucketUnit.HOUR) {
            val days = calendarEdges(firstMs, lastMs, BucketUnit.DAY, maxBuckets, dayMath)
                ?: return null
            val hours = days.zipWithNext(::hourStarts).flatten() + days.last()
            return hours.takeIf { it.size - 1 <= maxBuckets }
        }

        val lastMidnight = midnightOf(lastMs)
        // Midnight is taken again after the shift: where DST skips it, the last
        // day starts at 01:00, and shifting that would put every edge at 01:00.
        fun edge(unitsBack: Int): Long = when (unit) {
            BucketUnit.DAY -> midnightOf(addDays(lastMidnight, 1 - unitsBack))
            BucketUnit.WEEK -> midnightOf(addDays(lastMidnight, 1 - 7 * unitsBack))
            BucketUnit.CALENDAR_MONTH -> firstOfMonth(lastMs, monthsAgo = unitsBack - 1)
            BucketUnit.HOUR, BucketUnit.DAYS_30, BucketUnit.EVEN -> error("No calendar edges for $unit")
        }

        val newestFirst = mutableListOf(edge(0))
        while (newestFirst.last() > firstMs) {
            if (newestFirst.size > maxBuckets) return null
            newestFirst.add(edge(newestFirst.size))
        }
        newestFirst.reversed()
    }

    /**
     * Starts of the hourly buckets that tile the local day `[dayStart, dayEnd)`
     * exactly, so a DST day yields 23 or 25 of them rather than 24 that overrun
     * or fall short.
     */
    private fun hourStarts(dayStart: Long, dayEnd: Long): List<Long> = buildList {
        var edge = dayStart
        while (edge < dayEnd) {
            add(edge)
            // minOf keeps the trailing bucket inside the day in the
            // half-hour-offset zones where a shift isn't a whole hour.
            edge = minOf(edge + MS_PER_HOUR, dayEnd)
        }
    }

    /**
     * The automatic bucket grid for [timeRange] ending at [anchorMs]. [sortedEntries] must
     * be non-empty and in ascending [EventEntry.createdAt] order.
     *
     * Day boundaries come from [DayMath.addDays], never from a fixed 24 hours, so
     * the grid stays pinned to local midnight across a DST transition — otherwise
     * every bucket after one drifts an hour and entries land a column off. Each
     * edge is measured from the anchor rather than from its neighbour, which is
     * what makes the buckets exactly contiguous (chaining `+1 day` off a bucket
     * start can drift in the zones where local midnight itself is the instant DST
     * skips) and is what the single-pass fill below relies on.
     */
    private fun bucketEdges(
        sortedEntries: List<EventEntry>,
        timeRange: TimeRange,
        anchorMs: Long,
        dayMath: DayMath
    ): BucketGrid = with(dayMath) {
        val edges: List<Long> = when (timeRange) {
            TimeRange.DAY -> {
                val dayStart = midnightOf(anchorMs)
                val dayEnd = addDays(dayStart, 1)
                hourStarts(dayStart, dayEnd) + dayEnd
            }

            // Seven daily buckets ending with the anchor's own day.
            TimeRange.WEEK -> {
                val anchorMidnight = midnightOf(anchorMs)
                (-6..1).map { addDays(anchorMidnight, it) }
            }

            // Four weekly buckets; the last runs to the end of the anchor's day.
            TimeRange.MONTH -> {
                val anchorMidnight = midnightOf(anchorMs)
                listOf(-28, -21, -14, -7, 1).map { addDays(anchorMidnight, it) }
            }

            // Twelve calendar months ending with the anchor's own month.
            TimeRange.YEAR -> (11 downTo -1).map { firstOfMonth(anchorMs, monthsAgo = it) }

            TimeRange.ALL -> {
                val minTime = sortedEntries.first().createdAt
                val span = sortedEntries.last().createdAt - minTime
                // A history logged at a single instant has no span to bin: one
                // bucket, just wide enough to hold that instant.
                if (span == 0L) return BucketGrid(listOf(minTime, minTime + 1), null, null)
                // Bin by natural calendar units so axis labels stay distinct;
                // only very long histories fall back to 20 even bins. These bins
                // start at the oldest entry rather than at midnight, so they are
                // elapsed-time spans by design and take no DST adjustment.
                val unit = when {
                    span <= 26 * MS_PER_HOUR -> BucketUnit.HOUR
                    span <= 20 * MS_PER_DAY -> BucketUnit.DAY
                    span <= 140 * MS_PER_DAY -> BucketUnit.WEEK
                    span <= 600 * MS_PER_DAY -> BucketUnit.DAYS_30
                    else -> BucketUnit.EVEN
                }
                val binSize = nominalMillis(unit) ?: ((span + 19) / 20)
                val binCount = (span / binSize + 1).toInt()
                return BucketGrid((0..binCount).map { minTime + it * binSize }, unit, binSize)
            }
        }
        val unit = bucketUnitFor(timeRange)
        BucketGrid(edges, unit, nominalMillis(unit))
    }

    /**
     * Splits [sortedEntries] across the half-open ranges between [edges] in one
     * pass: ascending input lets a single walk fill every bucket. All buckets are
     * returned even if empty, so every series shares the same bucket index space.
     *
     * An entry outside the outermost edges — one dated into the future, say,
     * which the anchor logic admits but no bucket covers — belongs to no bucket
     * and is dropped, exactly as the per-bucket filter dropped it.
     */
    private fun distribute(
        sortedEntries: List<EventEntry>,
        edges: List<Long>
    ): List<List<EventEntry>> {
        val bucketCount = edges.size - 1
        val contents = List(bucketCount) { mutableListOf<EventEntry>() }
        var index = 0
        for (entry in sortedEntries) {
            // Ascending input means the cursor only ever moves forward.
            while (index < bucketCount && entry.createdAt >= edges[index + 1]) index++
            if (index == bucketCount) break
            if (entry.createdAt >= edges[index]) contents[index].add(entry)
        }
        return contents
    }

    // ── Cartesian (Line + Bar) builder ────────────────────────────────────────

    private fun buildCartesianData(
        config: ChartConfig,
        entries: List<EventEntry>,
        fields: List<EventField>,
        anchorMs: Long,
        anchoredEndMs: Long?,
        dayMath: DayMath
    ): ChartData {
        val fieldMap = fields.associateBy { it.id }
        val timeRange = TimeRange.fromDays(config.timeRangeDays)
        val sorted = entries.sortedBy { it.createdAt }
        val grid = chosenGrid(config, sorted, timeRange, anchorMs, dayMath)
            ?: bucketEdges(sorted, timeRange, anchorMs, dayMath)
        val buckets = distribute(sorted, grid.edges)

        val series = config.numericFieldIds.mapNotNull { fieldId ->
            val field = fieldMap[fieldId] ?: return@mapNotNull null
            val seriesColor = config.fieldColors[fieldId] ?: config.colorArgb
            val points = buckets.mapIndexedNotNull { idx, bucketEntries ->
                val values = numericValues(bucketEntries, fieldId)
                if (values.isEmpty()) null
                else ChartData.Cartesian.Point(
                    idx, aggregate(values, config.aggregation), values.size
                )
            }
            if (points.isEmpty()) null
            else ChartData.Cartesian.Series(
                field.name, seriesColor, points,
                if (config.showUnits) field.unit else ""
            )
        }

        if (series.isEmpty()) return ChartData.Empty
        return ChartData.Cartesian(
            type = config.type,
            series = series,
            bucketTimestamps = grid.edges.zipWithNext(::midpoint),
            bucketEdges = grid.edges,
            aggregation = AggregationInfo(
                grouped = true,
                unit = grid.unit,
                bucketMillis = grid.bucketMillis,
                strategy = config.aggregation,
                // Every windowed entry has a plotted value; the buckets leave
                // out only those dated past the last one.
                entryCount = buckets.sumOf { it.size },
                pointCount = series.maxOf { it.points.size }
            ),
            anchoredEndMs = anchoredEndMs
        )
    }

    // ── Pie builder ───────────────────────────────────────────────────────────

    private fun buildPieData(
        config: ChartConfig,
        entries: List<EventEntry>,
        fields: List<EventField>,
        anchoredEndMs: Long?
    ): ChartData {
        val numericFieldId = config.numericFieldIds.firstOrNull() ?: return ChartData.Empty
        val groupFieldId = config.groupByFieldId ?: return ChartData.Empty

        val accumulator = mutableMapOf<String, Double>()
        var entryCount = 0
        for (entry in entries) {
            val numeric = (entry.fieldValues[numericFieldId] as? FieldValue.Numeric)?.value
                ?: continue
            if (numeric <= 0) continue
            when (val groupValue = entry.fieldValues[groupFieldId]) {
                is FieldValue.Choice -> {
                    accumulator[groupValue.value] = (accumulator[groupValue.value] ?: 0.0) + numeric
                    entryCount++
                }
                is FieldValue.MultiSelect -> {
                    groupValue.values.forEach { tag ->
                        accumulator[tag] = (accumulator[tag] ?: 0.0) + numeric
                    }
                    if (groupValue.values.isNotEmpty()) entryCount++
                }
                else -> Unit
            }
        }

        if (accumulator.isEmpty()) return ChartData.InsufficientData

        val sorted = accumulator.entries.sortedByDescending { it.value }
        val slices = sorted.mapIndexed { i, (label, value) ->
            ChartData.Pie.Slice(label, value, PALETTE[i % PALETTE.size])
        }
        val unit = if (config.showUnits) {
            fields.firstOrNull { it.id == numericFieldId }?.unit.orEmpty()
        } else ""
        return ChartData.Pie(
            slices = slices,
            aggregation = AggregationInfo(
                grouped = true,
                unit = null,
                bucketMillis = null,
                // Slices are always totals; the stored strategy is ignored.
                strategy = AggregationStrategy.SUM,
                entryCount = entryCount,
                pointCount = slices.size
            ),
            groupFieldName = fields.firstOrNull { it.id == groupFieldId }?.name.orEmpty(),
            anchoredEndMs = anchoredEndMs,
            unit = unit
        )
    }

    // ── Heatmap builder ───────────────────────────────────────────────────────

    /**
     * Aggregates entries into one value per calendar day, then lays the days out
     * into GitHub-style week columns. Heatmaps always bucket daily regardless of
     * the selected lookback — the lookback only sets how far back the grid runs.
     */
    private fun buildHeatmapData(
        config: ChartConfig,
        entries: List<EventEntry>,
        fields: List<EventField>,
        anchorMs: Long,
        anchoredEndMs: Long?,
        dayMath: DayMath
    ): ChartData {
        val fieldId = config.numericFieldIds.firstOrNull() ?: return ChartData.Empty
        val field = fields.firstOrNull { it.id == fieldId } ?: return ChartData.Empty
        val isBoolean = field.type == FieldType.BOOLEAN

        // Collect the day's values in chronological order so LATEST resolves to
        // the last entry of the day. Sorted input lets a day cursor carry the
        // current day's bounds forward, so the calendar is consulted once per
        // day with data rather than once per entry.
        val perDayValues = linkedMapOf<Long, MutableList<Double>>()
        var dayStart = Long.MAX_VALUE
        var dayEnd = Long.MIN_VALUE
        for (entry in entries.sortedBy { it.createdAt }) {
            val value = heatmapValue(entry.fieldValues[fieldId], isBoolean) ?: continue
            if (entry.createdAt !in dayStart until dayEnd) {
                dayStart = dayMath.midnightOf(entry.createdAt)
                dayEnd = dayMath.addDays(dayStart, 1)
            }
            perDayValues.getOrPut(dayStart) { mutableListOf() }.add(value)
        }
        if (perDayValues.isEmpty()) return ChartData.InsufficientData

        val perDayAggregated = perDayValues.mapValues { aggregate(it.value, config.aggregation) }

        // Grid runs from the window start (or earliest data for ALL) to the end
        // day, with the start backed up to the first day of its week so every
        // column is a full Sun–Sat (locale-aware) stack. ALL ends at the latest
        // entry — mirroring the cartesian ALL range — to avoid an empty tail when
        // the newest data is old; fixed windows end at the anchor (today, or the
        // latest entry when the now-anchored window would be empty) and start at
        // the same windowStartMs boundary the entry filter applied.
        val firstDataDay = perDayValues.keys.min()
        val lastDay = if (config.timeRangeDays == null) dayMath.midnightOf(perDayValues.keys.max())
                      else dayMath.midnightOf(anchorMs)
        val windowStartDay = if (config.timeRangeDays == null) firstDataDay
                             else windowStartMs(config, config.timeRangeDays, anchorMs, dayMath)
        val firstWeekday = dayMath.firstDayOfWeek
        val gridStart = startOfWeek(minOf(windowStartDay, lastDay), firstWeekday, dayMath)

        val columns = mutableListOf<ChartData.Heatmap.Week>()
        var week = arrayOfNulls<ChartData.Heatmap.Day>(7)
        // The grid starts on a week boundary and steps a day at a time, so the
        // row is the step count — no need to ask the calendar for each weekday.
        var row = 0
        var cursor = gridStart
        while (cursor <= lastDay) {
            week[row] = ChartData.Heatmap.Day(
                dateMs = cursor,
                value = perDayAggregated[cursor],
                entryCount = perDayValues[cursor]?.size ?: 0
            )
            if (row == 6) {
                columns.add(ChartData.Heatmap.Week(week.toList()))
                week = arrayOfNulls(7)
                row = 0
            } else {
                row++
            }
            cursor = dayMath.addDays(cursor, 1)
        }
        if (week.any { it != null }) columns.add(ChartData.Heatmap.Week(week.toList()))

        val dayValues = perDayAggregated.values
        val drawnDays = columns.flatMap { it.days }.filterNotNull().filter { it.entryCount > 0 }
        return ChartData.Heatmap(
            columns = columns,
            monthLabels = monthLabels(gridStart, columns.size, dayMath),
            weekdayLabels = weekdayLabels(firstWeekday),
            minValue = dayValues.min(),
            maxValue = dayValues.max(),
            diverging = dayValues.min() < 0.0,
            daysWithData = perDayValues.size,
            aggregation = AggregationInfo(
                grouped = true,
                unit = BucketUnit.DAY,
                bucketMillis = MS_PER_DAY,
                strategy = config.aggregation,
                entryCount = drawnDays.sumOf { it.entryCount },
                pointCount = drawnDays.size
            ),
            isBoolean = isBoolean,
            unit = if (config.showUnits && !isBoolean) field.unit else "",
            fieldName = field.name,
            anchoredEndMs = anchoredEndMs
        )
    }

    /** Yes/No → 1/0; numeric passes through; anything else is not heatmap-able. */
    private fun heatmapValue(value: FieldValue?, isBoolean: Boolean): Double? =
        if (isBoolean) (value as? FieldValue.Bool)?.let { if (it.value) 1.0 else 0.0 }
        else (value as? FieldValue.Numeric)?.value

    /** Row index 0..6 for a day, honoring the locale's first day of week. */
    private fun weekdayRow(dayMs: Long, firstWeekday: Int, dayMath: DayMath): Int =
        (dayMath.dayOfWeek(dayMs) - firstWeekday + 7) % 7

    /** Midnight of the first day of [dayMs]'s week. */
    private fun startOfWeek(dayMs: Long, firstWeekday: Int, dayMath: DayMath): Long =
        dayMath.addDays(dayMs, -weekdayRow(dayMs, firstWeekday, dayMath))

    /** Short weekday names in row order (e.g. Sun..Sat or Mon..Sun by locale). */
    private fun weekdayLabels(firstWeekday: Int): List<String> {
        val names = DateFormatSymbols.getInstance().shortWeekdays // [1]=Sun..[7]=Sat
        return (0 until 7).map { row -> names[(firstWeekday - 1 + row) % 7 + 1] }
    }

    /** A month label at the first column each calendar month appears over. */
    private fun monthLabels(
        gridStart: Long,
        columnCount: Int,
        dayMath: DayMath
    ): List<ChartData.Heatmap.MonthLabel> {
        val fmt = SimpleDateFormat("MMM", Locale.getDefault())
        val labels = mutableListOf<ChartData.Heatmap.MonthLabel>()
        var lastMonth = -1
        for (col in 0 until columnCount) {
            val columnStart = dayMath.addDays(gridStart, col * 7)
            val month = dayMath.monthOf(columnStart)
            if (month != lastMonth) {
                labels.add(ChartData.Heatmap.MonthLabel(col, fmt.format(Date(columnStart))))
                lastMonth = month
            }
        }
        return labels
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * True when [config] references fields that no longer fit their chart role:
     * a plotted field that is missing or no longer [FieldType.NUMERIC], or — for
     * pie charts — a group-by field that is missing or no longer a choice /
     * multi-select. Such a chart cannot be rendered and should prompt edit/delete.
     */
    private fun isStaleConfig(config: ChartConfig, fields: List<EventField>): Boolean {
        val byId = fields.associateBy { it.id }
        if (config.numericFieldIds.isEmpty()) return true
        // Heatmaps plot exactly one Numeric or Yes/No field, so they have their
        // own eligibility rule before the numeric-only check below.
        if (config.type == ChartType.HEATMAP) {
            val type = config.numericFieldIds.singleOrNull()?.let { byId[it]?.type }
            return type != FieldType.NUMERIC && type != FieldType.BOOLEAN
        }
        if (config.numericFieldIds.any { byId[it]?.type != FieldType.NUMERIC }) return true
        if (config.type == ChartType.PIE) {
            val groupType = config.groupByFieldId?.let { byId[it]?.type }
            if (groupType != FieldType.CHOICE && groupType != FieldType.MULTI_SELECT) return true
        }
        return false
    }

    private fun numericValues(entries: List<EventEntry>, fieldId: Long): List<Double> =
        entries.mapNotNull { (it.fieldValues[fieldId] as? FieldValue.Numeric)?.value }

    private fun aggregate(values: List<Double>, strategy: AggregationStrategy): Double =
        when (strategy) {
            AggregationStrategy.MEAN -> values.average()
            AggregationStrategy.SUM -> values.sum()
            AggregationStrategy.MIN -> values.min()
            AggregationStrategy.MAX -> values.max()
            AggregationStrategy.MEDIAN -> {
                val sorted = values.sorted()
                val mid = sorted.size / 2
                if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0
                else sorted[mid]
            }
            AggregationStrategy.LATEST -> values.last()
        }

    /** Label position for a bucket: its own midpoint, so 23/25-hour days sit right. */
    private fun midpoint(startMs: Long, endMs: Long): Long = startMs + (endMs - startMs) / 2
}

/**
 * Local-calendar day arithmetic over one reusable [Calendar].
 *
 * Every method assigns `timeInMillis` first, which recomputes all fields and
 * supersedes any earlier `set`, so a single instance answers any number of
 * questions in sequence. [ChartDataProcessor.process] creates one and threads it
 * through: a year-long heatmap used to allocate a calendar per entry plus two
 * per grid day, and each one of those re-reads the default zone and recomputes
 * its fields from scratch.
 *
 * Deliberately per-call rather than a shared instance on the processor. A
 * long-lived calendar would pin the time zone the process started in — the same
 * bug M10 fixed in the display formatters — and would make the object unsafe to
 * use from two charts at once.
 */
private class DayMath {

    private val cal: Calendar = Calendar.getInstance()

    /** The locale's first day of the week, `Calendar.SUNDAY`..`Calendar.SATURDAY`. */
    val firstDayOfWeek: Int get() = cal.firstDayOfWeek

    fun midnightOf(timestampMs: Long): Long = cal.run {
        timeInMillis = timestampMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /**
     * DST-safe day arithmetic: shifts a midnight timestamp by whole calendar
     * days, keeping the result on local midnight where a fixed 24-hour step
     * would land an hour off on either side of a transition. Shared by the
     * window filter, the cartesian buckets, and the heatmap grid — they have
     * to agree on where a day starts.
     */
    fun addDays(dayMs: Long, days: Int): Long = cal.run {
        timeInMillis = dayMs
        add(Calendar.DAY_OF_YEAR, days)
        timeInMillis
    }

    /** Midnight on the 1st of the month [monthsAgo] whole months before [anchorMs]'s. */
    fun firstOfMonth(anchorMs: Long, monthsAgo: Int): Long = cal.run {
        timeInMillis = anchorMs
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.MONTH, -monthsAgo)
        timeInMillis
    }

    /** `Calendar.SUNDAY`..`Calendar.SATURDAY` for the local day holding [timestampMs]. */
    fun dayOfWeek(timestampMs: Long): Int = cal.run {
        timeInMillis = timestampMs
        get(Calendar.DAY_OF_WEEK)
    }

    /** `Calendar.JANUARY`..`Calendar.DECEMBER` for the local day holding [timestampMs]. */
    fun monthOf(timestampMs: Long): Int = cal.run {
        timeInMillis = timestampMs
        get(Calendar.MONTH)
    }
}
