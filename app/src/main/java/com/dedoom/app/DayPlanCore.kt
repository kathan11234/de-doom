package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * The plain rules (no Android, unit-tested in DayPlanCoreTest) behind what partner controls can change:
 * de-doom alarms of one's own ([UserAlarm]), one-off changes to a single day's routine ([RoutineOnce]: move,
 * swap or skip, never the weekly plan), daily app limits and lock windows that use the existing Protect locks
 * ([AppLimit], [LockWindow]), pausing study or school ([PauseSpan]), and a workout plan or study goal that
 * starts on a later day ([PlanFrom], [GoalFrom]) so a change can never count today's routine as done.
 */

// ============================== de-doom alarms ==============================

/**
 * An alarm of one's own: one time ([date]) or repeating on [days] (1 = Monday … 7 = Sunday). Separate from the
 * morning wake alarm and the wake check: stopping it starts no wake check. It rings only while the Alarms
 * switch is on.
 */
@Serializable
data class UserAlarm(
    val id: String,
    /** Minutes after midnight. */
    val min: Int,
    val days: List<Int> = emptyList(),
    /** One-time alarms: the day (yyyy-MM-dd). */
    val date: String = "",
    val label: String = "",
    val on: Boolean = true,
    /** Who set it last: [ByWho]. */
    val by: String = "",
    val setAt: Long = 0,
)

object ByWho {
    const val SELF = "self"
    const val PARTNER = "partner"
}

object UserAlarmCore {
    const val MAX = 12
    const val MAX_LABEL = 40
    private val ID = Regex("[A-Za-z0-9]{6,40}")

    fun repeating(a: UserAlarm) = a.days.isNotEmpty()

    fun valid(a: UserAlarm): Boolean =
        ID.matches(a.id) && a.min in 0 until 24 * 60 && a.label.length <= MAX_LABEL &&
            a.days.all { it in 1..7 } && a.days.toSet().size == a.days.size &&
            (a.days.isNotEmpty() || CtlCore.parseDay(a.date) != null)

    /** The next time [a] rings after [now], or null (off, or a one-time alarm in the past). */
    fun next(a: UserAlarm, now: LocalDateTime): LocalDateTime? {
        if (!a.on) return null
        if (a.days.isEmpty()) {
            val d = CtlCore.parseDay(a.date) ?: return null
            val t = d.atStartOfDay().plusMinutes(a.min.toLong())
            return t.takeIf { it.isAfter(now) }
        }
        for (i in 0..7) {
            val d = now.toLocalDate().plusDays(i.toLong())
            if (d.dayOfWeek.value !in a.days) continue
            val t = d.atStartOfDay().plusMinutes(a.min.toLong())
            if (t.isAfter(now)) return t
        }
        return null
    }

    /** The soonest ring of all [list] after [now]. */
    fun nextOfAll(list: List<UserAlarm>, now: LocalDateTime): Pair<UserAlarm, LocalDateTime>? =
        list.mapNotNull { a -> next(a, now)?.let { a to it } }.minByOrNull { it.second }

    /** "7:00 am · Mon–Fri", "7:00 am · Sat 19 Dec". */
    fun text(a: UserAlarm, today: LocalDate): String =
        SchedCore.fmt(a.min) + " · " + if (a.days.isNotEmpty()) SchedCore.daysText(a.days) else (CtlCore.parseDay(a.date)?.let { CtlCore.dayText(it, today) } ?: "Once")

    /** The one-time date for a new alarm at [min]: today if still ahead, else tomorrow. */
    fun onceDate(min: Int, now: LocalDateTime): LocalDate =
        if (now.toLocalDate().atStartOfDay().plusMinutes(min.toLong()).isAfter(now)) now.toLocalDate() else now.toLocalDate().plusDays(1)

    /** The list after putting [a] (replacing the one with its id). Null when full. */
    fun put(list: List<UserAlarm>, a: UserAlarm): List<UserAlarm>? {
        val rest = list.filter { it.id != a.id }
        if (rest.size >= MAX) return null
        return (rest + a).sortedWith(compareBy({ it.min }, { it.id }))
    }

    /** A one-time alarm that already rang is turned off (it stays in the list until deleted). */
    fun afterRing(list: List<UserAlarm>, id: String): List<UserAlarm> =
        list.map { if (it.id == id && it.days.isEmpty()) it.copy(on = false) else it }

    /** One-time alarms more than [LATE_MIN] past their time (the phone was off) won't ring any more: turned off. */
    fun expire(list: List<UserAlarm>, now: LocalDateTime): List<UserAlarm> = list.map { a ->
        val at = if (a.on && a.days.isEmpty()) CtlCore.parseDay(a.date)?.atStartOfDay()?.plusMinutes(a.min.toLong()) else null
        if (at != null && at.plusMinutes(LATE_MIN).isBefore(now)) a.copy(on = false) else a
    }

    /** An alarm delivered later than this doesn't ring. */
    const val LATE_MIN = 10L

    /** The wake alarm if [a] takes it over: its time, and its repeat days if it has any. */
    fun wakeFrom(a: UserAlarm, wake: Wake) = Wake(a.min, if (a.days.isNotEmpty()) a.days.toSet() else wake.days)

    /** Why a time can't be the wake alarm's. */
    enum class WakeNo(val text: String) {
        EVENING("The wake alarm has to be before 12:00 pm: the wake check can only be done in the morning."),
        NIGHT("While Night Lock is on, the wake alarm can't be set before 4:00 am."),
    }

    /** Whether the wake alarm can go from [old] to [new]; [locked]: the Night Lock is on (an early alarm would open its check). */
    fun wakeNo(old: Wake, new: Wake, locked: Boolean): WakeNo? = when {
        new.min >= 12 * 60 -> WakeNo.EVENING
        locked && new.min < Night.EARLIEST_CHECK_MIN && new.min != old.min -> WakeNo.NIGHT
        else -> null
    }

    /** What moving the wake alarm to [new] takes away, as a question, or null when no alarm day is lost. */
    fun daysLost(old: Wake, new: Wake): String? =
        if ((old.days - new.days).isEmpty()) null
        else "Wake check, study and college move from ${SchedCore.daysText(old.days)} to ${SchedCore.daysText(new.days).let { if (new.days.size == 1) "$it only" else it }}."

    /** "7 h 12 m", "45 m", "under a minute": how long until [at]. Seconds round up, so 6:19:30 to 6:20 is 1 m. */
    fun ringsIn(now: LocalDateTime, at: LocalDateTime): String {
        val sec = java.time.Duration.between(now, at).seconds
        if (sec < 60) return "under a minute"
        val min = (sec + 59) / 60
        val h = min / 60
        val m = min % 60
        return when {
            h == 0L -> "$m m"
            m == 0L -> "$h h"
            else -> "$h h $m m"
        }
    }

    /** The morning wake alarm (the one with the 60-step wake check after it): its time and alarm days. */
    data class Wake(val min: Int, val days: Set<Int>)

    /**
     * "60 steps after" moves to the alarm [id] (build 67, one alarm list): that alarm's time (and its repeat days,
     * if it has any) become the wake alarm and it leaves the list. The old wake time stays in the list as an
     * ordinary alarm, turned off, so nothing rings twice and nothing is lost. Null if [id] isn't in [list].
     */
    fun moveWake(list: List<UserAlarm>, wake: Wake, id: String, newId: String, now: LocalDateTime): Pair<Wake, List<UserAlarm>>? {
        val a = list.firstOrNull { it.id == id } ?: return null
        val next = wakeFrom(a, wake)
        val old = UserAlarm(
            newId, wake.min, wake.days.sorted(),
            date = if (wake.days.isEmpty()) onceDate(wake.min, now).toString() else "",
            on = false, by = ByWho.SELF,
        )
        val rest = list.filter { it.id != id }
        return next to (rest + old).sortedWith(compareBy({ it.min }, { it.id }))
    }
}

// ============================== one-off changes to one day ==============================

/**
 * One day's change to one routine, never the weekly plan: [CtlCore.Once.MOVE] its time to [min],
 * [CtlCore.Once.SWAP] the workout for [item], or [CtlCore.Once.SKIP] it (not judged that day, so no break
 * and no penalty, and never counted as done). [day] is the activity day.
 */
@Serializable
data class RoutineOnce(
    val day: String,
    val routine: String,
    val kind: String,
    val min: Int = -1,
    val item: WItem? = null,
    val by: String = "",
    val reason: String = "",
    val setAt: Long = 0,
)

object OnceCore {
    /** How far ahead a one-off change may be made (days after today). */
    const val AHEAD = 6L

    fun valid(o: RoutineOnce, today: LocalDate): Boolean {
        val d = CtlCore.parseDay(o.day) ?: return false
        if (d.isBefore(today) || d.isAfter(today.plusDays(AHEAD))) return false
        val r = RoutineId.of(o.routine) ?: return false
        return when (o.kind) {
            CtlCore.Once.MOVE -> o.min in 0 until 24 * 60
            CtlCore.Once.SWAP -> r == RoutineId.WORKOUT && o.item != null && WorkoutCore.validItem(o.item)
            CtlCore.Once.SKIP -> true
            else -> false
        }
    }

    /** The change for [routine] on [day], if any (the newest wins). */
    fun find(list: List<RoutineOnce>, routine: RoutineId, day: LocalDate): RoutineOnce? =
        list.lastOrNull { it.routine == routine.key && it.day == day.toString() }

    /** The list after [o]: one change per routine and day; changes older than two weeks drop off. */
    fun put(list: List<RoutineOnce>, o: RoutineOnce, today: LocalDate): List<RoutineOnce> =
        (list.filter { !(it.routine == o.routine && it.day == o.day) } + o)
            .filter { CtlCore.parseDay(it.day)?.isBefore(today.minusDays(14)) == false }

    fun remove(list: List<RoutineOnce>, routine: String, day: String): List<RoutineOnce> =
        list.filter { !(it.routine == routine && it.day == day) }

    /** Routines skipped on [day]. */
    fun skipped(list: List<RoutineOnce>, day: LocalDate): Set<RoutineId> =
        list.filter { it.day == day.toString() && it.kind == CtlCore.Once.SKIP }.mapNotNull { RoutineId.of(it.routine) }.toSet()

    /** [occ] with a moved start (the same length), or as it was. */
    fun moved(occ: Occurrence?, o: RoutineOnce?, day: LocalDate): Occurrence? {
        if (o == null || o.kind != CtlCore.Once.MOVE || o.min < 0) return occ
        val r = RoutineId.of(o.routine) ?: return occ
        val start = day.atStartOfDay().plusMinutes(o.min.toLong())
        val len = occ?.end?.let { java.time.Duration.between(occ.start, it) }
        return Occurrence(r, start, len?.let { start.plus(it) })
    }
}

// ============================== app limits and lock windows ==============================

/** A daily limit of one's own (not a penalty): [min] minutes a day, counted and enforced as penalty limits are. */
@Serializable
data class AppLimit(val pkg: String, val label: String = "", val min: Int, val by: String = "", val setAt: Long = 0)

/**
 * A weekly lock window: [apps] are locked (as at night, without quick passes) on [days] from [start] to [end]
 * (minutes after midnight; an end at or before the start runs into the next day).
 */
@Serializable
data class LockWindow(
    val id: String,
    val apps: List<AppMode>,
    val days: List<Int>,
    val start: Int,
    val end: Int,
    val by: String = "",
    val setAt: Long = 0,
)

object LimitCore {
    const val MIN = 5
    const val MAX = 600
    const val MAX_LIMITS = 40
    private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    fun validPkg(p: String) = p.length <= 200 && PKG.matches(p)

    fun valid(l: AppLimit) = validPkg(l.pkg) && l.min in MIN..MAX && l.label.length <= 80

    fun put(list: List<AppLimit>, l: AppLimit): List<AppLimit>? {
        val rest = list.filter { it.pkg != l.pkg }
        if (rest.size >= MAX_LIMITS) return null
        return (rest + l).sortedBy { it.label.lowercase() }
    }
}

object WindowCore {
    const val MAX_WINDOWS = 12
    const val MAX_APPS = 40
    private val ID = Regex("[A-Za-z0-9]{6,40}")

    fun valid(w: LockWindow): Boolean =
        ID.matches(w.id) && w.apps.isNotEmpty() && w.apps.size <= MAX_APPS && w.apps.all { LimitCore.validPkg(it.pkg) } &&
            w.days.isNotEmpty() && w.days.all { it in 1..7 } && w.days.toSet().size == w.days.size &&
            w.start in 0 until 24 * 60 && w.end in 0 until 24 * 60 && w.start != w.end

    private fun overnight(w: LockWindow) = w.end <= w.start

    /** Whether [w] locks at [t]. An overnight window belongs to the day it starts on. */
    fun active(w: LockWindow, t: LocalDateTime): Boolean {
        val m = t.hour * 60 + t.minute
        val dow = t.dayOfWeek.value
        if (!overnight(w)) return dow in w.days && m >= w.start && m < w.end
        if (dow in w.days && m >= w.start) return true
        val yesterday = if (dow == 1) 7 else dow - 1
        return yesterday in w.days && m < w.end
    }

    /** When the window running at [t] ends. */
    fun endsAt(w: LocalDateTime, win: LockWindow): LocalDateTime {
        val m = w.hour * 60 + w.minute
        val day = if (overnight(win) && m >= win.start) w.toLocalDate().plusDays(1) else w.toLocalDate()
        return day.atStartOfDay().plusMinutes(win.end.toLong())
    }

    /**
     * When the lock windows running for [pkg] at [t] let go: the latest end, a window that overlaps or follows
     * directly included (looked at for a week). Null when none is running.
     */
    fun lockedUntil(list: List<LockWindow>, pkg: String, t: LocalDateTime): LocalDateTime? {
        val mine = list.filter { covers(it, pkg) }
        var end: LocalDateTime? = null
        var at = t
        while (at.isBefore(t.plusDays(7))) {
            at = mine.filter { active(it, at) }.maxOfOrNull { endsAt(at, it) } ?: break
            end = at
        }
        return end
    }

    /** When [w] next starts after [t] (a start exactly at [t] has already happened), or null if it never does. */
    fun nextStart(w: LockWindow, t: LocalDateTime): LocalDateTime? {
        for (i in 0..7) {
            val day = t.toLocalDate().plusDays(i.toLong())
            if (day.dayOfWeek.value !in w.days) continue
            val s = day.atStartOfDay().plusMinutes(w.start.toLong())
            if (s.isAfter(t)) return s
        }
        return null
    }

    fun covers(w: LockWindow, pkg: String) = w.apps.any { it.pkg == pkg }

    /** "Instagram, YouTube". */
    fun appsText(w: LockWindow): String = LockShareCore.names(w.apps.map { it.label.ifBlank { it.pkg.substringAfterLast('.') } })

    /** "Instagram, YouTube · Mon–Fri 9:00 am–1:00 pm". */
    fun text(w: LockWindow): String =
        appsText(w) + " · " + SchedCore.daysText(w.days) + " " + SchedCore.timeText(w.start, w.end)

    fun put(list: List<LockWindow>, w: LockWindow): List<LockWindow>? {
        val rest = list.filter { it.id != w.id }
        if (rest.size >= MAX_WINDOWS) return null
        return (rest + w).sortedWith(compareBy({ it.start }, { it.id }))
    }
}

// ============================== pausing study or school ==============================

/** Study or school paused from [from] until [to] (0: still paused). While paused it isn't judged. */
@Serializable
data class PauseSpan(val routine: String, val from: Long, val to: Long = 0, val by: String = "")

object PauseCore {
    val PAUSABLE = setOf(RoutineId.STUDY.key, RoutineId.SCHOOL.key)

    fun open(spans: List<PauseSpan>, routine: RoutineId): PauseSpan? = spans.lastOrNull { it.routine == routine.key && it.to == 0L }

    fun pausedAt(spans: List<PauseSpan>, routine: RoutineId, t: Long): Boolean =
        spans.any { it.routine == routine.key && t >= it.from && (it.to == 0L || t < it.to) }

    fun pause(spans: List<PauseSpan>, routine: RoutineId, now: Long, by: String): List<PauseSpan> =
        if (open(spans, routine) != null) spans else (spans + PauseSpan(routine.key, now, 0, by)).takeLast(40)

    fun resume(spans: List<PauseSpan>, routine: RoutineId, now: Long): List<PauseSpan> =
        spans.map { if (it.routine == routine.key && it.to == 0L) it.copy(to = maxOf(now, it.from + 1)) else it }
}

// ============================== workout plan and study goal by day ==============================

/** A workout plan from day [from] on. */
@Serializable
data class PlanFrom(val from: String, val plan: WorkoutPlan)

/** A study goal (minutes a day) from day [from] on. */
@Serializable
data class GoalFrom(val from: String, val min: Int)

object WorkoutCore {
    const val MAX_ITEMS = 6
    const val MAX_SETS = 10

    fun validItem(i: WItem): Boolean = i.ramp.isNotEmpty() && i.ramp.size <= 12 && i.ramp.all { it in 1..20_000 } && i.sets in 1..MAX_SETS &&
        i.stretch.size <= 12

    fun validPlan(p: WorkoutPlan): Boolean = p.items.isNotEmpty() && p.items.size <= MAX_ITEMS && p.items.all { validItem(it) } &&
        p.items.map { it.type }.toSet().size == p.items.size

    /** The plan for [day]: the newest of [hist] that has started by then, else [base]. */
    fun planFor(base: WorkoutPlan, hist: List<PlanFrom>, day: LocalDate): WorkoutPlan =
        hist.filter { CtlCore.parseDay(it.from)?.isAfter(day) == false }.maxByOrNull { it.from }?.plan ?: base

    /** The plan list after a change from [from] on: later ones it replaces go. */
    fun addPlan(hist: List<PlanFrom>, from: LocalDate, plan: WorkoutPlan): List<PlanFrom> =
        (hist.filter { it.from < from.toString() } + PlanFrom(from.toString(), plan)).takeLast(6)

    fun goalFor(base: Int, hist: List<GoalFrom>, day: LocalDate): Int =
        hist.filter { CtlCore.parseDay(it.from)?.isAfter(day) == false }.maxByOrNull { it.from }?.min ?: base

    fun addGoal(hist: List<GoalFrom>, from: LocalDate, min: Int): List<GoalFrom> =
        (hist.filter { it.from < from.toString() } + GoalFrom(from.toString(), min)).takeLast(6)

    /** One set's amount in week [week] (the ramp's last value repeats). */
    fun amount(i: WItem, week: Int): Int = i.ramp[week.coerceIn(0, i.ramp.size - 1)]

    /** "3 × 10 push-ups", "20 min jog", "2 × 60 s plank". */
    fun itemText(i: WItem, week: Int, factor: Int = 1): String {
        val a = amount(i, week) * factor
        val base = when (i.type) {
            WType.JOG -> "$a min jog"
            WType.PLANK -> "$a s plank"
            else -> "$a ${i.type.title.lowercase()}"
        }
        return if (i.sets > 1) "${i.sets} × $base" else base
    }

    fun planText(p: WorkoutPlan, week: Int, factor: Int = 1): String =
        p.items.joinToString(if (p.all) " + " else " or ") { itemText(it, week, factor) }

    /** The day's total for [i] (all sets), as [Workout.goal] counts it. */
    fun total(i: WItem, week: Int, factor: Int = 1): Int = amount(i, week) * maxOf(1, i.sets) * factor

    /** Whether [p] counts as done with [progress] (per exercise) in week [week]. */
    fun done(p: WorkoutPlan, progress: (WType) -> Int, week: Int, factor: Int = 1): Boolean {
        if (p.items.isEmpty()) return true
        val ok = p.items.map { progress(it.type) >= total(it, week, factor) }
        return if (p.all) ok.all { it } else ok.any { it }
    }

    /** "30 push-ups · 12 min jog": a result left empty (stored as 0) isn't one. */
    fun fitnessText(e: FitnessEntry): String = listOfNotNull(
        "${e.pushups} push-ups".takeIf { e.pushups > 0 }, "${e.squats} squats".takeIf { e.squats > 0 }, "${e.jogMin} min jog".takeIf { e.jogMin > 0 },
    ).joinToString(" · ").ifEmpty { "No results" }

    /** What a change to the plan did, for Activity: "20 push-ups → 10 push-ups". Null when nothing changed. */
    fun changeText(old: WorkoutPlan, new: WorkoutPlan, week: Int): String? {
        if (old == new) return null
        val a = planText(old, week)
        val b = planText(new, week)
        return if (a == b) "$b, changed for later weeks" else "$a → $b"
    }

    /** A swap for today must not count today's workout as done when it wasn't. */
    fun swapCompletes(before: Boolean, item: WItem, progress: (WType) -> Int, week: Int, factor: Int = 1): Boolean =
        !before && progress(item.type) >= total(item, week, factor)
}

// ============================== Bedtime & wake, day by day ==============================

object DayTimes {
    /** Each day's (start, end) from [groups], or null for a day with none. */
    fun perDay(groups: List<DayGroup>): Map<Int, Pair<Int, Int>?> =
        (1..7).associateWith { d -> SchedCore.groupFor(groups, d)?.let { it.start to it.end } }

    /** Days with the same times become one group. */
    fun groups(perDay: Map<Int, Pair<Int, Int>?>): List<DayGroup> =
        SchedCore.normalize(
            perDay.entries.filter { it.value != null && it.key in 1..7 }
                .groupBy({ it.value!! }, { it.key })
                .map { (t, days) -> DayGroup(days.sorted(), t.first, t.second) },
        )

    fun validGroups(groups: List<DayGroup>): Boolean =
        groups.size <= 7 && groups.all { g -> g.days.isNotEmpty() && g.days.all { it in 1..7 } && g.start in 0..DayGroup.LAST && (g.end == DayGroup.NO_END || g.end in 0 until 24 * 60) } &&
            groups.flatMap { it.days }.let { it.toSet().size == it.size }
}
