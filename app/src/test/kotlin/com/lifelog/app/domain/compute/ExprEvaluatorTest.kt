package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Tree + entries → a column of values, NaN where there is none (CF-02). */
class ExprEvaluatorTest {

    private val missing = Double.NaN

    private fun expr(source: String): Expr = when (val result = ExprParser.parse(source)) {
        is ParseResult.Ok -> result.expr
        is ParseResult.Error -> throw AssertionError("'$source' did not parse: ${result.error}")
    }

    private fun entry(id: Long, createdAt: Long, vararg values: Pair<Long, FieldValue>) =
        EventEntry(id = id, eventTypeId = 1, createdAt = createdAt, fieldValues = mapOf(*values))

    private fun number(value: Number) = FieldValue.Numeric(value.toDouble())

    /** These fields as inputs, all of them Number fields. */
    private fun numbers(vararg ids: Long) = ids.associateWith { FieldType.NUMERIC }

    private fun evaluate(source: String, table: EntryTable) =
        ExprEvaluator.evaluate(expr(source), table, emptyMap())

    /** The value of [source] in one entry where field 1, 2, … holds [inputs]; null is no value. */
    private fun value(source: String, vararg inputs: Number?): Double {
        val ids = inputs.indices.map { it + 1L }
        val values = ids.zip(inputs).mapNotNull { (id, input) -> input?.let { id to number(it) } }
        return evaluate(source, EntryTable.ofRow(values.toMap(), numbers(*ids.toLongArray()))).single()
    }

    private fun assertColumn(expected: List<Number>, actual: DoubleArray) =
        assertArrayEquals(expected.map { it.toDouble() }.toDoubleArray(), actual, 1e-12)

    // region Values

    @Test
    fun `the formula from the brief`() {
        val entries = listOf(
            entry(1, 100, 1L to number(10), 2L to number(0)),
            entry(2, 200, 1L to number(-50), 2L to number(25)),
            entry(3, 300, 1L to number(5)),
            entry(4, 400, 1L to number(-100), 2L to number(1)),
            entry(5, 500, 1L to number(0), 2L to number(0))
        )
        assertColumn(
            // ln 1.1; ln 0.5 - ln 1.25 = ln 0.4; PORT2 is missing; ln 0; ln 1 - ln 1
            listOf(0.09531017980432487, -0.916290731874155, missing, missing, 0),
            evaluate("Log(1 + ({1} / 100)) - Log(1 + ({2} / 100))", EntryTable.of(entries, numbers(1, 2)))
        )
    }

    @Test
    fun `operators`() {
        assertEquals(10.0, value("{1} + {2}", 7, 3), 0.0)
        assertEquals(4.0, value("{1} - {2}", 7, 3), 0.0)
        assertEquals(21.0, value("{1} * {2}", 7, 3), 0.0)
        assertEquals(3.5, value("{1} / {2}", 7, 2), 0.0)
        assertEquals(343.0, value("{1} ^ {2}", 7, 3), 0.0)
        assertEquals(-7.0, value("-{1}", 7), 0.0)
        assertEquals(-4.0, value("-2^2"), 0.0)
        assertEquals(512.0, value("2^3^2"), 0.0)
        assertEquals(1.0, value("0^0"), 0.0)
    }

    @Test
    fun `functions get their arguments in order`() {
        assertEquals(3.0, value("log({1}, {2})", 8, 2), 1e-12)
        assertEquals(8.0, value("pow({1}, {2})", 2, 3), 0.0)
        assertEquals(1.01, value("round({1}, 2)", 1.005), 0.0)
        assertEquals(1.0, value("min({1}, {2}, {3})", 3, 1, 2), 0.0)
    }

    @Test
    fun `a power is the same written either way`() {
        val numbers = listOf(-2.0, -1.0, -0.5, 0.0, 0.5, 1.0, 3.0, 400.0)
        for (x in numbers) for (y in numbers) {
            assertEquals("$x ^ $y", value("pow({1}, {2})", x, y), value("{1} ^ {2}", x, y), 0.0)
        }
    }

    @Test
    fun `a constant has a value in every row`() {
        val entries = listOf(entry(1, 100), entry(2, 200))
        assertColumn(listOf(6, 6), evaluate("2 * 3", EntryTable.of(entries, numbers())))
    }

    @Test
    fun `a result is never minus zero`() {
        for (source in listOf("{1} * -1", "-{1}", "{1} / -5", "-0", "round(-0.4)", "{2}")) {
            assertEquals(source, 0.0.toRawBits(), value(source, 0, -0.0).toRawBits())
        }
    }

    // endregion

    // region Missing values

    @Test
    fun `a missing operand or argument makes the result missing`() {
        // 0 and 1 are the operands for which a power can hide a missing one.
        for (present in listOf(0, 1, 2)) {
            for (op in listOf("+", "-", "*", "/", "^")) {
                assertEquals("? $op $present", missing, value("{1} $op {2}", null, present), 0.0)
                assertEquals("$present $op ?", missing, value("{1} $op {2}", present, null), 0.0)
            }
        }
        assertEquals(missing, value("-{1}", null), 0.0)

        for (function in FunctionRegistry.all.filterNot { it.nullAware }) {
            for (count in function.minArgs..(function.maxArgs ?: 4)) {
                // round() only takes a literal as its second argument.
                val refs = if (function.name == "round") 1 else count
                val args = (1..count).joinToString { if (it <= refs) "{$it}" else "2" }
                val source = "${function.name}($args)"
                assertTrue("$source of 2s and 3s", value(source, 2, 3, 2, 3).isFinite())
                for (absent in 0 until refs) for (present in listOf(0, 1, 2)) {
                    val inputs = Array<Number?>(count) { if (it == absent) null else present }
                    assertEquals("$source of ${inputs.toList()}", missing, value(source, *inputs), 0.0)
                }
            }
        }
    }

    @Test
    fun `coalesce takes the first value there is`() {
        assertEquals(0.0, value("coalesce({1}, 0)", null), 0.0)
        assertEquals(5.0, value("coalesce({1}, 0)", 5), 0.0)
        assertEquals(7.0, value("coalesce({1}, {2}, {3})", null, 7, 8), 0.0)
        assertEquals(missing, value("coalesce({1}, {2})", null, null), 0.0)
        assertEquals(1.0, value("coalesce(1 / {1}, 1)", 0), 0.0)
    }

    @Test
    fun `domain errors and overflow are missing`() {
        val sources = listOf(
            "1 / 0", "-1 / 0", "0 / 0", "0 ^ -1", "(-2) ^ 0.5", "10 ^ 400", "10 ^ 300 * 10 ^ 300",
            "-(10 ^ 300) * 10 ^ 300", "10 ^ 308 + 10 ^ 308", "-(10 ^ 308) - 10 ^ 308",
            "ln(0)", "ln(-1)", "log(0)", "log(5, 1)", "log(5, 0)", "log10(0)", "sqrt(-1)",
            "exp(1000)", "pow(10, 400)"
        )
        for (source in sources) assertEquals(source, missing, value(source), 0.0)
        // Missing, not an infinity that the next step could turn into a number again.
        assertEquals(missing, value("1 / (1 / 0)"), 0.0)
        assertEquals(missing, value("exp(ln(0))"), 0.0)
    }

    @Test
    fun `a number too large to hold is missing`() {
        val huge = "9".repeat(400)
        assertEquals(missing, value(huge), 0.0)
        assertEquals(missing, value("1 / $huge"), 0.0)
    }

    @Test
    fun `stored values that are not finite numbers are missing`() {
        val stored = listOf(
            FieldValue.Text("5"), FieldValue.Bool(true), FieldValue.Choice("5"),
            FieldValue.MultiSelect(listOf("5")), number(Double.NaN),
            number(Double.POSITIVE_INFINITY), number(Double.NEGATIVE_INFINITY)
        )
        val entries = stored.mapIndexed { i, value -> entry(i + 1L, i + 1L, 1L to value) }
        val table = EntryTable.of(entries, numbers(1))
        assertColumn(stored.map { missing }, evaluate("{1}", table))
        assertColumn(stored.map { missing }, evaluate("1 / {1}", table))
        assertColumn(stored.map { 0 }, evaluate("coalesce({1}, 0)", table))
    }

    @Test
    fun `names and unknown functions are missing`() {
        assertEquals(missing, value("[Weight] * 2"), 0.0)
        assertEquals(0.0, value("coalesce(Weight, 0)"), 0.0)
        val unknown = ExprEvaluator.evaluate(
            Expr.Call("future", listOf(Expr.Num(1.0))), EntryTable.ofRow(emptyMap(), numbers()), emptyMap()
        )
        assertColumn(listOf(missing), unknown)
    }

    // endregion

    // region The table

    @Test
    fun `only input fields can be read`() {
        val entries = listOf(entry(1, 100, 1L to number(5)), entry(2, 200, 1L to number(6)))

        val without = EntryTable.of(entries, numbers(2))
        assertColumn(listOf(missing, missing), without.column(1))
        assertColumn(listOf(missing, missing), evaluate("{1} * 2", without))
        assertColumn(listOf(0, 0), evaluate("coalesce({1}, 0)", without))

        val with = EntryTable.of(entries, numbers(1, 2))
        assertColumn(listOf(5, 6), with.column(1))
        assertColumn(listOf(10, 12), evaluate("{1} * 2", with))
        assertColumn(listOf(missing, missing), with.column(2))

        val stored = mapOf<Long, FieldValue>(1L to number(5))
        assertColumn(listOf(missing), EntryTable.ofRow(stored, numbers()).column(1))
        assertColumn(listOf(5), EntryTable.ofRow(stored, numbers(1)).column(1))
    }

    @Test
    fun `yes is 1, no is 0, and no answer is missing`() {
        val entries = listOf(
            entry(1, 100, 1L to FieldValue.Bool(true)),
            entry(2, 200, 1L to FieldValue.Bool(false)),
            entry(3, 300)
        )
        val table = EntryTable.of(entries, mapOf(1L to FieldType.BOOLEAN))
        assertColumn(listOf(1, 0, missing), table.column(1))
        assertColumn(listOf(7, 2, missing), evaluate("{1} * 5 + 2", table))
        assertColumn(listOf(1, 0, 0), evaluate("coalesce({1}, 0)", table))
    }

    /** What is left from before the field was changed from one of these types to the other. */
    @Test
    fun `a value that does not fit the field's type is missing`() {
        val entries = listOf(entry(1, 100, 1L to number(37)), entry(2, 200, 1L to FieldValue.Bool(true)))
        assertColumn(listOf(missing, 1), EntryTable.of(entries, mapOf(1L to FieldType.BOOLEAN)).column(1))
        assertColumn(listOf(37, missing), EntryTable.of(entries, mapOf(1L to FieldType.NUMERIC)).column(1))
        for (type in listOf(FieldType.TEXT, FieldType.CHOICE, FieldType.MULTI_SELECT)) {
            assertColumn(listOf(missing, missing), EntryTable.of(entries, mapOf(1L to type)).column(1))
        }
    }

    @Test
    fun `rows are ordered by time and then by id, however the entries come`() {
        val entries = listOf(
            entry(7, 100, 1L to number(1)),
            entry(2, 200, 1L to number(2)),
            entry(5, 200, 1L to number(3)),
            entry(1, 300, 1L to number(4))
        )
        for (given in listOf(entries, entries.reversed(), entries.shuffled(Random(1)))) {
            val table = EntryTable.of(given, numbers(1))
            assertArrayEquals(longArrayOf(7, 2, 5, 1), table.entryIds)
            assertArrayEquals(longArrayOf(100, 200, 200, 300), table.timestamps)
            assertColumn(listOf(10, 20, 30, 40), evaluate("{1} * 10", table))
        }
    }

    @Test
    fun `a table can be empty`() {
        val table = EntryTable.of(emptyList(), numbers(1))
        assertEquals(0, table.size)
        for (source in listOf("{1}", "1", "-{1} + 2", "ln({1})", "coalesce({1}, 0)", "Name")) {
            assertEquals(source, 0, evaluate(source, table).size)
        }
    }

    @Test
    fun `a single row is the same from an entry and from its values`() {
        val values = mapOf<Long, FieldValue>(1L to number(4))
        val source = "sqrt({1}) + {1}"
        val whole = EntryTable.of(listOf(EventEntry(eventTypeId = 1, fieldValues = values)), numbers(1))
        assertColumn(listOf(6), evaluate(source, whole))
        assertColumn(listOf(6), evaluate(source, EntryTable.ofRow(values, numbers(1))))
    }

    // endregion

    // region Any formula at all

    @Test
    fun `the longest sum evaluates`() {
        val source = "1" + "+1".repeat(499)
        assertEquals(500.0, value(source), 0.0)
    }

    @Test
    fun `no formula throws or gives an infinite value`() {
        val random = Random(20270102)
        val numbers = listOf(0, -0.0, 1, -1, 0.5, 400, -400, 1e300, -1e300, 1e-300, 4.9e-324)
        val entries = (1L..40L).map { id ->
            val values = (1L..3L).filter { random.nextInt(4) > 0 }.map { it to number(numbers.random(random)) }
            entry(id, id, *values.toTypedArray())
        }
        val table = EntryTable.of(entries, numbers(1, 2, 3))
        repeat(3_000) {
            val source = randomFormula(random, depth = 4)
            for (value in evaluate(source, table)) assertTrue("$source gave $value", !value.isInfinite())
        }
    }

    private fun randomFormula(random: Random, depth: Int): String {
        fun operand() = randomFormula(random, depth - 1)
        return when (if (depth == 0) random.nextInt(2) else random.nextInt(6)) {
            0 -> "{${random.nextInt(1, 5)}}"
            1 -> listOf("0", "1", "0.5", "3", "999", "Name").random(random)
            2 -> "-${operand()}"
            3, 4 -> "(${operand()} ${listOf("+", "-", "*", "/", "^").random(random)} ${operand()})"
            else -> {
                val function = FunctionRegistry.all.random(random)
                val count = random.nextInt(function.minArgs, (function.maxArgs ?: 3) + 1)
                val args = List(count) { if (function.name == "round" && it == 1) "3" else operand() }
                "${function.name}(${args.joinToString()})"
            }
        }.let { if (it.length > 400) "{1}" else it }
    }

    // endregion
}
