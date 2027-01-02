package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.isComputed

/** What a formula gives for the event's newest entry. */
sealed interface PreviewResult {
    data object NoEntries : PreviewResult

    /** [createdAt] is the entry's. */
    data class Value(val createdAt: Long, val value: Double) : PreviewResult

    /** No result. [emptyFields] are the names of the fields in the formula that have no value. */
    data class Missing(val emptyFields: List<String>) : PreviewResult
}

sealed interface FormulaCheck {
    /** [computedSpecJson] is the formula as it is stored. */
    data class Ok(val computedSpecJson: String) : FormulaCheck

    /** [error] is the most fundamental problem. */
    data class Invalid(val error: FormulaError) : FormulaCheck
}

/**
 * What the event editor has to know about the formulas of the fields being edited. In each
 * function the fields are all those of the event, as currently edited.
 */
object FormulaEdits {

    /** [text], as the user wrote it, as the formula of [field], which [fields] includes. */
    fun check(field: EventField, text: String, decimals: Int?, fields: List<EventField>): FormulaCheck {
        val spec = ComputedSpec(ComputedSpec.CURRENT_VERSION, text, decimals)
        ComputedFieldValidator.validate(field.id, spec, fields).firstOrNull()?.let { return FormulaCheck.Invalid(it) }
        return when (val stored = FormulaText.toStored(text, fields)) {
            is StoredResult.Ok -> FormulaCheck.Ok(ComputedSpecCodec.encode(spec.copy(source = stored.source)))
            is StoredResult.Error -> FormulaCheck.Invalid(stored.errors.first())
        }
    }

    /** The fields whose formulas refer to [fieldId], other than itself. */
    fun dependentsOf(fieldId: Long, fields: List<EventField>): List<EventField> =
        fields.filter { field ->
            field.id != fieldId && storedExpr(field)?.let { fieldId in ComputedGraph.references(it) } == true
        }

    /** The ids of the fields that use [fieldId], directly or through other formulas. */
    fun allUsersOf(fieldId: Long, fields: List<EventField>): Set<Long> {
        val found = mutableSetOf<Long>()
        val queue = ArrayDeque(listOf(fieldId))
        while (queue.isNotEmpty()) {
            dependentsOf(queue.removeFirst(), fields).forEach { if (found.add(it.id)) queue += it.id }
        }
        return found
    }

    /**
     * The first problem of each formula that has one, by field id. The event must not be saved
     * with any of them. A formula this version cannot read is not a problem: it is kept as it is.
     */
    fun brokenFormulas(fields: List<EventField>): Map<Long, FormulaError> = buildMap {
        for (field in fields) {
            val spec = readableSpec(field) ?: continue
            ComputedFieldValidator.validate(field.id, spec, fields).firstOrNull()?.let { put(field.id, it) }
        }
    }

    /** The value of the computed field [fieldId] for the newest of [entries], which are in any order. */
    fun preview(fieldId: Long, fields: List<EventField>, entries: List<EntryRow>): PreviewResult {
        val newest = entries.maxWithOrNull(compareBy<EntryRow> { it.createdAt }.thenBy { it.id })
            ?: return PreviewResult.NoEntries
        val results = ComputedFields.compile(fields).evaluateTable(entries)[newest.id].orEmpty()
        results[fieldId]?.let { return PreviewResult.Value(newest.createdAt, it) }

        val used = fields.find { it.id == fieldId }?.let(::storedExpr)
            ?.let(ComputedGraph::references).orEmpty()
        val inputs = fields.filter { it.id in used }
        val table = EntryTable.ofRow(
            newest.fieldValues,
            inputs.filter { !it.isComputed }.associate { it.id to it.type }
        )
        val empty = inputs.filter {
            if (it.isComputed) it.id !in results else table.column(it.id).single().isNaN()
        }
        return PreviewResult.Missing(empty.map { it.name })
    }

    private fun readableSpec(field: EventField): ComputedSpec? {
        if (!field.isComputed) return null
        return (field.computedSpecJson?.let(ComputedSpecCodec::decode) as? SpecState.Readable)?.spec
    }

    private fun storedExpr(field: EventField): Expr? =
        readableSpec(field)?.let { ExprParser.parse(it.source) as? ParseResult.Ok }?.expr
}
