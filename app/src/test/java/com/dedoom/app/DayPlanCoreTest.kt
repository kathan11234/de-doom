package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class DayPlanCoreTest {
    // 2026-12-19 is a Saturday.
    private val sat = LocalDate.parse("2026-12-19")
    private fun t(d: LocalDate, h: Int, m: Int = 0): LocalDateTime = d.atTime(h, m)

    // ---------------- alarms ----------------

    @Test fun oneTimeAlarmRingsOnceAndNeverInThePast() {
        val a = UserAlarm("alarm01", 7 * 60, date = "2026-12-20")
        assertEquals(t(sat.plusDays(1), 7), UserAlarmCore.next(a, t(sat, 22)))
        assertNull(UserAlarmCore.next(a, t(sat.plusDays(1), 7, 1)))
        assertNull(UserAlarmCore.next(a.copy(on = false), t(sat, 22)))
        // After it rang it turns itself off.
        assertFalse(UserAlarmCore.afterRing(listOf(a), "alarm01").single().on)
    }

    @Test fun repeatingAlarmFindsItsNextDay() {
        val weekdays = UserAlarm("alarm02", 6 * 60 + 30, days = listOf(1, 2, 3, 4, 5))
        // Saturday evening: next is Monday.
        assertEquals(t(sat.plusDays(2), 6, 30), UserAlarmCore.next(weekdays, t(sat, 20)))
        // Monday 6:29: today.
        assertEquals(t(sat.plusDays(2), 6, 30), UserAlarmCore.next(weekdays, t(sat.plusDays(2), 6, 29)))
        assertTrue(UserAlarmCore.repeating(weekdays))
        // Repeating alarms stay on after ringing.
        assertTrue(UserAlarmCore.afterRing(listOf(weekdays), "alarm02").single().on)
    }

    @Test fun ringsInRoundsUpToTheMinute() {
        val at = t(sat.plusDays(1), 6, 20)
        assertEquals("7 h 12 m", UserAlarmCore.ringsIn(t(sat, 23, 8), at))
        assertEquals("8 h", UserAlarmCore.ringsIn(t(sat, 22, 20), at))
        assertEquals("45 m", UserAlarmCore.ringsIn(t(sat.plusDays(1), 5, 35), at))
        assertEquals("1 m", UserAlarmCore.ringsIn(at.minusSeconds(60), at))
        assertEquals("2 m", UserAlarmCore.ringsIn(at.minusSeconds(61), at))
        assertEquals("under a minute", UserAlarmCore.ringsIn(at.minusSeconds(30), at))
    }

    @Test fun wakeCheckMovesToAnotherAlarmAndTheOldTimeStaysOff() {
        val wake = UserAlarmCore.Wake(6 * 60 + 20, setOf(1, 2, 3, 4, 5, 6))
        val seven = UserAlarm("alarm07", 7 * 60, listOf(1, 2, 3, 4, 5), label = "College")
        val nine = UserAlarm("alarm09", 9 * 60, listOf(7))
        val (w, list) = UserAlarmCore.moveWake(listOf(nine, seven), wake, "alarm07", "alarmOld", t(sat, 22))!!
        assertEquals(UserAlarmCore.Wake(7 * 60, setOf(1, 2, 3, 4, 5)), w)
        assertEquals(listOf("alarmOld", "alarm09"), list.map { it.id })
        val old = list.first()
        assertEquals(6 * 60 + 20, old.min)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), old.days)
        assertFalse(old.on)
        assertTrue(UserAlarmCore.valid(old))
        assertEquals("the label went with the alarm", "", old.label)
        // A one-time alarm takes the time only; the alarm days stay.
        val once = UserAlarm("alarmOne", 5 * 60 + 45, date = "2026-12-20")
        assertEquals(UserAlarmCore.Wake(5 * 60 + 45, wake.days), UserAlarmCore.moveWake(listOf(once), wake, "alarmOne", "alarmOld", t(sat, 22))!!.first)
        // No alarm days before: the old time is kept as a one-time alarm, still valid.
        val (_, l2) = UserAlarmCore.moveWake(listOf(seven), UserAlarmCore.Wake(6 * 60, emptySet()), "alarm07", "alarmOld", t(sat, 22))!!
        assertTrue(UserAlarmCore.valid(l2.first { it.id == "alarmOld" }))
        assertNull(UserAlarmCore.moveWake(listOf(seven), wake, "missing", "alarmOld", t(sat, 22)))
    }

    @Test fun wakeAlarmTimesAndLostDays() {
        val wake = UserAlarmCore.Wake(6 * 60 + 20, setOf(1, 2, 3, 4, 5, 6))
        fun no(min: Int, locked: Boolean) = UserAlarmCore.wakeNo(wake, wake.copy(min = min), locked)
        assertEquals(UserAlarmCore.WakeNo.EVENING, no(18 * 60 + 20, false))
        assertEquals(UserAlarmCore.WakeNo.EVENING, no(12 * 60, false))
        assertNull(no(11 * 60 + 59, false))
        assertEquals(UserAlarmCore.WakeNo.NIGHT, no(60, true))
        assertNull(no(60, false))
        assertNull(no(4 * 60, true))
        assertEquals("Wake check, study and college move from Mon–Sat to Sun only.", UserAlarmCore.daysLost(wake, wake.copy(days = setOf(7))))
        assertNull(UserAlarmCore.daysLost(wake, wake.copy(days = (1..7).toSet())))
        assertEquals("every day", SchedCore.everyText((1..7).toList()))
        assertEquals("every Mon–Fri", SchedCore.everyText((1..5).toList()))
    }

    @Test fun aPassedOneTimeAlarmTurnsOffAfterTenMinutes() {
        val once = UserAlarm("alarm01", 7 * 60, date = sat.toString())
        val weekly = UserAlarm("alarm02", 7 * 60, days = listOf(6))
        assertEquals(listOf(once, weekly), UserAlarmCore.expire(listOf(once, weekly), sat.atTime(7, 10)))
        assertEquals(listOf(once.copy(on = false), weekly), UserAlarmCore.expire(listOf(once, weekly), sat.atTime(7, 11)))
    }

    @Test fun alarmValidationAndLimit() {
        assertFalse(UserAlarmCore.valid(UserAlarm("alarm01", 24 * 60, date = "2026-12-20")))
        assertFalse(UserAlarmCore.valid(UserAlarm("alarm01", 60)))
        assertFalse(UserAlarmCore.valid(UserAlarm("alarm01", 60, days = listOf(1, 1))))
        assertTrue(UserAlarmCore.valid(UserAlarm("alarm01", 60, days = listOf(7))))
        val full = (1..UserAlarmCore.MAX).map { UserAlarm("alarm%03d".format(it), it, days = listOf(1)) }
        assertNull(UserAlarmCore.put(full, UserAlarm("alarmXYZ", 5, days = listOf(1))))
        // Replacing one in a full list is fine.
        assertEquals(UserAlarmCore.MAX, UserAlarmCore.put(full, full[0].copy(min = 9))!!.size)
    }

    @Test fun nextOfAllPicksTheSoonest() {
        val l = listOf(UserAlarm("alarm01", 9 * 60, days = listOf(6)), UserAlarm("alarm02", 8 * 60, date = "2026-12-20"))
        assertEquals("alarm01", UserAlarmCore.nextOfAll(l, t(sat, 7))!!.first.id)
        assertEquals("alarm02", UserAlarmCore.nextOfAll(l, t(sat, 10))!!.first.id)
    }

    // ---------------- one-off changes ----------------

    @Test fun oneOffValidityAndReplacement() {
        val skip = RoutineOnce("2026-12-19", RoutineId.WORKOUT.key, CtlCore.Once.SKIP)
        assertTrue(OnceCore.valid(skip, sat))
        assertFalse(OnceCore.valid(skip.copy(day = "2026-12-18"), sat))
        assertFalse(OnceCore.valid(skip.copy(day = "2026-12-27"), sat))
        assertFalse(OnceCore.valid(skip.copy(kind = CtlCore.Once.SWAP, routine = RoutineId.STUDY.key, item = WItem(WType.JOG, listOf(10))), sat))
        val move = RoutineOnce("2026-12-19", RoutineId.WORKOUT.key, CtlCore.Once.MOVE, min = 18 * 60)
        val list = OnceCore.put(listOf(skip), move, sat)
        assertEquals(listOf(move), list)
        assertTrue(OnceCore.skipped(list, sat).isEmpty())
        assertEquals(setOf(RoutineId.WORKOUT), OnceCore.skipped(listOf(skip), sat))
    }

    @Test fun moveKeepsLengthAndNeverTouchesOtherDays() {
        val occ = Occurrence(RoutineId.WORKOUT, t(sat, 7), t(sat, 8))
        val move = RoutineOnce("2026-12-19", RoutineId.WORKOUT.key, CtlCore.Once.MOVE, min = 18 * 60)
        val moved = OnceCore.moved(occ, move, sat)!!
        assertEquals(t(sat, 18), moved.start)
        assertEquals(t(sat, 19), moved.end)
        assertEquals(occ, OnceCore.moved(occ, null, sat))
    }

    // ---------------- lock windows ----------------

    @Test fun windowAcrossMidnightBelongsToItsStartDay() {
        // Friday and Saturday nights, 10 pm to 2 am.
        val w = LockWindow("window1", listOf(AppMode("com.instagram.android")), listOf(5, 6), 22 * 60, 2 * 60)
        assertTrue(WindowCore.active(w, t(sat, 23)))
        assertTrue(WindowCore.active(w, t(sat.plusDays(1), 1, 59)))
        assertFalse(WindowCore.active(w, t(sat.plusDays(1), 2)))
        assertFalse(WindowCore.active(w, t(sat.plusDays(1), 23)))
        assertTrue(WindowCore.active(w, t(sat, 1)))
        assertEquals(t(sat.plusDays(1), 2), WindowCore.endsAt(t(sat, 23), w))
        assertEquals(t(sat, 2), WindowCore.endsAt(t(sat, 1), w))
        assertTrue(WindowCore.valid(w))
        assertFalse(WindowCore.valid(w.copy(start = 120, end = 120)))
    }

    @Test fun dayWindow() {
        val w = LockWindow("window2", listOf(AppMode("com.google.android.youtube")), listOf(6), 9 * 60, 13 * 60)
        assertFalse(WindowCore.active(w, t(sat, 8, 59)))
        assertTrue(WindowCore.active(w, t(sat, 9)))
        assertFalse(WindowCore.active(w, t(sat, 13)))
        assertFalse(WindowCore.active(w, t(sat.plusDays(1), 10)))
    }

    @Test fun overlappingAndTouchingWindowsGiveTheLatestEnd() {
        val yt = "com.google.android.youtube"
        fun w(id: String, from: Int, to: Int, pkg: String = yt) = LockWindow(id, listOf(AppMode(pkg)), listOf(6), from * 60, to * 60)
        val list = listOf(w("window1", 9, 13), w("window2", 12, 15), w("window3", 15, 16), w("window4", 17, 18), w("window5", 9, 20, "com.other"))
        assertEquals(t(sat, 16), WindowCore.lockedUntil(list, yt, t(sat, 12, 30)))
        assertEquals(t(sat, 16), WindowCore.lockedUntil(list, yt, t(sat, 9)))
        assertEquals(t(sat, 18), WindowCore.lockedUntil(list, yt, t(sat, 17)))
        assertNull(WindowCore.lockedUntil(list, yt, t(sat, 16)))
        // Locked all day, every day: an answer all the same.
        val always = listOf(LockWindow("window6", listOf(AppMode(yt)), (1..7).toList(), 0, 12 * 60), LockWindow("window7", listOf(AppMode(yt)), (1..7).toList(), 12 * 60, 0))
        assertFalse(WindowCore.lockedUntil(always, yt, t(sat, 1))!!.isBefore(t(sat.plusDays(7), 0)))
    }

    @Test fun nextStartOfAWindow() {
        // Saturdays 9 am to 1 pm; 2026-12-19 is a Saturday.
        val w = LockWindow("window3", listOf(AppMode("com.google.android.youtube")), listOf(6), 9 * 60, 13 * 60)
        assertEquals(t(sat, 9), WindowCore.nextStart(w, t(sat, 8, 45)))
        // A start exactly now has already happened: next week's.
        assertEquals(t(sat.plusDays(7), 9), WindowCore.nextStart(w, t(sat, 9)))
        assertEquals(t(sat.plusDays(7), 9), WindowCore.nextStart(w, t(sat, 10)))
        // Fridays and Saturdays at 10 pm: from Saturday noon, the same evening.
        val night = LockWindow("window4", listOf(AppMode("com.instagram.android")), listOf(5, 6), 22 * 60, 2 * 60)
        assertEquals(t(sat, 22), WindowCore.nextStart(night, t(sat, 12)))
        assertEquals(t(sat.plusDays(6), 22), WindowCore.nextStart(night, t(sat, 23)))
        assertNull(WindowCore.nextStart(w.copy(days = emptyList()), t(sat, 8)))
    }

    // ---------------- pauses ----------------

    @Test fun pausesOpenAndClose() {
        var s = PauseCore.pause(emptyList(), RoutineId.STUDY, 1000, ByWho.PARTNER)
        assertTrue(PauseCore.pausedAt(s, RoutineId.STUDY, 1500))
        assertFalse(PauseCore.pausedAt(s, RoutineId.SCHOOL, 1500))
        assertEquals(s, PauseCore.pause(s, RoutineId.STUDY, 2000, ByWho.SELF))
        s = PauseCore.resume(s, RoutineId.STUDY, 3000)
        assertFalse(PauseCore.pausedAt(s, RoutineId.STUDY, 3000))
        assertTrue(PauseCore.pausedAt(s, RoutineId.STUDY, 2999))
        assertNull(PauseCore.open(s, RoutineId.STUDY))
    }

    // ---------------- workout plans ----------------

    @Test fun setsMultiplyTheDailyMinimum() {
        val i = WItem(WType.PUSHUPS, listOf(10, 12), sets = 3)
        assertEquals(30, WorkoutCore.total(i, 0))
        assertEquals(36, WorkoutCore.total(i, 5))
        assertEquals("3 × 12 push-ups", WorkoutCore.itemText(i, 1))
        assertEquals("20 min jog", WorkoutCore.itemText(WItem(WType.JOG, listOf(20)), 0))
        // Plans saved before sets existed count as one set.
        assertEquals(20, WorkoutCore.total(WItem(WType.PUSHUPS, listOf(20)), 0))
    }

    @Test fun aPartnerPlanStartsTomorrowSoTodayCanNeverTurnDone() {
        val base = WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(30))))
        val easier = WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(5))))
        val hist = WorkoutCore.addPlan(emptyList(), sat.plusDays(1), easier)
        assertEquals(base, WorkoutCore.planFor(base, hist, sat))
        assertEquals(easier, WorkoutCore.planFor(base, hist, sat.plusDays(1)))
        // 10 push-ups done today: still not done under today's plan.
        assertFalse(WorkoutCore.done(WorkoutCore.planFor(base, hist, sat), { 10 }, 0))
        // A later change from an earlier day replaces it.
        val again = WorkoutCore.addPlan(hist, sat, base)
        assertEquals(base, WorkoutCore.planFor(base, again, sat.plusDays(3)))
    }

    @Test fun swapThatWouldCompleteIsCaught() {
        val jog = WItem(WType.JOG, listOf(10))
        assertTrue(WorkoutCore.swapCompletes(false, jog, { if (it == WType.JOG) 15 else 0 }, 0))
        assertFalse(WorkoutCore.swapCompletes(false, jog, { 0 }, 0))
        assertFalse(WorkoutCore.swapCompletes(true, jog, { 15 }, 0))
    }

    @Test fun studyGoalByDay() {
        val h = WorkoutCore.addGoal(emptyList(), sat.plusDays(1), 30)
        assertEquals(60, WorkoutCore.goalFor(60, h, sat))
        assertEquals(30, WorkoutCore.goalFor(60, h, sat.plusDays(1)))
    }

    // ---------------- Bedtime & wake ----------------

    @Test fun dayByDayRoundTrip() {
        val per = mapOf(1 to (23 * 60 to 7 * 60), 2 to (23 * 60 to 7 * 60), 6 to (60 to 9 * 60), 7 to null)
        val g = DayTimes.groups(per)
        assertEquals(listOf(DayGroup(listOf(1, 2), 23 * 60, 7 * 60), DayGroup(listOf(6), 60, 9 * 60)), g)
        assertEquals(23 * 60 to 7 * 60, DayTimes.perDay(g)[2])
        assertNull(DayTimes.perDay(g)[7])
        assertTrue(DayTimes.validGroups(g))
        assertFalse(DayTimes.validGroups(listOf(DayGroup(listOf(1), 0, 60), DayGroup(listOf(1), 0, 60))))
    }

    // ---------------- backup ----------------

    @Test fun backupKeepsOwnSettingsButNeverPartnerAccess() {
        for (k in listOf("user_alarms", "own_limits", "lock_windows", "workout_plan_from", "study_goal_from")) {
            assertEquals(k, BackupSchema.Kind.ROUTINE, BackupSchema.kind(BackupSchema.DB, k))
        }
        for (k in listOf("ctl_perms", "ctl_pending", "ctl_acks", "ctl_sent", "ctl_hist", "once_list", "pauses")) {
            assertNull(k, BackupSchema.kind(BackupSchema.DB, k))
        }
    }
}
