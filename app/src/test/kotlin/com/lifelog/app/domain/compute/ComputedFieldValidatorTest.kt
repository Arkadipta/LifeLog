package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which computed fields may be saved, and why not (CF-05). */
class ComputedFieldValidatorTest {

    private fun field(id: Long, name: String, type: FieldType = FieldType.NUMERIC, formula: String? = null) =
        EventField(
            id = id, name = name, type = type,
            computedSpecJson = formula?.let { ComputedSpecCodec.encode(ComputedSpec(1, it)) }
        )

    private val port1 = field(1, "PORT1")
    private val port2 = field(2, "PORT2")
    private val mood = field(3, "Mood", FieldType.CHOICE)
    private val done = field(4, "Done", FieldType.BOOLEAN)

    /** The field being validated. */
    private val bmi = field(BMI, "BMI")

    private fun validate(
        source: String,
        vararg siblings: EventField = arrayOf(port1, port2, mood, done),
        decimals: Int? = null
    ) = ComputedFieldValidator.validate(BMI, ComputedSpec(1, source, decimals), siblings.toList() + bmi)

    /** The single problem with [source], which has to be one of parsing. */
    private fun syntaxError(source: String): ParseError =
        (validate(source).single() as FormulaError.Syntax).error

    @Test
    fun `the brief's formula is valid, with names and with ids`() {
        assertEquals(emptyList<FormulaError>(), validate("log(1 + [PORT1] / 100) - log(1 + [PORT2] / 100)"))
        assertEquals(emptyList<FormulaError>(), validate("Log(1 + (PORT1 / 100)) - Log(1 + (PORT2 / 100))"))
        assertEquals(emptyList<FormulaError>(), validate("log(1 + {1} / 100) - log(1 + {2} / 100)", decimals = 4))
    }

    @Test
    fun `a field may use computed fields and fields that are not saved yet`() {
        val siblings = arrayOf(port1, field(-1, "New"), field(11, "Double", formula = "{1} * 2"))
        assertEquals(emptyList<FormulaError>(), validate("[Double] + [New] + {-1}", *siblings))
    }

    @Test
    fun `a field may use Yes or No fields`() {
        assertEquals(emptyList<FormulaError>(), validate("[Done] * 2 + {4}"))
    }

    @Test
    fun `no formula`() {
        assertEquals(listOf(FormulaError.EmptyFormula), validate(""))
        assertEquals(listOf(FormulaError.EmptyFormula), validate(" \n"))
    }

    @Test
    fun `syntax, with the position in the text as written`() {
        val error = syntaxError("[PORT1] + )")
        assertEquals(ParseErrorKind.UNEXPECTED_TOKEN, error.kind)
        assertEquals(10, error.position)
        assertEquals("Unexpected ')' at position 11.", error.detail)
    }

    @Test
    fun `unknown function`() {
        val error = syntaxError("[PORT1] + logg(2)")
        assertEquals(ParseErrorKind.UNKNOWN_FUNCTION, error.kind)
        assertEquals("There's no function called 'logg'.", error.detail)
    }

    @Test
    fun `wrong number of values`() {
        val error = syntaxError("round(PORT1, 1, 2)")
        assertEquals(ParseErrorKind.WRONG_ARITY, error.kind)
        assertEquals("round() takes 1 or 2 values, but 3 were given.", error.detail)
    }

    @Test
    fun `value a function does not accept`() {
        val error = syntaxError("round(PORT1, 11)")
        assertEquals(ParseErrorKind.BAD_ARGUMENT, error.kind)
        assertEquals("round()'s second value must be a whole number from 0 to 10.", error.detail)
    }

    @Test
    fun `id that is not in the event`() {
        assertEquals(listOf(FormulaError.UnknownField(99)), validate("{99} + {1} + {99}"))
    }

    @Test
    fun `name that is not in the event`() {
        assertEquals(listOf(FormulaError.UnknownFieldName("PORT3", 8)), validate("PORT1 + [PORT3]"))
    }

    @Test
    fun `name that two fields have`() {
        assertEquals(
            listOf(FormulaError.AmbiguousFieldName("Weight", 0)),
            validate("Weight * 2", field(5, "Weight"), field(6, "weight", FieldType.TEXT))
        )
    }

    @Test
    fun `field of a type formulas cannot use`() {
        assertEquals(
            listOf(
                FormulaError.UnusableField("Mood", FieldType.CHOICE),
                FormulaError.UnusableField("Tags", FieldType.MULTI_SELECT)
            ),
            validate("[Mood] + {5} + [PORT1]", port1, mood, field(5, "Tags", FieldType.MULTI_SELECT))
        )
        // A formula on a field that is not a Number is ignored, so this is one too.
        assertEquals(
            listOf(FormulaError.UnusableField("Note", FieldType.TEXT)),
            validate("[Note]", field(5, "Note", FieldType.TEXT, formula = "{$BMI}"))
        )
    }

    @Test
    fun `formula that uses itself`() {
        val cycle = listOf(FormulaError.Cycle(listOf("BMI", "BMI")))
        assertEquals(cycle, validate("[BMI] + 1"))
        assertEquals(cycle, validate("{$BMI} + 1"))
    }

    @Test
    fun `formula that uses itself through others`() {
        assertEquals(
            listOf(FormulaError.Cycle(listOf("BMI", "Adjusted BMI", "BMI"))),
            validate("[Adjusted BMI] + 1", field(11, "Adjusted BMI", formula = "{$BMI} * 2"))
        )
    }

    @Test
    fun `the formula being replaced does not count`() {
        val sibling = field(11, "Adjusted BMI", formula = "{$BMI} * 2")
        val old = field(BMI, "BMI", formula = "{11}")
        assertEquals(
            emptyList<FormulaError>(),
            ComputedFieldValidator.validate(BMI, ComputedSpec(1, "{1}"), listOf(port1, sibling, old))
        )
    }

    @Test
    fun `problems of other formulas are theirs`() {
        val siblings = arrayOf(
            field(11, "A", formula = "{12}"), field(12, "B", formula = "{11}"),
            field(13, "Broken", formula = "1 +"),
            field(14, "Newer").copy(computedSpecJson = """{"version":99,"source":"future()"}""")
        )
        assertEquals(emptyList<FormulaError>(), validate("[A] + [Broken] + [Newer]", *siblings))
    }

    @Test
    fun `decimals`() {
        for (allowed in listOf(null, 0, 10)) assertEquals(emptyList<FormulaError>(), validate("1", decimals = allowed))
        for (bad in listOf(-1, 11)) assertEquals(listOf(FormulaError.BadDecimals), validate("1", decimals = bad))
    }

    @Test
    fun `every problem is reported`() {
        assertEquals(
            listOf(
                FormulaError.UnknownFieldName("Nope", 8),
                FormulaError.UnknownField(99),
                FormulaError.UnusableField("Mood", FieldType.CHOICE),
                FormulaError.Cycle(listOf("BMI", "BMI")),
                FormulaError.BadDecimals
            ),
            validate("[BMI] + [Nope] + [Mood] + {99}", decimals = 11)
        )
        assertEquals(listOf(FormulaError.EmptyFormula, FormulaError.BadDecimals), validate("", decimals = 11))
    }

    /** The stored text is the one that has to be short enough to be evaluated. */
    @Test
    fun `the length limit is that of the stored formula`() {
        val longName = "x".repeat(200)
        val written = List(10) { "[$longName]" }.joinToString("+")
        assertTrue(written.length > ExprParser.MAX_LENGTH)
        assertEquals(emptyList<FormulaError>(), validate(written, field(5, longName)))

        val short = List(400) { "a" }.joinToString("+")
        assertTrue(short.length <= ExprParser.MAX_LENGTH)
        val error = validate(short, field(5, "a")).single() as FormulaError.Syntax
        assertEquals(ParseErrorKind.TOO_LONG, error.error.kind)
    }

    private companion object {
        const val BMI = 10L
    }
}
