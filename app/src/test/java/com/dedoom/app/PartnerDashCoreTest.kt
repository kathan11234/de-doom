package com.dedoom.app

import org.junit.Assert.*
import org.junit.Test

class PartnerDashCoreTest {
    private val h = 3_600_000L
    private val m = 60_000L
    private val day0 = 1_000 * 24 * h
    private val now = day0 + 21 * h
    private val time = { t: Long -> "t${(t - day0) / m}" }

    private fun screen(day: HistView.Day?, asOf: Long = now, shared: Boolean = true, noAccess: Boolean = false, picked: Int = 0, left: Int = 0) =
        PartnerDash.screen(shared, noAccess, day, asOf, day0, now, picked, left, time)
    private fun used(sec: Long, from: Long = 0, gaps: Boolean = false) = HistView.Day(HistView.State.USED, sec, from = from, gaps = gaps)

    @Test fun missingScreenTimeIsNeverZero() {
        assertEquals(PartnerDash.NOT_SHARED, screen(used(60), shared = false).value)
        for (s in listOf(HistView.State.MISSING, HistView.State.NOT_YET, HistView.State.SYNCING, HistView.State.BEFORE)) {
            val r = screen(HistView.Day(s))
            assertEquals(PartnerDash.WAITING, r.value); assertTrue(r.status)
        }
        assertEquals(PartnerDash.WAITING, screen(null).value)
        // Yesterday's numbers are not today's.
        assertEquals(PartnerDash.WAITING, screen(used(600), asOf = day0 - m).value)
        assertEquals("Not counted", screen(null, noAccess = true).value)
        assertEquals("0m", screen(HistView.Day(HistView.State.ZERO)).value)
    }

    @Test fun todayOnlyForAWholeCurrentDay() {
        assertEquals(PartnerDash.Reading("3h 18m", "Today"), screen(used(11_880)))
        assertEquals("Since t600", screen(used(60, from = day0 + 10 * h)).note)
        assertEquals("Part of today", screen(used(60, gaps = true)).note)
        assertEquals("Part of today", screen(used(60), left = 3).note)
        assertEquals("In 1 app", screen(used(60), picked = 1).note)
        assertEquals("Until t1020", screen(used(60), asOf = now - 4 * h).note)
        assertEquals("t600 to t1020", screen(used(60, from = day0 + 10 * h), asOf = now - 4 * h).note)
    }

    private fun unlock(u: LastUnlock?, guard: Boolean = true, sync: Long = now) = PartnerDash.unlock(u, true, guard, sync, now, time, { "ago" })

    @Test fun lastUnlockIsNeverTheLastSync() {
        assertEquals(PartnerDash.NOT_SHARED, unlock(null).value)
        assertEquals("None yet", unlock(LastUnlock(now - h)).value)
        assertEquals(PartnerDash.Reading(time(now - 8 * m), "ago"), unlock(LastUnlock(now - h, now - 8 * m)))
        assertEquals("As of ${time(now - 3 * h)}", unlock(LastUnlock(now - 5 * h, now - 4 * h), sync = now - 3 * h).note)
        assertEquals("Not recorded now", unlock(LastUnlock(now - h, now - 8 * m), guard = false).note)
    }

    @Test fun unlockSharingNeedsConsentForThisLink() {
        val yes = UnlockConsent("A", 100)
        assertNull(UnlockShareCore.payload(null, "A", 200))
        assertNull(UnlockShareCore.payload(yes, "B", 200))
        assertNull(UnlockShareCore.payload(yes, null, 200))
        assertEquals(LastUnlock(100, 0), UnlockShareCore.payload(yes, "A", 99))
        assertEquals(LastUnlock(100, 200), UnlockShareCore.payload(yes, "A", 200))
    }

    @Test fun unlocksAreSentMinutesApart() {
        val p = LastUnlock(0, now)
        assertFalse(UnlockShareCore.due(null, 0, now, 5 * m))
        assertFalse(UnlockShareCore.due(p, now - 4 * m, now, 5 * m))
        assertTrue(UnlockShareCore.due(p, now - 5 * m, now, 5 * m))
        assertFalse(UnlockShareCore.due(LastUnlock(0, now - 9 * m), now - 8 * m, now, 5 * m))
    }

    private fun night(start: Long, on: Boolean = false, off: Long = 0) = NightNow("x", start, on, off, ends = day0 + 32 * h)

    @Test fun nightPassesByItself() {
        val ts = now
        val n = night(day0 + 23 * h)
        assertEquals(PartnerDash.Lamp.SCHEDULED, PartnerDash.night(n, ts, now).state)
        assertEquals(day0 + 23 * h, PartnerDash.night(n, ts, now).next)
        assertEquals(PartnerDash.Lamp.ACTIVE, PartnerDash.night(n, ts, day0 + 23 * h).state)
        assertEquals(day0 + 32 * h, PartnerDash.night(n, ts, day0 + 23 * h).next)
        // Over, and nothing newer: not "off", not known.
        assertEquals(PartnerDash.Lamp.UNKNOWN, PartnerDash.night(n, ts, day0 + 32 * h).state)
        assertEquals(PartnerDash.Lamp.UNKNOWN, PartnerDash.night(null, ts, now).state)
        assertEquals(PartnerDash.Lamp.ACTIVE, PartnerDash.night(night(now - h, on = true), ts, now).state)
        assertEquals(PartnerDash.Lamp.OFF, PartnerDash.night(night(now - h), ts, now).state)
        assertEquals(PartnerDash.Lamp.OFF, PartnerDash.night(night(now - h, on = true, off = now - m), ts, now).state)
        assertEquals(PartnerDash.Lamp.OFF, PartnerDash.night(night(now + h, off = now - m), ts, now).state)
    }

    private fun req(id: String, at: Long, min: Int, instant: Boolean = true, more: String = "", why: String = "why $id") =
        Request(id, RKind.UNLOCK, at, why, minutes = min, instant = instant, more = more)
    private fun emergency(view: Long, r: List<Request> = emptyList(), g: List<PartnerDash.Given> = emptyList(), current: Boolean = true, at: Long = now) =
        PartnerDash.emergency(view, r, g, current, at) { it > day0 }

    @Test fun emergencyUsesItsOwnEndOnly() {
        val run = emergency(now + 6 * m, listOf(req("a", now - 9 * m, 15)))
        assertTrue(run.on(now)); assertEquals(now + 6 * m, run.until); assertEquals("why a", run.reason); assertFalse(run.mine)
        // Extra time is not an emergency unlock.
        val extra = emergency(-1, listOf(req("b", now - m, 30, instant = false, more = Request.MORE_NIGHT)))
        assertFalse(extra.on(now)); assertEquals(0L, extra.ended); assertTrue(extra.known)
        // A phone that doesn't send its end: added up from the unlocks.
        assertEquals(now + 20 * m, emergency(-1, listOf(req("a", now - 10 * m, 15), req("c", now - 5 * m, 15))).until)
    }

    @Test fun emergencyEndedMineAndUnknown() {
        val e = emergency(now - 5 * m, listOf(req("a", now - 20 * m, 15)))
        assertFalse(e.on(now)); assertEquals(now - 5 * m, e.ended)
        assertEquals(0L, emergency(day0 - h).ended)
        assertFalse(emergency(0, current = false).known)
        assertTrue(emergency(0).known)
        val mine = emergency(now + 10 * m, g = listOf(PartnerDash.Given(now - 5 * m, 15, " mine ")))
        assertTrue(mine.mine); assertEquals("mine", mine.reason)
    }

    @Test fun clockCountsDownToZero() {
        assertEquals("06:38", PartnerDash.clock(398_000))
        assertEquals("00:01", PartnerDash.clock(1))
        assertEquals("00:00", PartnerDash.clock(-5))
        assertEquals("1:12:08", PartnerDash.clock(4_328_000))
    }

    @Test fun nightAsksAndApproval() {
        val exam = Request("e", RKind.EXAM, 5, "x", day = "2026-12-27")
        val more = req("n", 3, 30, instant = false, more = Request.MORE_NIGHT)
        val app = req("p", 1, 30, instant = false, more = "com.app")
        assertEquals(listOf("n", "e"), PartnerDash.nightAsks(listOf(exam, app, more, Request("s", RKind.SICK, 0, "x"))).map { it.id })
        assertEquals(60, PartnerDash.approved(listOf(exam), listOf(Decision("e", true, 9, 60)), "2026-12-27"))
        assertEquals(-1, PartnerDash.approved(listOf(exam), listOf(Decision("e", false, 9)), "2026-12-27"))
        assertEquals(-1, PartnerDash.approved(listOf(exam), listOf(Decision("e", true, 9, 60)), "2026-12-28"))
        assertEquals(-1, PartnerDash.approved(listOf(exam.copy(status = RStatus.APPROVED)), listOf(Decision("e", true, 9, 60)), "2026-12-27"))
    }

    @Test fun ownerByName() {
        assertEquals("Meera", PartnerDash.owner("Meera ", "Partner"))
        assertEquals("partner", PartnerDash.owner("Partner", "Partner"))
        assertEquals("partner", PartnerDash.owner(" ", "Partner"))
    }

    @Test fun unlinkingClearsTheUnlock() =
        assertNull(WireCore.farewell(Wire(from = Profile("p", "Sam"), ts = 1, unlock = LastUnlock(1, 2))).unlock)

    @Test fun theBatteryIsOptionalAndEndsWithTheLink() {
        val w = Wire(from = Profile("p", "Sam"), ts = 1, battery = 72)
        assertEquals(72, JsonCfg.decodeFromString(Wire.serializer(), JsonCfg.encodeToString(Wire.serializer(), w)).battery)
        // A phone before this version sends none, which is not 0 %.
        assertEquals(-1, JsonCfg.decodeFromString(Wire.serializer(), """{"from":{"id":"p","name":"Sam"},"ts":1}""").battery)
        assertEquals(-1, WireCore.farewell(w).battery)
    }

    // ---------------- bedtime, sleep and alarms ----------------

    private val sat = java.time.LocalDateTime.of(2026, 12, 26, 21, 50)
    private fun sleep(day: String, start: Int, end: Int, startIn: Int = 0) = SharedRoutine(day, "sleep", "upcoming", start = start, end = end, startIn = startIn)

    @Test fun bedtimeIsTheNightThatIsOnOrNext() {
        val week = listOf(DayGroup(listOf(1, 2, 3, 4, 5), 1350, 390), DayGroup(listOf(6, 7), 1380, 480))
        PartnerDash.bed(emptyList(), week, sat)!!.let { assertEquals(java.time.LocalDateTime.of(2026, 12, 26, 23, 0), it.start); assertEquals(java.time.LocalDateTime.of(2026, 12, 27, 8, 0), it.end) }
        // After midnight it is still last evening's; once that has ended, the next one.
        assertEquals(26, PartnerDash.bed(emptyList(), week, sat.plusHours(5))!!.start.dayOfMonth)
        assertEquals(27, PartnerDash.bed(emptyList(), week, sat.plusHours(11))!!.start.dayOfMonth)
        assertNull(PartnerDash.bed(emptyList(), emptyList(), sat))
    }

    @Test fun aSharedSleepDayWinsOverTheWeeklyTimes() {
        val week = listOf(DayGroup((1..7).toList(), 1380, 480))
        assertEquals(java.time.LocalDateTime.of(2026, 12, 27, 0, 30), PartnerDash.bed(listOf(sleep("2026-12-26", 30, 480, 1)), week, sat)!!.start)
        assertEquals(22, PartnerDash.bed(listOf(sleep("2026-12-26", 1320, 400)), week, sat)!!.start.hour)
        // No wake time: it still counts as over after nine hours.
        assertNull(PartnerDash.bed(listOf(sleep("2026-12-25", 1320, -1)), emptyList(), sat))
    }

    @Test fun sleepIsOnlyLastNight() {
        fun at(d: Int, h: Int) = java.time.LocalDateTime.of(2026, 12, d, h, 0).toEpochSecond(java.time.ZoneOffset.UTC) * 1000
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate()
        val old = sleep("2026-12-24", 1380, 420).copy(startAt = at(24, 23), endAt = at(25, 7), activeMin = 470)
        val last = sleep("2026-12-25", 1380, 420).copy(startAt = at(25, 23), endAt = at(26, 7), activeMin = 452)
        val today = setOf(java.time.LocalDate.of(2026, 12, 26))
        assertEquals(452, PartnerDash.slept(listOf(old, last), today, ::day)!!.min)
        assertNull("an earlier night isn't last night", PartnerDash.slept(listOf(old), today, ::day))
        assertNull("no length, nothing said", PartnerDash.slept(listOf(last.copy(activeMin = -1)), today, ::day))
        assertEquals("7 h 32 min", PartnerDash.hours(452)); assertEquals("8 h", PartnerDash.hours(480)); assertEquals("45 min", PartnerDash.hours(45))
    }

    @Test fun theNextAlarmNeverClaimsMoreThanWasSent() {
        assertEquals(PartnerDash.Ring.NOT_SHARED, PartnerDash.alarm(null, sat).state)
        assertEquals(PartnerDash.Ring.OFF, PartnerDash.alarm(AlarmsView(listOf(UserAlarm("a", 390, (1..7).toList())), on = false), sat).state)
        assertEquals(PartnerDash.Ring.NONE_SENT, PartnerDash.alarm(AlarmsView(on = true), sat).state)
        val a = PartnerDash.alarm(AlarmsView(listOf(UserAlarm("a", 390, (1..7).toList()), UserAlarm("b", 360, (1..7).toList(), on = false), UserAlarm("c", 400, (1..7).toList())), on = true), sat)
        assertEquals(PartnerDash.Ring.SET, a.state); assertEquals("a", a.alarm!!.id); assertEquals(java.time.LocalDateTime.of(2026, 12, 27, 6, 30), a.at)
    }

    @Test fun theWakeAlarmCountsAsTheNextAlarm() {
        val college = UserAlarm("a", 390, (1..7).toList())
        val v = AlarmsView(listOf(college), on = true, wakeMin = 380, wakeDays = (1..7).toList())
        val sun = java.time.LocalDate.of(2026, 12, 27)
        val a = PartnerDash.alarm(v, sat)
        assertEquals(PartnerDash.WAKE_ID, a.alarm!!.id); assertEquals(sun.atTime(6, 20), a.at); assertEquals(college to sun.atTime(6, 30), a.other)
        // An exam night cancels that morning's: the other one is next, the wake alarm the day after.
        val exam = PartnerDash.alarm(v.copy(wakeOff = listOf("2026-12-27")), sat)
        assertEquals("a", exam.alarm!!.id); assertEquals(sun.plusDays(1).atTime(6, 20), exam.other!!.second)
        assertEquals(PartnerDash.Ring.NONE, PartnerDash.alarm(v.copy(list = emptyList(), wakeDays = emptyList()), sat).state)
        assertEquals(PartnerDash.Ring.OFF, PartnerDash.alarm(v.copy(on = false), sat).state)
        assertEquals(380, PartnerDash.wakeOn(v, sun))
        assertEquals(null, PartnerDash.wakeOn(v.copy(wakeOff = listOf("2026-12-27")), sun)); assertEquals(null, PartnerDash.wakeOn(v.copy(on = false), sun))
    }
}
