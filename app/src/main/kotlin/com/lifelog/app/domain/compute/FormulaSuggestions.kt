package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField

/** Something the formula editor offers to insert at the cursor. */
sealed interface Suggestion {
    /** What its chip says. */
    val label: String

    /** [insert] is `[Name]`, or `{id}` if the name could not be read back. */
    data class Field(val fieldId: Long, override val label: String, val insert: String) : Suggestion

    /** Inserts `name()` with the cursor between the parentheses. */
    data class Function(val name: String, override val label: String = name) : Suggestion

    data class Symbol(override val label: String, val insert: String) : Suggestion
}

/** [items] are for the text from [replaceStart] to [replaceEnd], which is empty at a bare cursor. */
data class SuggestionSet(val replaceStart: Int, val replaceEnd: Int, val items: List<Suggestion>)

/**
 * What the formula editor offers, depending on the text before the cursor: names that match a
 * half-typed one, the start of a value where one is expected, or what can follow a finished value.
 */
object FormulaSuggestions {

    /** How many names are offered for a half-typed one. */
    const val MAX_MATCHES = 12

    private val operators = listOf(
        Suggestion.Symbol("+", "+"),
        Suggestion.Symbol("−", "-"),
        Suggestion.Symbol("×", "*"),
        Suggestion.Symbol("÷", "/"),
        Suggestion.Symbol("^", "^")
    )
    private val openParen = Suggestion.Symbol("(", "(")
    private val closeParen = Suggestion.Symbol(")", ")")
    private val comma = Suggestion.Symbol(",", ",")

    /**
     * The fields that the formula of [fieldId] may use, in the order of [allFields]. Those that
     * use [fieldId] themselves are left out, since using them would close a cycle.
     */
    fun fieldsFor(fieldId: Long, allFields: List<EventField>): List<Suggestion.Field> {
        val usingIt = FormulaEdits.allUsersOf(fieldId, allFields)
        return allFields
            .filter { it.type.isFormulaInput && it.id != fieldId && it.id !in usingIt }
            .map { Suggestion.Field(it.id, it.name.trim(), FormulaText.toDisplay("{${it.id}}", allFields)) }
    }

    /** [fields] are those of [fieldsFor]. */
    fun suggest(
        text: String,
        selectionStart: Int,
        selectionEnd: Int,
        fields: List<Suggestion.Field>,
        functions: List<FunctionDef>
    ): SuggestionSet {
        val start = minOf(selectionStart, selectionEnd)
        val end = maxOf(selectionStart, selectionEnd)
        val before = text.substring(0, start)

        val bracket = before.lastIndexOf('[')
        if (bracket > before.lastIndexOf(']')) {
            val replaceEnd = if (start == end) bracketedNameEnd(text, end) else end
            val items = matches(before.substring(bracket + 1).trim(), fields, functions)
            return SuggestionSet(bracket, replaceEnd, items)
        }
        val word = wordStart(before)
        if (word < start) {
            val replaceEnd = if (start == end) wordEnd(text, end) else end
            return SuggestionSet(word, replaceEnd, matches(before.substring(word), fields, functions))
        }
        return SuggestionSet(start, end, next(before, fields, functions))
    }

    /** The text and the cursor position after picking [pick] from [set]. */
    fun apply(text: String, set: SuggestionSet, pick: Suggestion): Pair<String, Int> {
        val rest = text.substring(set.replaceEnd)
        val (inserted, cursor) = when (pick) {
            is Suggestion.Field -> pick.insert to pick.insert.length
            is Suggestion.Function -> {
                // Completing the name of a call that is already there keeps its parentheses.
                val name = if (rest.startsWith("(")) pick.name else "${pick.name}()"
                name to pick.name.length + 1
            }
            is Suggestion.Symbol -> {
                val moveOver = pick == closeParen && rest.startsWith(")") && isBalanced(text)
                (if (moveOver) "" else pick.insert) to 1
            }
        }
        return text.replaceRange(set.replaceStart, set.replaceEnd, inserted) to set.replaceStart + cursor
    }

    private fun matches(
        partial: String,
        fields: List<Suggestion.Field>,
        functions: List<FunctionDef>
    ): List<Suggestion> {
        fun <T : Suggestion> ranked(all: List<T>): List<T> {
            val (prefixed, others) = all.partition { it.label.startsWith(partial, ignoreCase = true) }
            return prefixed + others.filter { it.label.contains(partial, ignoreCase = true) }
        }
        return (ranked(fields) + ranked(functions.map { Suggestion.Function(it.name) })).take(MAX_MATCHES)
    }

    /** What can follow [before], which does not end in a half-typed name. */
    private fun next(
        before: String,
        fields: List<Suggestion.Field>,
        functions: List<FunctionDef>
    ): List<Suggestion> {
        val tokens = (ExprLexer.tokenize(before) as? LexResult.Ok)?.tokens.orEmpty()
        val valueIsComplete = when (tokens.lastOrNull()?.kind) {
            TokenKind.NUMBER, TokenKind.FIELD_ID, TokenKind.FIELD_NAME, TokenKind.RIGHT_PAREN -> true
            else -> false
        }
        if (!valueIsComplete) return fields + openParen + functions.map { Suggestion.Function(it.name) }

        // For each parenthesis still open, whether it is that of a function call.
        val open = ArrayDeque<Boolean>()
        tokens.forEachIndexed { i, token ->
            when (token.kind) {
                TokenKind.LEFT_PAREN -> open.addLast(tokens.getOrNull(i - 1)?.kind == TokenKind.IDENT)
                TokenKind.RIGHT_PAREN -> open.removeLastOrNull()
                else -> Unit
            }
        }
        return buildList {
            addAll(operators)
            if (open.isNotEmpty()) add(closeParen)
            if (open.lastOrNull() == true) add(comma)
        }
    }

    /** Where the name that [before] ends in begins; its length if it does not end in one. */
    private fun wordStart(before: String): Int {
        var start = before.length
        while (start > 0 && isWordChar(before[start - 1])) start--
        // In "2po" the 2 is a number.
        while (start < before.length && before[start].isDigit()) start++
        return start
    }

    private fun wordEnd(text: String, from: Int): Int {
        var end = from
        while (end < text.length && isWordChar(text[end])) end++
        return end
    }

    /** The end of the bracketed name that [from] is inside, or [from] if it is never closed. */
    private fun bracketedNameEnd(text: String, from: Int): Int {
        val bracket = text.indexOfAny(charArrayOf('[', ']'), from)
        return if (bracket >= 0 && text[bracket] == ']') bracket + 1 else from
    }

    /** Wider than what the lexer takes for a bare name, so that any field can be found by typing. */
    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_'

    private fun isBalanced(text: String): Boolean {
        val tokens = (ExprLexer.tokenize(text) as? LexResult.Ok)?.tokens ?: return false
        return tokens.count { it.kind == TokenKind.LEFT_PAREN } <= tokens.count { it.kind == TokenKind.RIGHT_PAREN }
    }
}
