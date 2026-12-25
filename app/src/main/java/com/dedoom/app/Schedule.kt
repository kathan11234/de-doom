package com.dedoom.app

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * The Android side of the weekly schedule, the early wake check, Adjust today and the routines shared
 * with a partner (0.3.9). The rules for all of it are in ScheduleCore.kt.
 *
 * None of this changes an alarm or a lock. Alarms ring at the Routines times, the Night Lock follows
 * the bedtime plan, and workout and study are still due by bedtime. Two changes to the rules: a routine
 * excused in Adjust today is not judged that day (see [Excuses]), and days left out of the Workout
 * schedule are rest days (0.6.1, [workoutDays]).
 */
object Schedule {
    /** Bumped after every change, so screens redraw. */
    val version = mutableIntStateOf(0)

    private val listSer = ListSerializer(DayGroup.serializer())
    private fun key(r: RoutineId) = "sched_${r.key}"

    /** What was saved on the Schedule screen, or null when it was never edited there. */
    fun saved(c: Context, r: RoutineId): List<DayGroup>? = Db.getObj(c, key(r), listSer)?.let { SchedCore.normalize(it) }

    /** The schedule in use: as saved, or (never edited) the routine times this phone already has. */
    fun groups(c: Context, r: RoutineId): List<DayGroup> = saved(c, r) ?: fromRoutines(c, r)

    fun all(c: Context): Map<RoutineId, List<DayGroup>> = RoutineId.entries.associateWith { groups(c, it) }

    private const val K_DAYS_FROM = "workout_days_from"

    private fun workoutDaysNow(c: Context): List<Int> = groups(c, RoutineId.WORKOUT).flatMap { it.days }.distinct().sorted()

    /** Which days workouts are due, and from when each change counts ([RulesCore.workoutDue]). */
    fun workoutDays(c: Context): List<DaysFrom> =
        Db.getList(c, K_DAYS_FROM, DaysFrom.serializer()).ifEmpty { listOf(DaysFrom("", workoutDaysNow(c))) }

    /** Notes a change of the Workout days, from the Schedule screen, the partner or a restored backup. */
    fun noteWorkoutDays(c: Context) {
        val old = Db.getList(c, K_DAYS_FROM, DaysFrom.serializer())
        val next = RulesCore.workoutDays(old, Rules.activityDay(), workoutDaysNow(c))
        if (next != old) Db.setList(c, K_DAYS_FROM, DaysFrom.serializer(), next)
    }

    fun save(c: Context, r: RoutineId, groups: List<DayGroup>) {
        if (r == RoutineId.WORKOUT) noteWorkoutDays(c)
        Db.setObj(c, key(r), listSer, SchedCore.normalize(groups))
        if (r == RoutineId.WORKOUT) noteWorkoutDays(c)
        Controls.ownChange(c, CtlCore.Own.schedule(r.key))
        Store.log(c, "SCHEDULE", "${r.title} schedule: ${SchedCore.summary(groups(c, r))}")
        version.intValue++
        if (r.key in shared(c)) Sync.changed(c)
    }

    /** When [r] happens on [d]: the weekly time, or a one-off move for that day (partner controls). */
    fun occurrence(c: Context, r: RoutineId, d: LocalDate): Occurrence? =
        OnceCore.moved(SchedCore.occurrence(r, groups(c, r), d), runCatching { DayPlan.once(c, r, d) }.getOrNull(), d)

    /**
     * Until a routine is edited on the Schedule screen, it shows the times the phone already keeps:
     * Sleep from tonight's cutoff to the alarm (or, on days without one, to when the lock ends), School
     * on alarm days at the first lecture. Workout and Study have no saved time, so they start unscheduled.
     * Read fresh each time, so it follows the Routines and bedtime settings until edited.
     */
    fun fromRoutines(c: Context, r: RoutineId): List<DayGroup> = when (r) {
        RoutineId.SLEEP -> {
            val cutoff = Night.cutoffMin(c, Night.morningOf(Night.now()))
            val alarm = Store.alarmDays(c)
            val wake = Store.wakeMin(c)
            val free = Store.noAlarmUnlockMin(c)
            // A night starting on [start] ends the next morning (or the same one for a cutoff after midnight).
            val byEnd = (1..7).groupBy { start ->
                val morning = if (cutoff >= 12 * 60) start % 7 + 1 else start
                if (morning in alarm) wake else free
            }
            SchedCore.normalize(byEnd.map { (end, days) -> DayGroup(days, cutoff, end) })
        }
        RoutineId.SCHOOL ->
            if (College.configured(c) || Db.int(c, "college_min", -1) >= 0) {
                SchedCore.normalize(listOf(DayGroup(Store.alarmDays(c).toList(), College.startMin(c))))
            } else emptyList()
        RoutineId.WORKOUT, RoutineId.STUDY -> emptyList()
    }

    // ---------------- sharing with the partner ----------------

    /**
     * The routines this phone shares with the partner (their keys). Empty until the person turns one on
     * in its schedule: nothing new is ever shared without that. Not in the backup, so a restore never
     * turns sharing on.
     */
    fun shared(c: Context): Set<String> =
        Db.str(c, "share_routines").split(',').filter { RoutineId.of(it) != null }.toSet()

    fun setShared(c: Context, r: RoutineId, on: Boolean) {
        val now = shared(c).let { if (on) it + r.key else it - r.key }
        Db.setStr(c, "share_routines", RoutineId.entries.filter { it.key in now }.joinToString(",") { it.key })
        Store.log(c, "SHARE", if (on) "Sharing ${r.title} with ${Roles.PARTNER_MID}" else "Stopped sharing ${r.title}")
        version.intValue++
        Sync.changed(c)
    }

    // ---------------- completion times ----------------

    /** When [r] was first seen done on [d] (0: not done, or done before 0.3.9 kept the time). */
    fun doneAt(c: Context, r: RoutineId, d: LocalDate): Long = Db.long(c, "done_at_${r.key}_$d")

    /** [r]'s sessions on activity day [d] ([RoutineSpan]): first start, last finish, time spent. */
    fun span(c: Context, r: RoutineId, d: LocalDate): RoutineSpan? = RoutineSpan.parse(Db.str(c, "span_${r.key}_$d"))

    /** One more session of [r] on [d], from [start] to [end] (a session that makes no sense is left out). */
    fun noteSession(c: Context, r: RoutineId, d: LocalDate, start: Long, end: Long, counted: Long = end - start) {
        val next = RoutineSpan.add(span(c, r, d), start, end, counted) ?: return
        Db.setStr(c, "span_${r.key}_$d", next.encode())
    }

    /** Keeps the first time [r] counted as done on [d]. Called where workouts and study are counted. */
    fun noteDone(c: Context, r: RoutineId, d: LocalDate) {
        if (doneAt(c, r, d) == 0L) Db.setLong(c, "done_at_${r.key}_$d", Clock.ms())
    }
}

// ============================== early wake check ==============================

/**
 * "I'm awake", on alarm mornings (others have "Woke up early", [Night.wakeEarly]): one tap before the scheduled wake time (Sleep's end) records when you got up. Only a
 * record: no steps, no confirmation, and it changes no alarm, lock or schedule (the wake check after
 * the alarm still works as before). Once per morning.
 */
object EarlyWake {
    private fun key(morning: LocalDate) = "woke_$morning"

    fun loggedAt(c: Context, morning: LocalDate): Long = Db.long(c, key(morning))

    fun wakeOn(c: Context, morning: LocalDate): LocalDateTime? = SchedCore.wakeOn(Schedule.groups(c, RoutineId.SLEEP), morning)

    /** What the row on Home shows now. */
    sealed interface Row {
        data class Open(val morning: LocalDate, val wake: LocalDateTime) : Row
        data class Logged(val at: Long) : Row
        /** A morning without an alarm, from 4:00 am, Night Lock on: "Woke up early" ends it. */
        data object Release : Row
    }

    fun row(c: Context, now: LocalDateTime = Night.now()): Row? {
        val today = now.toLocalDate()
        if (now.hour < 12) {
            // Said until noon, and only until the real wake check is done.
            val done = Store.wakeDoneAt(c, today)
            if (done != null) return if (Store.wokeEarly(c, today)) Row.Logged(done) else null
            if (Night.earlyNo(c, now) == null) return Row.Release
            loggedAt(c, today).takeIf { it > 0 }?.let { return Row.Logged(it) }
        }
        // A wake time just after midnight opens the evening before.
        for (m in listOf(today, today.plusDays(1))) {
            if (loggedAt(c, m) > 0 || !Night.isAlarmDay(c, m)) continue
            val w = wakeOn(c, m) ?: continue
            if (SchedCore.earlyWakeOpen(w, now)) return Row.Open(m, w)
        }
        return null
    }

    /** Records the tap; false when it no longer counts (already logged, or the wake time has passed). */
    fun log(c: Context, morning: LocalDate, at: Long = Clock.ms()): Boolean {
        if (loggedAt(c, morning) > 0 || !Night.isAlarmDay(c, morning)) return false
        val w = wakeOn(c, morning) ?: return false
        if (!SchedCore.earlyWakeOpen(w, Night.fromMillis(at))) return false
        Db.setLong(c, key(morning), at)
        Store.log(c, "WOKE_UP", "Woke up at ${Night.fmtTime(at)}")
        Schedule.version.intValue++
        if (RoutineId.SLEEP.key in Schedule.shared(c)) Sync.changed(c)
        return true
    }
}

// ============================== Adjust today ==============================

/** Why today is adjusted. Its label is logged with the excuse, so the partner sees it in their Activity (Dec 2026). */
enum class ExcuseReason(val label: String) { SICK("Sick"), OUT("Out"), OTHER("Other") }

@Serializable
data class DayExcuse(val reason: String, val routines: List<String>, val at: Long)

/**
 * Adjust today: the chosen routines are excused for one day: today, or until 5 am either the coming
 * morning's day or the one ending ([RulesCore.excuseDays]). An excused routine is not judged that day ([JudgeCore]): no break, so no
 * missed-routine penalty, and it is not counted as done. Sleep covers this morning's wake check.
 * Earlier days are never changed, a break already recorded stays, and tomorrow follows the schedule.
 * Alarms, the Night Lock, app locks and private tasks are untouched. Undoing an excuse puts what is
 * still ahead back under the normal rules; a routine whose time has passed stays excused. The reason is
 * logged, so a linked partner reads it in Activity ([LogShareCore]); their status list shows "Excused"
 * only for a routine shared with them.
 */
object Excuses {
    private fun key(d: LocalDate) = "excuse_$d"

    fun day(): LocalDate = Rules.activityDay()

    fun get(c: Context, d: LocalDate): DayExcuse? = Db.getObj(c, key(d), DayExcuse.serializer())

    fun routines(c: Context, d: LocalDate): Set<RoutineId> = get(c, d)?.routines?.mapNotNull { RoutineId.of(it) }?.toSet().orEmpty()

    fun excused(c: Context, r: RoutineId, d: LocalDate): Boolean = r in routines(c, d)

    /** Finished well on [d]: nothing is left to excuse, and it stays shown as done. */
    fun done(c: Context, r: RoutineId, d: LocalDate = day()): Boolean = when (r) {
        RoutineId.WORKOUT -> Workout.done(c, d)
        RoutineId.STUDY -> Study.done(c, d)
        RoutineId.SCHOOL -> College.status(c, d) == College.Status.ON_TIME
        RoutineId.SLEEP -> Night.wakeStatus(c, d) == Night.Wake.ON_TIME
    }

    /** Already counted as missed today: an excuse can't take that back, so it isn't offered. */
    fun counted(c: Context, r: RoutineId, d: LocalDate = day()): Boolean = Rules.counted(c, JudgeCore.ruleOf(r), d)

    /** Excused on [d] and past their time: taking the excuse back would record them as missed at once. */
    fun locked(c: Context, d: LocalDate): Set<RoutineId> =
        routines(c, d).let { r -> if (r.isEmpty()) r else r intersect runCatching { Rules.wouldBreak(c, d) }.getOrDefault(emptySet()) }

    /** Sets [d]'s excused routines ([routines] empty: none). Ones already counted are left out, [locked] ones stay. */
    fun setToday(c: Context, reason: ExcuseReason, routines: Collection<RoutineId>, d: LocalDate = day()) {
        val old = get(c, d)
        val before = routines(c, d)
        val stay = locked(c, d)
        val keep = RoutineId.entries.filter { it in stay || it in routines && (it in before || !counted(c, it, d)) }
        if (keep.isEmpty()) Db.setObj(c, key(d), DayExcuse.serializer(), null)
        else Db.setObj(c, key(d), DayExcuse.serializer(), DayExcuse(reason.name, keep.map { it.key }, Clock.ms()))
        // Every excuse is logged with its reason; the log goes to the partner's Activity (LogShareCore),
        // so excuses have no limit but are never hidden.
        val added = keep.filter { it !in before }
        val removed = before.filter { it !in keep }
        val reasonChanged = added.isEmpty() && keep.isNotEmpty() && reasonOf(old) != reason
        if (added.isNotEmpty()) Store.log(c, "EXCUSED", "${reason.label}: " + added.joinToString(", ") { it.title } + " · " + (if (Night.now().hour < 5) CtlCore.dayShort(d) else "today") + " only")
        else if (reasonChanged) Store.log(c, "EXCUSED", "Reason now ${reason.label}: " + keep.joinToString(", ") { it.title })
        if (removed.isNotEmpty()) Store.log(c, "EXCUSE_OFF", removed.joinToString(", ") { it.title } + " · normal rules again")
        Schedule.version.intValue++
        runCatching { College.dayChanged(c) }
        // An undone excuse is judged by the normal rules straight away.
        if (removed.isNotEmpty()) runCatching { Rules.evaluate(c) }
        if (added.isNotEmpty() || removed.isNotEmpty() || reasonChanged) Sync.changed(c)
    }

    fun reasonOf(e: DayExcuse?): ExcuseReason = ExcuseReason.entries.firstOrNull { it.name == e?.reason } ?: ExcuseReason.SICK
}

// ============================== what the partner sees ==============================

object SharedRoutines {
    /** Days sent: two weeks back (as the day results are) and the coming week. */
    private const val BACK = 13L
    private const val AHEAD = 6L

    /**
     * Each shared routine on each day it applies, as [SharedRoutine]s. Only routines turned on in
     * [Schedule.shared]; never a reason, a private task or app use. Missed only where this phone's own
     * rules judged it missed after its window closed.
     */
    fun build(c: Context): List<SharedRoutine> {
        val shared = Schedule.shared(c).mapNotNull { RoutineId.of(it) }
        if (shared.isEmpty()) return emptyList()
        val today = Rules.activityDay()
        val install = Store.installDay(c)
        val out = mutableListOf<SharedRoutine>()
        var d = maxOf(install, today.minusDays(BACK))
        while (!d.isAfter(today.plusDays(AHEAD))) {
            for (r in shared) runCatching { entry(c, r, d, install) }.getOrNull()?.let { out += it }
            d = d.plusDays(1)
        }
        return out
    }

    private fun mins(t: LocalDateTime?) = t?.let { it.hour * 60 + it.minute } ?: -1

    private fun entry(c: Context, r: RoutineId, d: LocalDate, install: LocalDate): SharedRoutine? {
        val now = Night.now()
        val occ = Schedule.occurrence(c, r, d)
        // Sleep is excused by the day of its morning (that day's wake check).
        val excuseDay = if (r == RoutineId.SLEEP) (occ?.end?.toLocalDate() ?: d.plusDays(1)) else d
        val excused = Excuses.excused(c, r, excuseDay) || r in DayPlan.skipped(c, excuseDay) || Rules.sickOn(c, excuseDay)
        fun make(s: SharedStatus, at: Long, start: Int, end: Int, due: Boolean = false, startAt: LocalDateTime? = null) =
            SharedRoutine(
                d.toString(), r.key, s.key, if (s == SharedStatus.DONE) at else 0, start, end, due,
                startIn = startAt?.let { (it.toLocalDate().toEpochDay() - d.toEpochDay()).toInt().coerceIn(0, 2) } ?: 0,
            ).let { base ->
                // Done Workout or Study: its session times, when this phone recorded them (build 51 on).
                // Study's minutes are the ones each session credited; a workout's, the sessions' sum.
                if (s != SharedStatus.DONE || (r != RoutineId.WORKOUT && r != RoutineId.STUDY)) return@let base
                val sp = Schedule.span(c, r, d) ?: return@let base
                // The minutes of the sessions inside this span only, so time and length always match (a
                // session from before build 51, or one left out of the span, isn't in either).
                base.copy(startAt = sp.start, endAt = sp.end, activeMin = (sp.activeMs / 60_000L).toInt())
            }
        return when (r) {
            RoutineId.WORKOUT -> {
                val deadline = Rules.deadline(c, d)
                val done = !d.isAfter(now.toLocalDate()) && Workout.done(c, d)
                val due = Rules.isWorkoutDay(c, d)
                // A rest day: nothing to say, unless a workout was done or planned for it all the same.
                if (!due && !done && occ == null) return null
                val closed = !now.isBefore(deadline)
                val s = ShareCore.status(done, excused, ruleMissed = due && d.isAfter(install) && !done, windowClosed = closed)
                if (occ != null) make(s, Schedule.doneAt(c, r, d), mins(occ.start), mins(occ.end), startAt = occ.start)
                else make(s, Schedule.doneAt(c, r, d), mins(deadline), -1, due = true, startAt = deadline)
            }
            RoutineId.STUDY -> {
                val studyDay = Rules.isStudyDay(c, d)
                if (!studyDay && occ == null) return null
                val deadline = Rules.deadline(c, d)
                val done = !d.isAfter(now.toLocalDate()) && Study.done(c, d)
                val closed = !now.isBefore(deadline)
                val s = ShareCore.status(done, excused, ruleMissed = studyDay && d.isAfter(install) && !done, windowClosed = closed)
                if (occ != null) make(s, Schedule.doneAt(c, r, d), mins(occ.start), mins(occ.end), startAt = occ.start)
                else make(s, Schedule.doneAt(c, r, d), mins(deadline), -1, due = true, startAt = deadline)
            }
            RoutineId.SCHOOL -> {
                val checkIn = College.configured(c) && Night.isAlarmDay(c, d)
                if (!checkIn && occ == null) return null
                val inAt = College.checkInAt(c, d)
                val closeAt = when {
                    checkIn -> Night.fromMillis(College.dueMs(c, d) + Plan.CHECK_IN_WINDOW_MS)
                    else -> occ!!.end ?: occ.start
                }
                // A late check-in is still a check-in (its time shows); no check-in is never "missed".
                val s = ShareCore.status(inAt > 0, excused || College.holiday(c, d), ruleMissed = false, windowClosed = !now.isBefore(closeAt))
                make(s, inAt, if (occ != null) mins(occ.start) else College.startMin(c), mins(occ?.end), startAt = occ?.start)
            }
            RoutineId.SLEEP -> {
                occ ?: return null
                val morning = occ.end?.toLocalDate() ?: d.plusDays(1)
                // Build 67: the night worked out from phone use counts as woken too, and its times go with it.
                val rec = Sleep.get(c, morning)
                val woke = listOf(EarlyWake.loggedAt(c, morning), Store.wakeDoneAt(c, morning) ?: 0L, rec?.woke ?: 0L).filter { it > 0 }.minOrNull() ?: 0L
                val missed = !morning.isAfter(now.toLocalDate()) && Night.wakeStatus(c, morning) == Night.Wake.MISSED
                val closeAt = (occ.end ?: occ.start.plusHours(9)).plusHours(2)
                val s = ShareCore.status(woke > 0, excused, ruleMissed = missed, windowClosed = !now.isBefore(closeAt))
                make(s, woke, mins(occ.start), mins(occ.end), startAt = occ.start).let { base ->
                    if (rec == null || s != SharedStatus.DONE) base
                    else base.copy(startAt = rec.asleep, endAt = rec.woke, activeMin = (rec.sleptMs / 60_000L).toInt())
                }
            }
        }
    }
}
