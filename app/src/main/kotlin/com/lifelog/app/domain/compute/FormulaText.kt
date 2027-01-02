package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField

sealed interface StoredResult {
    data class Ok(val source: String) : StoredResult
    data class Error(val errors: List<FormulaError>) : StoredResult
}

/**
 * Translates formulas between the form the user edits, which has field names (`[Weight]`), and
 * the form that is stored, which has field ids (`{12}`). Only the references change; the rest
 * of the text, spacing included, stays as it was written.
 *
 * Names are compared without regard to case or surrounding spaces.
 */
object FormulaText {

    /** Ids that [text] already has are kept, whether or not [fields] has them. */
    fun toStored(text: String, fields: List<EventField>): StoredResult =
        when (val lexed = ExprLexer.tokenize(text)) {
            is LexResult.Error -> StoredResult.Error(listOf(FormulaError.Syntax(lexed.error)))
            is LexResult.Ok -> {
                val resolved = resolveNames(text, lexed.tokens, fields)
                if (resolved.errors.isEmpty()) StoredResult.Ok(resolved.text)
                else StoredResult.Error(resolved.errors)
            }
        }

    /**
     * An id stays in the text if its field does not exist, or has a name that could not be
     * read back: one that is blank, contains a bracket, or is shared with another field.
     */
    fun toDisplay(stored: String, fields: List<EventField>): String {
        val byName = fields.groupBy { nameKey(it.name) }
        val names = fields
            .filter { field ->
                field.name.isNotBlank() && field.name.none { it == '[' || it == ']' } &&
                    byName.getValue(nameKey(field.name)).size == 1
            }
            .associate { it.id to it.name.trim() }
        return replaceIds(stored) { id -> names[id]?.let { "[$it]" } }
    }

    /** Replaces each id that is a key of [newIds]. */
    fun remapIds(stored: String, newIds: Map<Long, Long>): String =
        replaceIds(stored) { id -> newIds[id]?.let { "{$it}" } }

    /** [text] has an id for every name except those that [errors] is about. */
    internal class ResolvedNames(val text: String, val errors: List<FormulaError>)

    /** [tokens] are those of [text]. */
    internal fun resolveNames(text: String, tokens: List<Token>, fields: List<EventField>): ResolvedNames {
        val byName = fields.groupBy { nameKey(it.name) }
        val errors = mutableListOf<FormulaError>()
        val resolved = replaceTokens(text, tokens) { token ->
            if (token.kind != TokenKind.FIELD_NAME) return@replaceTokens null
            val matches = byName[nameKey(token.fieldName)].orEmpty()
            when (matches.size) {
                1 -> return@replaceTokens "{${matches.single().id}}"
                0 -> errors += FormulaError.UnknownFieldName(token.fieldName, token.start)
                else -> errors += FormulaError.AmbiguousFieldName(token.fieldName, token.start)
            }
            null
        }
        return ResolvedNames(resolved, errors)
    }

    private fun nameKey(name: String) = name.trim().lowercase()

    /** Text that cannot be split into tokens is returned as it is. */
    private fun replaceIds(source: String, replacement: (Long) -> String?): String {
        val lexed = ExprLexer.tokenize(source) as? LexResult.Ok ?: return source
        return replaceTokens(source, lexed.tokens) { token ->
            if (token.kind == TokenKind.FIELD_ID) replacement(token.fieldId) else null
        }
    }

    /** A token whose [replacement] is null is kept. */
    private fun replaceTokens(
        source: String,
        tokens: List<Token>,
        replacement: (Token) -> String?
    ): String = buildString {
        var copied = 0
        for (token in tokens) {
            val new = replacement(token) ?: continue
            append(source, copied, token.start)
            append(new)
            copied = token.endExclusive
        }
        append(source, copied, source.length)
    }
}
