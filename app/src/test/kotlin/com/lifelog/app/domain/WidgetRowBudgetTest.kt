package com.lifelog.app.domain

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetRowBudgetTest {

    private fun fields(count: Int) = List(count) {
        EventField(id = it + 1L, eventTypeId = 1, name = "Field $it", type = FieldType.NUMERIC, unit = "kg")
    }

    /** Newest first, like the repository's reads: ids count down. */
    private fun entries(count: Int, fieldCount: Int = 2, note: String = "") = List(count) { i ->
        EventEntry(
            id = (count - i).toLong(),
            eventTypeId = 1,
            eventTypeName = "Weight",
            fieldValues = (1L..fieldCount).associateWith { FieldValue.Numeric(70.5) },
            note = note
        )
    }

    private fun fit(
        entries: List<EventEntry>,
        fieldCount: Int = 2,
        copies: Int = 2,
        namesEvent: Boolean = true,
        maxBytes: Int = WidgetRowBudget.MAX_UPDATE_BYTES
    ) = WidgetRowBudget.fit(entries, mapOf(1L to fields(fieldCount)), copies, namesEvent, maxBytes)

    @Test
    fun `everything fits`() {
        val entries = entries(10, note = "after lunch")
        val result = fit(entries)
        assertEquals(entries, result.rows.map { it.entry })
        assertFalse(result.hasMore)
        assertEquals(
            listOf(WidgetFieldLine("Field 0", "70.5 kg"), WidgetFieldLine("Field 1", "70.5 kg")),
            result.rows.first().lines
        )
    }

    @Test
    fun `no entries`() {
        assertEquals(WidgetRows(), fit(emptyList()))
    }

    @Test
    fun `the cut keeps the newest without gaps`() {
        val entries = entries(50, fieldCount = 10)
        val result = fit(entries, fieldCount = 10)
        assertTrue(result.hasMore)
        assertTrue(result.rows.size in 2 until 50)
        assertEquals(entries.take(result.rows.size), result.rows.map { it.entry })
    }

    @Test
    fun `a small entry after one that does not fit is not pulled forward`() {
        val big = entries(3, note = "x".repeat(400))
        val small = entries(1).map { it.copy(id = 99, fieldValues = emptyMap()) }
        val room = 2 * 7_000 + 2 * 2 * 7_000
        assertEquals(big.take(2), fit(big + small, maxBytes = room).rows.map { it.entry })
    }

    @Test
    fun `the newest entry is kept even when over the budget`() {
        val result = fit(entries(3), maxBytes = 1)
        assertEquals(listOf(3L), result.rows.map { it.entry.id })
        assertTrue(result.hasMore)
    }

    @Test
    fun `more fields, longer text, more copies or the event's name mean fewer rows`() {
        val plain = fit(entries(50, fieldCount = 3), fieldCount = 3).rows.size
        assertTrue(plain < 50)
        assertTrue(fit(entries(50, fieldCount = 6), fieldCount = 6).rows.size < plain)
        assertTrue(fit(entries(50, fieldCount = 3, note = "x".repeat(400)), fieldCount = 3).rows.size < plain)
        assertTrue(fit(entries(50, fieldCount = 3), fieldCount = 3, copies = 3).rows.size < plain)
        assertTrue(fit(entries(50, fieldCount = 3), fieldCount = 3, namesEvent = false).rows.size > plain)
    }

    @Test
    fun `text outside Latin counts by its encoded size`() {
        val latin = fit(entries(50, note = "x".repeat(400))).rows.size
        val bengali = fit(entries(50, note = "\u0995".repeat(400))).rows.size
        assertTrue("$bengali < $latin", bengali < latin)
    }

    @Test
    fun `the largest possible row fits`() {
        val long = "\u0995".repeat(5_000)
        val fields = List(200) { EventField(id = it + 1L, eventTypeId = 1, name = long, type = FieldType.TEXT) }
        val entry = EventEntry(
            id = 1,
            eventTypeId = 1,
            eventTypeName = long,
            eventTypeCategory = long,
            fieldValues = fields.associate { it.id to FieldValue.Text(long) },
            note = long
        )
        // Followed by an empty one, which is only added while the first is inside the budget.
        val empty = EventEntry(id = 2, eventTypeId = 2)
        val result = WidgetRowBudget.fit(listOf(entry, empty), mapOf(1L to fields), 2, namesEvent = true)
        assertEquals(2, result.rows.size)
        assertEquals(WidgetRowBudget.MAX_LINES, result.rows.first().lines.size)
        assertTrue("fields left out are disclosed", result.hasMore)
    }

    @Test
    fun `fields without a value have no line`() {
        val entry = entries(1).single().copy(fieldValues = mapOf(2L to FieldValue.Numeric(1.0)))
        assertEquals(listOf(WidgetFieldLine("Field 1", "1 kg")), fit(listOf(entry)).rows.single().lines)
    }

    @Test
    fun `a computed value is rounded as its formula says`() {
        val computed = fields(1).single().copy(computedSpecJson = """{"version":1,"source":"1/3","decimals":2}""")
        val entry = entries(1).single().copy(fieldValues = mapOf(1L to FieldValue.Numeric(1.0 / 3)))
        val result = WidgetRowBudget.fit(listOf(entry), mapOf(1L to listOf(computed)), 2, namesEvent = true)
        assertEquals(listOf(WidgetFieldLine("Field 0", "0.33 kg")), result.rows.single().lines)
    }

    @Test
    fun `text is shortened only beyond the limit`() {
        val exact = "x".repeat(WidgetRowBudget.MAX_TEXT_LENGTH)
        assertEquals(exact, WidgetRowBudget.shorten(exact))
        assertEquals("x".repeat(WidgetRowBudget.MAX_TEXT_LENGTH - 1) + "…", WidgetRowBudget.shorten(exact + "x"))
    }

    @Test
    fun `shortening does not split an emoji`() {
        val limit = WidgetRowBudget.MAX_TEXT_LENGTH - 1
        // Two UTF-16 units, the second one just past the cut.
        val text = "x".repeat(limit - 1) + "\uD83D\uDE00".repeat(5)
        assertEquals("x".repeat(limit - 1) + "…", WidgetRowBudget.shorten(text))
    }

    @Test
    fun `every text of a row is shortened`() {
        val long = "y".repeat(5_000)
        val entry = EventEntry(
            id = 1, eventTypeId = 1, eventTypeName = long, eventTypeCategory = long,
            fieldValues = mapOf(1L to FieldValue.Text(long)), note = long
        )
        val field = EventField(id = 1, eventTypeId = 1, name = long, type = FieldType.TEXT)
        val row = WidgetRowBudget.fit(listOf(entry), mapOf(1L to listOf(field)), 2, true).rows.single()
        val short = WidgetRowBudget.shorten(long)
        assertEquals(listOf(WidgetFieldLine(short, short)), row.lines)
        assertEquals(listOf(short, short, short), with(row.entry) { listOf(eventTypeName, eventTypeCategory, note) })
    }
}
