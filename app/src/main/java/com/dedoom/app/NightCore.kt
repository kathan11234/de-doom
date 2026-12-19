package com.dedoom.app

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The night's maths without a phone (Night.kt, Penalties.kt and Calls.kt call these), unit-tested in
 * NightCoreTest: which week of the cutoff ramp a night is in, the wake check's window and deadline, the
 * "Bedtime earlier" penalty, and the twice-in-3-minutes emergency call.
 */
object NightCore {
    /** The ramp week of night [morning] (the night before it): whole weeks since [rampStart], within [size]. */
    fun rampWeek(morning: LocalDate, rampStart: LocalDate, size: Int): Int {
        val days = morning.minusDays(1).toEpochDay() - rampStart.toEpochDay()
        val week = if (days < 0) 0 else (days / 7).toInt()
        return week.coerceIn(0, (size - 1).coerceAtLeast(0))
    }

    /** [Night.WAKE_WINDOW_MS] after the alarm was stopped ([stopAt]), or after it gave up ringing. */
    fun wakeDeadline(alarmAt: Long, stopAt: Long?): Long = (stopAt ?: (alarmAt + Night.RING_MAX_MS)) + Night.WAKE_WINDOW_MS

    /** The morning's wake check window: from 4 am (or an earlier alarm at [wakeMin]) until noon. */
    fun wakeCheckOpen(t: LocalDateTime, wakeMin: Int): Boolean {
        val mins = t.hour * 60 + t.minute
        return t.hour < 12 && mins >= minOf(Night.EARLIEST_CHECK_MIN, wakeMin)
    }

    /**
     * How much earlier the night starting at [base] starts: the biggest "Bedtime earlier" penalty that is
     * on at [base] or at the earlier start itself (at most 3 hours).
     */
    fun earlierMin(penalties: List<ActivePenalty>, base: Long): Int {
        var best = 0
        for (p in penalties) {
            if (p.option.type != PType.EARLIER_CUTOFF) continue
            val m = p.option.minutes.coerceIn(0, 180)
            if (p.activeAt(base) || p.activeAt(base - m * 60_000L)) best = maxOf(best, m)
        }
        return best
    }

    /** A blocked call goes through when the same number was tried within [Calls.EMERGENCY_WINDOW_MS] ([last] 0: never). */
    fun emergencyCall(last: Long, now: Long): Boolean = last > 0 && now - last <= Calls.EMERGENCY_WINDOW_MS
}
