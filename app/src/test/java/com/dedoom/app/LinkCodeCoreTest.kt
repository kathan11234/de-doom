package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCodeCoreTest {
    private val code = "KRQ4UNJXFJ4YTFR6"

    /** The rules the app shipped with before the redesign (Link.normalize up to 0.4.4). */
    private fun oldNormalize(input: String): String? {
        val s = input.uppercase().filter { it.isLetterOrDigit() }
        if (s.length != 16 || s.any { it !in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }) return null
        return s
    }

    @Test fun acceptsAnySpacingDashesOrCase() {
        listOf(code, "krq4-unjx-fj4y-tfr6", " KRQ4 UNJX FJ4Y TFR6 ", "Krq4-Unjx\nFj4y-Tfr6").forEach {
            assertEquals(it, code, LinkCode.normalize(it))
            assertNull(it, LinkCode.problem(it))
        }
    }

    @Test fun prettyAndBackGiveTheSameCode() {
        assertEquals("KRQ4-UNJX-FJ4Y-TFR6", LinkCode.pretty(code))
        assertEquals(code, LinkCode.normalize(LinkCode.pretty(code)))
    }

    @Test fun tellsTheFormatProblemsApart() {
        assertEquals(LinkCode.Problem.EMPTY, LinkCode.problem(""))
        assertEquals(LinkCode.Problem.EMPTY, LinkCode.problem(" - - "))
        assertEquals(LinkCode.Problem.TOO_SHORT, LinkCode.problem("KRQ4-UNJX-FJ4Y"))
        assertEquals(LinkCode.Problem.TOO_LONG, LinkCode.problem(code + "AB"))
        // 0, 1, O and I are never in a code; a typo wins over the length.
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("KRQ4-UNJX-FJ4Y-TFR0"))
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("KRQ4-UNJX-FJ4Y-TFRO"))
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("1RQ4"))
        LinkCode.Problem.entries.forEach { assertTrue(LinkCode.message(it).isNotBlank()) }
    }

    @Test fun acceptsExactlyWhatTheOldRulesAccepted() {
        val samples = listOf(
            "", code, code.lowercase(), LinkCode.pretty(code), code.dropLast(1), code + "A", "KRQ4UNJXFJ4YTFR0",
            "KRQ4UNJXFJ4YTFRI", "ÉRQ4UNJXFJ4YTFR6", "KRQ4_UNJX_FJ4Y_TFR6", "Code: $code", "ß".repeat(8), "٣".repeat(16),
        )
        samples.forEach { assertEquals(it, oldNormalize(it), LinkCode.normalize(it)) }
    }

    @Test fun cancellingUndoesOnlyAPracticeWeekThisCodeStarted() {
        // paired_at was 0 before this code: setCode wrote both at the same moment.
        assertEquals(0L, LinkCode.pairedAtAfterCancel(5_000L, 5_000L))
        // An earlier link started the practice week: it stays.
        assertEquals(1_000L, LinkCode.pairedAtAfterCancel(1_000L, 5_000L))
        assertEquals(0L, LinkCode.pairedAtAfterCancel(0L, 5_000L))
    }
}
