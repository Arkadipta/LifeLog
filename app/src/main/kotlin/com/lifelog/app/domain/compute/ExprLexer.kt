package com.lifelog.app.domain.compute

sealed interface LexResult {
    data class Ok(val tokens: List<Token>) : LexResult
    data class Error(val error: ParseError) : LexResult
}

/**
 * Splits formula text into [Token]s. Whitespace separates tokens and is otherwise
 * dropped; the spans let a caller rewrite single tokens and keep the rest verbatim.
 *
 * Digits and letters are ASCII only, so that a formula means the same in every
 * locale. A field name outside that range is written in brackets.
 */
object ExprLexer {

    fun tokenize(source: String): LexResult {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < source.length) {
            val c = source[i]
            if (isSpace(c)) {
                i++
                continue
            }
            val symbol = symbolKind(c)
            val kind: TokenKind
            val end: Int
            when {
                symbol != null -> {
                    kind = symbol
                    end = i + 1
                }
                isDigit(c) || (c == '.' && isDigit(source.getOrNull(i + 1))) -> {
                    kind = TokenKind.NUMBER
                    end = numberEnd(source, i)
                }
                isIdentStart(c) -> {
                    end = skipWhile(source, i) { isIdentStart(it) || isDigit(it) }
                    val next = source.getOrNull(skipWhile(source, end, ::isSpace))
                    kind = if (next == '(') TokenKind.IDENT else TokenKind.FIELD_NAME
                }
                c == '[' -> {
                    val close = skipWhile(source, i + 1) { it != '[' && it != ']' }
                    if (close == source.length) return missing("]", source)
                    if (source[close] == '[' || source.substring(i + 1, close).isBlank()) {
                        return unexpectedChar(source, close)
                    }
                    kind = TokenKind.FIELD_NAME
                    end = close + 1
                }
                c == '{' -> {
                    val digits = if (source.getOrNull(i + 1) == '-') i + 2 else i + 1
                    val close = skipWhile(source, digits, ::isDigit)
                    if (close >= source.length) return missing("}", source)
                    if (close == digits || source[close] != '}') return unexpectedChar(source, close)
                    if (source.substring(i + 1, close).toLongOrNull() == null) {
                        return LexResult.Error(unexpected(ParseErrorKind.UNEXPECTED_TOKEN, source.substring(i, close + 1), i))
                    }
                    kind = TokenKind.FIELD_ID
                    end = close + 1
                }
                else -> return unexpectedChar(source, i)
            }
            tokens += Token(kind, source.substring(i, end), i, end)
            i = end
        }
        return LexResult.Ok(tokens)
    }

    /** `12`, `12.5` or `.5`. A dot with no digit after it is not part of the number. */
    private fun numberEnd(source: String, start: Int): Int {
        val whole = skipWhile(source, start, ::isDigit)
        val hasFraction = source.getOrNull(whole) == '.' && isDigit(source.getOrNull(whole + 1))
        return if (hasFraction) skipWhile(source, whole + 1, ::isDigit) else whole
    }

    private inline fun skipWhile(source: String, from: Int, matches: (Char) -> Boolean): Int {
        var i = from
        while (i < source.length && matches(source[i])) i++
        return i
    }

    private fun symbolKind(c: Char): TokenKind? = when (c) {
        '+' -> TokenKind.PLUS
        '-' -> TokenKind.MINUS
        '*' -> TokenKind.STAR
        '/' -> TokenKind.SLASH
        '^' -> TokenKind.CARET
        '(' -> TokenKind.LEFT_PAREN
        ')' -> TokenKind.RIGHT_PAREN
        ',' -> TokenKind.COMMA
        else -> null
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'
    private fun isDigit(c: Char?) = c != null && c in '0'..'9'
    private fun isIdentStart(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == '_'

    private fun missing(closer: String, source: String) = LexResult.Error(
        ParseError(ParseErrorKind.UNEXPECTED_END, source.length, "A '$closer' is missing.")
    )

    private fun unexpectedChar(source: String, position: Int): LexResult.Error {
        // A whole code point, so that an emoji is not cut in half in the message.
        val end = position + Character.charCount(source.codePointAt(position))
        return LexResult.Error(
            unexpected(ParseErrorKind.UNEXPECTED_CHAR, source.substring(position, end), position)
        )
    }
}
