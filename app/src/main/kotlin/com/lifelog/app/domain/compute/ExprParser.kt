package com.lifelog.app.domain.compute

enum class ParseErrorKind {
    EMPTY,
    TOO_LONG,
    TOO_DEEP,
    UNEXPECTED_CHAR,
    UNEXPECTED_TOKEN,
    UNEXPECTED_END,
    UNKNOWN_FUNCTION,
    WRONG_ARITY,
    BAD_ARGUMENT
}

/**
 * Why a formula cannot be read. [position] is a 0-based index into the source (its
 * length when something is missing at the end); [detail] is a sentence for the user,
 * which counts positions from 1.
 */
data class ParseError(val kind: ParseErrorKind, val position: Int, val detail: String)

sealed interface ParseResult {
    data class Ok(val expr: Expr, val tokens: List<Token>) : ParseResult
    data class Error(val error: ParseError) : ParseResult
}

internal fun unexpected(kind: ParseErrorKind, text: String, position: Int) =
    ParseError(kind, position, "Unexpected '$text' at position ${position + 1}.")

/**
 * Recursive-descent parser for formulas, one method per grammar rule:
 *
 * ```
 * additive       := multiplicative (('+' | '-') multiplicative)*
 * multiplicative := unary (('*' | '/') unary)*
 * unary          := '-' unary | power
 * power          := primary ('^' unary)?
 * primary        := NUMBER | FIELD_ID | FIELD_NAME | call | '(' additive ')'
 * call           := IDENT '(' [ additive (',' additive)* ] ')'
 * ```
 *
 * [parse] never throws: whatever the input, the outcome is a [ParseResult].
 */
object ExprParser {

    const val MAX_LENGTH = 1_000
    const val MAX_DEPTH = 50

    /** A stored formula can only be evaluated if it parses within [MAX_LENGTH]. */
    fun parse(source: String, maxLength: Int = MAX_LENGTH): ParseResult {
        if (source.isBlank()) {
            return ParseResult.Error(ParseError(ParseErrorKind.EMPTY, 0, "Enter a formula."))
        }
        if (source.length > maxLength) {
            val detail = "A formula can have at most $maxLength characters."
            return ParseResult.Error(ParseError(ParseErrorKind.TOO_LONG, maxLength, detail))
        }
        val tokens = when (val lexed = ExprLexer.tokenize(source)) {
            is LexResult.Error -> return ParseResult.Error(lexed.error)
            is LexResult.Ok -> lexed.tokens
        }
        return try {
            ParseResult.Ok(Parser(tokens, source.length).parseAll(), tokens)
        } catch (e: ParseFailure) {
            ParseResult.Error(e.error)
        }
    }

    /** Unwinds the descent; never leaves [parse]. */
    private class ParseFailure(val error: ParseError) : Exception(error.detail)

    private class Parser(private val tokens: List<Token>, private val sourceLength: Int) {
        private var index = 0
        private var depth = 0

        fun parseAll(): Expr {
            val expr = additive()
            peek()?.let { failUnexpected(it) }
            return expr
        }

        private fun additive(): Expr {
            var left = multiplicative()
            while (true) {
                val op = when (peek()?.kind) {
                    TokenKind.PLUS -> BinaryOp.ADD
                    TokenKind.MINUS -> BinaryOp.SUB
                    else -> return left
                }
                index++
                left = Expr.Binary(op, left, multiplicative())
            }
        }

        private fun multiplicative(): Expr {
            var left = unary()
            while (true) {
                val op = when (peek()?.kind) {
                    TokenKind.STAR -> BinaryOp.MUL
                    TokenKind.SLASH -> BinaryOp.DIV
                    else -> return left
                }
                index++
                left = Expr.Binary(op, left, unary())
            }
        }

        private fun unary(): Expr {
            val minus = take(TokenKind.MINUS) ?: return power()
            return Expr.Neg(nested(minus) { unary() })
        }

        private fun power(): Expr {
            val base = primary()
            val caret = take(TokenKind.CARET) ?: return base
            return Expr.Binary(BinaryOp.POW, base, nested(caret) { unary() })
        }

        private fun primary(): Expr {
            val token = peek() ?: fail(
                ParseErrorKind.UNEXPECTED_END, sourceLength, "The formula ends where a value should follow."
            )
            index++
            return when (token.kind) {
                TokenKind.NUMBER -> Expr.Num(token.text.toDouble())
                TokenKind.FIELD_ID -> Expr.FieldRef(token.fieldId)
                TokenKind.FIELD_NAME -> Expr.NameRef(token.fieldName)
                TokenKind.IDENT -> call(token)
                TokenKind.LEFT_PAREN -> nested(token) { additive().also { expectRightParen() } }
                else -> failUnexpected(token)
            }
        }

        private fun call(name: Token): Expr {
            val function = FunctionRegistry.find(name.text) ?: fail(
                ParseErrorKind.UNKNOWN_FUNCTION, name.start, "There's no function called '${name.text}'."
            )
            // The lexer only calls an identifier a function name when '(' follows.
            index++
            val args = mutableListOf<Expr>()
            val argStarts = mutableListOf<Int>()
            nested(name) {
                if (peek()?.kind != TokenKind.RIGHT_PAREN) {
                    do {
                        argStarts += peek()?.start ?: sourceLength
                        args += additive()
                    } while (take(TokenKind.COMMA) != null)
                }
                expectRightParen()
            }
            if (args.size < function.minArgs || (function.maxArgs != null && args.size > function.maxArgs)) {
                fail(ParseErrorKind.WRONG_ARITY, name.start, arityDetail(function, args.size))
            }
            if (function.name == "round" && args.size == 2 && !isRoundDigits(args[1])) {
                fail(
                    ParseErrorKind.BAD_ARGUMENT, argStarts[1],
                    "round()'s second value must be a whole number from 0 to ${FunctionRegistry.MAX_ROUND_DIGITS}."
                )
            }
            return Expr.Call(function.name, args)
        }

        private fun isRoundDigits(arg: Expr): Boolean =
            arg is Expr.Num && arg.value % 1.0 == 0.0 && arg.value <= FunctionRegistry.MAX_ROUND_DIGITS

        private fun arityDetail(function: FunctionDef, given: Int): String {
            val min = function.minArgs
            val max = function.maxArgs
            val takes = when (max) {
                null -> "$min or more values"
                min -> if (min == 1) "1 value" else "$min values"
                else -> "$min or $max values"
            }
            val were = if (given == 1) "was" else "were"
            return "${function.name}() takes $takes, but ${if (given == 0) "none" else given} $were given."
        }

        /** Runs [rule] one level deeper; [opener] is the token that opened the level. */
        private inline fun <T> nested(opener: Token, rule: () -> T): T {
            if (++depth > MAX_DEPTH) {
                fail(ParseErrorKind.TOO_DEEP, opener.start, "This formula is nested too deeply.")
            }
            return rule().also { depth-- }
        }

        private fun expectRightParen() {
            if (take(TokenKind.RIGHT_PAREN) != null) return
            peek()?.let { failUnexpected(it) }
            fail(ParseErrorKind.UNEXPECTED_END, sourceLength, "A ')' is missing.")
        }

        private fun peek(): Token? = tokens.getOrNull(index)

        private fun take(kind: TokenKind): Token? =
            peek()?.takeIf { it.kind == kind }?.also { index++ }

        private fun failUnexpected(token: Token): Nothing =
            throw ParseFailure(unexpected(ParseErrorKind.UNEXPECTED_TOKEN, token.text, token.start))

        private fun fail(kind: ParseErrorKind, position: Int, detail: String): Nothing =
            throw ParseFailure(ParseError(kind, position, detail))
    }
}
