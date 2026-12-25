package com.dedoom.app

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.temporal.IsoFields

/**
 * The weekly summary (Sunday evening, for both partners): wins, broken rules, excuses and emergency
 * unlocks over the last 7 days, counted from the Activity events. Plain Kotlin, unit-tested in WeekCoreTest.
 */
object WeekCore {
    /** Things done: the wake check on time, study, a workout, the fitness test, arriving at college. */
    val WINS = setOf("WAKE_ON_TIME", "STUDY_DONE", "WORKOUT", "FITNESS", "COLLEGE_IN")
    const val HOUR = 19

    data class Week(val wins: Int, val broken: Int, val excused: Int, val unlocks: Int)

    /** The week ending at [to]: events in (to − 7 days, to]. */
    fun of(events: List<Event>, to: Long): Week {
        val from = to - 7 * 86_400_000L
        val w = events.filter { it.at in (from + 1)..to }
        return Week(
            wins = w.count { it.type in WINS },
            broken = w.count { it.type == "BREAK" },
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
