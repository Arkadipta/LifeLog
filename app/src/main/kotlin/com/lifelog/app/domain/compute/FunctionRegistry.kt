package com.lifelog.app.domain.compute

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

enum class FunctionKind { POINTWISE }

/**
 * A function formulas can call. [signature], [summary] and [example] are what the
 * formula editor shows.
 */
class FunctionDef(
    /** Lowercase; formulas may use any case. */
    val name: String,
    val minArgs: Int,
    /** Null for any number. */
    val maxArgs: Int?,
    val kind: FunctionKind,
    val category: String,
    val signature: String,
    val summary: String,
    val example: String,
    /** Whether [pointwise] wants to see missing arguments (as NaN) instead of being skipped. */
    val nullAware: Boolean = false,
    /** The arguments of one row → its result. NaN means missing; the result is never infinite. */
    val pointwise: ((DoubleArray) -> Double)? = null
)

/** Every function there is: the parser, the evaluator and the editor all read this table. */
object FunctionRegistry {

    const val MAX_ROUND_DIGITS = 10

    private const val MATH = "Math"
    private const val ROUNDING = "Rounding"
    private const val COMPARING = "Smallest and largest"
    private const val MISSING_VALUES = "Missing values"

    val all: List<FunctionDef> = listOf(
        pointwise(
            "log", 1, 2, MATH, "log(x, base)",
            "Natural logarithm of x, or its logarithm to the base you give.", "log(1 + [Return] / 100)"
        ) { if (it.size == 1) ln(it[0]) else log(it[0], it[1]) },
        pointwise(
            "ln", 1, 1, MATH, "ln(x)",
            "Natural logarithm of x, the same as log(x).", "ln([Price])"
        ) { ln(it[0]) },
        pointwise(
            "log10", 1, 1, MATH, "log10(x)",
            "Logarithm of x to base 10.", "log10([Count])"
        ) { log10(it[0]) },
        pointwise(
            "exp", 1, 1, MATH, "exp(x)",
            "e raised to the power x; undoes log(x).", "exp([Log return]) - 1"
        ) { exp(it[0]) },
        pointwise(
            "sqrt", 1, 1, MATH, "sqrt(x)",
            "Square root of x.", "sqrt([Area])"
        ) { sqrt(it[0]) },
        pointwise(
            "pow", 2, 2, MATH, "pow(x, y)",
            "x raised to the power y, the same as x ^ y.", "[Weight] / pow([Height], 2)"
        ) { it[0].pow(it[1]) },
        pointwise(
            "abs", 1, 1, MATH, "abs(x)",
            "x without its sign.", "abs([Actual] - [Target])"
        ) { abs(it[0]) },
        pointwise(
            "round", 1, 2, ROUNDING, "round(x, digits)",
            "x rounded to a whole number, or to the number of decimals you give (0 to 10).", "round([Price] * 1.2, 2)"
        ) { round(it[0], if (it.size == 1) 0 else it[1].toInt()) },
        pointwise(
            "floor", 1, 1, ROUNDING, "floor(x)",
            "x rounded down to a whole number.", "floor([Minutes] / 60)"
        ) { floor(it[0]) },
        pointwise(
            "ceil", 1, 1, ROUNDING, "ceil(x)",
            "x rounded up to a whole number.", "ceil([Pages] / 20)"
        ) { ceil(it[0]) },
        pointwise(
            "min", 2, null, COMPARING, "min(a, b, …)",
            "The smallest of the values. No result if any of them is missing.", "min([Morning], [Evening])"
        ) { it.min() },
        pointwise(
            "max", 2, null, COMPARING, "max(a, b, …)",
            "The largest of the values. No result if any of them is missing.", "max([Left], [Right])"
        ) { it.max() },
        pointwise(
            "coalesce", 2, null, MISSING_VALUES, "coalesce(a, b, …)",
            "The first of the values that is not missing.", "coalesce([Bonus], 0)", nullAware = true
        ) { args -> args.firstOrNull { !it.isNaN() } ?: Double.NaN }
    )

    private val byName = all.associateBy { it.name }

    /** [name] in any case. */
    fun find(name: String): FunctionDef? = byName[name.lowercase()]

    private fun pointwise(
        name: String,
        minArgs: Int,
        maxArgs: Int?,
        category: String,
        signature: String,
        summary: String,
        example: String,
        nullAware: Boolean = false,
        compute: (DoubleArray) -> Double
    ) = FunctionDef(
        name, minArgs, maxArgs, FunctionKind.POINTWISE, category, signature, summary, example, nullAware
    ) { args ->
        val result = compute(args)
        // Domain errors and overflow are missing values. Adding 0.0 turns -0.0 into 0.0.
        if (result.isFinite()) result + 0.0 else Double.NaN
    }

    private fun round(x: Double, digits: Int): Double {
        if (!x.isFinite()) return Double.NaN
        // Rounds the number as it is written. Scaling by a power of ten and flooring
        // goes wrong where the scaled number is inexact: 1.005 * 100 is 100.49999999999999.
        return BigDecimal(x.toString()).setScale(digits, RoundingMode.HALF_UP).toDouble()
    }
}
