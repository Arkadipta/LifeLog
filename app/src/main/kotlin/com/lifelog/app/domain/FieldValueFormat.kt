package com.lifelog.app.domain

import com.lifelog.app.domain.compute.ComputedSpecCodec
import com.lifelog.app.domain.compute.SpecState
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldValue
import com.lifelog.app.domain.model.isComputed
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * How a field's value is written wherever entries are shown. Entered values are shown as they
 * were typed; computed ones are rounded. Only what is shown is rounded, never the value.
 */
object FieldValueFormat {

    private val ROUNDING = RoundingMode.HALF_EVEN

    /** The digits an automatic value keeps, unless it has more before the decimal point. */
    private const val SIGNIFICANT_DIGITS = 6

    /** From here on a Double has no reliable decimals left, and plain digits get very long. */
    private const val TOO_LARGE = 1e15
    private const val TOO_SMALL = 1e-9

    /**
     * The decimals chosen for each of [fields] that is computed; one on automatic is absent.
     * Decodes the formulas, so call it once per list of fields, not once per value.
     */
    fun decimalsFor(fields: List<EventField>): Map<Long, Int> = buildMap {
        for (field in fields) {
            if (!field.isComputed) continue
            val spec = field.computedSpecJson?.let(ComputedSpecCodec::decode) as? SpecState.Readable
            spec?.spec?.decimals?.let { put(field.id, it) }
        }
    }

    /** [value] with its unit. [decimals] is the field's from [decimalsFor]; null is automatic. */
    fun display(field: EventField, value: FieldValue, decimals: Int?): String = when {
        value !is FieldValue.Numeric -> value.displayString()
        field.isComputed -> displayComputed(value.value, field.unit, decimals)
        else -> withUnit(value.displayString(), field.unit)
    }

    /** A formula's result with its [unit]. */
    fun displayComputed(value: Double, unit: String, decimals: Int?): String =
        withUnit(rounded(value, decimals), unit)

    private fun withUnit(number: String, unit: String) = if (unit.isBlank()) number else "$number $unit"

    private fun rounded(value: Double, decimals: Int?): String {
        if (!value.isFinite() || abs(value) >= TOO_LARGE) return value.toString()
        val exact = BigDecimal.valueOf(value)
        if (decimals != null) return exact.setScale(decimals, ROUNDING).toPlainString()

        if (exact.signum() == 0) return "0"
        if (abs(value) < TOO_SMALL) return value.toString()
        // Zero or negative for a value below 1, whose leading zeros are not significant.
        val digitsBeforePoint = exact.precision() - exact.scale()
        val scale = (SIGNIFICANT_DIGITS - digitsBeforePoint).coerceAtLeast(0)
        return exact.setScale(scale, ROUNDING).stripTrailingZeros().toPlainString()
    }
}
