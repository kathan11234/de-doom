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

    // ---------------- a break inside a session (StudyBreak.kt) ----------------

    private const val K_PAUSED = "study_paused_at"
    private const val K_LEFT = "study_left"
    private const val K_BREAK = "study_break_until"
    private const val K_BEGAN = "study_began"

    /** The session is on hold: on its break, or after it, until resumed. */
    fun pause(c: Context): StudyBreak? {
        val at = Db.long(c, K_PAUSED)
        return if (at > 0 && startedAt(c) > 0) StudyBreak(at, Db.long(c, K_LEFT), Db.long(c, K_BREAK)) else null
    }

    fun paused(c: Context) = pause(c) != null
    /** The break is still running. */
    fun onBreak(c: Context) = paused(c) && Deadline.active(c, K_BREAK, Db.long(c, K_BREAK))

    /** Five minutes off: the session stops counting and its lock opens. After it, it waits for [resume]. */
    fun takeBreak(c: Context) {
        if (!active(c) || paused(c)) return
        val b = StudyBreak.begin(Clock.ms(), until(c)) ?: return
        Db.setLong(c, K_LEFT, b.left)
        Deadline.set(c, K_BREAK, b.until)
        Db.setLong(c, K_PAUSED, b.at)
        Deadline.set(c, "study_until", 0)
        // The same alarm that ends a session now ends the break.
        Scheduler.studyEnd(c, b.until)
        Notif.cancel(c, Notif.ID_STUDY)
        Store.log(c, "STUDY_BREAK", "5 min, ${Night.fmtWait(b.left)} left to study")
        changed(c)
    }

    /** Back to the session, during the break or any time after it. */
    fun resume(c: Context) {
        val b = pause(c) ?: return
        val now = Clock.ms()
        val (start, end) = b.resume(startedAt(c), now)
        Db.setLong(c, "study_start", start)
        Deadline.set(c, "study_until", end)
        clearPause(c)
        Scheduler.studyEnd(c, end)
        Notif.cancel(c, Notif.ID_STUDY)
        Store.log(c, "STUDY_RESUME", "Until ${Night.fmtTime(end)}")
        changed(c)
    }

    private fun clearPause(c: Context) {
        Db.setLong(c, K_PAUSED, 0)
        Db.setLong(c, K_LEFT, 0)
        Deadline.set(c, K_BREAK, 0)
    }

    private fun changed(c: Context) {
        Enforcer.apply(c)
        LiveNow.refresh(c)
        Needs.version.intValue++
        Sync.changed(c)
    }

    /** The 5-minute break after a finished pomodoro while another is still needed today (0: none). */
    fun breakUntil(c: Context) = Db.long(c, "pomo_break_until")

    fun minutes(c: Context, d: LocalDate) = Db.int(c, "study_min_$d")
    fun pomos(c: Context, d: LocalDate) = Db.int(c, "study_pomo_$d")
    fun done(c: Context, d: LocalDate) = minutes(c, d) >= goalFor(c, d) || pomos(c, d) >= POMOS_NEEDED

    /** [pomodoro]: 25 minutes (2 make a day); otherwise a focus block of [lengthMin]. */
    fun start(c: Context, pomodoro: Boolean, lengthMin: Int = FOCUS_MIN) {
        if (active(c) || paused(c)) return
        val now = Clock.ms()
        val len = if (pomodoro) POMO_MIN else lengthMin
        Db.setLong(c, "study_start", now)
        Db.setLong(c, K_BEGAN, now)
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
        // On a break nothing counts: the session ends where it was left.
        val rest = pause(c)
        val now = rest?.at ?: Clock.ms()
        val end = rest?.let { it.at + it.left } ?: until(c)
        val finished = now >= end
        val day = runCatching { LocalDate.parse(Db.str(c, "study_day")) }.getOrDefault(Rules.activityDay())
        val planned = ((end - start) / 60_000L).toInt() - added(c)
        val mins = if (finished) planned else ((now - start) / 60_000L).toInt().coerceAtMost(planned)
        Db.setInt(c, "study_min_$day", minutes(c, day) + mins.coerceAtLeast(0))
        // Its start and finish, for a partner Study is shared with (only a session that counted minutes).
        if (mins > 0) Schedule.noteSession(c, RoutineId.STUDY, day, Db.long(c, K_BEGAN).takeIf { it in 1..start } ?: start, minOf(now, end), counted = mins * 60_000L)
        if (finished && kind(c) == "pomo") {
            Db.setInt(c, "study_pomo_$day", pomos(c, day) + 1)
            // Another one still needed today: a break, shown as a live countdown (LiveNow).
            if (pomos(c, day) < POMOS_NEEDED) Db.setLong(c, "pomo_break_until", now + LiveNow.BREAK_MS)
        }
        if (done(c, day)) Schedule.noteDone(c, RoutineId.STUDY, day)
        Db.setLong(c, "study_start", 0)
        Db.setLong(c, K_BEGAN, 0)
        Deadline.set(c, "study_until", 0)
        clearPause(c)
        if (!finished) runCatching { Scheduler.cancelStudyEnd(c) }
        Notif.cancel(c, Notif.ID_STUDY)
        Store.log(c, if (finished) "STUDY_DONE" else "STUDY_STOP", "$mins min" + if (finished && kind(c) == "pomo") " · pomodoro" else "")
        if (finished) {
            Notif.show(
                c, Notif.ID_STUDY_NOTE, Notif.CH_REMIND, "✅ Study session done",
                "Today: ${minutes(c, day)} min" + pomos(c, day).let { if (it > 0) " · $it pomodoro${if (it == 1) "" else "s"}" else "" },
                tap = Notif.openApp(c, LiveNow.Go.STUDY),
                discreet = "Focus session done.",
            )
        }
        changed(c)
    }

    /** Ends a session whose time is up, says when a break is over, and ends one left paused past its day. */
    fun finishIfDue(c: Context) {
        if (startedAt(c) <= 0 || active(c)) return
        val b = pause(c)
        if (b == null) { stop(c); return }
        if (onBreak(c)) return
        val day = runCatching { LocalDate.parse(Db.str(c, "study_day")) }.getOrDefault(Rules.activityDay())
        if (StudyBreak.expired(Clock.ms(), breakOver = true, dayEnd = Night.millis(day.plusDays(1).atTime(5, 0)))) {
            stop(c)
            Notif.show(
                c, Notif.ID_STUDY, Notif.CH_REMIND, "📚 Study session ended",
                "It was still paused at 5:00 am, when its day ends. ${minutes(c, day)} min counted.",
                tap = Notif.openApp(c),
                discreet = "Focus session ended.",
            )
            return
        }
        if (b.until == 0L) return // said already
        Deadline.set(c, K_BREAK, 0)
        Notif.show(
            c, Notif.ID_STUDY_NOTE, Notif.CH_REMIND, "☕ Break over",
            "Study is still paused with ${Night.fmtWait(b.left)} to go. Resume whenever you're ready.",
            tap = Notif.openApp(c, LiveNow.Go.STUDY),
            discreet = "Break over.",
            // The list already has "Study is paused" under Needs you.
            needs = setOf("☕ Break over"),
            request = Needs.STUDY,
        )
        LiveNow.refresh(c)
        Needs.version.intValue++
    }

    fun summary(c: Context, d: LocalDate): String {
        val m = minutes(c, d)
        val p = pomos(c, d)
        return "$m of ${goalFor(c, d)} min" + if (p > 0) " · $p/$POMOS_NEEDED pomodoros" else ""
    }
}
