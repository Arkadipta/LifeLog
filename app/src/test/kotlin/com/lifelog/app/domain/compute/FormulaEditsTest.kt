package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the event editor refuses, and the preview of a formula (CF-06). */
class FormulaEditsTest {

    private fun field(id: Long, name: String, type: FieldType = FieldType.NUMERIC, formula: String? = null) =
        EventField(
            id = id, name = name, type = type,
            computedSpecJson = formula?.let { ComputedSpecCodec.encode(ComputedSpec(1, it)) }
        )

    private val height = field(1, "Height")
    private val weight = field(-1, "Weight")
    private val bmi = field(-2, "BMI", formula = "{-1} / {1}^2")
    private val adjusted = field(4, "Adjusted", formula = "{-2} * 2")
    private val newer = field(5, "Newer").copy(computedSpecJson = """{"version":99,"source":"{1}"}""")
    private val fields = listOf(height, weight, bmi, adjusted, newer)

    private fun entry(id: Long, createdAt: Long, vararg values: Pair<Long, FieldValue>) =
        EventEntry(id = id, eventTypeId = 1, fieldValues = mapOf(*values), createdAt = createdAt)

    private fun number(value: Double) = FieldValue.Numeric(value)

    @Test
    fun `a formula is checked as written and stored with ids`() {
        val edited = bmi.copy(computedSpecJson = null)
        val all = listOf(height, weight, edited)
        fun check(text: String) = FormulaEdits.check(edited, text, 2, all)

        val ok = check("[weight] / Height ^ 2") as FormulaCheck.Ok
        assertEquals(
            SpecState.Readable(ComputedSpec(1, "{-1} / {1} ^ 2", 2)),
            ComputedSpecCodec.decode(ok.computedSpecJson)
        )
        assertEquals(FormulaCheck.Invalid(FormulaError.EmptyFormula), check(" "))
        assertEquals(FormulaCheck.Invalid(FormulaError.UnknownFieldName("Waist", 0)), check("Waist * 2"))
        assertEquals(FormulaCheck.Invalid(FormulaError.Cycle(listOf("BMI", "BMI"))), check("BMI + 1"))
    }

    @Test
    fun `fields whose formula refers to a field`() {
        assertEquals(listOf(bmi), FormulaEdits.dependentsOf(1, fields))
        assertEquals(listOf(bmi), FormulaEdits.dependentsOf(-1, fields))
        assertEquals(listOf(adjusted), FormulaEdits.dependentsOf(-2, fields))
        assertEquals(emptyList<EventField>(), FormulaEdits.dependentsOf(4, fields))
    }

    @Test
    fun `what does not count as a dependent`() {
        val others = listOf(
            field(1, "Self", formula = "{1} + 1"),
            field(2, "Ignored", FieldType.TEXT, formula = "{1}"),
            field(3, "Broken", formula = "{1} +")
        )
        assertEquals(emptyList<EventField>(), FormulaEdits.dependentsOf(1, others))
    }

    @Test
    fun `users through other formulas, also in a cycle`() {
        assertEquals(setOf(-2L, 4L), FormulaEdits.allUsersOf(1, fields))
        val loop = listOf(field(1, "A", formula = "{2}"), field(2, "B", formula = "{1}"))
        assertEquals(setOf(1L, 2L), FormulaEdits.allUsersOf(1, loop))
    }

    @Test
    fun `formulas that block the save`() {
        assertEquals(emptyMap<Long, FormulaError>(), FormulaEdits.brokenFormulas(fields))
        assertEquals(
            mapOf(-2L to FormulaError.UnknownField(1)),
            FormulaEdits.brokenFormulas(fields - height)
        )
        assertEquals(
            mapOf(-2L to FormulaError.UnusableField("Height", FieldType.TEXT)),
            FormulaEdits.brokenFormulas(fields - height + height.copy(type = FieldType.TEXT))
        )
    }

    @Test
    fun `a formula from a newer version does not block the save`() {
        assertEquals(emptyMap<Long, FormulaError>(), FormulaEdits.brokenFormulas(listOf(newer)))
    }

    @Test
    fun `preview of the newest entry`() {
        val entries = listOf(
            entry(1, 200, 1L to number(2.0), -1L to number(80.0)),
            entry(3, 300, 1L to number(2.0), -1L to number(100.0)),
            entry(2, 300, 1L to number(2.0), -1L to number(60.0))
        )
        assertEquals(PreviewResult.Value(300, 25.0), FormulaEdits.preview(-2, fields, entries))
        assertEquals(PreviewResult.Value(300, 50.0), FormulaEdits.preview(4, fields, entries))
        assertEquals(PreviewResult.NoEntries, FormulaEdits.preview(-2, fields, emptyList()))
    }

    @Test
    fun `preview without a result names the empty fields`() {
        val noHeight = listOf(entry(1, 200, -1L to number(80.0)))
        assertEquals(PreviewResult.Missing(listOf("Height")), FormulaEdits.preview(-2, fields, noHeight))
        assertEquals(PreviewResult.Missing(listOf("BMI")), FormulaEdits.preview(4, fields, noHeight))
        // A value of another type than the field has now is not one.
        val text = listOf(entry(1, 200, 1L to FieldValue.Text("2"), -1L to number(80.0)))
        assertEquals(PreviewResult.Missing(listOf("Height")), FormulaEdits.preview(-2, fields, text))
        // Nothing is empty here; the division has no result.
        val zero = listOf(entry(1, 200, 1L to number(0.0), -1L to number(80.0)))
        assertEquals(PreviewResult.Missing(emptyList()), FormulaEdits.preview(-2, fields, zero))
    }
}
