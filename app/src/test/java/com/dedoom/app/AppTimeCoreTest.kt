package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AppTimeCoreTest {
    private val s = 1000L
    private val m = 60_000L
    private val h = 3600_000L
    private fun ev(at: Long, pkg: String, k: UsageEv.Kind) = UsageEv(at, pkg, k)
    private val R = UsageEv.Kind.RESUMED
    private val P = UsageEv.Kind.PAUSED
    private val OFF = UsageEv.Kind.SCREEN_OFF

    // ---------------- usage sums ----------------

    @Test fun sumsResumedToPaused() {
        val got = UsageCore.foreground(listOf(ev(10 * m, "a", R), ev(25 * m, "a", P), ev(30 * m, "b", R), ev(31 * m, "b", P)), 0, h, h)
        assertEquals(mapOf("a" to 15 * 60L, "b" to 60L), got)
    }

    @Test fun anotherAppResumingClosesTheFirst() {
        val got = UsageCore.foreground(listOf(ev(0, "a", R), ev(5 * m, "b", R), ev(6 * m, "a", P), ev(9 * m, "b", P)), 0, h, h)
        assertEquals(mapOf("a" to 300L, "b" to 240L), got)
    }

    @Test fun screenOffEndsTheInterval() {
        val got = UsageCore.foreground(listOf(ev(0, "a", R), ev(2 * m, "a", OFF), ev(50 * m, "a", P)), 0, h, h)
        assertEquals(mapOf("a" to 120L), got)
    }

    @Test fun clipsToTheWindowIncludingAnAppAlreadyOpen() {
        // Opened before the window: only the part inside counts.
        val got = UsageCore.foreground(listOf(ev(-10 * m, "a", R), ev(10 * m, "a", P), ev(50 * m, "b", R), ev(70 * m, "b", P)), 0, h, 2 * h)
        assertEquals(mapOf("a" to 600L, "b" to 600L), got)
    }

    @Test fun anOpenAppCountsUntilNowNotTheEndOfTheDay() {
        val got = UsageCore.foreground(listOf(ev(0, "a", R)), 0, 24 * h, 5 * m)
        assertEquals(mapOf("a" to 300L), got)
    }

    @Test fun skippedAppsNeverCount() {
        val got = UsageCore.foreground(listOf(ev(0, "launcher", R), ev(m, "a", R), ev(2 * m, "a", P)), 0, h, h, skip = setOf("launcher"))
        assertEquals(mapOf("a" to 60L), got)
    }

    // ---------------- what is shared ----------------

    private val today = LocalDate.of(2026, 12, 14)
    private val base = 1_800_000_000_000L
    /** Day d starts at base + (d - today) days. */
    private fun dayStart(d: LocalDate) = base + (d.toEpochDay() - today.toEpochDay()) * 24 * h
    private val consentAt = base + 15 * h // 3 pm today (day starts at base)

    /** Records every window the payload asked about, and answers one minute per hour asked, for every app asked. */
    private class Fake {
        val asked = mutableListOf<Triple<Set<String>, Long, Long>>()
        fun totals(pkgs: Set<String>, from: Long, to: Long): Map<String, Long> {
            asked += Triple(pkgs, from, to)
            return pkgs.associateWith { (to - from) / 60 / 1000 } // seconds = minutes in window
        }
    }

    @Test fun onlySelectedAppsAndNothingBeforeConsent() {
        val consent = AppShareConsent("link1", "Mira", listOf(SharedApp("insta", "Instagram", consentAt), SharedApp("yt", "YouTube", consentAt)))
        val f = Fake()
        val now = consentAt + 2 * h
        val share = AppShareCore.build(consent, today, now, ::dayStart, f::totals)
        // Only today: the days before consent aren't sent at all.
        assertEquals(listOf(today.toString()), share.days.map { it.day })
        // Asked only about the shared apps, only from consent to now.
        assertTrue(f.asked.all { it.first == setOf("insta", "yt") })
        assertTrue(f.asked.all { it.second >= consentAt && it.third <= now })
        assertEquals(setOf("insta", "yt"), share.days.single().secs.keys)
        assertEquals(120, share.days.single().secs["insta"])
        assertEquals(listOf("insta", "yt"), share.apps.map { it.pkg })
    }

    @Test fun laterDaysCountWholeDaysAndAnAppAddedLaterStartsWhenAdded() {
        val addedAt = consentAt + 26 * h // tomorrow 5 pm
        val consent = AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", addedAt)))
        val tomorrow = today.plusDays(1)
        val f = Fake()
        val share = AppShareCore.build(consent, tomorrow, dayStart(tomorrow) + 20 * h, ::dayStart, f::totals)
        assertEquals(listOf(today.toString(), tomorrow.toString()), share.days.map { it.day })
        assertEquals(setOf("a"), share.days[0].secs.keys) // b wasn't shared yet that day
        assertEquals(setOf("a", "b"), share.days[1].secs.keys)
        // b asked only from when it was added.
        assertTrue(f.asked.filter { "b" in it.first }.all { it.second >= addedAt })
        assertEquals(20 * 60, share.days[1].secs["a"])
        assertEquals((20 * h - (addedAt - dayStart(tomorrow))).toInt() / 60_000, share.days[1].secs["b"])
    }

    @Test fun removingAnAppDropsItAndItsPast() {
        val consent = AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", consentAt)))
        val less = AppShareCore.withoutApps(consent, setOf("b"))
        val share = AppShareCore.build(less, today, consentAt + h, ::dayStart, Fake()::totals)
        assertEquals(listOf("a"), share.apps.map { it.pkg })
        assertTrue(share.days.none { "b" in it.secs })
    }

    @Test fun consentIsTiedToOneLink() {
        val consent = AppShareConsent("link1", "M", listOf(SharedApp("a", "A", consentAt)))
        assertEquals(consent, AppShareCore.active(consent, "link1"))
        assertNull(AppShareCore.active(consent, "link2"))
        assertNull(AppShareCore.active(consent, null))
        assertNull(AppShareCore.active(consent.copy(apps = emptyList()), "link1"))
        assertNull(AppShareCore.active(null, "link1"))
    }

    @Test fun addingKeepsEachAppsOwnStartAndTheCap() {
        val consent = AppShareConsent("l", "M", listOf(SharedApp("a", "A", 1)))
        val more = AppShareCore.withApps(consent, listOf("a" to "A", "b" to "B"), 99)
        assertEquals(listOf(SharedApp("a", "A", 1), SharedApp("b", "B", 99)), more.apps)
        val many = AppShareCore.withApps(consent, (1..30).map { "p$it" to "P$it" }, 5)
        assertEquals(AppShareCore.MAX_APPS, many.apps.size)
    }

    // ---------------- the partner's view ----------------

    @Test fun viewerSeesOnlySharedAppsAndThePartialFirstDay() {
        val share = AppTimeShare(
            listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", consentAt + 30 * h)),
            listOf(AppTimeDay(today.toString(), mapOf("a" to 600))),
            consentAt + h,
        )
        val lines = AppTimeView.lines(share, today, ::dayStart)
        assertEquals(listOf("a"), lines.map { it.pkg }) // b was shared after today ended
        assertTrue(lines.single().partial)
        assertEquals(600, lines.single().secs)
        assertTrue(AppTimeView.lines(share, today.minusDays(1), ::dayStart).isEmpty()) // before consent: nothing
        assertTrue(AppTimeView.lines(null, today, ::dayStart).isEmpty())
        // A day not sent shows no number, never a zero.
        assertNull(AppTimeView.lines(share, today.plusDays(1), ::dayStart).first { it.pkg == "a" }.secs)
    }

    @Test fun staleAfterAnHourAndNeverFreshWithoutAnUpdate() {
        assertFalse(AppTimeView.stale(base, base + 30 * m))
        assertTrue(AppTimeView.stale(base, base + 2 * h))
        assertTrue(AppTimeView.stale(0, base))
    }

    // ---------------- request states ----------------

    @Test fun sentOnlyOnceTheServerTookAStateWithIt() {
        assertEquals(ReqState.SENDING, RequestCore.state(RStatus.PENDING, at = 100, deliveredUpTo = 0))
        assertEquals(ReqState.SENDING, RequestCore.state(RStatus.PENDING, at = 100, deliveredUpTo = 100))
        assertEquals(ReqState.PENDING, RequestCore.state(RStatus.PENDING, at = 100, deliveredUpTo = 101))
        assertEquals(ReqState.APPROVED, RequestCore.state(RStatus.APPROVED, 100, 0))
        assertEquals(ReqState.DECLINED, RequestCore.state(RStatus.DENIED, 100, 0))
        assertEquals(ReqState.TAKEN, RequestCore.state(RStatus.AUTO, 100, 0))
    }

    // ---------------- shared routines: the day of a midnight deadline ----------------

    @Test fun aDeadlineAfterMidnightNamesItsDay() {
        val fmt: (Long) -> String = { "x" }
        val mon = "2026-12-14" // a Monday
        // New senders say so ...
        val newer = SharedRoutine(mon, "workout", "upcoming", start = 0, due = true, startIn = 1)
        assertEquals("Upcoming · due 12:00 am Tue", ShareCore.line(newer, fmt))
        // ... and an older sender's due time before noon is the next day too.
        val older = SharedRoutine(mon, "workout", "upcoming", start = 30, due = true)
        assertEquals("Upcoming · due 12:30 am Tue", ShareCore.line(older, fmt))
        // A due time in the evening stays on its day.
        assertEquals("Upcoming · due 11:00 pm", ShareCore.line(SharedRoutine(mon, "workout", "upcoming", start = 23 * 60, due = true), fmt))
        // Missed keeps the day as well.
        assertEquals("Missed · due 12:00 am Tue", ShareCore.line(newer.copy(status = "missed"), fmt))
    }

    // ---------------- auto-update window ----------------

    private val quiet = UpdateWindow.Now(appVisible = false, studying = false, workout = false, inCall = false, alarmInMs = null)

    @Test fun installsOnlyWhenQuiet() {
        assertNull(UpdateWindow.blocker(quiet))
        assertEquals("de-doom is open", UpdateWindow.blocker(quiet.copy(appVisible = true)))
        assertTrue(UpdateWindow.blocker(quiet.copy(studying = true)) != null)
        assertTrue(UpdateWindow.blocker(quiet.copy(workout = true)) != null)
        assertTrue(UpdateWindow.blocker(quiet.copy(inCall = true)) != null)
        assertTrue(UpdateWindow.blocker(quiet.copy(alarmInMs = 10 * m)) != null)
        assertNull(UpdateWindow.blocker(quiet.copy(alarmInMs = 3 * h)))
    }

    @Test fun retriesBackOffAndTheGateWaitsAWeek() {
        assertEquals(15 * m, UpdateWindow.retryMs(1))
        assertEquals(h, UpdateWindow.retryMs(2))
        assertEquals(6 * h, UpdateWindow.retryMs(9))
        assertTrue(UpdateWindow.gate(autoOn = false, firstSeen = base, now = base))
        assertFalse(UpdateWindow.gate(autoOn = true, firstSeen = base, now = base + 6 * 24 * h))
        assertTrue(UpdateWindow.gate(autoOn = true, firstSeen = base, now = base + 7 * 24 * h))
    }
}
