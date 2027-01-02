package com.lifelog.app.domain.compute

import org.junit.Assert.assertEquals
import org.junit.Test

/** Token kinds and spans, which formula rewriting relies on (CF-01). */
class ExprLexerTest {

    private fun tokens(source: String): List<Token> =
        when (val result = ExprLexer.tokenize(source)) {
            is LexResult.Ok -> result.tokens
            is LexResult.Error -> throw AssertionError("'$source' did not tokenize: ${result.error}")
        }

    private fun error(source: String): Pair<ParseErrorKind, Int> =
        when (val result = ExprLexer.tokenize(source)) {
            is LexResult.Ok -> throw AssertionError("'$source' tokenized: ${result.tokens}")
            is LexResult.Error -> result.error.kind to result.error.position
        }

    @Test
    fun `every token kind has its span`() {
        val source = " round ( {12}+[ My Field ],\t2 )\n- .5*PORT1 / {-3}^1.25"
        val expected = listOf(
            TokenKind.IDENT to "round",
            TokenKind.LEFT_PAREN to "(",
            TokenKind.FIELD_ID to "{12}",
            TokenKind.PLUS to "+",
            TokenKind.FIELD_NAME to "[ My Field ]",
            TokenKind.COMMA to ",",
            TokenKind.NUMBER to "2",
            TokenKind.RIGHT_PAREN to ")",
            TokenKind.MINUS to "-",
            TokenKind.NUMBER to ".5",
            TokenKind.STAR to "*",
            TokenKind.FIELD_NAME to "PORT1",
            TokenKind.SLASH to "/",
            TokenKind.FIELD_ID to "{-3}",
            TokenKind.CARET to "^",
            TokenKind.NUMBER to "1.25"
        )
        val actual = tokens(source)
        assertEquals(expected, actual.map { it.kind to it.text })
        assertEquals(TokenKind.entries.toSet(), actual.map { it.kind }.toSet())
        actual.forEach { assertEquals(it.text, source.substring(it.start, it.endExclusive)) }
        // Spelled out for one token on each side of the whitespace, so the check above cannot
        // pass on spans that are consistent but wrong.
        assertEquals(Token(TokenKind.IDENT, "round", 1, 6), actual[0])
        assertEquals(Token(TokenKind.FIELD_NAME, "[ My Field ]", 14, 26), actual[4])
    }

    @Test
    fun `tokens and the gaps between them rebuild the source`() {
        val source = "  log( 1 +[PORT1]/100 )  -\tlog(1+ {7} / 100)\r\n "
        val rebuilt = StringBuilder()
        var copied = 0
        for (token in tokens(source)) {
            rebuilt.append(source, copied, token.start).append(token.text)
            copied = token.endExclusive
        }
        rebuilt.append(source, copied, source.length)
        assertEquals(source, rebuilt.toString())
    }

    @Test
    fun `field tokens give up their name and id`() {
        assertEquals("My Field", tokens("[  My Field ]").single().fieldName)
        assertEquals("PORT1", tokens("PORT1").single().fieldName)
        assertEquals("Größe (cm) + {1}", tokens("[Größe (cm) + {1}]").single().fieldName)
        assertEquals(12L, tokens("{12}").single().fieldId)
        assertEquals(-3L, tokens("{-3}").single().fieldId)
    }

    @Test
    fun `an identifier is a function name only before a parenthesis`() {
        assertEquals(TokenKind.IDENT, tokens("log(1)").first().kind)
        assertEquals(TokenKind.IDENT, tokens("log \n (1)").first().kind)
        assertEquals(TokenKind.FIELD_NAME, tokens("log").single().kind)
        assertEquals(TokenKind.FIELD_NAME, tokens("log + (1)").first().kind)
        assertEquals(TokenKind.FIELD_NAME, tokens("[log](1)").first().kind)
    }

    @Test
    fun `blank text has no tokens`() {
        assertEquals(emptyList<Token>(), tokens(""))
        assertEquals(emptyList<Token>(), tokens(" \t\r\n"))
    }

    @Test
    fun `malformed tokens are positioned`() {
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 4, error("1 + $"))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 1, error("1."))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 0, error("."))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 2, error("[a[b]"))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 1, error("{ 1}"))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 2, error("{1 }"))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 2, error("{-}"))
        // Letters and digits outside ASCII need brackets.
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 2, error("Größe"))
        assertEquals(ParseErrorKind.UNEXPECTED_CHAR to 0, error("٣"))
        // More digits than an id can have.
        assertEquals(ParseErrorKind.UNEXPECTED_TOKEN to 1, error(" {99999999999999999999}"))
    }
}
