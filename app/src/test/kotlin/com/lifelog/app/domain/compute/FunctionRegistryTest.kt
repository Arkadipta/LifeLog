package com.lifelog.app.domain.compute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.E

/** What each pointwise function computes, and when its result is missing (CF-01). */
class FunctionRegistryTest {

    private val missing = Double.NaN

    private fun call(name: String, vararg args: Double): Double =
        FunctionRegistry.find(name)!!.pointwise!!(args)

    /** Exact, and tells 0.0 from -0.0; NaN equals NaN. */
    private fun assertExactly(expected: Double, actual: Double) =
        assertEquals(expected as Any, actual as Any)

    private fun assertClose(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-12)

    @Test
    fun `logarithms`() {
        for (name in listOf("log", "ln")) {
            assertClose(1.0, call(name, E))
            assertExactly(0.0, call(name, 1.0))
            assertExactly(missing, call(name, 0.0))
            assertExactly(missing, call(name, -1.0))
        }
        assertClose(3.0, call("log", 8.0, 2.0))
        assertClose(-2.0, call("log", 4.0, 0.5))
        assertExactly(missing, call("log", 0.0, 2.0))
        assertExactly(missing, call("log", -1.0, 2.0))
        assertExactly(missing, call("log", 8.0, 0.0))
        assertExactly(missing, call("log", 8.0, -2.0))
        assertExactly(missing, call("log", 8.0, 1.0))
        assertClose(3.0, call("log10", 1000.0))
        assertExactly(missing, call("log10", 0.0))
        assertExactly(missing, call("log10", -1.0))
    }

    @Test
    fun `powers and roots`() {
        assertClose(E, call("exp", 1.0))
        assertExactly(0.0, call("exp", -1000.0))
        assertExactly(missing, call("exp", 1000.0))
        assertExactly(3.0, call("sqrt", 9.0))
        assertExactly(0.0, call("sqrt", 0.0))
        assertExactly(missing, call("sqrt", -1.0))
        assertExactly(8.0, call("pow", 2.0, 3.0))
        assertExactly(1.0, call("pow", 0.0, 0.0))
        assertExactly(-8.0, call("pow", -2.0, 3.0))
        assertExactly(missing, call("pow", 0.0, -1.0))
        assertExactly(missing, call("pow", -2.0, 0.5))
        assertExactly(missing, call("pow", 10.0, 400.0))
    }

    @Test
    fun `round works on the number as written`() {
        assertExactly(3.0, call("round", 2.5))
        assertExactly(-3.0, call("round", -2.5))
        assertExactly(2.0, call("round", 2.4))
        assertExactly(2.35, call("round", 2.345, 2.0))
        assertExactly(-2.35, call("round", -2.345, 2.0))
        assertExactly(1.01, call("round", 1.005, 2.0))
        assertExactly(-1.01, call("round", -1.005, 2.0))
        assertExactly(0.0, call("round", 0.49999999999999994))
        assertExactly(1e300, call("round", 1e300, 2.0))
        assertExactly(4503599627370497.0, call("round", 4503599627370497.0))
        assertExactly(0.0, call("round", -0.4))
        assertExactly(0.1234567891, call("round", 0.12345678912345, 10.0))
        assertExactly(Double.MAX_VALUE, call("round", Double.MAX_VALUE, 10.0))
    }

    @Test
    fun `floor, ceil and abs`() {
        assertExactly(2.0, call("floor", 2.9))
        assertExactly(-3.0, call("floor", -2.1))
        assertExactly(3.0, call("ceil", 2.1))
        assertExactly(-2.0, call("ceil", -2.9))
        assertExactly(0.0, call("ceil", -0.4))
        assertExactly(2.5, call("abs", -2.5))
        assertExactly(2.5, call("abs", 2.5))
        assertExactly(0.0, call("abs", 0.0))
    }

    @Test
    fun `min and max`() {
        assertExactly(-1.0, call("min", 3.0, -1.0))
        assertExactly(1.0, call("min", 3.0, 2.0, 1.0, 4.0))
        assertExactly(3.0, call("max", 3.0, -1.0))
        assertExactly(4.0, call("max", 3.0, 2.0, 1.0, 4.0))
    }

    @Test
    fun `coalesce takes the first value that is not missing`() {
        assertExactly(1.0, call("coalesce", 1.0, 2.0))
        assertExactly(2.0, call("coalesce", missing, 2.0))
        assertExactly(3.0, call("coalesce", missing, missing, 3.0))
        assertExactly(0.0, call("coalesce", 0.0, 2.0))
        assertExactly(missing, call("coalesce", missing, missing))
    }

    @Test
    fun `no function returns an infinity or throws on one`() {
        val extremes = listOf(0.0, -1.0, Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (function in FunctionRegistry.all.filter { it.name != "round" }) {
            for (a in extremes) for (b in extremes) {
                val args = if (function.minArgs == 1) doubleArrayOf(a) else doubleArrayOf(a, b)
                val result = function.pointwise!!(args)
                assertTrue("${function.name}(${args.toList()}) = $result", result.isFinite() || result.isNaN())
            }
        }
        extremes.forEach { call("round", it, 10.0) }
    }

    @Test
    fun `the table is complete and consistent`() {
        val names = FunctionRegistry.all.map { it.name }
        assertEquals(
            setOf(
                "abs", "sqrt", "exp", "ln", "log", "log10", "pow", "round", "floor", "ceil",
                "min", "max", "coalesce"
            ),
            names.toSet()
        )
        assertEquals(names.size, names.toSet().size)
        for (function in FunctionRegistry.all) {
            assertEquals(function.name.lowercase(), function.name)
            assertTrue(function.name, function.signature.startsWith("${function.name}("))
            assertTrue(function.name, function.summary.isNotBlank())
            assertTrue(function.name, function.category.isNotBlank())
            assertTrue(function.name, function.pointwise != null)
            assertEquals(function.name, function.name == "coalesce", function.nullAware)
            val example = ExprParser.parse(function.example)
            assertTrue("${function.example}: $example", example is ParseResult.Ok)
            assertTrue(function.example, function.example.contains("${function.name}("))
        }
    }

    @Test
    fun `lookup ignores case`() {
        assertSame(FunctionRegistry.find("log10"), FunctionRegistry.find("LOG10"))
        assertNull(FunctionRegistry.find("logg"))
    }
}
