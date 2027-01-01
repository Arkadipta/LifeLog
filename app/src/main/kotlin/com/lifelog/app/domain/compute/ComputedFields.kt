package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import com.lifelog.app.domain.model.isComputed

/**
 * The computed fields of one event, ready to evaluate over its entries. A field whose formula
 * cannot be used has no values; it never causes an exception and does not stop the others.
 *
 * Two instances are equal when they give the same values for the same entries.
 */
class ComputedFields private constructor(
    /** Every computed field of the event, whether or not its formula can be used. */
    val states: Map<Long, FieldState>,
    private val exprs: Map<Long, Expr>,
    /** The entered Number fields that [exprs] use. */
    private val inputFieldIds: Set<Long>
) {
    enum class FieldState {
        OK,

        /** The stored spec is damaged, or was written by a newer version of the app. */
        UNREADABLE,

        /** The formula does not parse, or refers to a field by name. */
        INVALID_FORMULA,

        /** The field is on a cycle, or uses a field that is. */
        UNRESOLVABLE
    }

    val computedFieldIds: Set<Long> get() = states.keys

    /** Whether the event has no computed fields at all. */
    val isEmpty: Boolean get() = states.isEmpty()

    /** Entry id → field id → value, for [entries] in any order. Reads the values of every entry. */
    fun evaluateTable(entries: List<EntryRow>): Map<Long, Map<Long, Double>> {
        val table = EntryTable.of(entries, inputFieldIds)
        val columns = ComputedGraph.evaluateAll(exprs, table)
        return buildMap(table.size) {
            table.entryIds.forEachIndexed { row, entryId -> put(entryId, valuesAt(row, columns)) }
        }
    }

    /** Field id → value for one entry, from its stored [values] alone. */
    fun evaluateRow(values: Map<Long, FieldValue>): Map<Long, Double> =
        valuesAt(0, ComputedGraph.evaluateAll(exprs, EntryTable.ofRow(values, inputFieldIds)))

    /**
     * An entry's [stored] values with its computed [results] added. Anything stored under the
     * id of a computed field is dropped, also when there is no result to replace it.
     */
    fun merge(stored: Map<Long, FieldValue>, results: Map<Long, Double>): Map<Long, FieldValue> =
        stored - computedFieldIds + results.mapValues { FieldValue.Numeric(it.value) }

    private fun valuesAt(row: Int, columns: Map<Long, DoubleArray>): Map<Long, Double> = buildMap {
        columns.forEach { (fieldId, column) -> if (!column[row].isNaN()) put(fieldId, column[row]) }
    }

    override fun equals(other: Any?): Boolean = this === other || other is ComputedFields &&
        states == other.states &&
        exprs == other.exprs &&
        inputFieldIds == other.inputFieldIds

    override fun hashCode(): Int =
        31 * (31 * states.hashCode() + exprs.hashCode()) + inputFieldIds.hashCode()

    companion object {
        /** [fields] are all the fields of one event. Never throws. */
        fun compile(fields: List<EventField>): ComputedFields {
            val states = mutableMapOf<Long, FieldState>()
            val exprs = mutableMapOf<Long, Expr>()
            for (field in fields) {
                if (!field.isComputed) continue
                val spec = field.computedSpecJson?.let(ComputedSpecCodec::decode)
                val expr = (spec as? SpecState.Readable)?.let { parse(it.spec.source) }
                states[field.id] = when {
                    spec !is SpecState.Readable -> FieldState.UNREADABLE
                    expr == null -> FieldState.INVALID_FORMULA
                    else -> FieldState.OK
                }
                if (expr != null) exprs[field.id] = expr
            }
            val unresolvable = ComputedGraph.resolve(exprs).unresolvable
            unresolvable.forEach { states[it] = FieldState.UNRESOLVABLE }
            exprs -= unresolvable

            // Only current entered Number fields can be read. Entries keep the values of fields
            // that were since deleted or retyped, and those must not reach a formula.
            val used = exprs.values.flatMapTo(mutableSetOf()) { ComputedGraph.references(it) }
            val inputFieldIds = fields
                .filter { it.type == FieldType.NUMERIC && !it.isComputed && it.id in used }
                .mapTo(mutableSetOf()) { it.id }
            return ComputedFields(states, exprs, inputFieldIds)
        }

        /** The tree of a stored formula, or null if it cannot be evaluated. */
        private fun parse(source: String): Expr? {
            val parsed = ExprParser.parse(source) as? ParseResult.Ok ?: return null
            return parsed.expr.takeIf { parsed.tokens.none { it.kind == TokenKind.FIELD_NAME } }
        }
    }
}
