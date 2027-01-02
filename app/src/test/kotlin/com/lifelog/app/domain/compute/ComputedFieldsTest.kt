package com.lifelog.app.domain.compute

import com.lifelog.app.domain.compute.ComputedFields.FieldState
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An event's field list → values for its entries (CF-04). */
class ComputedFieldsTest {

    private fun number(id: Long) = EventField(id = id, name = "N$id", type = FieldType.NUMERIC)

    private fun withSpec(id: Long, spec: String) = number(id).copy(computedSpecJson = spec)

    private fun formula(id: Long, source: String) =
        withSpec(id, ComputedSpecCodec.encode(ComputedSpec(version = 1, source = source)))

    private fun compile(vararg fields: EventField) = ComputedFields.compile(fields.toList())

    private fun values(vararg values: Pair<Long, Number>): Map<Long, FieldValue> =
        values.associate { (id, value) -> id to FieldValue.Numeric(value.toDouble()) }

    /** The results for entries holding [rows], after checking that both entry points agree. */
    private fun evaluate(
        computed: ComputedFields,
        vararg rows: Map<Long, FieldValue>
    ): List<Map<Long, Double>> {
        // Newest first, as the repository has them.
        val entries = rows.mapIndexed { i, values ->
            EventEntry(id = i + 1L, eventTypeId = 1, createdAt = 100L - i, fieldValues = values)
        }
        val table = computed.evaluateTable(entries)
        assertEquals(entries.map { it.id }.toSet(), table.keys)
        val results = entries.map { table.getValue(it.id) }
        assertEquals("row by row", results, rows.map { computed.evaluateRow(it) })
        return results
    }

    // region States

    @Test
    fun `an event without formulas is empty`() {
        val computed = compile(number(1), number(2))
        assertTrue(computed.isEmpty)
        assertEquals(emptySet<Long>(), computed.computedFieldIds)
        assertTrue(compile().isEmpty)
    }

    @Test
    fun `each kind of broken formula has its state and no values`() {
        val computed = compile(
            number(1),
            formula(10, "{1} + 1"),
            withSpec(11, "not json"),
            withSpec(12, """{"version":99,"source":"{1}"}"""),
            formula(13, "{1} +"),
            formula(14, "[N1] + 1"),
            formula(15, "N1"),
            formula(16, "{17}"),
            formula(17, "{16}"),
            formula(18, "{16} + 1"),
            formula(19, "{19}")
        )
        assertEquals(
            mapOf(
                10L to FieldState.OK,
                11L to FieldState.UNREADABLE,
                12L to FieldState.UNREADABLE,
                13L to FieldState.INVALID_FORMULA,
                14L to FieldState.INVALID_FORMULA,
                15L to FieldState.INVALID_FORMULA,
                16L to FieldState.UNRESOLVABLE,
                17L to FieldState.UNRESOLVABLE,
                18L to FieldState.UNRESOLVABLE,
                19L to FieldState.UNRESOLVABLE
            ),
            computed.states
        )
        assertEquals(computed.states.keys, computed.computedFieldIds)
        assertEquals(listOf(mapOf(10L to 3.0)), evaluate(computed, values(1L to 2)))
    }

    @Test
    fun `an event whose every formula is broken is not empty`() {
        val computed = compile(number(1), withSpec(10, ""))
        assertFalse(computed.isEmpty)
        assertEquals(listOf(emptyMap<Long, Double>()), evaluate(computed, values(1L to 2)))
    }

    @Test
    fun `a spec on a field that is not a number is neither computed nor an input`() {
        val computed = compile(
            number(1),
            formula(2, "{1}").copy(type = FieldType.TEXT),
            formula(10, "coalesce({2}, 7)")
        )
        assertEquals(setOf(10L), computed.computedFieldIds)
        assertEquals(listOf(mapOf(10L to 7.0)), evaluate(computed, values(1L to 1, 2L to 2)))
    }

    // endregion
    // region Values

    @Test
    fun `values are computed for each entry, and absent where there is none`() {
        val computed = compile(
            number(1), number(2),
            formula(10, "log(1 + {1} / 100) - log(1 + {2} / 100)"),
            formula(11, "{1} / {2}")
        )
        assertEquals(
            listOf(
                mapOf(10L to Math.log(1.5) - Math.log(1.25), 11L to 2.0),
                mapOf(10L to Math.log(1.5)),
                emptyMap()
            ),
            evaluate(
                computed,
                values(1L to 50, 2L to 25),
                values(1L to 50, 2L to 0),
                values(1L to 50)
            )
        )
        assertEquals(emptyMap<Long, Map<Long, Double>>(), computed.evaluateTable(emptyList()))
    }

    @Test
    fun `a formula can use Yes or No fields`() {
        val smoked = EventField(id = 1, name = "Smoked", type = FieldType.BOOLEAN)
        val computed = compile(smoked, number(2), formula(10, "{1} * {2}"))
        assertEquals(
            listOf(mapOf(10L to 5.0), mapOf(10L to 0.0), emptyMap()),
            evaluate(
                computed,
                values(2L to 5) + (1L to FieldValue.Bool(true)),
                values(2L to 5) + (1L to FieldValue.Bool(false)),
                values(2L to 5)
            )
        )
        // The same formula now reads other values of the same entries.
        assertNotEquals(computed, compile(number(1), number(2), formula(10, "{1} * {2}")))
    }

    @Test
    fun `a computed field can use another, listed before or after it`() {
        val computed = compile(formula(11, "{10} + 1"), formula(10, "{1} * 2"), number(1))
        assertEquals(listOf(mapOf(10L to 6.0, 11L to 7.0)), evaluate(computed, values(1L to 3)))
    }

    @Test
    fun `a formula never reads what is stored under a computed field`() {
        val computed = compile(
            number(1),
            formula(10, "{1} * 2"), formula(11, "{10}"),
            formula(12, "{1} +"), formula(13, "{12}")
        )
        val stored = values(1L to 3, 10L to 99, 12L to 99)
        assertEquals(listOf(mapOf(10L to 6.0, 11L to 6.0)), evaluate(computed, stored))
    }

    @Test
    fun `a reference to a deleted, retyped or unknown field is missing on every entry`() {
        val computed = compile(
            number(1),
            EventField(id = 3, name = "Retyped", type = FieldType.TEXT),
            formula(10, "{1} + {2}"), // 2 was deleted
            formula(11, "{1} + {3}"),
            formula(12, "{1} + {404}"),
            formula(13, "coalesce({2}, {3}, {404}, 0)")
        )
        assertEquals(setOf(FieldState.OK), computed.states.values.toSet())
        assertEquals(
            listOf(mapOf(13L to 0.0), mapOf(13L to 0.0)),
            evaluate(computed, values(1L to 1, 2L to 2, 3L to 3), values(1L to 4, 2L to 5, 3L to 6))
        )
    }

    @Test
    fun `merging replaces or drops what is stored under a computed field`() {
        val computed = compile(number(1), formula(10, "{1}"), formula(11, "{1} +"))
        val stored = values(1L to 3, 2L to 4, 10L to 99, 11L to 99)

        assertEquals(values(1L to 3, 2L to 4, 10L to 3), computed.merge(stored, mapOf(10L to 3.0)))
        assertEquals(values(1L to 3, 2L to 4), computed.merge(stored, emptyMap()))
    }

    // endregion
    // region Equality

    @Test
    fun `only a change that can change a value makes a difference`() {
        val original = compile(number(1), number(2), formula(10, "{1} * 2"))

        val same = compile(formula(10, "{1}*2"), number(1).copy(name = "Renamed"), number(3))
        assertEquals(original, same)
        assertEquals(original.hashCode(), same.hashCode())

        assertNotEquals(original, compile(number(1), number(2), formula(10, "{1} * 3")))
        assertNotEquals(original, compile(number(1), number(2), formula(11, "{1} * 2")))
        // The formula is the same, but it can no longer read its input.
        assertNotEquals(original, compile(number(2), formula(10, "{1} * 2")))
        assertNotEquals(original, compile(number(1), formula(1, "3"), formula(10, "{1} * 2")))
    }

    // endregion
}
