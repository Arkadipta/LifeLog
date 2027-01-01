package com.lifelog.app.domain.compute

/**
 * How the computed fields of one event depend on each other. Formulas are given by the id
 * of their field; a reference to any other id is not a dependency.
 */
object ComputedGraph {

    /**
     * [order] has every field after the ones it uses. [unresolvable] are the fields that
     * have no such place: those on a cycle, and those that use one of them.
     */
    data class Resolution(val order: List<Long>, val unresolvable: Set<Long>)

    /** Kahn's algorithm. */
    fun resolve(exprs: Map<Long, Expr>): Resolution {
        val uses = dependencies(exprs)
        val usedBy = mutableMapOf<Long, MutableList<Long>>()
        uses.forEach { (id, used) -> used.forEach { usedBy.getOrPut(it) { mutableListOf() } += id } }

        val unmet = uses.mapValuesTo(mutableMapOf()) { it.value.size }
        val ready = ArrayDeque(uses.keys.filter { unmet[it] == 0 })
        val order = mutableListOf<Long>()
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst()
            order += id
            for (user in usedBy[id].orEmpty()) {
                val left = unmet.getValue(user) - 1
                unmet[user] = left
                if (left == 0) ready += user
            }
        }
        return Resolution(order, exprs.keys - order.toSet())
    }

    /**
     * The cycle that makes [from] unresolvable, or null if it is not. Each id uses the next
     * one, and the last uses the first. It starts at [from] when [from] is on a cycle
     * itself; otherwise it is a cycle that [from] depends on.
     */
    fun findCycle(exprs: Map<Long, Expr>, from: Long): List<Long>? {
        val uses = dependencies(exprs)
        val reachable = mutableListOf(from)
        var next = 0
        while (next < reachable.size) {
            uses[reachable[next++]].orEmpty().filterTo(reachable) { it !in reachable }
        }
        return reachable.firstNotNullOfOrNull { shortestCycleThrough(it, uses) }
    }

    /** The id of every field [expr] refers to, computed or not. */
    fun references(expr: Expr): Set<Long> = buildSet { collectReferences(expr, this) }

    /**
     * The column of every field that can be resolved. [table]'s inputs must not include
     * computed fields, or a formula could read a value stored under the id of one that has
     * no usable formula.
     */
    fun evaluateAll(exprs: Map<Long, Expr>, table: EntryTable): Map<Long, DoubleArray> {
        val computed = mutableMapOf<Long, DoubleArray>()
        for (id in resolve(exprs).order) {
            computed[id] = ExprEvaluator.evaluate(exprs.getValue(id), table, computed)
        }
        return computed
    }

    /** For each field, the computed fields its formula uses. */
    private fun dependencies(exprs: Map<Long, Expr>): Map<Long, Set<Long>> =
        exprs.mapValues { (_, expr) -> references(expr).filterTo(mutableSetOf()) { it in exprs } }

    private fun shortestCycleThrough(start: Long, uses: Map<Long, Set<Long>>): List<Long>? {
        val cameFrom = mutableMapOf<Long, Long>()
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            for (used in uses[id].orEmpty()) {
                if (used == start) return generateSequence(id) { cameFrom[it] }.toList().asReversed()
                if (used !in cameFrom) {
                    cameFrom[used] = id
                    queue += used
                }
            }
        }
        return null
    }

    private fun collectReferences(expr: Expr, into: MutableSet<Long>) {
        when (expr) {
            is Expr.FieldRef -> into += expr.fieldId
            is Expr.Neg -> collectReferences(expr.operand, into)
            is Expr.Binary -> {
                collectReferences(expr.left, into)
                collectReferences(expr.right, into)
            }
            is Expr.Call -> expr.args.forEach { collectReferences(it, into) }
            is Expr.Num, is Expr.NameRef -> Unit
        }
    }
}
