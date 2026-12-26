package com.dedoom.app

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The night's maths without a phone (Night.kt, Penalties.kt and Calls.kt call these), unit-tested in
 * NightCoreTest: which week of the cutoff ramp a night is in, the wake check's window and deadline, the
 * "Bedtime earlier" penalty, and the twice-in-3-minutes emergency call.
 */
object NightCore {
    /** The ramp week of night [morning] (the night before it): whole weeks since [rampStart], within [size]. */
    fun rampWeek(morning: LocalDate, rampStart: LocalDate, size: Int): Int {
        val days = morning.minusDays(1).toEpochDay() - rampStart.toEpochDay()
        val week = if (days < 0) 0 else (days / 7).toInt()
        return week.coerceIn(0, (size - 1).coerceAtLeast(0))
    }

    /**
     * [Night.WAKE_WINDOW_MS] after the alarm was stopped ([stopAt]) or gave up ringing, whichever came first: a Stop
     * an hour later doesn't start the 3 minutes again. [rangAt]: when it really rang, if Android delivered it late.
     */
    fun wakeDeadline(alarmAt: Long, stopAt: Long?, rangAt: Long? = null): Long {
        val gaveUp = maxOf(alarmAt, rangAt ?: alarmAt) + Night.RING_MAX_MS
        return minOf(stopAt ?: gaveUp, gaveUp) + Night.WAKE_WINDOW_MS
    }

    /** Why "Woke up early" doesn't count ([Night.wakeEarly]). */
    enum class EarlyNo { NOT_MORNING, ALARM_DAY, DONE, NOT_LOCKED }

    /**
     * "Woke up early" at [t]: only from 4:00 am to noon, on a morning without an alarm, once, and only while the
     * Night Lock is on. Null: it counts.
     */
    fun earlyNo(t: LocalDateTime, alarmDay: Boolean, done: Boolean, locked: Boolean): EarlyNo? = when {
        t.hour >= 12 || t.hour * 60 + t.minute < Night.EARLIEST_CHECK_MIN -> EarlyNo.NOT_MORNING
        alarmDay -> EarlyNo.ALARM_DAY
        done -> EarlyNo.DONE
        !locked -> EarlyNo.NOT_LOCKED
        else -> null
    }

    /** The morning's wake check window: from 4 am (or an earlier alarm at [wakeMin]) until noon. */
    fun wakeCheckOpen(t: LocalDateTime, wakeMin: Int): Boolean {
        val mins = t.hour * 60 + t.minute
        return t.hour < 12 && mins >= minOf(Night.EARLIEST_CHECK_MIN, wakeMin)
    }

    /**
     * How much earlier the night that ends on [morning], starting at [base], starts: the biggest "Bedtime earlier"
     * penalty meant for that night ([bedtimeNight]; at most 3 hours). One started before 0.6.1 names no night: it
     * counts when it is on at the earlier start itself, so it never moves a start that has already passed.
     */
    fun earlierMin(penalties: List<ActivePenalty>, base: Long, morning: LocalDate? = null): Int {
        var best = 0
        for (p in penalties) {
            if (p.option.type != PType.EARLIER_CUTOFF) continue
            val m = bedtimeMin(p.option)
            val on = if (p.night.isEmpty()) p.activeAt(base - m * 60_000L)
            else p.accepted && p.endedEarlyAt == 0L && p.night == morning?.toString()
            if (on) best = maxOf(best, m)
        }
        return best
    }

    fun bedtimeMin(o: PenaltyOption): Int = o.minutes.coerceIn(0, 180)

    /**
     * The one night (its morning) an "Earlier bedtime" of [min] minutes that goes on at [on] moves: the first from
     * [first] whose earlier start is still ahead. [base]: a night's usual start, or null for one it can't move (an
     * exam night).
     */
    fun bedtimeNight(on: Long, first: LocalDate, min: Int, base: (LocalDate) -> Long?): LocalDate? =
        (0L..14L).map { first.plusDays(it) }.firstOrNull { m -> base(m)?.let { it - min * 60_000L > on } == true }

    /** Whether a plan change at [now] would make tonight's routines late at once: due at [old] before, [new] has passed. */
    fun keepsDue(now: LocalDateTime, old: LocalDateTime, new: LocalDateTime): Boolean = now.isBefore(old) && !now.isBefore(new)

    /** A blocked call goes through when the same number was tried within [Calls.EMERGENCY_WINDOW_MS] ([last] 0: never). */
    fun emergencyCall(last: Long, now: Long): Boolean = last > 0 && now - last <= Calls.EMERGENCY_WINDOW_MS
}

/**
 * The weekly plan (build 75): one start for Mon–Fri nights and one for Sat–Sun nights, the same every week. A night
 * goes by its evening, so a start after midnight on Friday's night still is a weekday one. Until a time is saved here
 * the older plan (a start for each week, [NightCore.rampWeek]) goes on. Unit-tested in NightDaysTest.
 */
object NightDays {
    private val NAMES = listOf("Mon – Fri", "Sat – Sun")

    fun name(i: Int): String = NAMES[i]

    /** Which of the two starts night [morning] has. */
    fun of(morning: LocalDate): Int = if (morning.minusDays(1).dayOfWeek.value >= 6) 1 else 0

    fun valid(l: List<Int>): Boolean = l.size == NAMES.size && l.all { it in 0 until 24 * 60 }

    fun encode(l: List<Int>): String = l.joinToString(",")

    /** Null: never saved, or not readable. */
    fun decode(s: String?): List<Int>? = s?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf(::valid)

    /**
     * The nights as Bedtime & wake shows them until it is edited: from the lock's start to the wake alarm ([wake], on
     * [alarm] days) or to [free]. Days are the calendar days they start on, except when only one start is after
     * midnight: a day would then have two, so that one counts from its evening ([DayGroup.start] past 24 h).
     */
    fun sleep(starts: List<Int>, alarm: Set<Int>, wake: Int, free: Int): List<DayGroup> {
        val late = starts.map { it < 12 * 60 }
        val mixed = late.any { it } && !late.all { it }
        return SchedCore.normalize(
            (1..7).groupBy({ evening ->
                val i = if (evening >= 6) 1 else 0
                (if (late[i] && mixed) starts[i] + 24 * 60 else starts[i]) to if (evening % 7 + 1 in alarm) wake else free
            }) { evening -> if (late[0] && !mixed) evening % 7 + 1 else evening }
                .map { (t, days) -> DayGroup(days, t.first, t.second) },
        )
    }
}

/** One day's wake alarm: its time (minutes after midnight) and whether [day] was one of the alarm days. */
data class DayWake(val day: LocalDate, val min: Int, val alarmDay: Boolean)

/**
 * A new wake time or new alarm days count from the first morning whose alarm is still ahead: a day whose old or new
 * alarm time has already passed keeps what it had, so saving an alarm never records a missed check, and study and
 * college (the same days) stay as they were that day too. Unit-tested in WakeDaysTest.
 */
object WakeDays {
    /** As far back as the partner's list of past days goes. */
    const val KEEP = 14

    fun find(kept: List<DayWake>, d: LocalDate): DayWake? = kept.firstOrNull { it.day == d }

    /** The days kept after the wake alarm went from [old] to [new] at [now]; [kept]: those kept before. */
    fun after(now: LocalDateTime, kept: List<DayWake>, old: UserAlarmCore.Wake, new: UserAlarmCore.Wake): List<DayWake> {
        val today = now.toLocalDate()
        val min = now.hour * 60 + now.minute
        return (KEEP downTo 0).mapNotNull { i ->
            val d = today.minusDays(i.toLong())
            val was = find(kept, d) ?: DayWake(d, old.min, d.dayOfWeek.value in old.days)
            was.takeIf { i > 0 || (was.alarmDay && was.min <= min) || (d.dayOfWeek.value in new.days && new.min <= min) }
        }
    }

    fun encode(l: List<DayWake>): String = l.joinToString(";") { "${it.day.toEpochDay()},${it.min},${if (it.alarmDay) 1 else 0}" }

    fun decode(s: String?): List<DayWake> = s.orEmpty().split(';').mapNotNull { e ->
        val p = e.split(',').mapNotNull { it.toLongOrNull() }
        if (p.size == 3) DayWake(LocalDate.ofEpochDay(p[0]), p[1].toInt(), p[2] == 1L) else null
    }
}

/**
 * The wake check's steps while it runs. They live outside the screen, so turning the phone, Back, or opening the check
 * again from Home or its note goes on from the same count. [open]: it began inside the morning's window. Unit-tested in
 * WakeRunTest.
 */
class WakeRun(val day: LocalDate, val test: Boolean, val open: Boolean) {
    var steps = 0
        private set
    /** The step counter's reading at 0 steps; negative: not read yet. */
    private var base = -1f

    /** The step detector saw one step. */
    fun step() { steps += 1 }

    /** The step counter reads [total] steps since the phone started. */
    fun counter(total: Float) {
        // Going on after a pause: steps taken while the screen was closed don't count.
        if (base < 0) base = total - steps
        steps = (total - base).toInt()
    }

    /** The screen stopped listening. */
    fun pause() { base = -1f }

    companion object {
        /** [run] while it is still this morning's check; else a new one (another day, or it began before the window opened). */
        fun of(run: WakeRun?, day: LocalDate, test: Boolean, open: Boolean): WakeRun =
            run?.takeIf { it.day == day && it.test == test && (it.open || !open) } ?: WakeRun(day, test, open)
    }
}
