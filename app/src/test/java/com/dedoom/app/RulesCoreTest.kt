package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RulesCoreTest {
    private val day = LocalDate.parse("2026-12-19")
    private val normal = day.plusDays(1).atTime(0, 30)

    @Test fun deadlineIsTheNightLockWithoutAnExam() {
        assertEquals(normal, RulesCore.deadline(day, normal, null))
        assertEquals(normal, RulesCore.deadline(day, normal, -1))
    }

    @Test fun examCutoffMovesTheDeadlineLaterNeverEarlier() {
        // 2:00 after midnight is later than 0:30.
        assertEquals(day.plusDays(1).atTime(2, 0), RulesCore.deadline(day, normal, 120))
        // 23:00 the same evening is earlier than 0:30, so the usual deadline stays.
        assertEquals(normal, RulesCore.deadline(day, normal, 23 * 60))
        // Noon or later means that evening.
        val early = day.atTime(21, 0)
        assertEquals(day.atTime(23, 0), RulesCore.deadline(day, early, 23 * 60))
    }

    @Test fun anExamNightStartsAtThePickedTime() {
        val morning = day.plusDays(1)
        // After midnight: that morning; noon or later: the evening before.
        assertEquals(morning.atTime(1, 30), RulesCore.startAt(morning, 90))
        assertEquals(day.atTime(23, 15), RulesCore.startAt(morning, 23 * 60 + 15))
        // The deadline on an exam night is the same moment the Night Lock now starts.
        assertEquals(RulesCore.startAt(morning, 90), RulesCore.deadline(day, normal, 90))
    }

    @Test fun pausesOverlapTheDayOrNot() {
        val spans = listOf(PauseSpan("study", from = 100, to = 200), PauseSpan("workout", from = 500))
        assertTrue(RulesCore.pausedIn(spans, "study", 150, 300))
        assertFalse(RulesCore.pausedIn(spans, "study", 200, 300))
        assertFalse(RulesCore.pausedIn(spans, "study", 0, 100))
        // An open pause (to = 0) runs on.
        assertTrue(RulesCore.pausedIn(spans, "workout", 1000, 2000))
        assertFalse(RulesCore.pausedIn(spans, "workout", 0, 500))
    }

    @Test fun cancelledAndSkippedBreaksKeepADayClean() {
        fun b(status: BStatus) = Break("x", day.toString(), Rule.WORKOUT, 0, "", status, 2)
        assertTrue(RulesCore.clean(day, emptyList()))
        assertTrue(RulesCore.clean(day, listOf(b(BStatus.CANCELLED), b(BStatus.SKIPPED))))
        assertFalse(RulesCore.clean(day, listOf(b(BStatus.OPEN))))
        assertTrue(RulesCore.clean(day.minusDays(1), listOf(b(BStatus.OPEN))))
    }

    @Test fun onlyFreeSickDaysThisMonthCount() {
        fun r(d: String, s: RStatus) = Request("id$d$s", RKind.SICK, 0, "", day = d, status = s)
        val list = listOf(
            r("2026-12-01", RStatus.AUTO), r("2026-12-10", RStatus.AUTO),
            r("2026-12-11", RStatus.PENDING), r("2026-11-30", RStatus.AUTO),
        )
        assertEquals(2, RulesCore.sickUsedInMonth(list, day))
    }

    @Test fun streakCountsCleanDaysAndSkipsPausedOnes() {
        val install = day.minusDays(10)
        val dirty = setOf(day.minusDays(5))
        val paused = setOf(day.minusDays(1), day.minusDays(2))
        val n = RulesCore.streak(day, install, { it in paused }, { it !in dirty })
        // day, -3, -4 counted; -1 and -2 paused; -5 breaks it.
        assertEquals(3, n)
        // All clean back to install: 11 days.
        assertEquals(11, RulesCore.streak(day, install, { false }, { true }))
    }

    @Test fun rewardsEverySevenAndFourteenDays() {
        assertNull(RulesCore.reward(7, 7))
        assertNull(RulesCore.reward(3, 5))
        assertEquals(RulesCore.Reward(bonusHour = true, skipPass = false), RulesCore.reward(7, 6))
        assertEquals(RulesCore.Reward(bonusHour = true, skipPass = true), RulesCore.reward(14, 13))
        assertEquals(RulesCore.Reward(bonusHour = false, skipPass = false), RulesCore.reward(5, 4))
    }

    @Test fun aStreakThatJumpsPastAWeekIsPaid() {
        assertEquals(RulesCore.Reward(bonusHour = true, skipPass = false), RulesCore.reward(8, 1))
        assertEquals(RulesCore.Reward(bonusHour = true, skipPass = true), RulesCore.reward(15, 13))
        assertEquals(RulesCore.Reward(bonusHour = false, skipPass = false), RulesCore.reward(9, 8))
    }

    @Test fun beforeFiveTheComingMorningIsOfferedFirst() {
        assertEquals(listOf(day, day.minusDays(1)), RulesCore.excuseDays(day.atTime(0, 0)))
        assertEquals(listOf(day, day.minusDays(1)), RulesCore.excuseDays(day.atTime(4, 59)))
        assertEquals(listOf(day), RulesCore.excuseDays(day.atTime(5, 0)))
        assertEquals(listOf(day), RulesCore.excuseDays(day.atTime(23, 59)))
    }

    @Test fun aChangeOfWorkoutDaysCountsFromTomorrow() {
        val sat = day // Saturday 19 Dec 2026
        assertTrue(RulesCore.workoutDue(emptyList(), sat))
        val first = RulesCore.workoutDays(emptyList(), sat, listOf(1, 3))
        assertFalse(RulesCore.workoutDue(first, sat))
        assertEquals(first, RulesCore.workoutDays(first, sat, listOf(1, 3)))
        // Saturday and Sunday added on Saturday: today stays a rest day, tomorrow is due.
        val next = RulesCore.workoutDays(first, sat, listOf(6, 7))
        assertFalse(RulesCore.workoutDue(next, sat))
        assertTrue(RulesCore.workoutDue(next, sat.plusDays(1)))
        // Changed again the same day: only the last one counts; back to the old days leaves no change.
        assertFalse(RulesCore.workoutDue(RulesCore.workoutDays(next, sat, listOf(2)), sat.plusDays(1)))
        assertEquals(first, RulesCore.workoutDays(next, sat, listOf(1, 3)))
        // Taking every day out means every day again, from tomorrow.
        assertTrue(RulesCore.workoutDue(RulesCore.workoutDays(first, sat, emptyList()), sat.plusDays(1)))
    }

    @Test fun aDoubleWorkoutTakesTheNextDueDay() {
        assertEquals(day.plusDays(1), RulesCore.doubledDay(day) { true })
        assertEquals(day.plusDays(2), RulesCore.doubledDay(day) { it.dayOfWeek.value == 1 })
        assertNull(RulesCore.doubledDay(day) { false })
    }

    private fun b(status: BStatus, id: String = "x", needed: Int = 2) = Break(id, day.toString(), Rule.WORKOUT, 0, "", status, needed)

    @Test fun oneAppealPerBreak() {
        assertTrue(RulesCore.canAppeal(b(BStatus.OPEN), false))
        assertTrue(RulesCore.canAppeal(b(BStatus.PENALIZED), false))
        assertFalse(RulesCore.canAppeal(b(BStatus.PENALIZED), true))
        assertFalse(RulesCore.canAppeal(b(BStatus.PENALIZED).copy(appealAt = 5), false))
        assertFalse(RulesCore.canAppeal(b(BStatus.PENALIZED).copy(waived = true), false))
        assertEquals("Denied: up to 3 penalties instead of 2.", RulesCore.appealCost(b(BStatus.OPEN)))
        assertEquals("Denied: still up to 1 penalty.", RulesCore.appealCost(b(BStatus.OPEN, EmergencyPenalty.PREFIX + "r")))
    }

    @Test fun aSickDayHoldsAndRestoresExactly() {
        for (s in listOf(BStatus.OPEN, BStatus.APPEALED, BStatus.DENIED, BStatus.PENALIZED)) {
            val held = RulesCore.sickBreak(b(s), free = false, id = "r", started = false)
            assertEquals(BStatus.ON_HOLD, held.status)
            assertEquals(b(s), RulesCore.sickAnswer(held, approved = false))
            assertEquals(BStatus.CANCELLED, RulesCore.sickAnswer(held, approved = true).status)
            assertEquals(BStatus.CANCELLED, RulesCore.sickBreak(b(s), free = true, id = "r", started = false).status)
        }
        // A penalty already running, and a practice break asked for with a request, stay.
        assertEquals(BStatus.PENALIZED, RulesCore.sickBreak(b(BStatus.PENALIZED), free = true, id = "r", started = true).status)
        assertEquals(BStatus.PRACTICE, RulesCore.sickBreak(b(BStatus.PRACTICE), free = false, id = "r", started = false).status)
        // Held by an older version: nothing remembered, so it is open again.
        assertEquals(BStatus.OPEN, RulesCore.sickAnswer(b(BStatus.ON_HOLD), approved = false).status)
    }

    @Test fun unlocksAddUp() {
        assertEquals(60 * 60_000L, RulesCore.unlockEnd(0, 60, 0))
        assertEquals(120 * 60_000L, RulesCore.unlockEnd(5 * 60_000L, 60, 60 * 60_000L))
        assertEquals(100 * 60_000L, RulesCore.unlockEnd(40 * 60_000L, 60, 10 * 60_000L))
    }

    @Test fun titlesSayWhatHappened() {
        assertEquals("App turned off", RulesCore.headline(b(BStatus.OPEN).copy(rule = Rule.APP_OFF)))
        assertEquals("Not an emergency", RulesCore.headline(b(BStatus.DENIED, EmergencyPenalty.PREFIX + "r").copy(rule = Rule.CUTOFF)))
        assertEquals("Wake check late", RulesCore.headline(b(BStatus.OPEN).copy(rule = Rule.WAKE, detail = "Wake check late (7:00 am)")))
        assertEquals("Wake check missed", RulesCore.headline(b(BStatus.OPEN).copy(rule = Rule.WAKE, detail = RulesCore.NO_WAKE)))
    }

    @Test fun whatIsRecordedDoneOrExcusedCannotBeReported() {
        val w = Wire(
            from = Profile("p", ""), ts = 1, breaks = listOf(b(BStatus.OPEN).copy(rule = Rule.WAKE)),
            days = listOf(DayResult(day.toString(), workout = RulesCore.REST, study = "60/60 min ✓")),
        )
        assertEquals(setOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY), RulesCore.notReportable(w, day, 0))
        assertEquals(emptySet<Rule>(), RulesCore.notReportable(w, day.minusDays(1), 0))
        assertEquals(Rule.entries.toSet() - Rule.APP_OFF, RulesCore.notReportable(w.copy(breaks = emptyList(), days = listOf(DayResult(day.toString(), sick = true))), day, 0))
    }

    @Test fun onlyARoutineScheduledDueAndNotDoneCanBeReported() {
        fun no(r: Rule, excused: Boolean = false, scheduled: Boolean = true, done: Boolean = false, due: Boolean = true) = RulesCore.reportNo(r, excused, scheduled, done, due)
        for (r in listOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY)) {
            assertEquals(null, no(r))
            assertEquals(RulesCore.ReportNo.NOT_THAT_DAY, no(r, scheduled = false))
            assertEquals(RulesCore.ReportNo.EXCUSED, no(r, excused = true, scheduled = false))
            assertEquals(RulesCore.ReportNo.DONE, no(r, done = true, due = false))
            assertEquals(RulesCore.ReportNo.NOT_YET, no(r, due = false))
        }
        // These two belong to no schedule.
        for (r in listOf(Rule.CUTOFF, Rule.APP_OFF)) assertEquals(null, no(r, scheduled = false, due = false))
        assertEquals(null, no(Rule.APP_OFF, excused = true))
        assertEquals(RulesCore.ReportNo.EXCUSED, no(Rule.CUTOFF, excused = true))
    }

    @Test fun whatIsNotScheduledOrNotDueYetIsGreyForThePartner() {
        fun w(d: DayResult, night: NightNow? = null) = Wire(from = Profile("p", ""), ts = 1, days = listOf(d), nightNow = night)
        val off = DayResult(day.toString(), workout = "0/1 done")
        assertEquals("no alarm, college or study that day", setOf(Rule.WAKE, Rule.COLLEGE, Rule.STUDY), RulesCore.notReportable(w(off), day, 0))
        val missed = DayResult(day.toString(), wake = "late", college = "unverified", workout = "0/1 done", study = "10 min")
        assertEquals(emptySet<Rule>(), RulesCore.notReportable(w(missed), day, 0))
        // College without a saved spot sends nothing: it can still be reported on a day with an alarm.
        assertEquals(emptySet<Rule>(), RulesCore.notReportable(w(missed.copy(college = "")), day, 0))
        assertEquals(setOf(Rule.COLLEGE), RulesCore.notReportable(w(missed.copy(college = "", exam = true)), day, 0))
        assertEquals(setOf(Rule.COLLEGE), RulesCore.notReportable(w(missed.copy(college = "no college")), day, 0))
        val tonight = NightNow(day.plusDays(1).toString(), start = 1000)
        assertEquals(setOf(Rule.WORKOUT, Rule.STUDY), RulesCore.notReportable(w(missed, tonight), day, 999))
        assertEquals(emptySet<Rule>(), RulesCore.notReportable(w(missed, tonight), day, 1000))
    }

    @Test fun anExamNightOnlyClaimsWhatIsTrue() {
        assertEquals("Approved: study until 2:00 am. No alarm or college check the next morning.", RulesCore.examText(true, "2:00 am"))
        val kept = RulesCore.examText(false, "2:00 am")
        assertEquals("Approved: but Night Lock had already started, so it keeps its times tonight. No alarm or college check the next morning.", kept)
    }
}
