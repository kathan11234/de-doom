package com.dedoom.app

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime

/** Something with a time still ahead: it starts (or rings, or [ends]) at [at]. */
data class Coming(
    val kind: Kind,
    val name: String,
    val at: Long,
    val icon: Glyph,
    val go: LiveNow.Go,
    /** It is on now, and [at] is its end. */
    val ends: Boolean = false,
    /** Its line on Now and next, when the day and time of [at] alone would mislead. */
    val text: String = "",
) {
    enum class Kind { WAKE_CHECK, ALARM, NIGHT, WINDOW, COLLEGE, ROUTINE, PENALTY }
}

/** The rules for what is coming up. Plain Kotlin, unit-tested in ComingCoreTest. */
object ComingCore {
    const val AHEAD_MS = 24 * 3600_000L
    /** From here on it counts down in the droplet's ring, like a timer. */
    const val SOON_MS = 60 * 60_000L

    /** What is ahead of [now] within a day, soonest first; the same thing twice only once. */
    fun pick(all: List<Coming>, now: Long): List<Coming> =
        all.filter { it.at - now in 1..AHEAD_MS }.distinctBy { Triple(it.kind, it.name, it.at) }.sortedBy { it.at }

    fun soon(x: Coming, now: Long): Boolean = x.at - now <= SOON_MS

    /**
     * The droplet's name for something that begins at [at]. Its live alert (LiveNow) has the same one, so the countdown
     * goes on in place when the alert takes over near the start.
     */
    fun id(kind: Coming.Kind, at: Long): String = "$kind:$at"

    /** "6:20" for the small droplet, from "6:20 am". */
    fun small(time: String): String = time.substringBefore(' ')

    /** What stands above a running clock: "Night Lock in" 45:00, never as if it were on already. */
    fun counting(x: Coming): String = when {
        x.kind == Coming.Kind.WAKE_CHECK -> "Wake check within"
        else -> x.name.removeSuffix(" by") + " in"
    }

    /** Without the emoji a notification's words start with: the icon says the kind here. */
    fun words(t: String): String = t.dropWhile { !it.isLetterOrDigit() }.ifEmpty { t }
}

/**
 * What is coming up in the next 24 hours, for the droplet and the page Now and next: alarms (only with
 * the Alarms switch on), the Night Lock, lock windows, college, planned workouts and study, and penalties. Only
 * reads; each source is on its own, so one that fails never hides the others.
 */
object ComingUp {
    fun list(c: Context): List<Coming> {
        val t = Night.now()
        val all = listOf(::wakeCheck, ::alarms, ::night, ::windows, ::college, ::routines, ::penalties)
            .flatMap { f -> runCatching { f(c, t) }.getOrDefault(emptyList()) }
        return ComingCore.pick(all, Night.millis(t))
    }

    private fun wakeCheck(c: Context, t: LocalDateTime): List<Coming> {
        val d = t.toLocalDate()
        if (Night.wakeStatus(c, d) != Night.Wake.WAITING) return emptyList()
        return listOf(Coming(Coming.Kind.WAKE_CHECK, "Wake check by", Night.wakeDeadline(c, d), Glyph.SUN, LiveNow.Go.HOME, ends = true))
    }

    private fun alarms(c: Context, t: LocalDateTime): List<Coming> {
        if (!Alarms.on(c)) return emptyList()
        fun one(name: String, at: LocalDateTime) = Coming(Coming.Kind.ALARM, name, Night.millis(at), Glyph.BELL, LiveNow.Go.ALARMS)
        return listOfNotNull(Scheduler.nextWake(c, t)?.let { one("Wake alarm", it) }) +
            UserAlarms.list(c).mapNotNull { a -> UserAlarmCore.next(a, t)?.let { one(a.label.ifBlank { "Alarm" }, it) } }
    }

    private fun night(c: Context, t: LocalDateTime): List<Coming> {
        if (Night.isNight(c, t)) {
            val test = Store.testNightUntil(c)
            val end = if (test > Night.millis(t)) test else Night.millis(Night.autoEnd(c, Night.morningOf(t)))
            // "by": on alarm mornings the wake check ends it earlier.
            return listOf(Coming(Coming.Kind.NIGHT, "Night Lock ends by", end, Glyph.LOCK, LiveNow.Go.NIGHT, ends = true))
        }
        return listOfNotNull(Scheduler.nextNightStart(c, t)?.let { Coming(Coming.Kind.NIGHT, "Night Lock", Night.millis(it), Glyph.MOON, LiveNow.Go.NIGHT) })
    }

    private fun windows(c: Context, t: LocalDateTime): List<Coming> = DayPlan.windows(c).mapNotNull { w ->
        if (WindowCore.active(w, t)) Coming(Coming.Kind.WINDOW, "Lock window ends", Night.millis(WindowCore.endsAt(t, w)), Glyph.LOCK, LiveNow.Go.LIMITS, ends = true)
        else WindowCore.nextStart(w, t)?.let { Coming(Coming.Kind.WINDOW, "Lock window", Night.millis(it), Glyph.LOCK, LiveNow.Go.LIMITS) }
    }

    /**
     * A college morning still to come: not a holiday, a sick, paused or excused day, or one checked in already. The one
     * test for college on a day: the pill, the leave reminder and Home all ask here.
     */
    fun collegeDay(c: Context, d: LocalDate): Boolean =
        Night.isAlarmDay(c, d) && !College.off(c, d) && College.checkInAt(c, d) <= 0 &&
            !Rules.pausedOn(c, RoutineId.SCHOOL, d) && RoutineId.SCHOOL !in Rules.excusedOn(c, d)

    /** The next one: the time to leave, then the first lecture. */
    private fun college(c: Context, t: LocalDateTime): List<Coming> {
        val now = Night.millis(t)
        for (d in listOf(t.toLocalDate(), t.toLocalDate().plusDays(1))) {
            if (!collegeDay(c, d)) continue
            val start = College.dueMs(c, d)
            if (start <= now) continue
            val leave = Night.millis(d.atStartOfDay().plusMinutes(Store.leaveMin(c).toLong()))
            val x = if (leave in (now + 1) until start) "Leave for college" to leave else "College" to start
            return listOf(Coming(Coming.Kind.COLLEGE, x.first, x.second, Glyph.SCHOOL, LiveNow.Go.HOME))
        }
        return emptyList()
    }

    /** Workouts and study with a time in the schedule, unless done, excused, paused or a sick day. */
    private fun routines(c: Context, t: LocalDateTime): List<Coming> {
        val today = Rules.activityDay(t)
        return listOf(RoutineId.WORKOUT, RoutineId.STUDY).flatMap { r ->
            val study = r == RoutineId.STUDY
            listOf(today, today.plusDays(1)).mapNotNull { d ->
                val at = Schedule.occurrence(c, r, d)?.start ?: return@mapNotNull null
                if (Rules.sickOn(c, d) || r in Rules.excusedOn(c, d) || Rules.pausedOn(c, r, d)) return@mapNotNull null
                if (d == today && if (study) Study.done(c, d) else Workout.done(c, d)) return@mapNotNull null
                Coming(
                    Coming.Kind.ROUTINE, r.title, Night.millis(at), if (study) Glyph.BOOK else Glyph.BARBELL,
                    if (study) LiveNow.Go.STUDY else LiveNow.Go.WORKOUT,
                )
            }
        }
    }

    /**
     * Today's workout and study with no planned time ahead: due any time before the cutoff, as Home's Your day
     * counts them. For the page Now and next only; the droplet keeps to things that happen at a time.
     */
    fun due(c: Context, t: LocalDateTime = Night.now()): List<Coming> {
        val d = Rules.activityDay(t)
        val end = Rules.deadline(c, d)
        if (!t.isBefore(end) || Rules.sickOn(c, d)) return emptyList()
        return listOf(RoutineId.WORKOUT, RoutineId.STUDY).filter { r ->
            val study = r == RoutineId.STUDY
            val due = if (study) Rules.isStudyDay(c, d) && !Study.done(c, d) && !Study.active(c) && !Study.paused(c)
            else Rules.isWorkoutDay(c, d) && !Workout.done(c, d) && WorkoutService.type == null
            due && r !in Rules.excusedOn(c, d) && !Rules.pausedOn(c, r, d) && Schedule.occurrence(c, r, d)?.start?.isAfter(t) != true
        }.map { r ->
            val study = r == RoutineId.STUDY
            Coming(
                Coming.Kind.ROUTINE, r.title, Night.millis(end), if (study) Glyph.BOOK else Glyph.BARBELL,
                if (study) LiveNow.Go.STUDY else LiveNow.Go.WORKOUT, ends = true, text = "Any time before ${Night.fmtTime(Night.millis(end))}",
            )
        }
    }

    private fun penalties(c: Context, t: LocalDateTime): List<Coming> {
        fun one(name: String, at: Long, ends: Boolean) = Coming(Coming.Kind.PENALTY, name, at, Glyph.SCALE, LiveNow.Go.RULES, ends)
        return Penalties.active(c, Night.millis(t)).map { one("Penalty ends", it.until, true) } +
            Penalties.waiting(c).map { one("Penalty starts", it.autoAt(), false) }
    }
}
