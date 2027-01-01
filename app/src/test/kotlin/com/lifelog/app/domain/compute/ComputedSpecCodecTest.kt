package com.lifelog.app.domain.compute

import org.junit.Assert.assertEquals
import org.junit.Test

/** The stored form of a formula (CF-03). */
class ComputedSpecCodecTest {

    private fun assertReadable(expected: ComputedSpec, raw: String) =
        assertEquals(raw, SpecState.Readable(expected), ComputedSpecCodec.decode(raw))

    private fun assertUnreadable(raw: String) =
        assertEquals(raw, SpecState.Unreadable(raw), ComputedSpecCodec.decode(raw))

    @Test
    fun `a stored spec is read`() {
        assertReadable(
            ComputedSpec(1, "ln(1 + {12}/100) - ln(1 + {13}/100)", 4),
            """{"version":1,"source":"ln(1 + {12}/100) - ln(1 + {13}/100)","decimals":4}"""
        )
        assertReadable(ComputedSpec(1, "{1}", null), """{"version":1,"source":"{1}"}""")
        assertReadable(ComputedSpec(1, "{1}", null), """{"version":1,"source":"{1}","decimals":null}""")
    }

    @Test
    fun `the formula itself is not checked`() {
        assertReadable(ComputedSpec(1, ""), """{"version":1,"source":""}""")
        assertReadable(ComputedSpec(1, "1 +"), """{"version":1,"source":"1 +"}""")
    }

    @Test
    fun `unknown keys are ignored`() {
        assertReadable(ComputedSpec(1, "{1}"), """{"version":1,"source":"{1}","colour":{"a":[1]}}""")
    }

    @Test
    fun `decimals are clamped into range`() {
        for ((stored, read) in listOf(-1 to 0, 0 to 0, 10 to 10, 11 to 10, Int.MAX_VALUE to 10)) {
            assertReadable(ComputedSpec(1, "{1}", read), """{"version":1,"source":"{1}","decimals":$stored}""")
        }
    }

    @Test
    fun `damaged text is unreadable`() {
        listOf(
            "", " ", "null", "[]", "1", "not json", "{", "{}",
            """{"version":1}""",
            """{"version":1,"source":null}""",
            """{"version":1,"source":["{1}"]}""",
            """{"version":1,"source":"{1}"""",
            """{"version":1,"source":"{1}"} trailing""",
            """{"version":1,"source":"{1}","decimals":"many"}""",
            "[".repeat(100_000)
        ).forEach(::assertUnreadable)
    }

    @Test
    fun `a version other than the current one is unreadable`() {
        listOf(
            """{"source":"{1}"}""",
            """{"version":null,"source":"{1}"}""",
            """{"version":0,"source":"{1}"}""",
            """{"version":-1,"source":"{1}"}""",
            """{"version":${ComputedSpec.CURRENT_VERSION + 1},"source":"{1}"}""",
            """{"version":99,"source":"future()"}""",
            """{"version":99999999999,"source":"{1}"}"""
        ).forEach(::assertUnreadable)
    }

    @Test
    fun `what is encoded is decoded the same`() {
        for (decimals in listOf(null, 0, 4, 10)) {
            val spec = ComputedSpec(ComputedSpec.CURRENT_VERSION, "log([a \"b\" \\ é]) + {12}\n/ 2", decimals)
            assertReadable(spec, ComputedSpecCodec.encode(spec))
        }
    }

    /** These strings are in databases and backups: changing them changes what is stored. */
    @Test
    fun `the version is always written, and automatic decimals never are`() {
        assertEquals(
            """{"version":1,"source":"{1} / {2}"}""",
            ComputedSpecCodec.encode(ComputedSpec(1, "{1} / {2}"))
        )
        assertEquals(
            """{"version":1,"source":"{1}","decimals":0}""",
            ComputedSpecCodec.encode(ComputedSpec(1, "{1}", 0))
        )
    }
}
