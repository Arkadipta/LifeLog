package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.isComputed

/** Why a computed field cannot be saved. Positions are 0-based, as in [ParseError]. */
sealed interface FormulaError {
    data object EmptyFormula : FormulaError

    /**
     * The formula does not parse. This includes functions that do not exist or are given the
     * wrong values; [ParseError.kind] tells them apart, [ParseError.detail] says it in words.
     */
    data class Syntax(val error: ParseError) : FormulaError

    data class UnknownFieldName(val name: String, val position: Int) : FormulaError

    /** More than one field has this name. */
    data class AmbiguousFieldName(val name: String, val position: Int) : FormulaError

    /** The event has no field with this id, usually because it was deleted. */
    data class UnknownField(val id: Long) : FormulaError

    /** Formulas cannot use fields of this type ([isFormulaInput]). */
    data class UnusableField(val name: String, val type: FieldType) : FormulaError

    /** Each of [names] uses the next. The first and the last are the field itself. */
    data class Cycle(val names: List<String>) : FormulaError

    data object BadDecimals : FormulaError
}

/** The one statement of which computed fields may be saved. */
object ComputedFieldValidator {

    /**
     * Every problem with [spec] as the formula of the field [fieldId], most fundamental first;
     * empty if it may be saved. A formula that does not parse is not examined further.
     *
     * The formula may refer to fields by name or by id. [allFields] are the event's fields as
     * currently edited, each with an id of its own, the field itself included. What they hold
     * as the formula of the field itself is ignored.
     *
     * Problems of the other formulas are not reported, even where this one uses them.
     */
    fun validate(fieldId: Long, spec: ComputedSpec, allFields: List<EventField>): List<FormulaError> {
        val errors = formulaErrors(fieldId, spec.source, allFields)
        val decimalsAllowed = spec.decimals == null || spec.decimals in ComputedSpec.DECIMALS
        return if (decimalsAllowed) errors else errors + FormulaError.BadDecimals
    }

    private fun formulaErrors(fieldId: Long, source: String, allFields: List<EventField>): List<FormulaError> {
        if (source.isBlank()) return listOf(FormulaError.EmptyFormula)
        // Parsed as written, so that positions are those the user sees, and then as it will be
        // stored, which is the text the length limit applies to.
        val tokens = when (val written = ExprParser.parse(source, maxLength = Int.MAX_VALUE)) {
            is ParseResult.Error -> return listOf(FormulaError.Syntax(written.error))
            is ParseResult.Ok -> written.tokens
        }
        val resolved = FormulaText.resolveNames(source, tokens, allFields)
        val expr = when (val stored = ExprParser.parse(resolved.text)) {
            is ParseResult.Error -> return resolved.errors + FormulaError.Syntax(stored.error)
            is ParseResult.Ok -> stored.expr
        }
        return resolved.errors +
            referenceErrors(fieldId, expr, allFields) +
            listOfNotNull(cycle(fieldId, expr, allFields))
    }

    private fun referenceErrors(fieldId: Long, expr: Expr, allFields: List<EventField>): List<FormulaError> {
        val byId = allFields.associateBy { it.id }
        val others = ComputedGraph.references(expr) - fieldId
        val unknown = others.filter { it !in byId }.map { FormulaError.UnknownField(it) }
        val unusable = others.mapNotNull { byId[it] }
            .filterNot { it.type.isFormulaInput }
            .map { FormulaError.UnusableField(it.name, it.type) }
        return unknown + unusable
    }

    private fun cycle(fieldId: Long, expr: Expr, allFields: List<EventField>): FormulaError.Cycle? {
        val exprs = allFields
            .filter { it.isComputed }
            .mapNotNull { field -> storedExpr(field)?.let { field.id to it } }
            .toMap() + (fieldId to expr)
        // A field that only uses one on a cycle is given that cycle, which it is not part of.
        val ids = ComputedGraph.findCycle(exprs, fieldId)?.takeIf { fieldId in it } ?: return null
        val names = allFields.associate { it.id to it.name }
        return FormulaError.Cycle((ids + fieldId).map { names[it].orEmpty() })
    }

    private fun storedExpr(field: EventField): Expr? {
        val spec = field.computedSpecJson?.let(ComputedSpecCodec::decode) as? SpecState.Readable
        return spec?.let { ExprParser.parse(it.spec.source) as? ParseResult.Ok }?.expr
    }
}
