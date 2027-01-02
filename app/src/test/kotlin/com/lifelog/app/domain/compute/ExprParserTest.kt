package com.lifelog.app.domain.compute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Formula text → tree, or → a positioned error (CF-01). */
class ExprParserTest {

    private fun num(value: Number) = Expr.Num(value.toDouble())
    private fun name(name: String) = Expr.NameRef(name)
    private fun neg(operand: Expr) = Expr.Neg(operand)
    private fun call(function: String, vararg args: Expr) = Expr.Call(function, args.toList())
    private infix fun Expr.add(right: Expr) = Expr.Binary(BinaryOp.ADD, this, right)
    private infix fun Expr.sub(right: Expr) = Expr.Binary(BinaryOp.SUB, this, right)
    private infix fun Expr.mul(right: Expr) = Expr.Binary(BinaryOp.MUL, this, right)
    private infix fun Expr.div(right: Expr) = Expr.Binary(BinaryOp.DIV, this, right)
    private infix fun Expr.pow(right: Expr) = Expr.Binary(BinaryOp.POW, this, right)

    private fun parse(source: String): Expr = when (val result = ExprParser.parse(source)) {
        is ParseResult.Ok -> result.expr
        is ParseResult.Error -> throw AssertionError("'$source' did not parse: ${result.error}")
    }

    private fun error(source: String): ParseError = when (val result = ExprParser.parse(source)) {
        is ParseResult.Ok -> throw AssertionError("'$source' parsed: ${result.expr}")
        is ParseResult.Error -> result.error
    }

    private fun assertTrees(vararg cases: Pair<String, Expr>) =
        cases.forEach { (source, tree) -> assertEquals(source, tree, parse(source)) }

    private fun assertErrors(vararg cases: Triple<String, ParseErrorKind, Int>) =
        cases.forEach { (source, kind, position) ->
            assertEquals(source, kind to position, error(source).let { it.kind to it.position })
        }

    @Test
    fun `precedence and associativity`() = assertTrees(
        "2+3*4" to (num(2) add (num(3) mul num(4))),
        "(2+3)*4" to ((num(2) add num(3)) mul num(4)),
        "8-3-2" to ((num(8) sub num(3)) sub num(2)),
        "8/4/2" to ((num(8) div num(4)) div num(2)),
        "-2^2" to neg(num(2) pow num(2)),
        "(-2)^2" to (neg(num(2)) pow num(2)),
        "2^3^2" to (num(2) pow (num(3) pow num(2))),
        "2^-1" to (num(2) pow neg(num(1))),
        "2^-3^2" to (num(2) pow neg(num(3) pow num(2))),
        "-2*3" to (neg(num(2)) mul num(3)),
        "a - -b" to (name("a") sub neg(name("b"))),
        "--x" to neg(neg(name("x")))
    )

    @Test
    fun `numbers and references`() = assertTrees(
        "12" to num(12),
        "0.25" to num(0.25),
        ".5" to num(0.5),
        "{12}" to Expr.FieldRef(12),
        "{-3}" to Expr.FieldRef(-3),
        "[PORT1]" to name("PORT1"),
        "[ Body weight ]" to name("Body weight"),
        "PORT1" to name("PORT1"),
        "_x1" to name("_x1"),
        "log" to name("log"),
        "[log]" to name("log"),
        "log * 2" to (name("log") mul num(2))
    )

    @Test
    fun `calls`() = assertTrees(
        "ln(x)" to call("ln", name("x")),
        "pow(x, 2)" to call("pow", name("x"), num(2)),
        "min(a, b, c, 4)" to call("min", name("a"), name("b"), name("c"), num(4)),
        "max(abs(a - b), sqrt(c))" to
            call("max", call("abs", name("a") sub name("b")), call("sqrt", name("c"))),
        "Log(x)" to call("log", name("x")),
        "COALESCE ( [Bonus] , 0 )" to call("coalesce", name("Bonus"), num(0)),
        "round(x)" to call("round", name("x")),
        "round(x, 0)" to call("round", name("x"), num(0)),
        "round(x, 10)" to call("round", name("x"), num(10)),
        "round(x, 2.0)" to call("round", name("x"), num(2))
    )

    @Test
    fun `the formula from the brief parses as typed`() {
        fun logReturn(field: String) = call("log", num(1) add (name(field) div num(100)))
        assertTrees(
            "Log(1 + (PORT1 / 100)) - Log(1 + (PORT2 / 100))" to (logReturn("PORT1") sub logReturn("PORT2")),
            "log(1 + [PORT1] / 100) - log(1 + [PORT2] / 100)" to (logReturn("PORT1") sub logReturn("PORT2"))
        )
    }

    @Test
    fun `a parsed formula carries its tokens`() {
        val result = ExprParser.parse("1 + [a]") as ParseResult.Ok
        assertEquals(listOf("1", "+", "[a]"), result.tokens.map { it.text })
    }

    @Test
    fun `text that is not a formula`() = assertErrors(
        Triple("", ParseErrorKind.EMPTY, 0),
        Triple(" \n\t ", ParseErrorKind.EMPTY, 0),
        Triple("+x", ParseErrorKind.UNEXPECTED_TOKEN, 0),
        Triple("2 * * 3", ParseErrorKind.UNEXPECTED_TOKEN, 4),
        Triple("2 +", ParseErrorKind.UNEXPECTED_END, 3),
        Triple("-", ParseErrorKind.UNEXPECTED_END, 1),
        Triple("()", ParseErrorKind.UNEXPECTED_TOKEN, 1),
        Triple("(1 + 2", ParseErrorKind.UNEXPECTED_END, 6),
        Triple("(1 2)", ParseErrorKind.UNEXPECTED_TOKEN, 3),
        Triple("1 + $", ParseErrorKind.UNEXPECTED_CHAR, 4),
        Triple("a = b", ParseErrorKind.UNEXPECTED_CHAR, 2)
    )

    @Test
    fun `input after a complete expression`() = assertErrors(
        Triple("2(3)", ParseErrorKind.UNEXPECTED_TOKEN, 1),
        Triple("2[x]", ParseErrorKind.UNEXPECTED_TOKEN, 1),
        Triple("1,5", ParseErrorKind.UNEXPECTED_TOKEN, 1),
        Triple("1 + 2) * 3", ParseErrorKind.UNEXPECTED_TOKEN, 5),
        Triple("a b c", ParseErrorKind.UNEXPECTED_TOKEN, 2),
        // A duration, until CF-10.
        Triple("7d", ParseErrorKind.UNEXPECTED_TOKEN, 1)
    )

    @Test
    fun `malformed numbers and references`() = assertErrors(
        Triple("1.", ParseErrorKind.UNEXPECTED_CHAR, 1),
        Triple("1.2.3", ParseErrorKind.UNEXPECTED_TOKEN, 3),
        Triple("{}", ParseErrorKind.UNEXPECTED_CHAR, 1),
        Triple("{abc}", ParseErrorKind.UNEXPECTED_CHAR, 1),
        Triple("[]", ParseErrorKind.UNEXPECTED_CHAR, 1),
        Triple("[   ]", ParseErrorKind.UNEXPECTED_CHAR, 4),
        Triple("1 + [PORT1", ParseErrorKind.UNEXPECTED_END, 10),
        Triple("[", ParseErrorKind.UNEXPECTED_END, 1),
        Triple("1 + {12", ParseErrorKind.UNEXPECTED_END, 7),
        Triple("{", ParseErrorKind.UNEXPECTED_END, 1),
        Triple("{-", ParseErrorKind.UNEXPECTED_END, 2)
    )

    @Test
    fun `malformed calls`() = assertErrors(
        Triple("1 + logg(x)", ParseErrorKind.UNKNOWN_FUNCTION, 4),
        Triple("logg(", ParseErrorKind.UNKNOWN_FUNCTION, 0),
        Triple("1 + log()", ParseErrorKind.WRONG_ARITY, 4),
        Triple("log(1, 2, 3)", ParseErrorKind.WRONG_ARITY, 0),
        Triple("min(a)", ParseErrorKind.WRONG_ARITY, 0),
        Triple("coalesce(a)", ParseErrorKind.WRONG_ARITY, 0),
        Triple("log(x,)", ParseErrorKind.UNEXPECTED_TOKEN, 6),
        Triple("log(,x)", ParseErrorKind.UNEXPECTED_TOKEN, 4),
        Triple("log(x", ParseErrorKind.UNEXPECTED_END, 5),
        Triple("round(x, 1.5)", ParseErrorKind.BAD_ARGUMENT, 9),
        Triple("round(x, 11)", ParseErrorKind.BAD_ARGUMENT, 9),
        Triple("round(x, -1)", ParseErrorKind.BAD_ARGUMENT, 9),
        Triple("round(x, [n])", ParseErrorKind.BAD_ARGUMENT, 9),
        Triple("round(x, 1 + 1)", ParseErrorKind.BAD_ARGUMENT, 9)
    )

    @Test
    fun `length limit`() {
        val longest = "1".padEnd(ExprParser.MAX_LENGTH, ' ')
        assertEquals(num(1), parse(longest))
        assertErrors(Triple("$longest ", ParseErrorKind.TOO_LONG, 1_000))
    }

    @Test
    fun `nesting limit`() {
        fun nest(levels: Int, open: String, close: String) = open.repeat(levels) + "1" + close.repeat(levels)
        assertEquals(num(1), parse(nest(50, "(", ")")))
        assertErrors(
            Triple(nest(51, "(", ")"), ParseErrorKind.TOO_DEEP, 50),
            Triple(nest(51, "-", ""), ParseErrorKind.TOO_DEEP, 50),
            Triple(nest(51, "abs(", ")"), ParseErrorKind.TOO_DEEP, 200),
            Triple(nest(51, "1^", ""), ParseErrorKind.TOO_DEEP, 101)
        )
        parse(nest(50, "-", ""))
        parse(nest(50, "abs(", ")"))
        parse(nest(50, "1^", ""))
        // Levels are closed again: siblings do not add up, and neither does a long sum.
        parse(List(100) { "(1)" }.joinToString("+"))
        parse(List(500) { "1" }.joinToString("+"))
    }

    @Test
    fun `messages`() {
        mapOf(
            "" to "Enter a formula.",
            "1 + 2)" to "Unexpected ')' at position 6.",
            "1 + 😀" to "Unexpected '😀' at position 5.",
            "1 +" to "The formula ends where a value should follow.",
            "(1" to "A ')' is missing.",
            "[a" to "A ']' is missing.",
            "logg(1)" to "There's no function called 'logg'.",
            "round(1, 2, 3)" to "round() takes 1 or 2 values, but 3 were given.",
            "ln()" to "ln() takes 1 value, but none were given.",
            "pow(1)" to "pow() takes 2 values, but 1 was given.",
            "min(1)" to "min() takes 2 or more values, but 1 was given.",
            "round(1, 11)" to "round()'s second value must be a whole number from 0 to 10."
        ).forEach { (source, detail) -> assertEquals(source, detail, error(source).detail) }
    }

    @Test
    fun `no input throws`() {
        val pieces = listOf(
            "1", ".5", ".", "1.", "9".repeat(400), "{1}", "{-2}", "{", "}", "{99999999999999999999}",
            "[a]", "[", "]", "x", "log", "log(", "round(", "logg(", "min(", "(", ")", ",",
            "+", "-", "*", "/", "^", " ", "\n", "\u0000", "é", "٣", "😀", "\uD83D", "\uDE00", "$", "7d"
        )
        val random = Random(20270102)
        repeat(50_000) {
            val source = buildString { repeat(random.nextInt(1, 25)) { append(pieces.random(random)) } }
            val result = ExprParser.parse(source)
            if (result is ParseResult.Error) {
                assertTrue(source, result.error.position in 0..source.length)
                assertTrue(source, result.error.detail.isNotBlank())
            }
        }
    }
}
