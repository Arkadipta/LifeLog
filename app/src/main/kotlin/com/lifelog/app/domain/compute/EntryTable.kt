package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.FieldValue

/**
 * An event's entries as formulas see them: one row per entry, oldest first, entries of
 * the same time in the order of their ids.
 *
 * Only the fields named as inputs can be read. Entries keep the values of fields that were
 * since deleted or changed to another type, and those must not reach a formula.
 */
class EntryTable private constructor(
    val entryIds: LongArray,
    /** Each row's `createdAt`. */
    val timestamps: LongArray,
    private val values: List<Map<Long, FieldValue>>,
    private val inputFieldIds: Set<Long>
) {
    val size: Int get() = values.size

    /**
     * The stored numbers of a field, one per row. NaN where there is none: the entry has no
     * value, or one that is not a finite number, or the field is not an input.
     */
    fun column(fieldId: Long): DoubleArray {
        if (fieldId !in inputFieldIds) return DoubleArray(size) { Double.NaN }
        return DoubleArray(size) { row ->
            finiteOrMissing((values[row][fieldId] as? FieldValue.Numeric)?.value ?: Double.NaN)
        }
    }

    companion object {
        /** [entries] in any order; [inputFieldIds] are the event's current entered Number fields. */
        fun of(entries: List<EntryRow>, inputFieldIds: Set<Long>): EntryTable {
            val rows = entries.sortedWith(compareBy<EntryRow> { it.createdAt }.thenBy { it.id })
            return EntryTable(
                entryIds = LongArray(rows.size) { rows[it].id },
                timestamps = LongArray(rows.size) { rows[it].createdAt },
                values = rows.map { it.fieldValues },
                inputFieldIds = inputFieldIds
            )
        }

        /** A table of one entry on its own. Its id and time are not known here, and are 0. */
        fun ofRow(values: Map<Long, FieldValue>, inputFieldIds: Set<Long>): EntryTable =
            EntryTable(LongArray(1), LongArray(1), listOf(values), inputFieldIds)
    }
}
