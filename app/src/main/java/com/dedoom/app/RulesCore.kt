package com.dedoom.app

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The parts of [Rules] that need no phone: deadlines, pauses, streaks and rewards. Rules.kt reads the
 * stored data and passes it in; everything here is plain data in, answer out, so it can be unit tested.
 */
object RulesCore {
    /**
     * When day [d]'s workout and study are due: the usual Night Lock start ([normal]), or the later of that and
     * an approved exam night's cutoff ([examCutoffMin], minutes after midnight; noon or later means that evening).
     */
    fun deadline(d: LocalDate, normal: LocalDateTime, examCutoffMin: Int?): LocalDateTime {
        val exam = examCutoffMin?.takeIf { it >= 0 } ?: return normal
        return maxOf(normal, startAt(d.plusDays(1), exam))
    }

    /** Night [morning] starting at [min] minutes past midnight: noon or later is the evening before. */
    fun startAt(morning: LocalDate, min: Int): LocalDateTime =
        (if (min >= 12 * 60) morning.minusDays(1) else morning).atStartOfDay().plusMinutes(min.toLong())

    /** Whether any of [spans] pauses [routineKey] at some time in [from, to). An open pause has to = 0. */
    fun pausedIn(spans: List<PauseSpan>, routineKey: String, from: Long, to: Long): Boolean =
        spans.any { it.routine == routineKey && it.from < to && (it.to == 0L || it.to > from) }

    /** A day with no break that still counts (cancelled and skipped ones don't). */
    fun clean(d: LocalDate, all: List<Break>): Boolean =
        all.none { it.day == d.toString() && stands(it) }

    fun stands(b: Break): Boolean = b.status != BStatus.CANCELLED && b.status != BStatus.SKIPPED

    /** Free sick days already taken in [d]'s month. */
    fun sickUsedInMonth(requests: List<Request>, d: LocalDate): Int {
        val ym = d.toString().take(7)
        return requests.count { it.kind == RKind.SICK && it.day.startsWith(ym) && it.status == RStatus.AUTO }
    }

    /**
     * Days in a row with no broken rule, counting back from [last] (the newest finished day) to [install].
     * A [paused] day neither counts nor breaks the streak. Stops after 400 counted days.
     */
    fun streak(last: LocalDate, install: LocalDate, paused: (LocalDate) -> Boolean, clean: (LocalDate) -> Boolean): Int {
        var d = last
        var n = 0
        while (!d.isBefore(install) && n < 400) {
            if (!paused(d)) {
                if (!clean(d)) break
                n++
            }
            d = d.minusDays(1)
        }
        return n
    }

    /** What reaching streak [s] earns: a bonus hour every 7 days, a skip pass every 14. */
    data class Reward(val bonusHour: Boolean, val skipPass: Boolean)

    /** The reward for moving from [last] to [s], or null when the streak didn't grow. */
    fun reward(s: Int, last: Int): Reward? {
        if (s <= last) return null
        return Reward(bonusHour = s > 0 && s % 7 == 0, skipPass = s > 0 && s % 14 == 0)
    }
}
