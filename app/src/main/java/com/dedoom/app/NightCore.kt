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
     * How much earlier the night that ends on [morning], starting at [base], starts: the biggest "Bedtime earlier"
     * penalty meant for that night ([bedtimeNight]; at most 3 hours). One started before 0.6.1 names no night: it
     * counts when it is on at the earlier start itself, so it never moves a start that has already passed.
     */
    fun earlierMin(penalties: List<ActivePenalty>, base: Long, morning: LocalDate? = null): Int {
        var best = 0
        for (p in penalties) {
            if (p.option.type != PType.EARLIER_CUTOFF) continue
            val m = bedtimeMin(p.option)
            val on = if (p.night.isEmpty()) p.activeAt(base - m * 60_000L)
            else p.accepted && p.endedEarlyAt == 0L && p.night == morning?.toString()
            if (on) best = maxOf(best, m)
        }
        return best
    }

    fun bedtimeMin(o: PenaltyOption): Int = o.minutes.coerceIn(0, 180)

    /**
     * The one night (its morning) an "Earlier bedtime" of [min] minutes that goes on at [on] moves: the first from
     * [first] whose earlier start is still ahead. [base]: a night's usual start, or null for one it can't move (an
     * exam night).
     */
    fun bedtimeNight(on: Long, first: LocalDate, min: Int, base: (LocalDate) -> Long?): LocalDate? =
        (0L..14L).map { first.plusDays(it) }.firstOrNull { m -> base(m)?.let { it - min * 60_000L > on } == true }

    /** Whether a plan change at [now] would make tonight's routines late at once: due at [old] before, [new] has passed. */
    fun keepsDue(now: LocalDateTime, old: LocalDateTime, new: LocalDateTime): Boolean = now.isBefore(old) && !now.isBefore(new)

    /** A blocked call goes through when the same number was tried within [Calls.EMERGENCY_WINDOW_MS] ([last] 0: never). */
    fun emergencyCall(last: Long, now: Long): Boolean = last > 0 && now - last <= Calls.EMERGENCY_WINDOW_MS
}
