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

    /**
     * Records every window the payload asked about, and answers one minute per hour asked, for every app
     * asked. Asked about every app (null, All apps only): the apps in [phone], except those in [unused].
     */
    private class Fake(val phone: Set<String> = emptySet(), val unused: Set<String> = emptySet()) {
        val asked = mutableListOf<Triple<Set<String>?, Long, Long>>()
        fun totals(pkgs: Set<String>?, from: Long, to: Long): Map<String, Long> {
            asked += Triple(pkgs, from, to)
            return (pkgs ?: phone).associateWith { if (it in unused) 0L else (to - from) / 60 / 1000 } // seconds = minutes in window
        }
    }

    @Test fun wholeDaysCountFromTheStartOfEachDay() {
        // 0.4.1: shared at 3 pm, but today counts from the day's start, and the week before is sent too.
        val consent = AppShareConsent("link1", "Mira", emptyList(), allSince = consentAt)
        val f = Fake(phone = setOf("insta"))
        val now = consentAt + 2 * h
        val share = AppShareCore.build(AppShareCore.wholeDays(consent), today, now, ::dayStart, totals = f::totals)
        assertEquals(AppShareCore.DAYS, share.days.size)
        val todays = share.days.single { it.day == today.toString() }
        assertEquals(((now - dayStart(today)) / 60_000).toInt(), todays.secs["insta"])
        val lines = AppTimeView.lines(share, today, ::dayStart)
        assertFalse(lines.single().partial)
        assertEquals(AppTimeView.DayState.LINES, AppTimeView.dayState(share, today.minusDays(3), ::dayStart))
    }

    @Test fun wholeDaysKeepSelectedApps() {
        val consent = AppShareConsent("link1", "Mira", listOf(SharedApp("yt", "YouTube", consentAt)))
        val whole = AppShareCore.wholeDays(consent)
        assertFalse(whole.all)
        assertEquals(listOf("yt"), whole.apps.map { it.pkg })
        assertTrue(whole.apps.all { it.since == AppShareCore.WHOLE_SINCE })
    }

    @Test fun onlySelectedAppsAndNothingBeforeConsent() {
        val consent = AppShareConsent("link1", "Mira", listOf(SharedApp("insta", "Instagram", consentAt), SharedApp("yt", "YouTube", consentAt)))
        val f = Fake()
        val now = consentAt + 2 * h
        val share = AppShareCore.build(consent, today, now, ::dayStart, totals = f::totals)
        // Only today: the days before consent aren't sent at all.
        assertEquals(listOf(today.toString()), share.days.map { it.day })
        // Asked only about the shared apps, only from consent to now.
        assertTrue(f.asked.all { it.first == setOf("insta", "yt") }) // never "every app"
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
        val share = AppShareCore.build(consent, tomorrow, dayStart(tomorrow) + 20 * h, ::dayStart, totals = f::totals)
        assertEquals(listOf(today.toString(), tomorrow.toString()), share.days.map { it.day })
        assertEquals(setOf("a"), share.days[0].secs.keys) // b wasn't shared yet that day
        assertEquals(setOf("a", "b"), share.days[1].secs.keys)
        // b asked only from when it was added.
        assertTrue(f.asked.filter { "b" in it.first.orEmpty() }.all { it.second >= addedAt })
        assertEquals(20 * 60, share.days[1].secs["a"])
        assertEquals((20 * h - (addedAt - dayStart(tomorrow))).toInt() / 60_000, share.days[1].secs["b"])
    }

    @Test fun removingAnAppDropsItAndItsPast() {
        val consent = AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", consentAt)))
        val less = AppShareCore.withoutApps(consent, setOf("b"))
        val share = AppShareCore.build(less, today, consentAt + h, ::dayStart, totals = Fake()::totals)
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

    // ---------------- all apps (0.4.0) ----------------

    private val allAt = consentAt + 2 * h // 5 pm today

    @Test fun allAppsCountsEveryAppOnlyFromOptInAndKeepsEarlierStarts() {
        // "a" was shared on its own at 3 pm; All apps from 5 pm; the phone also has b, c (unused) and a new app.
        val consent = AppShareCore.toAll(AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt))), "l", "M", allAt)
        assertEquals(allAt, consent.allSince)
        assertEquals(consentAt, consent.apps.single().since)
        val f = Fake(phone = setOf("a", "b", "c", "new"), unused = setOf("c"))
        val now = allAt + h
        val share = AppShareCore.build(consent, today, now, ::dayStart, label = { it.uppercase() }, totals = f::totals)
        // Every app is asked about only from opt-in: the same app's time before 5 pm never counts.
        assertTrue(f.asked.filter { it.first == null }.all { it.second >= allAt && it.third <= now })
        val day = share.days.single().secs
        assertEquals(180, day["a"]) // from its own 3 pm start
        assertEquals(60, day["b"]) // from 5 pm only
        assertEquals(60, day["new"]) // an app installed later counts as any other
        assertFalse("c" in day) // no time: not sent
        assertEquals(listOf("a", "b", "new"), share.apps.map { it.pkg })
        assertEquals(listOf(consentAt, allAt, allAt), share.apps.map { it.since })
        assertEquals("B", share.apps[1].label)
        assertEquals(allAt, share.allSince)
        assertEquals(0, share.more)
        // Days before opt-in aren't sent (nothing from before consent).
        assertEquals(listOf(today.toString()), share.days.map { it.day })
    }

    @Test fun allAppsAgainIsUnchangedAndANewLinkStartsOver() {
        val on = AppShareCore.toAll(null, "l", "M", allAt)
        assertEquals(on, AppShareCore.toAll(on, "l", "M", allAt + h))
        assertEquals(AppShareConsent("l2", "N", emptyList(), allSince = allAt + h), AppShareCore.toAll(on, "l2", "N", allAt + h))
        assertEquals(on, AppShareCore.active(on, "l")) // All apps with no listed app is still on
        assertNull(AppShareCore.active(on, "l2"))
    }

    @Test fun backToSelectedKeepsStartsAndRevokesTheRest() {
        val all = AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt)), allSince = allAt)
        val back = AppShareCore.toSelected(all, listOf("a" to "A", "b" to "B"), allAt + 3 * h)
        assertFalse(back.all)
        // a keeps its own start; b was covered by All apps from 5 pm, so it keeps that.
        assertEquals(listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", allAt)), back.apps)
        val f = Fake(phone = setOf("a", "b", "c"))
        val share = AppShareCore.build(back, today, allAt + 4 * h, ::dayStart, totals = f::totals)
        assertTrue(f.asked.none { it.first == null }) // never every app again
        assertEquals(setOf("a", "b"), share.days.single().secs.keys) // c and its past totals are gone
        assertEquals(0L, share.allSince)
        // From selected apps, a newly picked app starts now.
        val sel = AppShareConsent("l", "M", listOf(SharedApp("a", "A", consentAt)))
        assertEquals(SharedApp("d", "D", 77), AppShareCore.toSelected(sel, listOf("a" to "A", "d" to "D"), 77).apps[1])
    }

    @Test fun consentSavedBefore040StaysSelectedApps() {
        val old = """{"link":"l","to":"M","apps":[{"pkg":"a","label":"A","since":5}]}"""
        val c = JsonCfg.decodeFromString(AppShareConsent.serializer(), old)
        assertFalse(c.all)
        assertEquals(listOf("a"), c.apps.map { it.pkg })
        // And a 0.3.11 phone reading a 0.4.0 state still gets its apps and days (new fields ignored).
        val share = AppTimeShare(listOf(SharedApp("a", "A", 5)), listOf(AppTimeDay(today.toString(), mapOf("a" to 60))), 9, allSince = 5, more = 2)
        val text = JsonCfg.encodeToString(AppTimeShare.serializer(), share)
        assertEquals(share, JsonCfg.decodeFromString(AppTimeShare.serializer(), text))
    }

    /** A busy phone: package names as long as most real ones, time in every app on every day. */
    private fun busyPhone(apps: Int) = (1..apps).map { "com.vendor$it.android.appname" }.toSet()

    @Test fun aRealisticAllAppsWeekIsSentWhole() {
        val phone = busyPhone(60)
        val consent = AppShareConsent("l", "M", emptyList(), allSince = dayStart(today.minusDays(6)))
        val share = AppShareCore.build(consent, today, dayStart(today) + 20 * h, ::dayStart, label = { "Some App Name ${it.length}" }, totals = Fake(phone)::totals)
        assertEquals(7, share.days.size)
        assertEquals(60, share.apps.size)
        assertEquals(0, share.more)
        assertTrue(share.days.all { it.secs.size == 60 })
        assertTrue(AppShareCore.bytes(share) <= AppShareCore.MAX_BYTES)
    }

    @Test fun tooManyAppsAreCountedNotDroppedSilently() {
        val phone = busyPhone(400)
        val consent = AppShareConsent("l", "M", listOf(SharedApp("com.listed", "Listed", 1)), allSince = dayStart(today.minusDays(6)))
        val share = AppShareCore.build(consent, today, dayStart(today) + 20 * h, ::dayStart, label = { "Some App Name" }, totals = Fake(phone + "com.listed")::totals)
        assertTrue(AppShareCore.bytes(share) <= AppShareCore.MAX_BYTES)
        assertTrue(share.more > 0)
        // Every app with time is either sent or counted in [more]; an app shared on its own always stays.
        assertEquals(400, share.apps.size - 1 + share.more)
        assertEquals("com.listed", share.apps.first().pkg)
        val sent = share.apps.map { it.pkg }.toSet()
        assertTrue(share.days.all { d -> d.secs.keys.all { it in sent } })
    }

    @Test fun viewerOfAllAppsSeesAppsWithTimeAndWhyADayIsEmpty() {
        val share = AppTimeShare(
            apps = listOf(SharedApp("a", "A", consentAt), SharedApp("b", "B", allAt), SharedApp("z", "Z", allAt)),
            days = listOf(AppTimeDay(today.toString(), mapOf("a" to 600, "b" to 900))),
            asOf = allAt + h,
            allSince = allAt,
        )
        val lines = AppTimeView.lines(share, today, ::dayStart)
        assertEquals(listOf("b", "a"), lines.map { it.pkg }) // z had no time that day: not listed
        assertTrue(lines.all { it.partial }) // the day sharing began: only time after it
        assertEquals(AppTimeView.DayState.LINES, AppTimeView.dayState(share, today, ::dayStart))
        assertEquals(AppTimeView.DayState.BEFORE, AppTimeView.dayState(share, today.minusDays(1), ::dayStart))
        assertEquals(AppTimeView.DayState.NO_DATA, AppTimeView.dayState(share, today.plusDays(1), ::dayStart))
        val quiet = share.copy(days = listOf(AppTimeDay(today.toString(), emptyMap())))
        assertEquals(AppTimeView.DayState.NONE_USED, AppTimeView.dayState(quiet, today, ::dayStart))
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
