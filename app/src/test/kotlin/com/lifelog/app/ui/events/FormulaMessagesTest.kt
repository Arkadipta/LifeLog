package com.lifelog.app.ui.events

import com.lifelog.app.domain.compute.FormulaError
import com.lifelog.app.domain.compute.ParseError
import com.lifelog.app.domain.compute.ParseErrorKind
import com.lifelog.app.domain.compute.PreviewResult
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.util.toShortDisplayDate
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the event editor says about formulas (CF-05 §3, CF-06). */
class FormulaMessagesTest {

    @Test
    fun errors() {
        val messages = mapOf(
            FormulaError.EmptyFormula to "Enter a formula.",
            FormulaError.Syntax(ParseError(ParseErrorKind.UNEXPECTED_TOKEN, 11, "Unexpected ')' at position 12."))
                to "Unexpected ')' at position 12.",
            FormulaError.UnknownField(9) to "This formula uses a field that no longer exists.",
            FormulaError.UnknownFieldName("PORT3", 0) to "There's no field called 'PORT3'.",
            FormulaError.AmbiguousFieldName("Weight", 0)
                to "Two fields are called 'Weight'. Rename one to use it in a formula.",
            FormulaError.UnusableField("Mood", FieldType.CHOICE)
                to "'Mood' is a Single Choice field. Formulas can only use Number and Yes/No fields.",
            FormulaError.Cycle(listOf("BMI", "Adjusted BMI", "BMI"))
                to "This formula refers back to itself: BMI → Adjusted BMI → BMI.",
            FormulaError.BadDecimals to "Decimals must be between 0 and 10."
        )
        messages.forEach { (error, message) -> assertEquals(message, error.message()) }
    }

    @Test
    fun `refused edits`() {
        assertEquals(
            "'Height' is used by the formula for 'BMI'. Edit or remove 'BMI' first.",
            EditBlock.FieldInUse("Height", listOf("BMI")).message()
        )
        assertEquals(
            "'Height' is used by the formulas for 'A', 'B' and 'C'. Edit or remove them first.",
            EditBlock.FieldInUse("Height", listOf("A", "B", "C")).message()
        )
        assertEquals(
            "Fix the formula for 'BMI' before saving. This formula uses a field that no longer exists.",
            EditBlock.BrokenFormula("BMI", FormulaError.UnknownField(1)).message()
        )
    }

    @Test
    fun preview() {
        val now = System.currentTimeMillis()
        val date = now.toShortDisplayDate()
        val value = PreviewResult.Value(now, 0.01234567)
        assertEquals("Latest entry ($date): 0.0123457 %", value.message("%", null))
        assertEquals("Latest entry ($date): 0.01 %", value.message("%", 2))
        assertEquals("Latest entry ($date): 3", PreviewResult.Value(now, 3.0).message("", null))
        assertEquals("Preview appears once this event has entries", PreviewResult.NoEntries.message("%", null))
        assertEquals("No value for the latest entry", PreviewResult.Missing(emptyList()).message("%", null))
        assertEquals(
            "No value for the latest entry (PORT2 is empty)", PreviewResult.Missing(listOf("PORT2")).message("%", null)
        )
        assertEquals(
            "No value for the latest entry (PORT1 and PORT2 are empty)",
            PreviewResult.Missing(listOf("PORT1", "PORT2")).message("%", null)
        )
    }
}
