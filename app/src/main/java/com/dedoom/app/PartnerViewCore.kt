package com.dedoom.app

import java.time.LocalDate

/**
 * How much the partner's last update still says (Partner › Right now, Today, Recent days). Plain Kotlin,
 * unit-tested in PartnerViewCoreTest. Old data must never read as current.
 */
object PartnerViewCore {
    /** A partner's or relay's clock may run this far ahead of this phone's; further, the time says nothing. */
    const val AHEAD_MS = 5 * 60_000L

    /** [current]: may be called "Right now". [today]: from this activity day (days turn at 5:00 am), may be called "Today". */
    data class Age(val current: Boolean, val today: Boolean)

    /** [last]: when the update was made (0: unknown); [dayOf]: the activity day of a time. */
    fun age(last: Long, now: Long, dayOf: (Long) -> LocalDate): Age {
        if (last <= 0 || last - now > AHEAD_MS) return Age(current = false, today = false)
        return Age(!AppTimeView.stale(last, now), dayOf(minOf(last, now)) == dayOf(now))
    }

    /** What a past day's workout was: done (with what), still open today, or not done. [lastDay]: the last update's activity day. */
    fun workoutWord(d: DayResult, today: LocalDate, lastDay: LocalDate?): String = when {
        d.workout == RulesCore.REST -> "Rest day"
        d.workout.startsWith("done") -> "Done" + d.workout.removePrefix("done").let { if (it.isNotBlank()) " ·" + it.removePrefix(" ·") else "" }
        d.day == today.toString() -> "Pending"
        // The last update came before that day was over: how it ended isn't known here.
        lastDay != null && d.day >= lastDay.toString() -> "Open at last update"
        else -> "Not done"
    }
}
