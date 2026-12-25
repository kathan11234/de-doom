package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCodeCoreTest {
    private val code = "TESTC2DEABCD2345"

    /** The rules the app shipped with before the redesign (Link.normalize up to 0.4.4). */
    private fun oldNormalize(input: String): String? {
        val s = input.uppercase().filter { it.isLetterOrDigit() }
        if (s.length != 16 || s.any { it !in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }) return null
        return s
    }

    @Test fun acceptsAnySpacingDashesOrCase() {
        listOf(code, "test-c2de-abcd-2345", " TEST C2DE ABCD 2345 ", "Test-C2de\nAbcd-2345").forEach {
            assertEquals(it, code, LinkCode.normalize(it))
            assertNull(it, LinkCode.problem(it))
        }
    }

    @Test fun prettyAndBackGiveTheSameCode() {
        assertEquals("TEST-C2DE-ABCD-2345", LinkCode.pretty(code))
        assertEquals(code, LinkCode.normalize(LinkCode.pretty(code)))
    }

    @Test fun tellsTheFormatProblemsApart() {
        assertEquals(LinkCode.Problem.EMPTY, LinkCode.problem(""))
        assertEquals(LinkCode.Problem.EMPTY, LinkCode.problem(" - - "))
        assertEquals(LinkCode.Problem.TOO_SHORT, LinkCode.problem("TEST-C2DE-ABCD"))
        assertEquals(LinkCode.Problem.TOO_LONG, LinkCode.problem(code + "AB"))
        // 0, 1, O and I are never in a code; a typo wins over the length.
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("TEST-C2DE-ABCD-2340"))
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("TEST-C2DE-ABCD-234O"))
        assertEquals(LinkCode.Problem.BAD_CHARS, LinkCode.problem("1EST"))
        LinkCode.Problem.entries.forEach { assertTrue(LinkCode.message(it).isNotBlank()) }
    }

    @Test fun acceptsExactlyWhatTheOldRulesAccepted() {
        val samples = listOf(
            "", code, code.lowercase(), LinkCode.pretty(code), code.dropLast(1), code + "A", "TESTC2DEABCD2340",
            "TESTC2DEABCD234I", "ÉESTC2DEABCD2345", "TEST_C2DE_ABCD_2345", "Code: $code", "ß".repeat(8), "٣".repeat(16),
        )
        samples.forEach { assertEquals(it, oldNormalize(it), LinkCode.normalize(it)) }
    }

    @Test fun everyOldLinkWaitsForItsOwnLastState() {
        val a = code
        val b = code.reversed()
        // One code alone, as builds before this one stored it.
        val both = LinkCode.addWaiting(a, b)
        assertEquals(listOf(a, b), LinkCode.waiting(both))
        assertEquals(listOf(b), LinkCode.waiting(LinkCode.doneWaiting(both, a)))
        assertEquals("", LinkCode.doneWaiting(LinkCode.doneWaiting(both, a), b))
        assertEquals("once, however often it was unlinked", listOf(b, a), LinkCode.waiting(LinkCode.addWaiting(both, a)))
        assertTrue(LinkCode.waiting("").isEmpty())
    }

    @Test fun cancellingUndoesOnlyAPracticeWeekThisCodeStarted() {
        // paired_at was 0 before this code: setCode wrote both at the same moment.
        assertEquals(0L, LinkCode.pairedAtAfterCancel(5_000L, 5_000L))
        // An earlier link started the practice week: it stays.
        assertEquals(1_000L, LinkCode.pairedAtAfterCancel(1_000L, 5_000L))
        assertEquals(0L, LinkCode.pairedAtAfterCancel(0L, 5_000L))
    }
}
