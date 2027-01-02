package com.lifelog.app.domain

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class FieldValueFormatTest {

    private fun computed(id: Long = 1, decimals: Int? = null, unit: String = "") = EventField(
        id = id, name = "F$id", type = FieldType.NUMERIC, unit = unit,
        computedSpecJson = """{"version":1,"source":"{9}"${decimals?.let { ""","decimals":$it""" }.orEmpty()}}"""
    )

    private fun shown(value: Double, decimals: Int? = null) =
        FieldValueFormat.display(computed(), FieldValue.Numeric(value), decimals)

    @Test
    fun `automatic keeps six significant digits`() {
        assertEquals("0.0123457", shown(0.012345678901234567))
        assertEquals("-0.0123457", shown(-0.012345678901234567))
        assertEquals("0.3", shown(0.1 + 0.2))
        assertEquals("0.333333", shown(1.0 / 3))
        assertEquals("66.6667", shown(200.0 / 3))
        assertEquals("70.5", shown(70.5))
        assertEquals("10", shown(9.9999999))
    }

    @Test
    fun `automatic never rounds off digits before the decimal point`() {
        assertEquals("3", shown(3.0))
        assertEquals("1234567", shown(1_234_567.0))
        assertEquals("1234568", shown(1_234_567.89))
        assertEquals("1000000", shown(999_999.9))
        assertEquals("999999999999999", shown(999_999_999_999_999.0))
        assertEquals("12000000000", shown(1.2e10))
    }

    @Test
    fun `chosen decimals are always all shown`() {
        assertEquals("3.00", shown(3.0, 2))
        assertEquals("0.01", shown(0.0123456, 2))
        assertEquals("1234567.9", shown(1_234_567.89, 1))
        assertEquals("67", shown(200.0 / 3, 0))
        assertEquals("0.0123456789", shown(0.0123456789, 10))
    }

    /** On the number as it is written, to the even digit (P-27). */
    @Test
    fun ties() {
        assertEquals("0.12", shown(0.125, 2))
        assertEquals("0.14", shown(0.135, 2))
        assertEquals("2", shown(2.5, 0))
        assertEquals("1.23456", shown(1.234565))
    }

    @Test
    fun `zero has no sign`() {
        assertEquals("0", shown(0.0))
        assertEquals("0", shown(-0.0))
        assertEquals("0", shown(-0.4, 0))
        assertEquals("0.00", shown(-0.001, 2))
    }

    @Test
    fun `very large and very small values`() {
        assertEquals("1.0E15", shown(1e15))
        assertEquals("-2.5E300", shown(-2.5e300))
        assertEquals("2.5E300", shown(2.5e300, 2))
        assertEquals("1.0E-10", shown(1e-10))
        assertEquals("0.000000001", shown(1e-9))
        assertEquals("0.00", shown(1e-10, 2))
    }

    @Test
    fun `the unit follows a number`() {
        assertEquals("0.33 %", FieldValueFormat.display(computed(unit = "%"), FieldValue.Numeric(1.0 / 3), 2))
        val entered = EventField(id = 1, name = "Weight", type = FieldType.NUMERIC, unit = "kg")
        assertEquals("70.5 kg", FieldValueFormat.display(entered, FieldValue.Numeric(70.5), null))
        // Stored before the field became a Number field.
        assertEquals("heavy", FieldValueFormat.display(entered, FieldValue.Text("heavy"), null))
    }

    @Test
    fun `entered values are shown as they are`() {
        val values = listOf(
            FieldValue.Numeric(0.012345678901234567), FieldValue.Numeric(1234567.891), FieldValue.Numeric(5.0),
            FieldValue.Text("a"), FieldValue.Bool(true), FieldValue.Choice("b"),
            FieldValue.MultiSelect(listOf("a", "b"))
        )
        val field = EventField(id = 1, name = "F", type = FieldType.NUMERIC)
        values.forEach { assertEquals(it.displayString(), FieldValueFormat.display(field, it, null)) }
    }

    @Test
    fun `decimals are read from the formulas`() {
        val fields = listOf(
            computed(1, decimals = 2), computed(2), computed(3, decimals = 0),
            EventField(id = 4, name = "Entered", type = FieldType.NUMERIC),
            computed(5).copy(computedSpecJson = "damaged"),
            computed(6, decimals = 2).copy(type = FieldType.TEXT)
        )
        assertEquals(mapOf(1L to 2, 3L to 0), FieldValueFormat.decimalsFor(fields))
    }
}
