package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

private fun min(h: Int, m: Int = 0) = h * 60 + m

/**
 * Build 62: Night Lock's own end time ("Lock ends at"), checked against the starts, and nights kept as they were
 * through a schedule edit. Times are UTC here; [Night] does the same in the phone's zone.
 */
class NightEndCoreTest {
    private fun ms(t: LocalDateTime) = t.toEpochSecond(ZoneOffset.UTC) * 1000
    private fun at(d: String, h: Int, m: Int = 0): Long = ms(LocalDate.parse(d).atTime(h, m))
    private val noon: (LocalDate) -> Long = { ms(it.atTime(12, 0)) }
    private val sat = LocalDate.parse("2026-12-19") // the morning; the night starts Friday evening

    /** The settings as [Night] reads them, in one place. */
    private data class Settings(
        val ramp: List<Int> = listOf(min(22, 30)),
        val end: Int = NightEnd.NOT_SET,
        val alarmDay: Boolean = true,
        val noAlarm: Int = min(9),
    ) {
        fun start(m: LocalDate): Long {
            val s = ramp.last()
            val day = if (s >= 12 * 60) m.minusDays(1) else m
            return day.atStartOfDay().plusMinutes(s.toLong()).toEpochSecond(ZoneOffset.UTC) * 1000
        }
        fun end(m: LocalDate): Long = NightEnd.autoEnd(m, end, alarmDay, noAlarm).toEpochSecond(ZoneOffset.UTC) * 1000
    }

    /** [Night.isNight] for night [m] with a night possibly [held] by an earlier edit. */
    private fun locked(t: Long, s: Settings, m: LocalDate, held: NightEnd.Hold? = null, wake: Long? = null, over: NightOver? = null): Boolean {
        val h = held?.takeIf { it.morning == m }
        return NightShareCore.isNight(t, h?.start ?: s.start(m), h?.end ?: s.end(m), wake, over)
    }

    // ---------------- the end time itself ----------------

    @Test fun endTimesFrom4amToNoon() {
        assertFalse(NightEnd.allowed(min(3, 59)))
        assertTrue(NightEnd.allowed(min(4)))
        assertTrue(NightEnd.allowed(min(6, 30)))
        assertTrue(NightEnd.allowed(min(12)))
        assertFalse(NightEnd.allowed(min(12, 1)))
        assertFalse(NightEnd.allowed(min(22, 30))) // an evening is never an end
        assertFalse(NightEnd.allowed(-1))
        assertEquals(NightEnd.No.Range, NightEnd.check(min(0, 30), listOf(min(22, 30))))
    }

    @Test fun startsAcrossMidnightComeBeforeTheMorningEnd() {
        // 12:30 am is after 11:30 pm and before 6:30 am; 12:30 pm is not a start at all.
        assertTrue(NightEnd.startPos(min(0, 30)) > NightEnd.startPos(min(23, 30)))
        assertTrue(CutoffWindow.allowed(min(0, 30)))
        assertFalse(CutoffWindow.allowed(min(12, 30)))
        assertNull(NightEnd.check(min(6, 30), listOf(min(22, 30), min(23, 30), min(0, 30))))
        assertNull(NightEnd.clash(min(6, 30), listOf(min(21), min(0), min(6, 29))))
        assertEquals(min(6, 30), NightEnd.clash(min(6, 30), listOf(min(23), min(6, 30))))
        assertEquals(min(9), NightEnd.clash(min(6, 30), listOf(min(9))))
    }

    @Test fun anEndBeforeAWeeklyStartIsRefusedNamingTheWeek() {
        val no = NightEnd.check(min(6), listOf(min(23), min(0, 30), min(7)))
        assertEquals(NightEnd.No.Start(min(7), 3), no)
    }

    @Test fun anEndBeforeTonightsOwnStartIsRefused() {
        // The weekly plan is fine, but a start set for tonight only (by a partner or oneself) is later.
        assertEquals(NightEnd.No.Start(min(8), 0), NightEnd.check(min(7), listOf(min(23)), tonightStartMin = min(8)))
        assertNull(NightEnd.check(min(9), listOf(min(23)), tonightStartMin = min(8)))
    }

    @Test fun planEditsOnlyCheckTheWeeksChanged() {
        val old = listOf(min(23), min(22, 30))
        assertNull(NightEnd.planClash(NightEnd.NOT_SET, old, listOf(min(9), min(9)))) // no end time: as before
        assertNull(NightEnd.planClash(min(6, 30), old, listOf(min(0, 30), min(22, 30))))
        assertEquals(1, NightEnd.planClash(min(6, 30), old, listOf(min(23), min(7))))
    }

    // ---------------- when a night ends ----------------

    @Test fun withoutAnEndTimeNightsEndAsBefore() {
        assertEquals(sat.atTime(12, 0), NightEnd.autoEnd(sat, NightEnd.NOT_SET, alarmDay = true, noAlarmMin = min(9)))
        assertEquals(sat.atTime(9, 0), NightEnd.autoEnd(sat, NightEnd.NOT_SET, alarmDay = false, noAlarmMin = min(9)))
        assertEquals(sat.atTime(10, 15), NightEnd.autoEnd(sat, NightEnd.NOT_SET, alarmDay = false, noAlarmMin = min(10, 15)))
    }

    @Test fun anEndTimeIsTheSameOnAlarmAndNoAlarmDays() {
        assertEquals(sat.atTime(6, 30), NightEnd.autoEnd(sat, min(6, 30), alarmDay = true, noAlarmMin = min(9)))
        assertEquals(sat.atTime(6, 30), NightEnd.autoEnd(sat, min(6, 30), alarmDay = false, noAlarmMin = min(9)))
    }

    @Test fun lockAt1030UnlockBy630AcrossMidnight() {
        val s = Settings(end = min(6, 30))
        assertFalse(locked(at("2026-12-18", 22, 29), s, sat))
        assertTrue(locked(at("2026-12-18", 22, 30), s, sat))
        assertTrue(locked(at("2026-12-18", 23, 59), s, sat))
        assertTrue(locked(at("2026-12-19", 0, 0), s, sat))
        assertTrue(locked(at("2026-12-19", 6, 29), s, sat))
        assertFalse(locked(at("2026-12-19", 6, 30), s, sat))
        // Same on a day without an alarm.
        assertFalse(locked(at("2026-12-19", 6, 30), s.copy(alarmDay = false), sat))
        assertTrue(locked(at("2026-12-19", 6, 29), s.copy(alarmDay = false), sat))
    }

    @Test fun startAfterMidnightStillLocksUntilTheEnd() {
        val s = Settings(ramp = listOf(min(0, 30)), end = min(6, 30))
        assertFalse(locked(at("2026-12-18", 23, 0), s, sat))
        assertTrue(locked(at("2026-12-19", 0, 30), s, sat))
        assertFalse(locked(at("2026-12-19", 6, 30), s, sat))
    }

    @Test fun earlyWakeCheckUnlocksBeforeTheEnd() {
        val s = Settings(end = min(7))
        val wake = at("2026-12-19", 5, 40)
        assertTrue(locked(at("2026-12-19", 5, 39), s, sat)) // not done yet
        assertFalse(locked(at("2026-12-19", 5, 41), s, sat, wake = wake))
    }

    @Test fun missedWakeCheckUnlocksAtTheEndNotNoon() {
        val s = Settings(end = min(7))
        assertTrue(locked(at("2026-12-19", 6, 59), s, sat))
        assertFalse(locked(at("2026-12-19", 7, 0), s, sat))
        assertFalse(locked(at("2026-12-19", 11, 0), s, sat))
        // Without an end time a missed check still holds until noon on an alarm day.
        assertTrue(locked(at("2026-12-19", 11, 59), Settings(), sat))
    }

    @Test fun partnerStartOverrideAndTurnOnAfterWakeCheckUseTheEnd() {
        val s = Settings(end = min(7))
        val start = at("2026-12-18", 21, 30)
        val o = NightOver(sat.toString(), start = start, at = start - 1, by = NightShareCore.By.PARTNER, reason = "early night")
        assertTrue(locked(at("2026-12-18", 21, 31), s, sat, over = o))
        assertFalse(locked(at("2026-12-19", 7, 0), s, sat, over = o))
        // Turned on again after the wake check: locked until the end time, not past it.
        val wake = at("2026-12-19", 6, 0)
        val on = NightOver(sat.toString(), start = at("2026-12-19", 6, 15), at = at("2026-12-19", 6, 15), by = NightShareCore.By.PARTNER)
        assertTrue(locked(at("2026-12-19", 6, 20), s, sat, wake = wake, over = on))
        assertFalse(locked(at("2026-12-19", 7, 0), s, sat, wake = wake, over = on))
    }

    // ---------------- an edit never shortens or stretches a night that has begun ----------------

    @Test fun holdKeepsAnActiveLockAsItWas() {
        val before = Settings() // 10:30 pm, ends at noon (alarm day)
        val now = at("2026-12-19", 2, 0)
        assertTrue(NightEnd.mustHold(now, before.start(sat)))
        val hold = NightEnd.Hold(sat, before.start(sat), before.end(sat))
        // The end moved to 4:00 am and the start to 9:00 am: without the hold this would unlock now.
        val after = before.copy(ramp = listOf(min(9)), end = min(4))
        assertFalse(locked(now, after, sat))
        assertTrue(locked(now, after, sat, hold))
        assertTrue(locked(at("2026-12-19", 11, 59), after, sat, hold))
        assertFalse(locked(at("2026-12-19", 12, 0), after, sat, hold))
        // The next night follows the new settings.
        val sun = sat.plusDays(1)
        assertEquals(at("2026-12-20", 4, 0), after.end(sun))
        assertFalse(locked(at("2026-12-20", 5, 0), after, sun, hold))
    }

    @Test fun holdNeverStretchesAnActiveLock() {
        val before = Settings(end = min(6, 30))
        val hold = NightEnd.Hold(sat, before.start(sat), before.end(sat))
        val after = before.copy(end = min(11))
        assertTrue(locked(at("2026-12-19", 8, 0), after, sat)) // without the hold: stretched
        assertFalse(locked(at("2026-12-19", 8, 0), after, sat, hold))
    }

    @Test fun aMorningThatEndedDoesNotLockAgain() {
        // No alarm today: the lock ended at 9:00 am. At 10:00 am the end moves to 11:30 am.
        val before = Settings(alarmDay = false)
        val now = at("2026-12-19", 10, 0)
        assertFalse(locked(now, before, sat))
        assertTrue(NightEnd.mustHold(now, before.start(sat)))
        val hold = NightEnd.Hold(sat, before.start(sat), before.end(sat))
        val after = before.copy(end = min(11, 30))
        assertTrue(locked(now, after, sat)) // without the hold: locked again
        assertFalse(locked(now, after, sat, hold))
        // A wake check this morning ended it too, and that stays ended whatever the end becomes.
        val woke = at("2026-12-19", 7, 0)
        assertFalse(locked(now, after, sat, hold, wake = woke))
    }

    @Test fun anEditBeforeTheNightBeginsCountsTonight() {
        val before = Settings()
        assertFalse(NightEnd.mustHold(at("2026-12-18", 20, 0), before.start(sat)))
        // Edited at 8:00 pm: tonight ends by 6:30 am.
        assertFalse(locked(at("2026-12-19", 6, 30), before.copy(end = min(6, 30)), sat))
    }

    @Test fun holdSurvivesARestartAndIgnoresOtherNights() {
        val h = NightEnd.Hold(sat, at("2026-12-18", 22, 30), at("2026-12-19", 12, 0))
        assertEquals(h, NightEnd.Hold.decode(h.encode()))
        assertNull(NightEnd.Hold.decode(null))
        assertNull(NightEnd.Hold.decode("garbage"))
        assertNull(NightEnd.Hold.decode("2026-12-19,0,5"))
        val s = Settings(end = min(6, 30))
        // Kept for Saturday morning only; Sunday's night follows the settings.
        assertFalse(locked(at("2026-12-20", 8, 0), s, sat.plusDays(1), h))
    }

    // ---------------- the owner's own start for tonight ----------------

    @Test fun ownStartAtOrAfterTonightsEndIsRefused() {
        val end = at("2026-12-19", 6, 30)
        val now = at("2026-12-18", 20, 0)
        val (o, no) = NightShareCore.own(sat, at("2026-12-19", 7, 0), false, now, noon, min(7), end)
        assertNull(o)
        assertEquals(NightShareCore.OwnNo.AFTER_END, no)
        assertEquals(NightShareCore.OwnNo.AFTER_END, NightShareCore.own(sat, end, false, now, noon, min(6, 30), end).second)
        // 12:30 am is before 6:30 am that morning.
        val (ok, none) = NightShareCore.own(sat, at("2026-12-19", 0, 30), false, now, noon, min(0, 30), end)
        assertNotNull(ok)
        assertNull(none)
        // Back to the weekly plan is never refused for the end.
        assertNull(NightShareCore.own(sat, 0, false, now, noon, -1, end).second)
    }

    // ---------------- what the partner's phone sees ----------------

    @Test fun nightViewFromAnOlderPhoneHasNoEndTime() {
        val json = """{"ramp":[1380],"rampStart":"2026-12-01","week":0,"noAlarmUnlock":540}"""
        val v = JsonCfg.decodeFromString(NightView.serializer(), json)
        assertEquals(NightEnd.NOT_SET, v.end)
        val back = JsonCfg.decodeFromString(NightView.serializer(), JsonCfg.encodeToString(NightView.serializer(), v.copy(end = min(6, 30))))
        assertEquals(min(6, 30), back.end)
    }

    @Test fun backupKeepsTheEndTimeAsARoutineButNeverTheHold() {
        assertEquals(BackupSchema.Kind.ROUTINE, BackupSchema.kind(BackupSchema.STORE, "night_end_min"))
        assertNull(BackupSchema.kind(BackupSchema.STORE, "night_hold"))
    }

    @Test fun partnerRefusalForAStartAfterTheEndReadsPlainly() {
        assertEquals("it's at or after the time their Night Lock ends", CtlCore.reason(CtlCore.Why.AFTER_END))
        assertEquals("it's at or after the time your Night Lock ends", CtlCore.ownerReason(CtlCore.Why.AFTER_END))
    }
}
