package com.lifelog.app.ui.events

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks down [EntryFormState.toEventEntry] — the guard that keeps the entry
 * form from ever saving a foreign key it didn't load. The type id must come
 * from the loaded event type (editing from the Timeline used to pass 0L in and
 * corrupt the edited entry), and a form with no resolved type must not produce
 * an entry at all (deleted event behind a stale widget or notification).
 */
class EntryFormStateTest {

    private val bloodPressure = EventType(id = 42L, name = "Blood Pressure")

    @Test
    fun `edited entry keeps the type id it was loaded with`() {
        val state = EntryFormState(
            eventType = bloodPressure,
            existingEntryId = 7L,
            fieldValues = mapOf(1L to FieldValue.Numeric(120.0)),
            note = "after coffee",
            createdAt = 1_700_000_000_000L
        )

        val entry = state.toEventEntry()!!

        assertEquals(42L, entry.eventTypeId)
        assertEquals(7L, entry.id)
        assertEquals(mapOf<Long, FieldValue>(1L to FieldValue.Numeric(120.0)), entry.fieldValues)
        assertEquals("after coffee", entry.note)
        assertEquals(1_700_000_000_000L, entry.createdAt)
    }

    @Test
    fun `new entry carries the loaded type id and no existing id`() {
        val state = EntryFormState(eventType = bloodPressure)

        val entry = state.toEventEntry()!!

        assertEquals(42L, entry.eventTypeId)
        assertEquals(0L, entry.id)
    }

    @Test
    fun `no loaded event type means nothing to save`() {
        val state = EntryFormState(
            eventType = null,
            existingEntryId = 7L,
            fieldValues = mapOf(1L to FieldValue.Numeric(120.0))
        )

        assertNull(state.toEventEntry())
    }

    private val requiredWeight = EventField(id = 1L, name = "Weight", type = FieldType.NUMERIC, isRequired = true)
    private val optionalNote = EventField(id = 2L, name = "Notes", type = FieldType.TEXT, isRequired = false)
    private val requiredMood = EventField(id = 3L, name = "Mood", type = FieldType.CHOICE, isRequired = true)

    @Test
    fun `required fields with no value are flagged`() {
        val state = EntryFormState(
            eventType = bloodPressure.copy(fields = listOf(requiredWeight, optionalNote, requiredMood)),
            fieldValues = emptyMap()
        )

        assertEquals(setOf(1L, 3L), state.missingRequiredFieldIds())
    }

    @Test
    fun `a required field with a value is not flagged`() {
        val state = EntryFormState(
            eventType = bloodPressure.copy(fields = listOf(requiredWeight, optionalNote, requiredMood)),
            fieldValues = mapOf(
                1L to FieldValue.Numeric(70.0),
                3L to FieldValue.Choice("Good")
            )
        )

        assertTrue(state.missingRequiredFieldIds().isEmpty())
    }

    @Test
    fun `optional fields are never flagged`() {
        val state = EntryFormState(
            eventType = bloodPressure.copy(fields = listOf(optionalNote)),
            fieldValues = emptyMap()
        )

        assertTrue(state.missingRequiredFieldIds().isEmpty())
    }

    @Test
    fun `no loaded event type has nothing to flag`() {
        val state = EntryFormState(eventType = null)

        assertTrue(state.missingRequiredFieldIds().isEmpty())
    }

    // Computed fields

    private val port1 = EventField(id = 11L, name = "PORT1", type = FieldType.NUMERIC)
    private val port2 = EventField(id = 12L, name = "PORT2", type = FieldType.NUMERIC)
    private val spread = EventField(
        id = 13L, name = "Spread", type = FieldType.NUMERIC, isRequired = true,
        computedSpecJson = """{"version":1,"source":"{11} - {12}"}"""
    )
    private val portfolio = EventType(id = 7L, name = "Portfolio", fields = listOf(port1, spread, port2))

    @Test
    fun `computed values follow the inputs`() {
        val first = EntryFormState().withEventType(portfolio).withFieldValue(11L, FieldValue.Numeric(5.0))
        assertNull(first.shownValue(spread))

        val both = first.withFieldValue(12L, FieldValue.Numeric(2.0))
        assertEquals(FieldValue.Numeric(3.0), both.shownValue(spread))
        assertEquals(FieldValue.Numeric(1.0), both.withFieldValue(12L, FieldValue.Numeric(4.0)).shownValue(spread))

        assertNull(both.withFieldValue(11L, null).shownValue(spread))
    }

    @Test
    fun `computed values are there as soon as an entry is loaded, and follow its event`() {
        val loaded = EntryFormState(
            fieldValues = mapOf(11L to FieldValue.Numeric(5.0), 12L to FieldValue.Numeric(2.0))
        ).withEventType(portfolio)
        assertEquals(FieldValue.Numeric(3.0), loaded.shownValue(spread))

        val sum = spread.copy(computedSpecJson = """{"version":1,"source":"{11} + {12}"}""")
        val changed = loaded.withEventType(portfolio.copy(fields = listOf(port1, sum, port2)))
        assertEquals(FieldValue.Numeric(7.0), changed.shownValue(sum))
    }

    @Test
    fun `a value stored under a computed field is not shown`() {
        val stale = mapOf<Long, FieldValue>(13L to FieldValue.Numeric(99.0), 11L to FieldValue.Numeric(5.0))
        val state = EntryFormState(fieldValues = stale).withEventType(portfolio)
        assertNull(state.shownValue(spread))
        assertEquals(
            FieldValue.Numeric(3.0),
            state.withFieldValue(12L, FieldValue.Numeric(2.0)).shownValue(spread)
        )
    }

    @Test
    fun `a broken formula has no value`() {
        val broken = spread.copy(computedSpecJson = """{"version":1,"source":"{11} - {99}"}""")
        val state = EntryFormState().withEventType(portfolio.copy(fields = listOf(port1, broken)))
            .withFieldValue(11L, FieldValue.Numeric(5.0))
        assertNull(state.shownValue(broken))
    }

    @Test
    fun `a computed field is never missing and never saved`() {
        val state = EntryFormState().withEventType(portfolio)
        assertTrue(state.missingRequiredFieldIds().isEmpty())

        val entry = state.withFieldValue(11L, FieldValue.Numeric(5.0))
            .withFieldValue(12L, FieldValue.Numeric(2.0)).toEventEntry()!!
        assertEquals(setOf(11L, 12L), entry.fieldValues.keys)
    }

    @Test
    fun `a value coming in clears its required error`() {
        val state = EntryFormState(fieldErrors = setOf(11L, 12L)).withEventType(portfolio)
        assertEquals(setOf(12L), state.withFieldValue(11L, FieldValue.Numeric(5.0)).fieldErrors)
        assertEquals(setOf(11L, 12L), state.withFieldValue(11L, null).fieldErrors)
    }

    // withOptionSelected — how a just-added option lands in the field's value.

    @Test
    fun `choice selects the added option, replacing any previous selection`() {
        val value = FieldValue.Choice("Good").withOptionSelected(FieldType.CHOICE, "Great")

        assertEquals(FieldValue.Choice("Great"), value)
    }

    @Test
    fun `multi-select appends the added option to the current selection`() {
        val value = FieldValue.MultiSelect(listOf("Rice"))
            .withOptionSelected(FieldType.MULTI_SELECT, "Dal")

        assertEquals(FieldValue.MultiSelect(listOf("Rice", "Dal")), value)
    }

    @Test
    fun `multi-select with no value starts a selection from the added option`() {
        val value = (null as FieldValue?).withOptionSelected(FieldType.MULTI_SELECT, "Dal")

        assertEquals(FieldValue.MultiSelect(listOf("Dal")), value)
    }

    @Test
    fun `multi-select does not duplicate an already-selected option`() {
        val value = FieldValue.MultiSelect(listOf("Rice", "Dal"))
            .withOptionSelected(FieldType.MULTI_SELECT, "Dal")

        assertEquals(FieldValue.MultiSelect(listOf("Rice", "Dal")), value)
    }

    @Test
    fun `types without options keep their value unchanged`() {
        val value = FieldValue.Numeric(120.0).withOptionSelected(FieldType.NUMERIC, "Dal")

        assertEquals(FieldValue.Numeric(120.0), value)
    }
}
