package com.lifelog.app.domain.compute

import kotlin.math.pow

/**
 * Evaluates a parsed formula over an [EntryTable], a whole column at a time. A missing
 * value is NaN; a result is never infinite, and evaluating never throws.
 */
object ExprEvaluator {

    /**
     * One value per row of [table]. [computed] holds the columns of the computed fields
     * [expr] may use, which [ComputedGraph.evaluateAll] evaluates first. The result may be
     * one of those very arrays, so columns are not to be modified.
     */
    fun evaluate(expr: Expr, table: EntryTable, computed: Map<Long, DoubleArray>): DoubleArray =
        when (expr) {
            is Expr.Num -> column(table) { expr.value }
            is Expr.FieldRef -> computed[expr.fieldId] ?: table.column(expr.fieldId)
            is Expr.NameRef -> column(table) { Double.NaN }
            is Expr.Neg -> {
                val operand = evaluate(expr.operand, table, computed)
                column(table) { -operand[it] }
            }
            is Expr.Binary -> {
                val left = evaluate(expr.left, table, computed)
                val right = evaluate(expr.right, table, computed)
                column(table) { apply(expr.op, left[it], right[it]) }
            }
            is Expr.Call -> call(expr, table, computed)
        }

    private fun apply(op: BinaryOp, left: Double, right: Double): Double {
        // Not left to the arithmetic: NaN to the power 0 is 1.
        if (left.isNaN() || right.isNaN()) return Double.NaN
        return when (op) {
            BinaryOp.ADD -> left + right
            BinaryOp.SUB -> left - right
            BinaryOp.MUL -> left * right
            BinaryOp.DIV -> left / right
            BinaryOp.POW -> left.pow(right)
        }
    }

    private fun call(expr: Expr.Call, table: EntryTable, computed: Map<Long, DoubleArray>): DoubleArray {
        val function = FunctionRegistry.find(expr.function)
        val compute = function?.pointwise ?: return column(table) { Double.NaN }
        val args = expr.args.map { evaluate(it, table, computed) }
        return column(table) { row ->
            val values = DoubleArray(args.size) { args[it][row] }
            if (!function.nullAware && values.any { it.isNaN() }) Double.NaN else compute(values)
        }
    }

    private inline fun column(table: EntryTable, value: (Int) -> Double): DoubleArray =
        DoubleArray(table.size) { finiteOrMissing(value(it)) }
}

/**
 * [value], or NaN (missing) if it is infinite, as after an overflow or a division by zero.
 * Adding 0.0 turns -0.0, which would be displayed as "-0", into 0.0.
 */
internal fun finiteOrMissing(value: Double): Double =
    if (value.isFinite()) value + 0.0 else Double.NaN
