package com.lifelog.app.domain

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldValue
import java.text.BreakIterator

/** One entry as the Timeline widget draws it, every text already shortened. */
data class WidgetRow(
    val entry: EventEntry,
    val lines: List<WidgetFieldLine>
)

data class WidgetFieldLine(val name: String, val value: String)

/** The rows of one widget update; [hasMore] when something fetched is not among them. */
data class WidgetRows(
    val rows: List<WidgetRow> = emptyList(),
    val hasMore: Boolean = false
)

/**
 * Decides how many entries one update of the Timeline widget can carry.
 *
 * The system passes an update on to the launcher in a single message. When that is too large it
 * is dropped, out of the app's sight, and the widget keeps showing old entries. So the rows are
 * chosen by estimated size, newest first, and the texts are shortened here, before both
 * estimating and drawing.
 *
 * The cost constants were measured on real updates (TimelineWidgetSizeTest) and rounded up.
 */
object WidgetRowBudget {

    /**
     * The most one update may take. On API 36 one of 511,796 bytes arrives and one of 557,928
     * is dropped; the rest is left for other messages on their way to the launcher.
     */
    const val MAX_UPDATE_BYTES = 400_000

    /** The longest text a widget shows, in UTF-16 units including the "…". */
    const val MAX_TEXT_LENGTH = 500

    /**
     * The most fields one row shows. With [MAX_TEXT_LENGTH] it keeps the largest possible row
     * inside [MAX_UPDATE_BYTES], so the newest entry can always be shown. The widget's card
     * also has room for no more: it nests the lines in groups of ten, and holds four groups.
     */
    const val MAX_LINES = 40

    // What the parts of one copy take, without their texts. Measured on API 36.
    /** Header, list and "Show more in app" row. */
    private const val FRAME_BYTES = 7_000
    private const val ROW_BYTES = 2_200
    /** The icon, event name and tag that lead a row when a widget shows several events. */
    private const val EVENT_BYTES = 1_800
    private const val LINE_BYTES = 900
    private const val NOTE_BYTES = 400

    /**
     * The newest of [entries] (given newest first) that fit when each row travels [copies]
     * times, without gaps and never fewer than one. [namesEvent] when the rows name their event.
     */
    fun fit(
        entries: List<EventEntry>,
        fieldsByType: Map<Long, List<EventField>>,
        copies: Int,
        namesEvent: Boolean,
        maxBytes: Int = MAX_UPDATE_BYTES
    ): WidgetRows {
        var used = FRAME_BYTES * copies
        var linesLeftOut = false
        val rows = mutableListOf<WidgetRow>()
        for (entry in entries) {
            val lines = fieldLines(entry, fieldsByType[entry.eventTypeId].orEmpty())
            val row = WidgetRow(entry.shortened(), lines.take(MAX_LINES))
            used += estimatedBytes(row, namesEvent) * copies
            if (used > maxBytes && rows.isNotEmpty()) break
            rows += row
            linesLeftOut = linesLeftOut || lines.size > MAX_LINES
        }
        return WidgetRows(rows, hasMore = linesLeftOut || rows.size < entries.size)
    }

    private fun fieldLines(entry: EventEntry, fields: List<EventField>): List<WidgetFieldLine> =
        fields.mapNotNull { field ->
            entry.fieldValues[field.id]?.let { value ->
                WidgetFieldLine(shorten(field.name), shorten(displayValue(field, value)))
            }
        }

    /** Field value with its unit appended for numeric fields ("120 mmHg"). */
    private fun displayValue(field: EventField, value: FieldValue): String {
        val display = value.displayString()
        return if (value is FieldValue.Numeric && field.unit.isNotBlank()) "$display ${field.unit}" else display
    }

    private fun EventEntry.shortened(): EventEntry = copy(
        eventTypeName = shorten(eventTypeName),
        eventTypeCategory = shorten(eventTypeCategory),
        note = shorten(note)
    )

    /** [text], cut between two whole characters and ended with "…" when it is too long. */
    fun shorten(text: String): String {
        if (text.length <= MAX_TEXT_LENGTH) return text
        val limit = MAX_TEXT_LENGTH - 1
        val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
        val end = if (characters.isBoundary(limit)) limit else characters.preceding(limit)
        return text.take(end).trimEnd() + "…"
    }

    /** What one copy of [row] takes. Text is sent as UTF-8: up to three bytes per UTF-16 unit. */
    private fun estimatedBytes(row: WidgetRow, namesEvent: Boolean): Int {
        val entry = row.entry
        var bytes = ROW_BYTES
        if (namesEvent) {
            bytes += EVENT_BYTES + utf8Bytes(entry.eventTypeName) + utf8Bytes(entry.eventTypeCategory)
        }
        row.lines.forEach { bytes += LINE_BYTES + utf8Bytes(it.name) + utf8Bytes(it.value) }
        if (entry.note.isNotBlank()) bytes += NOTE_BYTES + utf8Bytes(entry.note)
        return bytes
    }

    private fun utf8Bytes(text: String): Int = text.toByteArray().size
}
