package com.lifelog.app.domain.compute

import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.FieldType
import org.junit.Assert.assertEquals
import org.junit.Test

/** Field names in formula text ↔ the ids that are stored (CF-05). */
class FormulaTextTest {

    private fun field(id: Long, name: String) = EventField(id = id, name = name, type = FieldType.NUMERIC)

    private val fields = listOf(
        field(12, "PORT1"),
        field(13, "PORT2"),
        field(14, "Body weight"),
        field(-1, " Größe "),
        field(20, "Sets"), field(21, "sets "),
        field(22, "Load [kg]"),
        field(23, " ")
    )

    private fun stored(text: String) = (FormulaText.toStored(text, fields) as StoredResult.Ok).source

    private fun errors(text: String) = (FormulaText.toStored(text, fields) as StoredResult.Error).errors

    private fun display(stored: String) = FormulaText.toDisplay(stored, fields)

    @Test
    fun `the brief's formula, both ways`() {
        val source = "log(1 + {12} / 100) - log(1 + {13} / 100)"
        assertEquals(source, stored("log(1 + [PORT1] / 100) - log(1 + [PORT2] / 100)"))
        assertEquals("log(1 + [PORT1] / 100) - log(1 + [PORT2] / 100)", display(source))
        assertEquals(
            "Log(1 + ({12} / 100)) - Log(1 + ({13} / 100))",
            stored("Log(1 + (PORT1 / 100)) - Log(1 + (PORT2 / 100))")
        )
    }

    @Test
    fun `names match without regard to case and surrounding spaces`() {
        assertEquals("{12}+{12}+{14}+{-1}", stored("port1+[ Port1 ]+[BODY WEIGHT]+[größe]"))
    }

    @Test
    fun `everything but the references is kept as written`() {
        assertEquals("  ( {12}\n*  02.50 )\t- {13} ", stored("  ( PORT1\n*  02.50 )\t- [PORT2] "))
        assertEquals("  ( [PORT1]\n*  02.50 )\t- [PORT2] ", display("  ( {12}\n*  02.50 )\t- {13} "))
        assertEquals("1 + 2", stored("1 + 2"))
        assertEquals("", stored(""))
    }

    @Test
    fun `ids in the text are kept, known or not`() {
        assertEquals("{12} + {99} + {-7} + {13}", stored("{12} + {99} + {-7} + PORT2"))
    }

    @Test
    fun `each name without exactly one field is an error`() {
        assertEquals(
            listOf(
                FormulaError.UnknownFieldName("PORT3", 0),
                FormulaError.AmbiguousFieldName("SETS", 16),
                FormulaError.UnknownFieldName("nope", 25)
            ),
            errors("[PORT3] + PORT1*[ SETS ]+nope")
        )
    }

    @Test
    fun `an id whose field has no usable name stays an id`() {
        assertEquals("{20} + {21} + {22} + {23} + {99}", display("{20} + {21} + {22} + {23} + {99}"))
        assertEquals("[Größe] + [Body weight]", display("{-1} + {14}"))
    }

    @Test
    fun `translating there and back again changes nothing more`() {
        for (text in listOf("port1 + [ body weight ]", "{20}*[GRÖßE]", "{12}+{22}-[größe]", "{99}", "2")) {
            val once = display(stored(text))
            assertEquals(once, display(stored(once)))
        }
        assertEquals("[PORT1] + [Body weight]", display(stored("port1 + [ body weight ]")))
    }

    @Test
    fun `text that is not a formula`() {
        assertEquals(
            listOf(FormulaError.Syntax((ExprLexer.tokenize("[PORT1] § 2") as LexResult.Error).error)),
            errors("[PORT1] § 2")
        )
        assertEquals("{12} § 2", display("{12} § 2"))
        assertEquals("{12} § 2", FormulaText.remapIds("{12} § 2", mapOf(12L to 1L)))
        // Splits into tokens, which is all that is needed here.
        assertEquals("{12} + )", stored("PORT1 + )"))
    }

    @Test
    fun `remapIds replaces the ids it is given, each once`() {
        assertEquals(
            "{-2} + {50} *{12} - [A]",
            FormulaText.remapIds("{-1} + {-2} *{12} - [A]", mapOf(-1L to -2L, -2L to 50L))
        )
        assertEquals("{-1}", FormulaText.remapIds("{-1}", emptyMap()))
    }
}
