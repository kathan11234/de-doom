package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PairScopeTest {
    private val h = 3600_000L
    private val day = 24 * h
    /** Day 0 is 2026-12-01; activity days run from midnight here (the app shifts by 5 h, tested elsewhere). */
    private val dayOf: (Long) -> LocalDate = { LocalDate.of(2026, 12, 1).plusDays(it / day) }
    private val me = Profile("me", "Me")

    private fun req(id: String, at: Long, status: RStatus = RStatus.DENIED) =
        Request(id, RKind.EXAM, at, "r", day = dayOf(at).toString(), status = status)

    private fun wire(vararg r: Request, v: Int = PairScope.SCOPED_V) = Wire(
        v = v, from = me, ts = 100 * day,
        requests = r.toList(),
        breaks = r.map { Break(id = "b" + it.id, rule = Rule.APP_OFF, day = it.day, at = it.at) },
        decisions = r.map { Decision("t" + it.id, false, it.at) },
        penalties = r.map { ActivePenalty("p" + it.id, "b" + it.id, PenaltyOption("o", PType.APP_LOCK, "x"), pickedAt = it.at) },
        overrides = r.map { it.at },
        days = (0..9).map { DayResult(day = LocalDate.of(2026, 12, 1).plusDays(it.toLong()).toString()) },
        fitness = listOf(FitnessEntry("2026-11"), FitnessEntry("2026-12")),
    )

    // ---------------- the repro: A, unlink, B ----------------

    @Test fun newPartnerGetsNothingFromTheFirstPair() {
        // Linked to A from the start; unlinked on day 3; linked to B on day 4.
        var segs = emptyList<LinkSeg>()
        segs = PairScope.close(segs, "A", 0L, 3 * day)
        val toB = PairScope.of("B", "B", 3 * day, segs)
        val w = PairScope.outgoing(wire(req("old", 2 * day), req("gap", 3 * day + h), req("new", 5 * day)), toB, dayOf)
        assertEquals(listOf("gap", "new"), w.requests.map { it.id })
        assertEquals(listOf("bgap", "bnew"), w.breaks.map { it.id })
        assertEquals(listOf("tgap", "tnew"), w.decisions.map { it.targetId })
        assertEquals(listOf("pgap", "pnew"), w.penalties.map { it.id })
        assertEquals(listOf(3 * day + h, 5 * day), w.overrides)
        // Days from the day the first pair ended; this month's fitness only.
        assertEquals("2026-12-04", w.days.minOf { it.day })
        assertEquals(listOf("2026-12"), w.fitness.map { it.month })
    }

    @Test fun relinkingTheSameCodeHidesNothing() {
        var segs = PairScope.close(emptyList(), "A", 0L, 3 * day)
        val againA = PairScope.of("A", "A", 3 * day, segs)
        assertTrue(againA.has(2 * day))
        assertTrue(againA.has(4 * day))
        assertEquals(3, PairScope.outgoing(wire(req("1", day), req("2", 2 * day), req("3", 4 * day)), againA, dayOf).requests.size)
        // A, then B, then A again: B's stretch is still not A's.
        segs = PairScope.close(segs, "A", 3 * day, 4 * day)
        segs = PairScope.close(segs, "B", 4 * day, 6 * day)
        val thirdA = PairScope.of("A", "A", 6 * day, segs)
        assertFalse(thirdA.has(5 * day))
        assertTrue(thirdA.has(3 * day + h))
        assertTrue(thirdA.has(7 * day))
    }

    @Test fun anOldLinkStillGetsItsOwnStretchAfterUnlink() {
        // The last state to the old code (app time revoke) carries that link's items, nothing newer.
        val segs = PairScope.close(emptyList(), "A", 2 * day, 5 * day)
        val oldA = PairScope.of("A", "", 5 * day, segs)
        assertFalse(oldA.has(day))
        assertTrue(oldA.has(3 * day))
        assertFalse(oldA.has(5 * day))
        assertEquals(listOf("2026-12-03", "2026-12-04", "2026-12-05", "2026-12-06"), PairScope.outgoing(wire(), oldA, dayOf).days.map { it.day })
    }

    @Test fun unlinkedPhoneScopesToWhatGoesToTheNextPartner() {
        val segs = PairScope.close(emptyList(), "A", 0L, 3 * day)
        val none = PairScope.of("", "", 3 * day, segs)
        assertFalse(none.has(2 * day))
        assertTrue(none.has(3 * day))
    }

    // ---------------- legacy (before link times were kept) ----------------

    @Test fun neverUnlinkedKeepsEverything() {
        assertEquals(0L, PairScope.migrateOpenFrom(paired = true, pairedAt = day, lastUnlink = 0L, now = 9 * day))
        assertEquals(0L, PairScope.migrateOpenFrom(paired = false, pairedAt = 0L, lastUnlink = 0L, now = 9 * day))
        val s = PairScope.of("A", "A", 0L, emptyList())
        assertTrue(s.everything)
        val w = wire(req("1", day))
        assertEquals(w, PairScope.outgoing(w, s, dayOf))
    }

    @Test fun legacyItemsBeforeTheLastUnlinkGoToNoPartner() {
        // Linked now (or not): what came before the newest logged Unlink can't be placed, so it stays local.
        val from = PairScope.migrateOpenFrom(paired = true, pairedAt = day, lastUnlink = 4 * day, now = 9 * day)
        assertEquals(4 * day, from)
        val cur = PairScope.of("X", "X", from, emptyList())
        assertEquals(listOf("new"), PairScope.outgoing(wire(req("old", 2 * day), req("new", 6 * day)), cur, dayOf).requests.map { it.id })
        // And to a partner linked later, too.
        val later = PairScope.of("Y", "Y", 7 * day, PairScope.close(emptyList(), "X", from, 7 * day))
        assertFalse(later.has(2 * day))
        assertFalse(later.has(6 * day))
    }

    @Test fun unlinkedWithoutALoggedUnlinkStartsNow() {
        assertEquals(9 * day, PairScope.migrateOpenFrom(paired = false, pairedAt = day, lastUnlink = 0L, now = 9 * day))
    }

    // ---------------- receiving ----------------

    @Test fun scopedPartnersAreTrusted() {
        val w = wire(req("1", day))
        assertEquals(w, PairScope.incoming(w, Scope(5 * day), dayOf))
    }

    @Test fun anOlderPartnerIsFilteredFromWhenILinkedWithClockSlack() {
        val w = wire(req("before", 5 * day - 30 * 60_000L), req("skew", 5 * day - 5 * 60_000L), req("after", 6 * day), v = 1)
        assertEquals(listOf("skew", "after"), PairScope.incoming(w, Scope(5 * day), dayOf).requests.map { it.id })
        // Unknown link start (linked before this version): their state is used whole, as before.
        assertEquals(3, PairScope.incoming(w, Scope.ALL, dayOf).requests.size)
    }

    @Test fun pastStretchesAreTrimmed() {
        var segs = emptyList<LinkSeg>()
        repeat(40) { segs = PairScope.close(segs, "K$it", it * day, it * day + h) }
        assertEquals(24, segs.size)
        assertEquals("K39", segs.last().k)
        assertEquals(segs, PairScope.close(segs, "", 0L, 99 * day))
    }
}
