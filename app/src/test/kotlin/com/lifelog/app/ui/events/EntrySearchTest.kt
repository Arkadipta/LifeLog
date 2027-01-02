package com.lifelog.app.ui.events

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** Event Detail's search matches what the cards show. */
class EntrySearchTest {

    private val weight = EventField(id = 1, name = "Weight", type = FieldType.NUMERIC, unit = "kg")
    private val ratio = EventField(
        id = 2, name = "Ratio", type = FieldType.NUMERIC,
        computedSpecJson = """{"version":1,"source":"{1}/3","decimals":2}"""
    )

    private fun entry(id: Long, values: Map<Long, FieldValue>, note: String = "") =
        EventEntry(id = id, eventTypeId = 1, fieldValues = values, note = note)

    private val entries = listOf(
        entry(1, mapOf(1L to FieldValue.Numeric(80.0), 2L to FieldValue.Numeric(80.0 / 3))),
        entry(2, mapOf(1L to FieldValue.Numeric(71.0), 2L to FieldValue.Numeric(71.0 / 3)), note = "After Lunch"),
        // Of a field that was deleted.
        entry(3, mapOf(9L to FieldValue.Text("Ghost")))
    )

    private fun search(query: String) = entries.matching(query, listOf(weight, ratio)).map { it.id }

    @Test
    fun `computed values match as rounded, not as calculated`() {
        assertEquals(listOf(1L), search("26.67"))
        assertEquals(emptyList<Long>(), search("26.66"))
    }

    @Test
    fun `entered values match with their unit`() {
        assertEquals(listOf(1L), search("80 KG"))
        assertEquals(listOf(1L, 2L), search("kg"))
    }

    @Test
    fun `notes, deleted fields and blank queries`() {
        assertEquals(listOf(2L), search("lunch"))
        assertEquals(listOf(3L), search("ghost"))
        assertEquals(listOf(1L, 2L, 3L), search(" "))
    }
}
