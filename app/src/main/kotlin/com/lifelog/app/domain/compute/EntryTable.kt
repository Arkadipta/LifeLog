package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue

/** Whether formulas can use entered fields of this type. Yes counts as 1, No as 0. */
val FieldType.isFormulaInput: Boolean
    get() = this == FieldType.NUMERIC || this == FieldType.BOOLEAN

/**
 * An event's entries as formulas see them: one row per entry, oldest first, entries of
 * the same time in the order of their ids.
 *
 * Only the fields named as inputs can be read, and only values of the type the field has now.
 * Entries keep the values of fields that were since deleted or changed to another type, and
 * those must not reach a formula.
 */
class EntryTable private constructor(
    val entryIds: LongArray,
    /** Each row's `createdAt`. */
    val timestamps: LongArray,
    private val values: List<Map<Long, FieldValue>>,
    private val inputs: Map<Long, FieldType>
) {
    val size: Int get() = values.size

    /**
     * The stored values of a field as numbers, one per row. NaN where there is none: the entry
     * has no value, or one that does not fit the field's type or is not finite, or the field is
     * not an input.
     */
    fun column(fieldId: Long): DoubleArray {
        val type = inputs[fieldId]
        return DoubleArray(size) { row ->
            val value = values[row][fieldId]
            when {
                type == FieldType.NUMERIC && value is FieldValue.Numeric -> finiteOrMissing(value.value)
                type == FieldType.BOOLEAN && value is FieldValue.Bool -> if (value.value) 1.0 else 0.0
                else -> Double.NaN
            }
        }
    }

    companion object {
        /**
         * [entries] in any order. [inputs] are the event's current entered fields that
         * formulas can use, with their types ([isFormulaInput]).
         */
        fun of(entries: List<EntryRow>, inputs: Map<Long, FieldType>): EntryTable {
            val rows = entries.sortedWith(compareBy<EntryRow> { it.createdAt }.thenBy { it.id })
            return EntryTable(
                entryIds = LongArray(rows.size) { rows[it].id },
                timestamps = LongArray(rows.size) { rows[it].createdAt },
                values = rows.map { it.fieldValues },
                inputs = inputs
            )
        }

        /** A table of one entry on its own. Its id and time are not known here, and are 0. */
        fun ofRow(values: Map<Long, FieldValue>, inputs: Map<Long, FieldType>): EntryTable =
            EntryTable(LongArray(1), LongArray(1), listOf(values), inputs)
    }
}
