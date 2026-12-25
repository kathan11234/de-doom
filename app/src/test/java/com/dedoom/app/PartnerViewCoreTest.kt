package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class PartnerViewCoreTest {
    private fun ms(s: String) = LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val dayOf = { t: Long -> LocalDateTime.ofEpochSecond(t / 1000, 0, ZoneOffset.UTC).minusHours(5).toLocalDate() }
    private fun age(last: String, now: String) = PartnerViewCore.age(ms(last), ms(now), dayOf).let { it.current to it.today }

    @Test fun onlyAFreshUpdateIsNow() {
        assertEquals(true to true, age("2026-12-25T10:00:00", "2026-12-25T10:10:00"))
        assertEquals(true to true, age("2026-12-25T10:00:00", "2026-12-25T11:05:00"))
        assertEquals(false to true, age("2026-12-25T10:00:00", "2026-12-25T11:06:00"))
        assertEquals(false to false, age("2026-12-24T23:00:00", "2026-12-25T08:00:00"))
    }

    @Test fun daysTurnAtFive() {
        // After midnight it is still the same activity day.
        assertEquals(false to true, age("2026-12-24T23:00:00", "2026-12-25T04:59:00"))
        // Twenty minutes old, but from yesterday: current, never today's.
        assertEquals(true to false, age("2026-12-25T04:50:00", "2026-12-25T05:10:00"))
    }

    @Test fun aTimeAheadOfThisPhoneSaysNothing() {
        assertEquals(true to true, age("2026-12-25T10:02:00", "2026-12-25T10:00:00"))
        assertEquals(false to false, age("2026-12-25T12:00:00", "2026-12-25T10:00:00"))
        assertEquals(PartnerViewCore.Age(false, false), PartnerViewCore.age(0, ms("2026-12-25T10:00:00"), dayOf))
    }

    @Test fun anUnfinishedDayIsNotCalledMissed() {
        val today = LocalDate.parse("2026-12-25")
        fun word(day: String, workout: String, last: String?) = PartnerViewCore.workoutWord(DayResult(day, workout = workout), today, last?.let(LocalDate::parse))
        assertEquals("Pending", word("2026-12-25", "0/20", "2026-12-25"))
        assertEquals("Not done", word("2026-12-24", "0/20", "2026-12-25"))
        assertEquals("Open at last update", word("2026-12-24", "0/20", "2026-12-24"))
        assertEquals("Not done", word("2026-12-23", "0/20", "2026-12-24"))
        assertEquals("Done · 20 push-ups", word("2026-12-24", "done · 20 push-ups", "2026-12-24"))
    }
}

/** A request nobody answered in time ([RequestCore.expired]). */
class RequestExpiryTest {
    private val asked = LocalDate.parse("2026-12-21")
    private fun more(st: RStatus = RStatus.PENDING) = Request("m", RKind.UNLOCK, 1, "", day = "$asked", minutes = 30, more = Request.MORE_NIGHT, status = st)
    private fun exam(morning: LocalDate) = Request("e", RKind.EXAM, 1, "x", day = "$morning")

    @Test fun moreTimeEndsWithItsDay() {
        assertFalse(RequestCore.expired(more(), asked))
        assertTrue(RequestCore.expired(more(), asked.plusDays(1)))
        assertFalse(RequestCore.expired(more(RStatus.APPROVED), asked.plusDays(5)))
        assertEquals(ReqState.EXPIRED, RequestCore.state(more(), 10, asked.plusDays(1)))
        assertEquals(ReqState.PENDING, RequestCore.state(more(), 10, asked))
    }

    @Test fun anExamNightEndsWithItsMorning() {
        assertFalse(RequestCore.expired(exam(asked.plusDays(1)), asked))
        assertTrue(RequestCore.expired(exam(asked.plusDays(1)), asked.plusDays(1)))
    }

    @Test fun sickDaysAndUnlocksToReviewStayAnswerable() {
        assertFalse(RequestCore.expired(Request("s", RKind.SICK, 1, "x", day = "$asked"), asked.plusDays(9)))
        assertFalse(RequestCore.expired(Request("u", RKind.UNLOCK, 1, "x", day = "$asked", instant = true), asked.plusDays(9)))
        assertFalse(RequestCore.expired(Request("b", RKind.EXAM, 1, "x", day = ""), asked.plusDays(9)))
    }

    @Test fun aYesInTimeForAnExamNightStillCountsWhenItArrivesLate() {
        val m = asked.plusDays(1)
        assertFalse(RequestCore.tooLate(exam(m), decided = asked, today = m))
        assertTrue(RequestCore.tooLate(exam(m), decided = m, today = m))
        // Minutes start on arrival, so more time goes by the day it arrives.
        assertTrue(RequestCore.tooLate(more(), decided = asked, today = m))
    }
}
