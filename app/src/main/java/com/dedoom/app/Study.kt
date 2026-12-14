package com.dedoom.app

import android.content.Context
import java.time.LocalDate

/**
 * Study sessions. While one runs, every restricted app and game is locked (no quick passes).
 * Each try to open one adds 2 minutes. The app can't see that you really study: your partner
 * sees the minutes, not the work.
 */
object Study {
    const val FOCUS_MIN = 60
    const val POMO_MIN = 25
    const val POMOS_NEEDED = 2
    const val ADD_MIN = 2

    fun goalMin(c: Context) = Db.int(c, "study_goal", FOCUS_MIN)
    fun setGoalMin(c: Context, v: Int) = Db.setInt(c, "study_goal", v.coerceIn(15, 600))

    fun until(c: Context) = Db.long(c, "study_until")
    fun startedAt(c: Context) = Db.long(c, "study_start")
    fun kind(c: Context) = Db.str(c, "study_kind")
    fun added(c: Context) = Db.int(c, "study_added")
    fun active(c: Context) = Clock.ms() < until(c)

    fun minutes(c: Context, d: LocalDate) = Db.int(c, "study_min_$d")
    fun pomos(c: Context, d: LocalDate) = Db.int(c, "study_pomo_$d")
    fun done(c: Context, d: LocalDate) = minutes(c, d) >= goalMin(c) || pomos(c, d) >= POMOS_NEEDED

    /** [pomodoro]: 25 minutes (2 make a day); otherwise a focus block of [lengthMin]. */
    fun start(c: Context, pomodoro: Boolean, lengthMin: Int = FOCUS_MIN) {
        if (active(c)) return
        val now = Clock.ms()
        val len = if (pomodoro) POMO_MIN else lengthMin
        Db.setLong(c, "study_start", now)
        Db.setLong(c, "study_until", now + len * 60_000L)
        Db.setStr(c, "study_kind", if (pomodoro) "pomo" else "focus")
        Db.setInt(c, "study_added", 0)
        Db.setStr(c, "study_day", Rules.activityDay().toString())
        Scheduler.studyEnd(c, now + len * 60_000L)
        Notif.show(
            c, Notif.ID_STUDY, Notif.CH_REMIND, "📚 Studying",
            "Distractions are locked until ${Night.fmtTime(now + len * 60_000L)}.", tap = Notif.openApp(c), ongoing = true,
        )
        Store.log(c, "STUDY_START", if (pomodoro) "Pomodoro ($POMO_MIN min)" else "Focus ($len min)")
        Sync.changed(c)
    }

    /** A locked app was tried during a session: 2 more minutes. */
    fun addPenaltyMinutes(c: Context) {
        if (!active(c)) return
        val last = Db.long(c, "study_add_at")
        val now = Clock.ms()
        if (now - last < 10_000) return
        Db.setLong(c, "study_add_at", now)
        Db.setLong(c, "study_until", until(c) + ADD_MIN * 60_000L)
        Db.setInt(c, "study_added", added(c) + ADD_MIN)
        Scheduler.studyEnd(c, until(c))
    }

    /** Ends a session. Minutes count either way; a pomodoro only counts if it was finished. */
    fun stop(c: Context) {
        val start = startedAt(c)
        if (start == 0L) return
        val now = Clock.ms()
        val end = until(c)
        val finished = now >= end
        val day = runCatching { LocalDate.parse(Db.str(c, "study_day")) }.getOrDefault(Rules.activityDay())
        val planned = ((end - start) / 60_000L).toInt() - added(c)
        val mins = if (finished) planned else ((now - start) / 60_000L).toInt().coerceAtMost(planned)
        Db.setInt(c, "study_min_$day", minutes(c, day) + mins.coerceAtLeast(0))
        // Its start and finish, for a partner Study is shared with (only a session that counted minutes).
        if (mins > 0) Schedule.noteSession(c, RoutineId.STUDY, day, start, minOf(now, end), counted = mins * 60_000L)
        if (finished && kind(c) == "pomo") Db.setInt(c, "study_pomo_$day", pomos(c, day) + 1)
        if (done(c, day)) Schedule.noteDone(c, RoutineId.STUDY, day)
        Db.setLong(c, "study_start", 0)
        Db.setLong(c, "study_until", 0)
        if (!finished) runCatching { Scheduler.cancelStudyEnd(c) }
        Notif.cancel(c, Notif.ID_STUDY)
        Store.log(c, if (finished) "STUDY_DONE" else "STUDY_STOP", "$mins min" + if (finished && kind(c) == "pomo") " · pomodoro" else "")
        if (finished) {
            Notif.show(
                c, Notif.ID_STUDY, Notif.CH_REMIND, "✅ Study session done",
                "Today: ${minutes(c, day)} min" + if (pomos(c, day) > 0) " · ${pomos(c, day)} pomodoro(s)" else "",
                tap = Notif.openApp(c),
            )
        }
        Enforcer.apply(c)
        Sync.changed(c)
    }

    fun finishIfDue(c: Context) {
        if (startedAt(c) > 0 && Clock.ms() >= until(c)) stop(c)
    }

    fun summary(c: Context, d: LocalDate): String {
        val m = minutes(c, d)
        val p = pomos(c, d)
        return "$m of ${goalMin(c)} min" + if (p > 0) " · $p/$POMOS_NEEDED pomodoros" else ""
    }
}
