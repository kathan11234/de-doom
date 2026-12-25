package com.dedoom.app

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.IsoFields

/**
 * The weekly summary (Sunday evening, for both partners): wins, broken rules, excuses and emergency
 * unlocks over the last 7 days. Wins and broken rules come from the day results and breaks the phones already
 * send each other, excuses and unlocks from the Activity events. Plain Kotlin, unit-tested in WeekCoreTest.
 */
object WeekCore {
    /** The partner's results are only told while they are at most this old. */
    const val CURRENT_MS = 86_400_000L
    const val HOUR = 19

    data class Week(val wins: Int, val broken: Int, val excused: Int, val unlocks: Int)

    /** One for each routine done that day: the wake check on time, college on time, workout, study ([DayResult]'s words). */
    fun wins(d: DayResult): Int = listOf(
        d.wake == "on time",
        d.college == "arrived",
        d.workout.startsWith("done") && !d.workout.endsWith("nothing yet"), // an empty plan is nothing done
        d.study.endsWith("✓"),
    ).count { it }

    /** Whether results heard at [last] still say something about the week ending [now]. */
    fun current(last: Long, now: Long): Boolean = last > 0 && now - last <= CURRENT_MS

    /** The 7 days up to [day], and the events in (to − 7 days, to]. Only broken rules that still stand count. */
    fun of(days: List<DayResult>, breaks: List<Break>, events: List<Event>, day: LocalDate, to: Long): Week {
        val week = (0L..6L).map { day.minusDays(it) }
        val from = to - 7 * 86_400_000L
        val w = events.filter { it.at in (from + 1)..to }
        return Week(
            wins = days.filter { r -> week.any { it.toString() == r.day } }.sumOf { wins(it) },
            broken = week.sumOf { d -> breaks.count { it.day == d.toString() && RulesCore.stands(it) } },
            excused = w.count { it.type == "EXCUSED" },
            unlocks = w.count { it.type == "UNLOCK" },
        )
    }

    private fun n(k: Int, one: String, many: String = one + "s") = "$k ${if (k == 1) one else many}"

    /** "12 wins · 1 rule broken · 2 excuses": excuses and unlocks only when there were any. */
    fun line(w: Week): String = listOfNotNull(
        n(w.wins, "win"),
        if (w.broken == 0) "no rules broken" else "${n(w.broken, "rule")} broken",
        if (w.excused > 0) n(w.excused, "excuse") else null,
        if (w.unlocks > 0) n(w.unlocks, "emergency unlock") else null,
    ).joinToString(" · ")

    /** The week's key ("2026-W51"), so the summary shows once a week. */
    fun key(t: LocalDateTime): String = "${t.get(IsoFields.WEEK_BASED_YEAR)}-W${t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}"

    /** Sunday from [HOUR] on, and not yet shown this week ([lastKey]). */
    fun due(t: LocalDateTime, lastKey: String): Boolean =
        t.dayOfWeek == DayOfWeek.SUNDAY && t.hour >= HOUR && key(t) != lastKey
}
