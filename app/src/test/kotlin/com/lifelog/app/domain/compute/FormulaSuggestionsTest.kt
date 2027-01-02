package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the formula editor offers, and what picking it does (CF-06). `|` marks the cursor. */
class FormulaSuggestionsTest {

    private fun field(id: Long, name: String, type: FieldType = FieldType.NUMERIC, formula: String? = null) =
        EventField(
            id = id, name = name, type = type,
            computedSpecJson = formula?.let { ComputedSpecCodec.encode(ComputedSpec(1, it)) }
        )

    private val port1 = field(1, "PORT1")
    private val port2 = field(2, "PORT2")
    private val result = field(RESULT, "Result")
    private val functionNames = FunctionRegistry.all.map { it.name }

    /** [marked] has one `|`, or two around a selection. */
    private fun suggest(marked: String, vararg fields: EventField = arrayOf(port1, port2)): SuggestionSet {
        val start = marked.indexOf('|')
        val end = marked.lastIndexOf('|').let { if (it == start) start else it - 1 }
        return FormulaSuggestions.suggest(
            marked.replace("|", ""), start, end,
            FormulaSuggestions.fieldsFor(RESULT, fields.toList() + result), FunctionRegistry.all
        )
    }

    private fun labels(marked: String, vararg fields: EventField = arrayOf(port1, port2)) =
        suggest(marked, *fields).items.map { it.label }

    /** The marked text after picking the item called [label]. */
    private fun pick(marked: String, label: String, vararg fields: EventField = arrayOf(port1, port2)): String {
        val set = suggest(marked, *fields)
        val item = set.items.firstOrNull { it.label == label } ?: error("'$label' is not offered for $marked: $set")
        val (text, cursor) = FormulaSuggestions.apply(marked.replace("|", ""), set, item)
        return text.replaceRange(cursor, cursor, "|")
    }

    @Test
    fun `half-typed name`() {
        assertEquals(listOf("PORT1", "PORT2", "pow"), labels("1 + po|"))
        assertEquals(listOf("log", "log10", "floor"), labels("LO|"))
        assertEquals(emptyList<String>(), labels("zzz|"))
    }

    @Test
    fun `fields come before functions, and matches at the start before others`() {
        val fields = arrayOf(field(3, "Total min"), field(4, "Minutes"))
        assertEquals(listOf("Minutes", "Total min", "min"), labels("min|", *fields))
    }

    @Test
    fun `matches are capped`() {
        val many = Array(20) { field(20L + it, "Port $it") }
        assertEquals(FormulaSuggestions.MAX_MATCHES, labels("po|", *many).size)
    }

    @Test
    fun `value expected`() {
        val all = listOf("PORT1", "PORT2", "(") + functionNames
        for (text in listOf("|", "  |", "1 +|", "1 - |", "2^|", "(|", "log(|", "min(1,|")) {
            assertEquals(text, all, labels(text))
        }
    }

    @Test
    fun `every field is offered where a value is expected`() {
        val many = Array(20) { field(20L + it, "Port $it") }
        assertEquals(many.map { it.name } + "(" + functionNames, labels("|", *many))
    }

    @Test
    fun `text that does not split into tokens counts as value expected`() {
        assertEquals(labels("|"), labels("1 # |"))
    }

    @Test
    fun `value complete`() {
        val operators = listOf("+", "−", "×", "÷", "^")
        for (text in listOf("12|", "1.5 |", "[PORT1]|", "PORT1 |", "{1}|", "(1 + 2)|", "log(1)|")) {
            assertEquals(text, operators, labels(text))
        }
    }

    @Test
    fun `closing parenthesis and comma only where they fit`() {
        assertEquals(listOf(")"), labels("(1|").drop(5))
        assertEquals(listOf(")", ","), labels("log(1|").drop(5))
        assertEquals(listOf(")"), labels("log((1|").drop(5))
        assertEquals(listOf(")", ","), labels("log((1)|").drop(5))
    }

    @Test
    fun `only the text before the cursor counts`() {
        assertEquals(labels("|"), labels("1 + | * 2"))
        assertEquals(listOf("PORT1", "PORT2", "pow"), labels("po| + 1"))
    }

    @Test
    fun `picking a field replaces the word`() {
        assertEquals("1 + [PORT1]|", pick("1 + po|", "PORT1"))
        assertEquals("1 + [PORT2]| * 2", pick("1 + PO|RT1 * 2", "PORT2"))
        assertEquals("2[PORT1]|", pick("2po|", "PORT1"))
    }

    @Test
    fun `picking a field replaces a bracketed name with spaces`() {
        val fields = arrayOf(field(3, "Log return 1"), field(4, "Log return 2"))
        assertEquals(SuggestionSet(4, 11, suggest("1 + [Log re|", *fields).items), suggest("1 + [Log re|", *fields))
        assertEquals("1 + [Log return 2]|", pick("1 + [Log re|", "Log return 2", *fields))
        assertEquals("[Log return 2]| * 2", pick("[Log re|turn 1] * 2", "Log return 2", *fields))
        assertEquals("[Log return 2]| + [X]", pick("[Log| + [X]", "Log return 2", *fields))
    }

    @Test
    fun `names outside the bare form are found by typing them`() {
        assertEquals("[Größe]|", pick("grö|", "Größe", field(3, "Größe")))
    }

    @Test
    fun `picking a function puts the cursor in its parentheses`() {
        assertEquals("1 + log(|)", pick("1 + lo|", "log"))
        assertEquals("log(|)", pick("|", "log"))
        assertEquals("log10(|[PORT1])", pick("lo|g([PORT1])", "log10"))
    }

    @Test
    fun `picking a symbol inserts its ASCII form`() {
        assertEquals("[PORT1]*|", pick("[PORT1]|", "×"))
        assertEquals("[PORT1]/|", pick("[PORT1]|", "÷"))
        assertEquals("[PORT1]-| 2", pick("[PORT1]| 2", "−"))
        assertEquals("round(1,|)", pick("round(1|)", ","))
    }

    @Test
    fun `a closing parenthesis that is already there is not doubled`() {
        assertEquals("log(1)|", pick("log(1|)", ")"))
        assertEquals("(log(1)|)", pick("(log(1|)", ")"))
        assertEquals("(log(1))|", pick("(log(1)|)", ")"))
    }

    @Test
    fun `a selection is replaced`() {
        assertEquals("1 + [PORT2]| * 2", pick("1 + |[PORT1]| * 2", "PORT2"))
        assertEquals("[PORT1]+|[PORT2]", pick("[PORT1]| - |[PORT2]", "+"))
    }

    @Test
    fun `a name that could not be read back is inserted as an id`() {
        val odd = field(3, "Size [cm]")
        assertEquals("{3}|", pick("|", "Size [cm]", odd))
        // The namesake is a field formulas cannot use, and still makes the name ambiguous.
        val fields = arrayOf(field(4, "Weight"), field(5, "weight", FieldType.TEXT))
        assertEquals("{4}|", pick("we|", "Weight", *fields))
    }

    @Test
    fun `only usable fields are offered`() {
        val offered = FormulaSuggestions.fieldsFor(
            RESULT,
            listOf(
                port1, result, field(3, "Mood", FieldType.CHOICE), field(4, "Done", FieldType.BOOLEAN),
                field(5, "Double", formula = "{1} * 2"),
                field(6, "Uses result", formula = "{$RESULT} + 1"), field(7, "Uses that", formula = "{6} + 1")
            )
        )
        assertEquals(listOf("PORT1", "Done", "Double"), offered.map { it.label })
    }

    @Test
    fun `the brief's formula from picks and digits`() {
        var text = "|"
        fun tap(label: String) { text = pick(text, label) }
        fun type(typed: String) { text = text.replace("|", "$typed|") }

        fun term(port: String) {
            tap("log"); type("1"); tap("+"); tap(port); tap("÷"); type("100"); tap(")")
        }
        term("PORT1")
        tap("−")
        term("PORT2")
        assertEquals("log(1+[PORT1]/100)-log(1+[PORT2]/100)|", text)
    }

    @Test
    fun `any cursor position in any text is fine`() {
        val text = "log(1 + [PORT1] / 100) - {2} + [x"
        for (start in 0..text.length) for (end in start..text.length) {
            val set = FormulaSuggestions.suggest(
                text, start, end, FormulaSuggestions.fieldsFor(RESULT, listOf(port1, port2, result)), FunctionRegistry.all
            )
            set.items.forEach { item ->
                val (after, cursor) = FormulaSuggestions.apply(text, set, item)
                assertTrue(cursor in 0..after.length)
            }
            assertFalse(set.replaceStart > set.replaceEnd)
        }
    }

    private companion object {
        const val RESULT = 10L
    }
}
