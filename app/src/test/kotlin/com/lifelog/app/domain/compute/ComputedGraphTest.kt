package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Computed fields that use computed fields: order, cycles, and values (CF-02). */
class ComputedGraphTest {

    private fun exprs(vararg formulas: Pair<Long, String>): Map<Long, Expr> =
        formulas.associate { (id, source) -> id to (ExprParser.parse(source) as ParseResult.Ok).expr }

    /** Two entries, in which the entered field 1 holds 2 and 3. */
    private val table = EntryTable.of(
        listOf(2.0, 3.0).mapIndexed { i, value ->
            EventEntry(
                id = i + 1L, eventTypeId = 1, createdAt = i + 1L,
                // Left behind under the ids of computed fields; never to be read.
                fieldValues = (10L..14L).associateWith { FieldValue.Numeric(99.0) } +
                    (1L to FieldValue.Numeric(value))
            )
        },
        inputs = mapOf(1L to FieldType.NUMERIC)
    )

    private fun assertColumns(expected: Map<Long, List<Number>>, exprs: Map<Long, Expr>) {
        val actual = ComputedGraph.evaluateAll(exprs, table)
        assertEquals(expected.keys, actual.keys)
        expected.forEach { (id, column) ->
            assertArrayEquals("field $id", column.map { it.toDouble() }.toDoubleArray(), actual[id], 0.0)
        }
    }

    @Test
    fun `references are every id in the tree`() {
        fun references(source: String) = ComputedGraph.references(exprs(1L to source).getValue(1))
        assertEquals(setOf(1L, 2L, 3L, -4L), references("-{1} + max({2}, ln({3}) ^ {-4}, {1}) * Name"))
        assertEquals(emptySet<Long>(), references("1 + 2"))
    }

    @Test
    fun `a chain is evaluated from its end`() {
        val chain = exprs(10L to "{11} + 1", 11L to "{12} * 10", 12L to "{1} ^ 2")
        assertEquals(ComputedGraph.Resolution(listOf(12, 11, 10), emptySet()), ComputedGraph.resolve(chain))
        assertColumns(mapOf(12L to listOf(4, 9), 11L to listOf(40, 90), 10L to listOf(41, 91)), chain)
    }

    @Test
    fun `a field used twice, directly and through another`() {
        val diamond = exprs(10L to "{11} + {12} + {12}", 11L to "{12} * 2", 12L to "{1}")
        assertEquals(listOf(12L, 11L, 10L), ComputedGraph.resolve(diamond).order)
        assertColumns(mapOf(12L to listOf(2, 3), 11L to listOf(4, 6), 10L to listOf(8, 12)), diamond)
    }

    @Test
    fun `a chain of twenty`() {
        val chain = (100L..119L).associateWith { id -> if (id == 119L) "{1}" else "{${id + 1}} + 1" }
        val columns = ComputedGraph.evaluateAll(exprs(*chain.toList().toTypedArray()), table)
        assertArrayEquals(doubleArrayOf(21.0, 22.0), columns[100], 0.0)
    }

    @Test
    fun `a formula that uses itself has no column`() {
        val self = exprs(10L to "{10} + 1", 11L to "{1}")
        assertEquals(ComputedGraph.Resolution(listOf(11), setOf(10)), ComputedGraph.resolve(self))
        assertEquals(listOf(10L), ComputedGraph.findCycle(self, 10))
        assertColumns(mapOf(11L to listOf(2, 3)), self)
    }

    @Test
    fun `a cycle takes the fields that use it with it, and no others`() {
        val exprs = exprs(
            10L to "{11}", 11L to "{1} + {10}", // the cycle
            12L to "coalesce({10}, 0)", // uses it
            13L to "{1} * 2", 14L to "{13} + 1" // unrelated
        )
        assertEquals(
            ComputedGraph.Resolution(listOf(13, 14), setOf(10, 11, 12)), ComputedGraph.resolve(exprs)
        )
        assertColumns(mapOf(13L to listOf(4, 6), 14L to listOf(5, 7)), exprs)
    }

    @Test
    fun `a field that is not in the event is no dependency`() {
        val exprs = exprs(10L to "{11} + 1", 12L to "coalesce({11}, 0)")
        assertEquals(ComputedGraph.Resolution(listOf(10, 12), emptySet()), ComputedGraph.resolve(exprs))
        assertColumns(mapOf(10L to listOf(Double.NaN, Double.NaN), 12L to listOf(0, 0)), exprs)
    }

    @Test
    fun `findCycle follows the loop from the field asked about`() {
        val loop = exprs(10L to "{1} + {11}", 11L to "{12} + {13}", 12L to "{10}", 13L to "{1}", 14L to "{11}")
        assertEquals(listOf(10L, 11L, 12L), ComputedGraph.findCycle(loop, 10))
        assertEquals(listOf(12L, 10L, 11L), ComputedGraph.findCycle(loop, 12))
        // Not on the loop, but using it.
        assertEquals(listOf(11L, 12L, 10L), ComputedGraph.findCycle(loop, 14))
        assertNull(ComputedGraph.findCycle(loop, 13))
        assertNull(ComputedGraph.findCycle(loop, 1))
    }

    @Test
    fun `findCycle prefers a loop through the field itself`() {
        val exprs = exprs(10L to "{11} + {12}", 11L to "{11}", 12L to "{10}")
        assertEquals(listOf(10L, 12L), ComputedGraph.findCycle(exprs, 10))
    }

    @Test
    fun `any graph is ordered, and a field has a cycle exactly when it is unresolvable`() {
        val random = Random(20270102)
        repeat(500) {
            val ids = 1L..random.nextLong(1, 9)
            val uses = ids.associateWith { ids.filter { random.nextInt(6) == 0 } }
            val exprs = uses.mapValues { (_, used) ->
                used.fold<Long, Expr>(Expr.Num(1.0)) { sum, id -> Expr.Binary(BinaryOp.ADD, sum, Expr.FieldRef(id)) }
            }
            val (order, unresolvable) = ComputedGraph.resolve(exprs)
            assertEquals("$uses", ids.toList(), (order + unresolvable).sorted())
            order.forEachIndexed { i, id ->
                assertTrue("$uses: $order", order.take(i).containsAll(uses.getValue(id)))
            }
            for (id in ids) {
                val cycle = ComputedGraph.findCycle(exprs, id)
                assertEquals("$uses: $id", id in unresolvable, cycle != null)
                cycle?.forEachIndexed { i, member ->
                    assertTrue("$uses: $cycle", cycle[(i + 1) % cycle.size] in uses.getValue(member))
                }
            }
        }
    }

    @Test
    fun `no formulas, no columns`() {
        assertEquals(ComputedGraph.Resolution(emptyList(), emptySet()), ComputedGraph.resolve(emptyMap()))
        assertColumns(emptyMap(), emptyMap())
    }
}
