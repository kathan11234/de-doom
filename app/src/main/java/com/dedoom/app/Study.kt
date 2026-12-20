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

    private const val K_GOALS = "study_goal_from"
    private fun baseGoal(c: Context) = Db.int(c, "study_goal", FOCUS_MIN)
    private fun goalHist(c: Context) = Db.getList(c, K_GOALS, GoalFrom.serializer())

    /** Today's goal. */
    fun goalMin(c: Context) = goalFor(c, Rules.activityDay())

    /** The goal on [d] (build 61: a partner's change starts the next day). */
    fun goalFor(c: Context, d: LocalDate) = WorkoutCore.goalFor(baseGoal(c), goalHist(c), d)

    /** A goal starting later than today, if one is waiting. */
    fun nextGoal(c: Context): GoalFrom? = goalHist(c).filter { it.from > Rules.activityDay().toString() }.maxByOrNull { it.from }

    /** The owner's own change: from today. */
    fun setGoalMin(c: Context, v: Int) {
        val m = v.coerceIn(15, 600)
        Db.setInt(c, "study_goal", m)
        Db.setList(c, K_GOALS, GoalFrom.serializer(), WorkoutCore.addGoal(goalHist(c), Rules.activityDay(), m))
    }

    /** A partner's change: from [from] on, so it never counts an earlier day as done. */
    fun setGoalFrom(c: Context, from: LocalDate, v: Int) {
        Db.setList(c, K_GOALS, GoalFrom.serializer(), WorkoutCore.addGoal(goalHist(c), from, v.coerceIn(15, 600)))
    }

    /** Once a later goal has started, it becomes the saved one (so a backup holds it). */
    fun promote(c: Context) {
        val g = goalMin(c)
        if (g != baseGoal(c)) Db.setInt(c, "study_goal", g)
    }

    fun until(c: Context) = Db.long(c, "study_until")
    fun startedAt(c: Context) = Db.long(c, "study_start")
    fun kind(c: Context) = Db.str(c, "study_kind")
    fun added(c: Context) = Db.int(c, "study_added")
    fun active(c: Context) = Deadline.active(c, "study_until", until(c))
    /** The 5-minute break after a finished pomodoro while another is still needed today (0: none). */
    fun breakUntil(c: Context) = Db.long(c, "pomo_break_until")

    fun minutes(c: Context, d: LocalDate) = Db.int(c, "study_min_$d")
    fun pomos(c: Context, d: LocalDate) = Db.int(c, "study_pomo_$d")
    fun done(c: Context, d: LocalDate) = minutes(c, d) >= goalFor(c, d) || pomos(c, d) >= POMOS_NEEDED

    /** [pomodoro]: 25 minutes (2 make a day); otherwise a focus block of [lengthMin]. */
    fun start(c: Context, pomodoro: Boolean, lengthMin: Int = FOCUS_MIN) {
        if (active(c)) return
        val now = Clock.ms()
        val len = if (pomodoro) POMO_MIN else lengthMin
        Db.setLong(c, "study_start", now)
        Deadline.set(c, "study_until", now + len * 60_000L)
        Db.setStr(c, "study_kind", if (pomodoro) "pomo" else "focus")
        Db.setInt(c, "study_added", 0)
        Db.setStr(c, "study_day", Rules.activityDay().toString())
        Db.setLong(c, "pomo_break_until", 0)
        Scheduler.studyEnd(c, now + len * 60_000L)
        // A live countdown with progress (LiveNow.kt), kept current by the guard's beat.
        LiveNow.refresh(c)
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
        Deadline.set(c, "study_until", until(c) + ADD_MIN * 60_000L)
        Db.setInt(c, "study_added", added(c) + ADD_MIN)
        Scheduler.studyEnd(c, until(c))
        LiveNow.refresh(c)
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
        if (finished && kind(c) == "pomo") {
            Db.setInt(c, "study_pomo_$day", pomos(c, day) + 1)
            // Another one still needed today: a break, shown as a live countdown (LiveNow).
            if (pomos(c, day) < POMOS_NEEDED) Db.setLong(c, "pomo_break_until", now + LiveNow.BREAK_MS)
        }
        if (done(c, day)) Schedule.noteDone(c, RoutineId.STUDY, day)
        Db.setLong(c, "study_start", 0)
        Deadline.set(c, "study_until", 0)
        if (!finished) runCatching { Scheduler.cancelStudyEnd(c) }
        Notif.cancel(c, Notif.ID_STUDY)
        Store.log(c, if (finished) "STUDY_DONE" else "STUDY_STOP", "$mins min" + if (finished && kind(c) == "pomo") " · pomodoro" else "")
        if (finished) {
            Notif.show(
                c, Notif.ID_STUDY, Notif.CH_REMIND, "✅ Study session done",
                "Today: ${minutes(c, day)} min" + if (pomos(c, day) > 0) " · ${pomos(c, day)} pomodoro(s)" else "",
                tap = Notif.openApp(c),
                discreet = "Focus session done.",
            )
        }
        Enforcer.apply(c)
        LiveNow.refresh(c)
        Sync.changed(c)
    }

    fun finishIfDue(c: Context) {
        if (startedAt(c) > 0 && !active(c)) stop(c)
    }

    fun summary(c: Context, d: LocalDate): String {
        val m = minutes(c, d)
        val p = pomos(c, d)
        return "$m of ${goalFor(c, d)} min" + if (p > 0) " · $p/$POMOS_NEEDED pomodoros" else ""
    }
}
