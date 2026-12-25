package com.dedoom.app

import android.content.Context

/**
 * Sunday evening: one notification with this week for both partners ([WeekCore]): your wins, broken
 * rules and streak, and, when linked, the same counts from the partner's shared Activity. Checked on
 * the guard's minute beat; shown once a week. Discreet mode keeps it to the planner's plain line.
 */
object Weekly {
    private const val K_SHOWN = "week_summary_shown"

    fun maybe(c: Context) {
        val t = Night.now()
        if (!WeekCore.due(t, Db.str(c, K_SHOWN))) return
        Db.setStr(c, K_SHOWN, WeekCore.key(t))
        val now = Clock.ms()
        val day = Rules.activityDay(t)
        val mine = WeekCore.of(Sync.dayResults(c, 7), Rules.breaks(c), Store.events(c), day, now)
        val lines = mutableListOf("You: ${WeekCore.line(mine)} · ${Rules.streak(c)}-day streak.")
        // Build 67: the week's average sleep, from the nights worked out from phone use.
        Sleep.average(c, t.toLocalDate().minusDays(6), t.toLocalDate())?.let { (ms, n) ->
            lines += "Sleep: ${SleepCore.dur(ms)} a night on average ($n ${if (n == 1) "night" else "nights"})."
        }
        if (Link.paired(c)) {
            // Nothing about a partner whose phone hasn't been heard for a day: nobody knows how their week ended.
            Sync.partner(c)?.takeIf { WeekCore.current(Sync.lastSync(c), now) }?.let { w ->
                val theirs = WeekCore.of(w.days, w.breaks, w.logs.map { Event(it.at, it.type, it.detail) }, day, now)
                lines += "${Roles.PARTNER}: ${WeekCore.line(theirs)}."
            }
        }
        Notif.show(
            c, Notif.ID_WEEK, Notif.CH_QUIET, "📅 Your week", lines.joinToString("\n"),
            tap = Notif.openApp(c, LiveNow.Go.ACTIVITY),
            discreet = "Your weekly review is ready.",
        )
    }
}
