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
}
