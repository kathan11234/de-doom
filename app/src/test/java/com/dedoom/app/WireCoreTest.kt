package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireCoreTest {
    private val day = 86_400_000L
    private val now = 1000 * day
    private val opt = PenaltyOption("o1", PType.APP_LIMIT, "Instagram: 30 minutes a day for one day", "com.instagram.android", minutes = 30)

    /** Characters of the state as it travels (12 + 16 bytes of encryption, base64). */
    private fun size(w: Wire) = (JsonCfg.encodeToString(Wire.serializer(), w).toByteArray().size + 28 + 2) / 3 * 4

    /** A bad month: 60 broken rules with two penalties each, and answers to as many of theirs. Every 20th is still open. */
    private fun badMonth(): Wire {
        fun at(i: Int) = now - i * day * 44 / 60
        return Wire(
            v = 2, from = Profile("x", "P"), ts = now,
            breaks = (0 until 60).map { Break("b-2026-12-%02d-WORKOUT".format(it), "2026-12-01", Rule.WORKOUT, at(it), "Workout not finished by the cutoff at 11:00 pm", if (it % 20 == 19) BStatus.OPEN else BStatus.PENALIZED, appeal = "I was travelling and had no time to finish it", appealAt = at(it)) },
            penalties = (0 until 120).map { ActivePenalty("p$it", "b-2026-12-%02d-WORKOUT".format(it / 2), opt, at(it / 2), at(it / 2), at(it / 2) + day, accepted = it % 40 != 39) },
            requests = (0 until 60).map { Request("r$it", RKind.UNLOCK, at(it), "I need the maps app for the way home tonight", "2026-12-01", 30, status = if (it % 20 == 19) RStatus.PENDING else RStatus.APPROVED, decidedAt = at(it)) },
            decisions = (0 until 120).map { Decision("t$it", true, at(it / 2)) },
            picks = (0 until 60).map { Pick("t$it", listOf("o1", "o2"), at(it)) },
        )
    }

    @Test fun aStateAfterABadMonthFitsAndKeepsEverythingOpen() {
        val w = badMonth()
        assertTrue("too large as it is: ${size(w)}", size(w) > 64 * 1024)
        val their = Wire(from = Profile("y", "Q"), ts = now, breaks = listOf(Break("t59", "2026-12-01", Rule.STUDY, 1)))
        val s = WireCore.shrink(w, their, 0, now)
        assertTrue("fits: ${size(s)}", size(s) <= 64 * 1024)
        for (i in WireCore.SHRINK.indices) WireCore.shrink(w, their, i, now).let { x ->
            assertEquals(w.breaks.filter { it.status == BStatus.OPEN }, x.breaks.filter { it.status == BStatus.OPEN })
            assertEquals(w.requests.filter { it.status == RStatus.PENDING }, x.requests.filter { it.status == RStatus.PENDING })
            assertEquals(w.penalties.filter { !it.accepted }, x.penalties.filter { !it.accepted })
            assertTrue("answers to what is still open there", x.decisions.any { it.targetId == "t59" } && x.picks.any { it.breakId == "t59" })
        }
        assertTrue("two weeks of what is closed stay", s.breaks.any { it.status == BStatus.PENALIZED && it.at < now - 13 * day })
        assertTrue(s.breaks.none { it.status == BStatus.PENALIZED && it.at < now - 14 * day })
    }

    @Test fun theLastStateOfAnOldLinkSaysNothingAboutMyDay() {
        val full = badMonth().copy(
            from = Profile("x", "P", "+10000"), guardOn = false, streak = 9, live = Live(workoutDone = true, wake = "late"), days = listOf(DayResult("2026-12-01")),
            options = listOf(opt), fitness = listOf(FitnessEntry("2026-12", 10)), plan = WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(5)))),
            unlockUntil = 5, examTonight = 60, sharing = listOf("sleep"), appTime = AppTimeShare(), logs = listOf(SharedLog(1, "X")), locks = LockGrant("g"),
            nightNow = NightNow("2026-12-02", 1), hist = HistPage("s"), histAck = HistAck("s", 1), who = LinkWho("k"), overrides = listOf(1L),
        )
        val f = WireCore.farewell(full)
        assertEquals(Wire(v = 2, from = Profile("x", "P"), ts = now, decisions = full.decisions, picks = full.picks, ctl = f.ctl), f)
        assertTrue("every area reads as off, also on older phones", CtlCore.perms(f.ctl!!.perms).isEmpty())
    }

    @Test fun myOwnStateFromBeforeAReinstallIsNotMyPartners() {
        fun w(dev: String, ts: Long) = Wire(from = Profile("id$ts", "P"), ts = ts, dev = dev)
        val got = listOf(1L to w("me", 1), 2L to w("them", 2), 5L to w("them", 5), 3L to w("", 3), 4L to w("", 4))
        // Mine is left out, theirs counts once (their old install doesn't), and phones that don't say are used as before.
        assertEquals(listOf(3L, 4L, 5L), WireCore.usable(got, "me").map { it.first })
        assertEquals("this phone can't tell which it is", listOf(1L, 3L, 4L, 5L), WireCore.usable(got, "").map { it.first })
    }

    @Test fun anUpdateWithSomethingUnknownIsNoticed() {
        val ok = JsonCfg.encodeToString(Wire.serializer(), Wire(from = Profile("x", "P"), ts = 1, requests = listOf(Request("r", RKind.SICK, 1, ""))))
        assertNotNull(WireCore.read(ok.dropLast(1) + ",\"later\":1}"))
        assertNull(WireCore.read(ok.replace("\"SICK\"", "\"HOLIDAY\"")))
    }
}
