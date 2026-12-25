package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepCoreTest {
    // Minutes from 10:00 pm on the night before the morning.
    private val base = 1_000_000_000_000L
    private fun at(h: Int, m: Int = 0): Long {
        // 22:00 is 0; hours after midnight are 24+.
        val hh = if (h < 12) h + 24 else h
        return base + ((hh - 22) * 60L + m) * 60_000L
    }
    private fun use(h1: Int, m1: Int, h2: Int, m2: Int) = UseSpan(at(h1, m1), at(h2, m2))
    private val start = at(22)
    private val morning = at(4)
    private fun night(vararg u: UseSpan, now: Long = at(11)) = SleepCore.night(u.toList(), "2026-12-24", start, morning, now)

    @Test fun theUsersExample() {
        // Lock at 10 pm, used apps that aren't locked until 11:30, then nothing until 7:00 am.
        val r = night(use(22, 0, 22, 40), use(22, 45, 23, 30), use(7, 0, 7, 10))!!
        assertEquals(at(23, 30), r.asleep)
        assertEquals(at(7), r.woke)
        assertEquals(7 * 3600_000L + 30 * 60_000L, r.sleptMs)
        assertEquals(emptyList<UseSpan>(), r.ups)
    }

    @Test fun aQuickCheckAt3amDoesNotRestartTheCount() {
        val r = night(use(22, 50, 23, 30), use(3, 0, 3, 2), use(7, 0, 7, 5))!!
        assertEquals(at(23, 30), r.asleep)
        assertEquals(at(7), r.woke)
        assertEquals(7 * 3600_000L + 28 * 60_000L, r.sleptMs)
        assertEquals(listOf(use(3, 0, 3, 2)), r.ups)
        assertEquals("up once at 3:00 (2 m)", SleepCore.upsText(r) { ms -> "%d:%02d".format(((ms - base) / 60_000L / 60 + 22) % 24, (ms - base) / 60_000L % 60) })
    }

    @Test fun wokenByHandWhileThePhoneWasInUseSinceBeforeFour() {
        // Unlocked at 3:50, "Woke up early" at 4:01, put away at 4:30, next unlock at 7:00.
        val r = SleepCore.night(listOf(use(22, 0, 23, 0), use(3, 50, 4, 30), use(7, 0, 7, 5)), "2026-12-24", start, morning, at(8), awakeAt = at(4, 1))!!
        assertEquals(at(4, 1), r.woke)
        assertEquals(at(23), r.asleep)
        assertEquals(4 * 3600_000L + 50 * 60_000L, r.sleptMs)
        // The wake check on the lock screen, no unlock yet; an earlier unlock still wins; before the morning it counts for nothing.
        assertEquals(at(6, 22), SleepCore.night(listOf(use(22, 0, 23, 0)), "2026-12-24", start, morning, at(7), awakeAt = at(6, 22))!!.woke)
        assertEquals(at(5), SleepCore.night(listOf(use(5, 0, 5, 5)), "2026-12-24", start, morning, at(7), awakeAt = at(6, 22))!!.woke)
        assertNull(SleepCore.night(listOf(use(22, 0, 23, 0)), "2026-12-24", start, morning, at(3), awakeAt = at(3)))
    }

    @Test fun noUseAtAllCountsFromTheNightLock() {
        val r = night(use(6, 45, 6, 50))!!
        assertEquals(start, r.asleep)
        assertEquals(at(6, 45), r.woke)
    }

    @Test fun usesBeforeTheMorningAreWakeUpsAndTheFirstMorningUnlockIsWaking() {
        // 3:55 to 4:05 started before 4 am: a wake-up. 4:30 is the first unlock of the morning.
        val r = night(use(22, 30, 23, 10), use(3, 55, 4, 5), use(4, 30, 4, 31))!!
        assertEquals(at(23, 10), r.asleep)
        assertEquals(at(4, 30), r.woke)
        assertEquals(listOf(use(3, 55, 4, 5)), r.ups)
    }

    @Test fun anHourUntouchedRightAfterTheLockStartCountsAsAsleep() {
        // The agreed rule: an hour without an unlock is asleep, so a later use is a wake-up, even before bed.
        val r = night(use(23, 0, 23, 10), use(7, 0, 7, 1))!!
        assertEquals(start, r.asleep)
        assertEquals(listOf(use(23, 0, 23, 10)), r.ups)
    }

    @Test fun stillAsleepOrNoMorningUnlockYet() {
        assertNull(night(use(23, 0, 23, 10), now = at(5)))
        assertNull(night(use(23, 0, 23, 10), use(3, 0, 3, 2)))
    }

    @Test fun phoneUsedAllNightIsNoSleep() {
        // Never 60 minutes without an unlock.
        val uses = (0 until 9).map { i -> UseSpan(at(22) + i * 50 * 60_000L, at(22) + (i * 50 + 20) * 60_000L) }
        assertNull(SleepCore.night(uses + use(7, 0, 7, 1), "2026-12-24", start, morning, at(11)))
    }

    @Test fun aUseRunningAtTheNightLockStartIsCut() {
        val r = night(UseSpan(at(21, 30), at(22, 30)), use(7, 0, 7, 1))!!
        assertEquals(at(22, 30), r.asleep)
    }

    @Test fun overlappingUsesJoin() {
        assertEquals(listOf(use(23, 0, 23, 30)), SleepCore.normalize(listOf(use(23, 10, 23, 30), use(23, 0, 23, 15)), start, at(11)))
    }

    @Test fun recordingUnlocksAndScreenOff() {
        val (l1, open) = SleepCore.unlocked(emptyList(), 0, at(23))
        assertEquals(emptyList<UseSpan>(), l1)
        val l2 = SleepCore.screenOff(l1, open, at(23, 20))
        assertEquals(listOf(use(23, 0, 23, 20)), l2)
        // A missed screen-off: the old use ends where it began, never across the night.
        val (l3, _) = SleepCore.unlocked(l2, at(23, 30), at(7))
        assertEquals(listOf(use(23, 0, 23, 20), use(23, 30, 23, 30)), l3)
        // Screen off with nothing open changes nothing.
        assertEquals(l2, SleepCore.screenOff(l2, 0, at(23, 40)))
        // Older than 8 days drops out.
        assertEquals(emptyList<UseSpan>(), SleepCore.trim(l2, at(23, 20) + SleepCore.KEEP_MS + 1))
    }

    @Test fun backupKeepsPastNightsButNeverTheUnlockTimes() {
        for (k in listOf("sleep_2026-12-24", "auto_steps_2026-12-24", "auto_jog_2026-12-24", "auto_done_2026-12-24"))
            assertEquals(k, BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.DB, k))
        for (k in listOf("use_spans", "use_open", "step_state")) assertNull(k, BackupSchema.kind(BackupSchema.DB, k))
    }

    @Test fun durations() {
        assertEquals("7 h 28 m", SleepCore.dur(7 * 3600_000L + 28 * 60_000L))
        assertEquals("45 m", SleepCore.dur(45 * 60_000L))
        assertEquals("8 h", SleepCore.dur(8 * 3600_000L))
    }
}
