package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/*
 * The weekly schedule (0.3.9): when Workout, Sleep, School and Study happen, as day groups with their
 * own times. Plain Kotlin (no Android), so all of it is covered by JUnit tests (ScheduleCoreTest);
 * Schedule.kt stores it and reads the saved routine times it starts from.
 *
 * The schedule is a plan. It never changes an alarm or a lock: alarms ring at the Routines times, the Night
 * Lock follows the bedtime plan, and workout and study are still due by bedtime. One rule follows it (0.6.1):
 * days left out of the Workout schedule are rest days ([RulesCore.workoutDue]).
 */

/** The routines on the Schedule screen, in its order. [key] is stored and sent to the partner. */
enum class RoutineId(val key: String, val title: String) {
    WORKOUT("workout", "Workout"),
    SLEEP("sleep", "Sleep"),
    SCHOOL("school", "School"),
    STUDY("study", "Study"),
    ;

    companion object {
        fun of(key: String): RoutineId? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Days ([days]: 1 = Monday … 7 = Sunday) that share one time: from [start] to [end] (minutes after
 * midnight). [end] at or before [start] ends the next day (overnight sleep); [end] = -1: no end time.
 * A [start] past 24 h is after midnight of the night of [days] ([NightDays.sleep]).
 */
@Serializable
data class DayGroup(val days: List<Int>, val start: Int, val end: Int = NO_END) {
    val overnight get() = end != NO_END && end <= start

    companion object {
        const val NO_END = -1

        /** The latest start: noon after the night of its day. */
        const val LAST = 36 * 60 - 1
    }
}

/** One time a routine happens: from [start] to [end] (null: no end time). */
data class Occurrence(val routine: RoutineId, val start: LocalDateTime, val end: LocalDateTime?)

object SchedCore {
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val shortFmt = DateTimeFormatter.ofPattern("h:mm", Locale.ENGLISH)
    val ALL_DAYS = (1..7).toList()

    /** "7:00 am", as the rest of the app writes times. */
    fun fmt(min: Int): String = LocalTime.of((min / 60) % 24, min % 60).format(timeFmt).lowercase()

    private fun half(min: Int) = if ((min / 60) % 24 < 12) "am" else "pm"

    /** "6:00–7:00 pm", "11:00 pm–7:00 am" (overnight), or "7:00 am" with no end time. */
    fun timeText(start: Int, end: Int): String = when {
        end == DayGroup.NO_END -> fmt(start)
        // "12:30–9:00 am" would read as half past noon: midnight hours keep their own "am".
        end > start && half(start) == half(end) && start >= 60 -> LocalTime.of(start / 60, start % 60).format(shortFmt) + "–" + fmt(end)
        else -> fmt(start) + "–" + fmt(end)
    }

    fun dayShort(d: Int): String = DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    fun dayLong(d: Int): String = DayOfWeek.of(d).getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    /** [daysText] inside a sentence: "every day", "every Mon–Fri". */
    fun everyText(days: Collection<Int>): String = daysText(days).let { if (it == "Every day") "every day" else "every $it" }

    /** "Every day", "Mon–Fri", "Mon, Wed, Fri", "Sat, Sun": runs of three or more days get a dash. */
    fun daysText(days: Collection<Int>): String {
        val ds = days.filter { it in 1..7 }.toSortedSet().toList()
        if (ds.size == 7) return "Every day"
        if (ds.isEmpty()) return "No days"
        val parts = mutableListOf<String>()
        var i = 0
        while (i < ds.size) {
            var j = i
            while (j + 1 < ds.size && ds[j + 1] == ds[j] + 1) j++
            if (j - i >= 2) parts += dayShort(ds[i]) + "–" + dayShort(ds[j])
            else (i..j).forEach { parts += dayShort(ds[it]) }
            i = j + 1
        }
        return parts.joinToString(", ")
    }

    /** Day groups with no days picked: they can't be saved, only given days or removed. */
    fun incomplete(groups: List<DayGroup>): List<Int> = groups.indices.filter { i -> groups[i].days.none { it in 1..7 } }

    /** Why these groups can't be saved yet, or null when they can. */
    fun saveProblem(groups: List<DayGroup>): String? = when (incomplete(groups).size) {
        0 -> null
        1 -> "One set of times has no days. Pick its days or remove it."
        else -> "Some times have no days. Pick their days or remove them."
    }

    /**
     * The groups as saved: no empty groups, every day in at most one group (the first keeps it), days in
     * order, times in range, and the groups ordered by their first day.
     */
    fun normalize(groups: List<DayGroup>): List<DayGroup> {
        val taken = mutableSetOf<Int>()
        return groups.mapNotNull { g ->
            val days = g.days.filter { it in 1..7 && taken.add(it) }.sorted()
            if (days.isEmpty()) null
            else DayGroup(days, g.start.coerceIn(0, DayGroup.LAST), if (g.end == DayGroup.NO_END) DayGroup.NO_END else g.end.coerceIn(0, 1439))
        }.sortedBy { it.days.first() }
    }

    fun groupFor(groups: List<DayGroup>, dayOfWeek: Int): DayGroup? = groups.firstOrNull { dayOfWeek in it.days }

    /** [g] with a new start: the end moves along, so the routine keeps its length. */
    fun withStart(g: DayGroup, start: Int): DayGroup =
        if (g.end == DayGroup.NO_END) g.copy(start = start)
        else g.copy(start = start, end = Math.floorMod(start + Math.floorMod(g.end - g.start, 1440), 1440))

    fun unscheduled(groups: List<DayGroup>): List<Int> = ALL_DAYS.filter { d -> groups.none { d in it.days } }

    /** One line for the list: "Mon–Fri · 6:00–7:00 pm", groups joined with "; ", or "Not scheduled". */
    fun summary(groups: List<DayGroup>): String =
        if (groups.isEmpty()) "Not scheduled"
        else groups.joinToString("; ") { daysText(it.days) + " · " + timeText(it.start, it.end) }

    /** When [r] happens on [date] (starting that day), or null. */
    fun occurrence(r: RoutineId, groups: List<DayGroup>, date: LocalDate): Occurrence? {
        val g = groupFor(groups, date.dayOfWeek.value) ?: return null
        val start = date.atStartOfDay().plusMinutes(g.start.toLong())
        val end = when {
            g.end == DayGroup.NO_END -> null
            g.overnight -> date.plusDays(1).atStartOfDay().plusMinutes(g.end.toLong())
            else -> date.atStartOfDay().plusMinutes(g.end.toLong())
        }
        return Occurrence(r, start, end)
    }

    /** Everything that starts on [date], earliest first. */
    fun day(all: Map<RoutineId, List<DayGroup>>, date: LocalDate): List<Occurrence> = day(weekly(all), date)

    /** The same from any source of times ([at]), so a change for one day is seen too. */
    fun day(at: (RoutineId, LocalDate) -> Occurrence?, date: LocalDate): List<Occurrence> =
        RoutineId.entries.mapNotNull { r -> at(r, date) }.sortedWith(compareBy({ it.start }, { it.routine.ordinal }))

    private fun weekly(all: Map<RoutineId, List<DayGroup>>) = { r: RoutineId, d: LocalDate -> occurrence(r, all[r].orEmpty(), d) }

    /**
     * Pairs that overlap on [date]: what starts that day, and anything from the night before that runs
     * into it (overnight sleep). A time with no end overlaps when it falls inside another (or two start
     * together). Touching end to start is not an overlap. Only ever a warning: nothing is refused.
     */
    fun overlaps(all: Map<RoutineId, List<DayGroup>>, date: LocalDate): List<Pair<Occurrence, Occurrence>> = overlaps(weekly(all), date)

    fun overlaps(at: (RoutineId, LocalDate) -> Occurrence?, date: LocalDate): List<Pair<Occurrence, Occurrence>> {
        val dayStart = date.atStartOfDay()
        val spill = day(at, date.minusDays(1)).filter { it.end != null && it.end > dayStart }
        val items = spill + day(at, date)
        val out = mutableListOf<Pair<Occurrence, Occurrence>>()
        for (i in items.indices) for (j in i + 1 until items.size) {
            val a = items[i]
            val b = items[j]
            if (a.routine == b.routine) continue
            if (overlap(a, b)) out += a to b
        }
        return out
    }

    private fun overlap(a: Occurrence, b: Occurrence): Boolean {
        val ae = a.end
        val be = b.end
        return when {
            ae == null && be == null -> a.start == b.start
            ae == null -> a.start >= b.start && a.start < be!!
            be == null -> b.start >= a.start && b.start < ae
            else -> a.start < be && b.start < ae
        }
    }

    // ---------------- early wake ----------------

    /** "I'm awake" opens this long before the scheduled wake time (and closes at it). */
    const val EARLY_WAKE_WINDOW_MIN = 4 * 60L

    /**
     * The scheduled wake time on the morning of [morning]: the end of the sleep that ends that day
     * (one that started the evening before, or one that starts after midnight on it). Null when no
     * sleep with an end time ends that day.
     */
    fun wakeOn(sleep: List<DayGroup>, morning: LocalDate): LocalDateTime? {
        val night = occurrence(RoutineId.SLEEP, sleep, morning.minusDays(1))?.end?.takeIf { it.toLocalDate() == morning }
        if (night != null) return night
        return occurrence(RoutineId.SLEEP, sleep, morning)?.end?.takeIf { it.toLocalDate() == morning }
    }

    /** Whether "I'm awake" can be tapped at [now] for a wake time of [wake]: in the hours before it, never after. */
    fun earlyWakeOpen(wake: LocalDateTime, now: LocalDateTime): Boolean =
        now.isBefore(wake) && !now.isBefore(wake.minusMinutes(EARLY_WAKE_WINDOW_MIN))
}

// ---------------- what a partner sees ----------------

/**
 * One shared routine on one day, as the partner's phone reports it. [status]: see [SharedStatus].
 * [at]: when it was done (epoch ms; 0 = time not known). [start] / [end]: the scheduled minutes that
 * day, or the time it is due by when it isn't scheduled (-1: none). Never a reason, a task or app use.
 */
@Serializable
data class SharedRoutine(
    val day: String,
    val id: String,
    val status: String,
    val at: Long = 0,
    val start: Int = -1,
    val end: Int = -1,
    /** [start] is a due-by time (the routine isn't scheduled that day). */
    val due: Boolean = false,
    /**
     * 0.3.11: days after [day] that [start] falls on (1: just after midnight, e.g. a 12:30 am cutoff).
     * Older apps don't send it; see [ShareCore.startDay].
     */
    val startIn: Int = 0,
    /**
     * 0.4.0 (build 51): a done Workout or Study's first session start and last finish (epoch ms, 0: not
     * known) and the minutes actually spent, breaks between sessions excluded (-1: not known). Older
     * apps neither send nor read them; without them the single [at] time shows ([RoutineTimes]).
     */
    val startAt: Long = 0,
    val endAt: Long = 0,
    val activeMin: Int = -1,
)

enum class SharedStatus(val key: String) {
    DONE("done"),
    /** Only when the rules on the partner's own phone judged it missed, after its window closed. */
    MISSED("missed"),
    EXCUSED("excused"),
    UPCOMING("upcoming"),
    /** Its window has closed with nothing recorded, and no rule calls that missed. */
    NOT_LOGGED("none"),
    ;

    companion object {
        /** An unknown word (a newer app) shows as not logged, never as missed. */
        fun of(key: String): SharedStatus = entries.firstOrNull { it.key == key } ?: NOT_LOGGED
    }
}

object ShareCore {
    /**
     * A routine's status on the sharing phone. [doneAtMs] > 0 or [done]: done. [excused]: Adjust today,
     * a sick day or no college that day. [ruleMissed]: the rules judged it missed (only ever after its
     * window closed). [windowClosed]: nothing can still count for it. Precedence: excused, done,
     * missed, then upcoming while the window is open, else not logged.
     */
    fun status(done: Boolean, excused: Boolean, ruleMissed: Boolean, windowClosed: Boolean): SharedStatus = when {
        excused -> SharedStatus.EXCUSED
        done -> SharedStatus.DONE
        ruleMissed && windowClosed -> SharedStatus.MISSED
        !windowClosed -> SharedStatus.UPCOMING
        else -> SharedStatus.NOT_LOGGED
    }

    /** The routines on [day] the partner shares, in the order they happen. Never inferred: only what was sent. */
    fun forDay(all: List<SharedRoutine>, shared: Collection<String>, day: LocalDate): List<SharedRoutine> {
        val d = day.toString()
        return all.filter { it.day == d && it.id in shared && RoutineId.of(it.id) != null }
            .distinctBy { it.id }
            .sortedWith(compareBy({ if (it.start < 0) Int.MAX_VALUE else it.start }, { RoutineId.of(it.id)!!.ordinal }))
    }

    /**
     * The status to show on [today] (the viewer's date): as sent, except that an Upcoming from a day
     * already over is only "Not logged" (the update after it never came). Never turned into Missed.
     */
    fun shown(r: SharedRoutine, today: LocalDate): SharedStatus {
        val s = SharedStatus.of(r.status)
        val day = runCatching { LocalDate.parse(r.day) }.getOrNull() ?: return SharedStatus.NOT_LOGGED
        return if (s == SharedStatus.UPCOMING && day.isBefore(today)) SharedStatus.NOT_LOGGED else s
    }

    /**
     * The calendar day [SharedRoutine.start] falls on. A due-by time before noon from an older app (which
     * sends no [SharedRoutine.startIn]) is a night cutoff after midnight, so it belongs to the next day.
     */
    fun startDay(r: SharedRoutine): LocalDate? {
        val d = runCatching { LocalDate.parse(r.day) }.getOrNull() ?: return null
        val off = when {
            r.startIn > 0 -> r.startIn
            r.due && r.start in 0 until 12 * 60 -> 1
            else -> 0
        }
        return d.plusDays(off.toLong())
    }

    /**
     * The line under a shared routine: "Done · 7:12 am", "Missed · 8:30 am", "Excused", "Upcoming · 11:00 pm".
     * A time on the next calendar day names that day ("Upcoming · due 12:00 am Wed"), so a midnight
     * deadline is never read as the start of the same day.
     */
    /**
     * [range]: given, a done routine with reliable session times reads "Done · 2:40 pm–3:05 pm" (its
     * length shows beside it, [RoutineTimes.activeMs]); otherwise, or without them, the single time.
     */
    fun line(
        r: SharedRoutine,
        fmtMs: (Long) -> String,
        status: SharedStatus = SharedStatus.of(r.status),
        range: ((Long, Long) -> String)? = null,
    ): String {
        val sd = startDay(r)
        val nextDay = sd != null && sd.toString() != r.day
        val dayName = if (nextDay) " " + sd!!.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) else ""
        val time = if (r.start >= 0) (if (r.due) "due " else "") + SchedCore.fmt(r.start) + dayName else null
        return when (status) {
            SharedStatus.DONE -> {
                val span = if (range != null) RoutineTimes.span(r) else null
                when {
                    span != null -> "Done · ${range!!(span.first, span.second)}"
                    r.at > 0 -> "Done · ${fmtMs(r.at)}"
                    else -> "Done"
                }
            }
            SharedStatus.MISSED -> if (time != null) "Missed · $time" else "Missed"
            SharedStatus.EXCUSED -> "Excused"
            SharedStatus.UPCOMING -> if (time != null) "Upcoming · $time" else "Upcoming"
            SharedStatus.NOT_LOGGED -> "Not logged"
        }
    }
}

// ---------------- Adjust today and the rules ----------------

/** What the rules know about one day, before sick days and excuses. */
data class DayFacts(
    val wakeLate: Boolean = false,
    val wakeMissed: Boolean = false,
    val collegeLate: Boolean = false,
    /** Workout and study are judged: the day is after the install day and its bedtime has passed. */
    val bedtimePassed: Boolean = false,
    /** A workout is due: not a rest day in the Workout schedule. */
    val workoutDay: Boolean = true,
    val workoutDone: Boolean = false,
    val studyDay: Boolean = false,
    val studyDone: Boolean = false,
)

/**
 * Which rules a day breaks (0.3.9). The rules are unchanged; a routine excused in Adjust today for
 * that day is simply not judged, so it records no break and no penalty can follow. It is not counted
 * as done either. Other routines, the night cutoff and the app staying on are judged as always.
 */
object JudgeCore {
    /** The rule an Adjust today routine covers on its day. Sleep: that morning's wake check. */
    fun ruleOf(r: RoutineId): Rule = when (r) {
        RoutineId.WORKOUT -> Rule.WORKOUT
        RoutineId.STUDY -> Rule.STUDY
        RoutineId.SCHOOL -> Rule.COLLEGE
        RoutineId.SLEEP -> Rule.WAKE
    }

    fun excuses(excused: Collection<RoutineId>, rule: Rule): Boolean = excused.any { ruleOf(it) == rule }

    /** The rules [f] breaks, in judging order, leaving out what a sick day or [excused] covers. */
    fun broken(f: DayFacts, sickDay: Boolean, excused: Collection<RoutineId>): List<Rule> {
        if (sickDay) return emptyList()
        val out = mutableListOf<Rule>()
        if (f.wakeLate || f.wakeMissed) out += Rule.WAKE
        if (f.collegeLate) out += Rule.COLLEGE
        if (f.bedtimePassed) {
            if (f.workoutDay && !f.workoutDone) out += Rule.WORKOUT
            if (f.studyDay && !f.studyDone) out += Rule.STUDY
        }
        return out.filterNot { excuses(excused, it) }
    }

    /**
     * The rules whose window on [d] has closed by [now]: the wake check at noon, the rest at that night's
     * [bedtime]. Once a closed rule has been judged for a day, later setting changes (a higher study goal,
     * a new alarm day, another workout plan) never add a break to it.
     */
    fun closed(d: java.time.LocalDate, now: java.time.LocalDateTime, bedtime: java.time.LocalDateTime): Set<Rule> = buildSet {
        if (!now.isBefore(d.atTime(12, 0))) add(Rule.WAKE)
        if (!now.isBefore(bedtime)) addAll(listOf(Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY))
    }

    fun encodeSettled(s: Set<Rule>) = s.sortedBy { it.ordinal }.joinToString(",") { it.name }
    fun decodeSettled(v: String): Set<Rule> = v.split(',').mapNotNull { n -> Rule.entries.firstOrNull { it.name == n } }.toSet()
}
