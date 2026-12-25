package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The parts of [Rules] that need no phone: deadlines, pauses, streaks and rewards. Rules.kt reads the
 * stored data and passes it in; everything here is plain data in, answer out, so it can be unit tested.
 */
object RulesCore {
    /**
     * When day [d]'s workout and study are due: the usual Night Lock start ([normal]), or the later of that and
     * an approved exam night's cutoff ([examCutoffMin], minutes after midnight; noon or later means that evening).
     */
    fun deadline(d: LocalDate, normal: LocalDateTime, examCutoffMin: Int?): LocalDateTime {
        val exam = examCutoffMin?.takeIf { it >= 0 } ?: return normal
        return maxOf(normal, startAt(d.plusDays(1), exam))
    }

    /** Night [morning] starting at [min] minutes past midnight: noon or later is the evening before. */
    fun startAt(morning: LocalDate, min: Int): LocalDateTime =
        (if (min >= 12 * 60) morning.minusDays(1) else morning).atStartOfDay().plusMinutes(min.toLong())

    /** Whether any of [spans] pauses [routineKey] at some time in [from, to). An open pause has to = 0. */
    fun pausedIn(spans: List<PauseSpan>, routineKey: String, from: Long, to: Long): Boolean =
        spans.any { it.routine == routineKey && it.from < to && (it.to == 0L || it.to > from) }

    /** A day with no break that still counts (cancelled and skipped ones don't). */
    fun clean(d: LocalDate, all: List<Break>): Boolean =
        all.none { it.day == d.toString() && stands(it) }

    fun stands(b: Break): Boolean = b.status != BStatus.CANCELLED && b.status != BStatus.SKIPPED

    /** The days a sick day or an excuse can be for at [now]: until 5 am the coming morning's day first, then the one ending. */
    fun excuseDays(now: LocalDateTime): List<LocalDate> =
        if (now.hour < 5) listOf(now.toLocalDate(), now.toLocalDate().minusDays(1)) else listOf(now.toLocalDate())

    const val EXAM_BEGUN = "Night Lock had already started, so it keeps its times tonight"

    /** What an approved exam night says. [applied]: the lock starts at [until]; else the night had begun before. */
    fun examText(applied: Boolean, until: String): String =
        "Approved: " + (if (applied) "study until $until" else EXAM_BEGUN.replaceFirst("Night Lock", "but Night Lock")) + ". No alarm or college check the next morning."

    // ---------------- workout days ----------------

    /**
     * Whether a workout is due on [d] by [hist] (from when each set of scheduled days counts, oldest first): a day
     * left out of the schedule is a rest day, and with no days scheduled every day is due.
     */
    fun workoutDue(hist: List<DaysFrom>, d: LocalDate): Boolean {
        val days = (hist.lastOrNull { it.from <= d.toString() } ?: hist.firstOrNull())?.days.orEmpty()
        return days.isEmpty() || d.dayOfWeek.value in days
    }

    /**
     * [hist] once the schedule has [days]. A change counts from tomorrow, so it never excuses today's workout nor
     * makes one due on a rest day that has begun. The first entry (what was saved before) covers every earlier day.
     */
    fun workoutDays(hist: List<DaysFrom>, today: LocalDate, days: List<Int>): List<DaysFrom> {
        if (hist.isEmpty()) return listOf(DaysFrom("", days))
        val past = hist.filter { it.from <= today.toString() }.ifEmpty { listOf(hist.first().copy(from = "")) }
        return if (past.last().days == days) past else (past + DaysFrom(today.plusDays(1).toString(), days)).takeLast(40)
    }

    /** The one day a "Double workout" that went on during activity day [begun] doubles: the next day a workout is due. */
    fun doubledDay(begun: LocalDate, due: (LocalDate) -> Boolean): LocalDate? =
        (1L..14L).map { begun.plusDays(it) }.firstOrNull(due)

    // ---------------- broken rules ----------------

    /** What happened, for a title: "Workout missed", "Late for college", "App turned off". */
    fun headline(b: Break): String = when {
        EmergencyPenalty.isDenial(b.id) -> "Not an emergency"
        b.rule == Rule.WAKE -> if (b.detail.startsWith(WAKE_LATE)) "Wake check late" else "Wake check missed"
        b.rule == Rule.COLLEGE -> "Late for college"
        b.rule == Rule.WORKOUT -> "Workout missed"
        b.rule == Rule.STUDY -> "Study missed"
        b.rule == Rule.CUTOFF -> "Night cutoff broken"
        else -> "App turned off"
    }

    const val WAKE_LATE = "Wake check late"
    const val NO_WAKE = "No wake check"

    /** One appeal per break, while no penalty for it has started and the partner hasn't let it go. */
    fun canAppeal(b: Break, started: Boolean): Boolean =
        b.appealAt == 0L && !b.waived && (b.status == BStatus.OPEN || b.status == BStatus.PENALIZED && !started)

    /** What a denied appeal of [b] costs, against what it costs now. */
    fun appealCost(b: Break): String {
        val now = EmergencyPenalty.limit(b.id, b.needed)
        val denied = EmergencyPenalty.limit(b.id, 3)
        fun n(k: Int) = "$k ${if (k == 1) "penalty" else "penalties"}"
        return if (denied > now) "Denied: up to ${n(denied)} instead of $now." else "Denied: still up to ${n(now)}."
    }

    /**
     * [b] once its day is asked off sick ([id]). [free]: taken at once, so what is not being served yet is cancelled;
     * otherwise it waits for the answer and remembers what it was. [started]: one of its penalties is already on.
     */
    fun sickBreak(b: Break, free: Boolean, id: String, started: Boolean): Break {
        val pending = b.status in setOf(BStatus.OPEN, BStatus.APPEALED, BStatus.DENIED) || b.status == BStatus.PENALIZED && !started && !b.waived
        return when {
            // A practice break carries no penalty: holding it (and a "no" later reopening it) would add one.
            free && (pending || b.status == BStatus.PRACTICE) -> b.copy(status = BStatus.CANCELLED, detail = b.detail + " · sick day")
            !free && pending -> b.copy(status = BStatus.ON_HOLD, holdFor = id, heldStatus = b.status)
            else -> b
        }
    }

    /** A held break after the partner's answer: cancelled, or exactly what it was. */
    fun sickAnswer(b: Break, approved: Boolean): Break =
        if (approved) b.copy(status = BStatus.CANCELLED, holdFor = "", heldStatus = null)
        else b.copy(status = b.heldStatus ?: BStatus.OPEN, holdFor = "", heldStatus = null)

    /** The end of an unlock of [minutes] given at [from]: they come after one already [running] (its end, 0: none). */
    fun unlockEnd(from: Long, minutes: Int, running: Long): Long = maxOf(from, running) + minutes * 60_000L

    /** A report says something about [rule] on [day]: the break already there for it, if any. */
    fun reported(all: List<Break>, rule: Rule, day: String): Break? =
        all.firstOrNull { it.rule == rule && it.day == day && !EmergencyPenalty.isDenial(it.id) }

    /** What a day's workout says to the partner on a rest day (an older app shows it as not done). */
    const val REST = "rest day"

    /** Why a partner's report of a routine isn't counted ([reportNo]); [why] ends the log line about it. */
    enum class ReportNo(val why: String) {
        EXCUSED("it was excused that day"), NOT_THAT_DAY("it wasn't scheduled that day"), DONE("it was done"), NOT_YET("it wasn't due yet")
    }

    /**
     * Whether a report of [rule] can be a broken rule on this phone, or why not: only a routine that was on that
     * day's schedule, is due by now and wasn't done. The cutoff and a switched-off app belong to every day.
     */
    fun reportNo(rule: Rule, excused: Boolean, scheduled: Boolean, done: Boolean, due: Boolean): ReportNo? = when {
        rule == Rule.APP_OFF -> null
        excused -> ReportNo.EXCUSED
        rule == Rule.CUTOFF -> null
        !scheduled -> ReportNo.NOT_THAT_DAY
        done -> ReportNo.DONE
        !due -> ReportNo.NOT_YET
        else -> null
    }

    /**
     * The rules the partner ([w]) can't be reported for on [day] at [now]: already recorded, excused, done, not
     * scheduled that day or not due yet. Their phone checks it again when the report arrives ([reportNo]).
     */
    fun notReportable(w: Wire, day: LocalDate, now: Long): Set<Rule> = buildSet {
        val key = day.toString()
        Rule.entries.filterTo(this) { reported(w.breaks, it, key) != null }
        val d = w.days.firstOrNull { it.day == key } ?: return@buildSet
        if (d.sick) addAll(Rule.entries - Rule.APP_OFF)
        // Empty: no wake check that day, or not yet. "now": the alarm rang and the check still counts.
        if (d.wake != "late" && d.wake != "missed") add(Rule.WAKE)
        // Empty with no wake alarm either: no college day (or the morning after an exam night).
        if (d.college == "arrived" || d.college == "no college" || d.college.isEmpty() && (d.wake.isEmpty() || d.exam)) add(Rule.COLLEGE)
        if (d.workout.startsWith("done") || d.workout == REST) add(Rule.WORKOUT)
        if (d.study.isEmpty() || d.study.endsWith("✓")) add(Rule.STUDY)
        // Both are due by that night's cutoff.
        if (w.nightNow?.let { it.morning == day.plusDays(1).toString() && now < it.start } == true) addAll(listOf(Rule.WORKOUT, Rule.STUDY))
        w.routines.filter { it.day == key && it.status == SharedStatus.EXCUSED.key && it.id != RoutineId.SLEEP.key }
            .mapNotNullTo(this) { r -> RoutineId.of(r.id)?.let { JudgeCore.ruleOf(it) } }
    }

    /** Free sick days already taken in [d]'s month. */
    fun sickUsedInMonth(requests: List<Request>, d: LocalDate): Int {
        val ym = d.toString().take(7)
        return requests.count { it.kind == RKind.SICK && it.day.startsWith(ym) && it.status == RStatus.AUTO }
    }

    /**
     * Days in a row with no broken rule, counting back from [last] (the newest finished day) to [install].
     * A [paused] day neither counts nor breaks the streak. Stops after 400 counted days.
     */
    fun streak(last: LocalDate, install: LocalDate, paused: (LocalDate) -> Boolean, clean: (LocalDate) -> Boolean): Int {
        var d = last
        var n = 0
        while (!d.isBefore(install) && n < 400) {
            if (!paused(d)) {
                if (!clean(d)) break
                n++
            }
            d = d.minusDays(1)
        }
        return n
    }

    /** What reaching streak [s] earns: a bonus hour every 7 days, a skip pass every 14. */
    data class Reward(val bonusHour: Boolean, val skipPass: Boolean)

    /**
     * The reward for moving from [last] to [s], or null when the streak didn't grow. It can jump past a full week
     * (an appeal won days later), so it goes by the full weeks reached since.
     */
    fun reward(s: Int, last: Int): Reward? {
        if (s <= last) return null
        return Reward(bonusHour = s / 7 > last / 7, skipPass = s / 14 > last / 14)
    }
}

/** From [from] on (a day, empty: always) workouts are scheduled on [days] (1 = Monday … 7 = Sunday; none: every day is due). */
@Serializable
data class DaysFrom(val from: String, val days: List<Int>)
