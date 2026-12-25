package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class GuardCoreTest {
    private val yt = "com.google.android.youtube"
    private val home = "com.home"
    private val free = GuardCore.Phone(screenOn = true, locked = false, call = false, ringing = false)
    private val ignore = setOf(yt, home, "com.keyboard")
    private fun win(p: String, active: Boolean = true, pip: Boolean = false) = GuardCore.Win(p, active, pip)

    // ---------------- K1: the lock screen gets out of the way ----------------

    @Test fun callsAlarmsAndThePhonesOwnLockScreenComeFirst() {
        val at = listOf(win(home))
        assertFalse(GuardCore.away(free, 60_000, at, ignore))
        // At once, also in the first moment after a block.
        assertTrue(GuardCore.away(free.copy(screenOn = false), 0, at, ignore))
        assertTrue(GuardCore.away(free.copy(locked = true), 0, at, ignore))
        assertTrue(GuardCore.away(free.copy(call = true), 0, at, ignore))
        assertTrue(GuardCore.away(free.copy(ringing = true), 0, at, ignore))
    }

    @Test fun anotherAppClosesItButTheLockedAppAndHomeDoNot() {
        assertTrue(GuardCore.away(free, 5_000, listOf(win("com.clock")), ignore))
        assertFalse(GuardCore.away(free, 5_000, listOf(win(home), win(yt, active = false)), ignore))
        assertFalse(GuardCore.away(free, 5_000, listOf(win("com.keyboard")), ignore))
        // Still closing right after the block, or only a small floating video: stays.
        assertFalse(GuardCore.away(free, 500, listOf(win("com.permission")), ignore))
        assertFalse(GuardCore.away(free, 5_000, listOf(win("com.video", pip = true)), ignore))
    }

    // ---------------- K5: the lock changed while its screen was up ----------------

    @Test fun aChangedLockIsNoticed() {
        val night = Verdict(LockMode.HARD, Why.NIGHT)
        assertTrue(GuardCore.sameLock(night, night))
        assertFalse(GuardCore.sameLock(Verdict(LockMode.HARD, Why.WINDOW, "until 3:00 pm"), night))
        assertFalse(GuardCore.sameLock(night.copy(why = Why.WINDOW, note = "until 3:00 pm"), night.copy(why = Why.WINDOW, note = "until 1:00 pm")))
        val study = Verdict(LockMode.HARD, Why.STUDY)
        assertTrue(GuardCore.sameLock(study, study.copy(note = LockCopy.STUDY_ADDED)))
    }

    // ---------------- K9: a floating video is blocked once ----------------

    @Test fun aFloatingVideoIsBlockedOnce() {
        assertEquals(setOf(yt), GuardCore.newPips(setOf(yt), emptySet()))
        assertEquals(emptySet<String>(), GuardCore.newPips(setOf(yt), setOf(yt)))
        // Gone, then floating again: a new try.
        assertEquals(setOf(yt), GuardCore.newPips(setOf(yt), GuardCore.newPips(emptySet(), setOf(yt))))
        assertEquals("com.chat", GuardCore.front(listOf(win(yt, pip = true), win("com.chat", active = false))))
        assertNull(GuardCore.front(listOf(win(yt, pip = true))))
    }

    // ---------------- K6: time on screen ----------------

    /** Adds up looks at the given seconds; false: the display is off or the phone locked. */
    private fun counted(vararg looks: Pair<Double, Boolean>): Int {
        var last = 0L
        var sum = 0
        for ((sec, on) in looks) ScreenTimeCore.step(last, 100_000 + (sec * 1000).toLong(), on).let { last = it.last; sum += it.addSec }
        return sum
    }

    @Test fun onlyTimeInUseCounts() {
        assertEquals(45, counted(0.0 to true, 15.0 to true, 30.0 to true, 45.0 to true))
        // Off from 15 s to 75 s, looked at in between: nothing for that minute, nor for the first look after it.
        assertEquals(30, counted(0.0 to true, 15.0 to true, 30.0 to false, 75.0 to false, 80.0 to true, 95.0 to true))
        // The guard didn't run for ten minutes: nothing is known, nothing is added.
        assertEquals(15, counted(0.0 to true, 600.0 to true, 615.0 to true))
    }

    @Test fun manyShortLooksLoseNoTime() {
        val looks = (0..100).map { it * 0.6 to true }.toTypedArray()
        assertEquals(60, counted(*looks))
    }

    // ---------------- decision 6 (K4): loosening at night ----------------

    @Test fun onlyLooserRulesAreNoted() {
        assertTrue(LoosenCore.looser(LockMode.HARD, LockMode.SOFT))
        assertTrue(LoosenCore.looser(LockMode.SOFT, LockMode.OFF))
        assertFalse(LoosenCore.looser(LockMode.OFF, LockMode.HARD))
        assertFalse(LoosenCore.looser(LockMode.SOFT, LockMode.SOFT))
        assertEquals("YouTube set to Always open during the Night Lock", LoosenCore.appLine("YouTube", LockMode.OFF))
        assertEquals("youtube.com removed from Blocked websites during the Night Lock", LoosenCore.siteLine("youtube.com", LockMode.HARD, LockMode.OFF))
        assertEquals("youtube.com set to Quick Peek allowed during the Night Lock", LoosenCore.siteLine("youtube.com", LockMode.HARD, LockMode.SOFT))
        assertNull(LoosenCore.siteLine("youtube.com", LockMode.OFF, LockMode.HARD))
        assertEquals(EventKinds.View.ACTIVITY, EventKinds.view(LoosenCore.TYPE))
    }

    // ---------------- K2: only what can be done this morning is promised ----------------

    @Test fun theLockScreenNamesTheRealWayOut() {
        assertEquals("Opens again after your wake check, or by itself at 12:00 pm.", NightEndText.of("Opens again", "12:00 pm", alarmMorning = true, wakeDone = false, early = "4:00 am"))
        assertEquals("Opens again at 9:00 am, or earlier with “Woke up early” in de-doom from 4:00 am.", NightEndText.of("Opens again", "9:00 am", alarmMorning = false, wakeDone = false, early = "4:00 am"))
        assertEquals("Opens again at 3:30 am.", NightEndText.of("Opens again", "3:30 am", alarmMorning = false, wakeDone = false, early = null))
        // Turned on again after the wake check (or the wake-up) was done: neither can end it.
        assertEquals("Opens again at 9:00 am.", NightEndText.of("Opens again", "9:00 am", alarmMorning = true, wakeDone = true, early = "4:00 am"))
    }

    // ---------------- K20, K16, M6: rows on Protect ----------------

    @Test fun aRuleRowShowsItsLimitAndWindow() {
        assertEquals("Always open", RuleText.value(LockMode.OFF, null, usedUp = false, window = false))
        assertEquals("30 min a day", RuleText.value(LockMode.OFF, 30, usedUp = false, window = false))
        assertEquals("Locked at night · 30 min a day · Lock window", RuleText.value(LockMode.HARD, 30, usedUp = false, window = true))
        assertEquals("Quick Peek allowed · Limit used up", RuleText.value(LockMode.SOFT, 30, usedUp = true, window = false))
    }

    @Test fun aLongValueGoesUnderTheName() {
        val alarms = "My alarms".length
        val value = "6:20 am · in 19 h 56 m".length
        assertFalse(RuleText.stacked(412, 1f, 116, alarms, value))
        assertTrue(RuleText.stacked(360, 1f, 116, alarms, value))
        assertTrue(RuleText.stacked(412, 2f, 116, 4, 3))
        assertFalse(RuleText.stacked(360, 1f, 116, "Bedtime".length, "11:00 pm".length))
    }

    @Test fun afterMidnightIsStillTonight() {
        fun t(s: String) = LocalDateTime.parse("2026-12-$s")
        val now = t("25T13:12:00")
        assertEquals("11:30 pm", friendlyDayTime(t("25T23:30:00"), now))
        assertEquals("12:00 am tonight", friendlyDayTime(t("26T00:00:00"), now))
        assertEquals("4:59 am tonight", friendlyDayTime(t("26T04:59:00"), now))
        assertEquals("5:00 am tomorrow", friendlyDayTime(t("26T05:00:00"), now))
        // At 1 am the coming midnight is the next night.
        assertEquals("12:00 am tomorrow", friendlyDayTime(t("26T00:00:00"), t("25T01:00:00")))
    }
}
