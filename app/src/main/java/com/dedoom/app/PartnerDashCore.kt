package com.dedoom.app

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * The Partner dashboard (PartnerDash.kt): what the partner's last update says about now. Plain Kotlin,
 * unit-tested in PartnerDashCoreTest.
 *
 * Nothing here is guessed. What wasn't sent is "Not shared", what hasn't arrived yet is "Waiting for sync", and
 * an old update keeps its time. A missing value is never a zero and never "off". Times that were already known
 * (a Night Lock's start and latest end, an unlock's end) still pass by themselves between two updates.
 */

/** The newest phone unlock, sent only while its owner shares it ([UnlockShare]). [at] 0: none since [since]. */
@Serializable
data class LastUnlock(val since: Long, val at: Long = 0)

/** "Share my phone unlocks", given for one link and only by the phone's own user. */
@Serializable
data class UnlockConsent(val link: String, val since: Long)

object UnlockShareCore {
    /** What goes to the partner: nothing without consent for [link], and never an unlock from before it. */
    fun payload(consent: UnlockConsent?, link: String?, last: Long): LastUnlock? =
        consent?.takeIf { it.link.isNotEmpty() && it.link == link }?.let { LastUnlock(it.since, if (last >= it.since) last else 0) }

    /** An unlock the partner hasn't got yet, sent at most every [every] ms, however often the phone is unlocked. */
    fun due(p: LastUnlock?, lastSent: Long, now: Long, every: Long = AppTimeView.FRESH_MS): Boolean =
        p != null && p.at > lastSent && now - lastSent >= every
}

object PartnerDash {
    /** One of the two readings. [value] with [unit] parts ("3h 18m"), or [status] words where there is no value. */
    data class Reading(val value: String = "", val note: String = "", val status: Boolean = false)

    const val NOT_SHARED = "Not shared"
    const val WAITING = "Waiting for sync"

    /** 11880 s: "3h 18m". */
    fun hm(sec: Long): String = (sec / 60).let { m -> if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" }

    /**
     * Today's screen time. [day]: what was kept for today (null: not read yet). [picked]: only these many apps are
     * shared (0: all). [left]: apps left out of the total. [dayStart]: midnight. "Today" only for a total that covers
     * all of today up to a current update.
     */
    fun screen(
        shared: Boolean, noAccess: Boolean, day: HistView.Day?, asOf: Long, dayStart: Long, now: Long,
        picked: Int = 0, left: Int = 0, time: (Long) -> String,
    ): Reading {
        if (!shared) return Reading(NOT_SHARED, "Screen time is off", status = true)
        val known = day?.takeIf { it.state == HistView.State.USED || it.state == HistView.State.ZERO }
        if (known == null || asOf < dayStart) return when {
            noAccess -> Reading("Not counted", "Usage access is off", status = true)
            else -> Reading(WAITING, if (asOf > 0) "No total for today yet" else "", status = true)
        }
        val until = if (noAccess || AppTimeView.usageStale(asOf, now)) time(asOf) else null
        val note = when {
            known.from > 0 && until != null -> "${time(known.from)} to $until"
            known.from > 0 -> "Since ${time(known.from)}"
            until != null -> "Until $until"
            known.gaps || left > 0 -> "Part of today"
            picked > 0 -> "In $picked app${if (picked == 1) "" else "s"}"
            else -> "Today"
        }
        return Reading(hm(known.total), note)
    }

    /** The last phone unlock, never the last sync. [lastSync]: how old what we know is. */
    fun unlock(u: LastUnlock?, linked: Boolean, guardOn: Boolean, lastSync: Long, now: Long, time: (Long) -> String, ago: (Long) -> String, asOf: (Long) -> String = time): Reading = when {
        !linked -> Reading(WAITING, status = true)
        u == null -> Reading(NOT_SHARED, "Unlocks are off", status = true)
        u.at <= 0 -> Reading("None yet", "Since ${time(u.since)}", status = true)
        !guardOn -> Reading(time(u.at), "Not recorded now")
        AppTimeView.stale(lastSync, now) -> Reading(time(u.at), "As of ${asOf(lastSync)}")
        else -> Reading(time(u.at), ago(u.at))
    }

    // ---------------- Night Lock ----------------

    enum class Lamp { ACTIVE, SCHEDULED, OFF, UNKNOWN }

    /** [next]: when this changes by itself (epoch ms), 0: only with an update. */
    data class NightState(val state: Lamp, val start: Long = 0, val ends: Long = 0, val off: Long = 0, val next: Long = 0) {
        val on get() = state == Lamp.ACTIVE
    }

    /**
     * The partner's Night Lock at [now], from the night their phone last sent at [ts]. Its start already has any
     * tonight-only change, exam night or partner change in it, and after an early wake check the phone sends the
     * next night. Once that night is over and nothing newer came, the next one isn't known.
     */
    fun night(n: NightNow?, ts: Long, now: Long): NightState {
        if (n == null || n.start <= 0) return NightState(Lamp.UNKNOWN)
        val end = n.ends
        fun s(st: Lamp, next: Long) = NightState(st, n.start, end, n.off, next)
        return when {
            end in 1..now -> s(Lamp.UNKNOWN, 0)
            n.off in 1..now -> s(Lamp.OFF, end)
            n.on -> s(Lamp.ACTIVE, end)
            now < n.start -> if (n.off in 1..n.start) s(Lamp.OFF, end) else s(Lamp.SCHEDULED, n.start)
            // Their phone said it wasn't on although its start had passed.
            n.start <= ts -> s(Lamp.OFF, end)
            else -> s(Lamp.ACTIVE, end)
        }
    }

    // ---------------- Emergency unlock ----------------

    /**
     * [until]: open until then, or 0. [ended]: when tonight's last one ended, or 0. [reason]: the one typed for the
     * unlock that runs. [mine]: I gave it. [known] false: nothing recent enough arrived to say there was none.
     */
    data class Emergency(val until: Long = 0, val ended: Long = 0, val reason: String = "", val mine: Boolean = false, val known: Boolean = true) {
        fun on(now: Long) = until > now
    }

    /** An unlock I gave through partner controls, once their phone applied it. */
    data class Given(val at: Long, val minutes: Int, val reason: String)

    /**
     * Only emergency unlocks: never bonus hours, extra time or a daily limit's minutes ([Wire.unlockUntil] mixes them).
     * [view]: the exact end from the partner's phone, -1 when it doesn't send it; then the end comes from the
     * emergency unlocks themselves, as their phone adds them up ([RulesCore.unlockEnd]). [tonight]: whether a time is in this activity day.
     */
    fun emergency(view: Long, requests: List<Request>, given: List<Given>, current: Boolean, now: Long, tonight: (Long) -> Boolean): Emergency {
        val all = (requests.filter { it.kind == RKind.UNLOCK && it.instant }.map { Given(it.at, it.minutes, it.reason) to false } + given.map { it to true }).sortedBy { it.first.at }
        var sum = 0L
        for ((g, _) in all) sum = RulesCore.unlockEnd(g.at, g.minutes, if (sum > g.at) sum else 0L)
        val run = if (view >= 0) view else sum
        if (run > now) {
            // The newest one is what runs now, unless its own minutes are long over.
            val (g, mine) = all.lastOrNull()?.takeIf { sum > now } ?: return Emergency(until = run)
            return Emergency(until = run, reason = g.reason.trim(), mine = mine)
        }
        val ended = run.takeIf { it > 0 && tonight(it) } ?: 0L
        return Emergency(ended = ended, known = current || ended > 0)
    }

    /** "06:38", and "1:12:08" from an hour on. */
    fun clock(leftMs: Long): String {
        val s = ((leftMs + 999) / 1000).coerceAtLeast(0)
        fun two(v: Long) = v.toString().padStart(2, '0')
        return if (s >= 3600) "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}" else "${two(s / 60)}:${two(s % 60)}"
    }

    // ---------------- Bedtime, sleep and alarms ----------------

    /** A bedtime and when it ends (null: no wake time set). */
    data class Bed(val start: LocalDateTime, val end: LocalDateTime?)

    /**
     * The bedtime that is on or comes next. [shared]: the Sleep days their phone sends while Sleep is shared (with
     * one-day changes already in them); [groups]: the weekly times it sends while I may manage Bedtime. Null: none.
     */
    fun bed(shared: List<SharedRoutine>, groups: List<DayGroup>, now: LocalDateTime): Bed? {
        val today = now.toLocalDate()
        for (i in -1L..7L) {
            val day = today.plusDays(i)
            val r = shared.firstOrNull { it.id == RoutineId.SLEEP.key && it.day == day.toString() && it.start >= 0 && !it.due }
            val b = if (r != null) {
                val start = (ShareCore.startDay(r) ?: day).atStartOfDay().plusMinutes(r.start.toLong())
                Bed(start, if (r.end < 0) null else start.toLocalDate().atStartOfDay().plusMinutes(r.end.toLong()).let { if (it.isAfter(start)) it else it.plusDays(1) })
            } else SchedCore.occurrence(RoutineId.SLEEP, groups, day)?.let { Bed(it.start, it.end) }
            if (b != null && (b.end ?: b.start.plusHours(9)).isAfter(now)) return b
        }
        return null
    }

    /** Last night, worked out on their phone from its use: an estimate, and only sent while Sleep is shared. */
    data class Slept(val asleep: Long, val woke: Long, val min: Int)

    /** The night that ended on one of [mornings], or null. */
    fun slept(shared: List<SharedRoutine>, mornings: Set<LocalDate>, dayOf: (Long) -> LocalDate): Slept? =
        shared.filter { it.id == RoutineId.SLEEP.key && it.startAt > 0 && it.endAt > it.startAt && it.activeMin > 0 && dayOf(it.endAt) in mornings }
            .maxByOrNull { it.endAt }?.let { Slept(it.startAt, it.endAt, it.activeMin) }

    /** 452: "7 h 32 min". */
    fun hours(min: Int): String = when {
        min < 60 -> "$min min"
        min % 60 == 0 -> "${min / 60} h"
        else -> "${min / 60} h ${min % 60} min"
    }

    /**
     * What the alarm pill can say. [NONE]: nothing is set to ring. [NONE_SENT]: nothing in the list, but a phone before
     * build 75 doesn't send its wake alarm.
     */
    enum class Ring { NOT_SHARED, OFF, NONE, NONE_SENT, SET }

    /** The next ring, and [other]: the next one of the other kind (the wake alarm, or the soonest of the rest). */
    data class NextAlarm(val state: Ring, val alarm: UserAlarm? = null, val at: LocalDateTime? = null, val other: Pair<UserAlarm, LocalDateTime>? = null)

    const val WAKE_ID = "wake"

    /** Whether [v]'s wake alarm rings on [day]. */
    private fun wakes(v: AlarmsView, day: LocalDate) = v.wakeMin in 0 until 24 * 60 && day.dayOfWeek.value in v.wakeDays && day.toString() !in v.wakeOff

    /** The wake alarm of the morning [day] (minutes after midnight), or null: none rings then. */
    fun wakeOn(v: AlarmsView, day: LocalDate): Int? = v.wakeMin.takeIf { v.on && wakes(v, day) }

    /** The next of their alarms, the wake alarm among them (sent while I may manage Alarms). */
    fun alarm(v: AlarmsView?, now: LocalDateTime): NextAlarm {
        if (v == null) return NextAlarm(Ring.NOT_SHARED)
        if (!v.on) return NextAlarm(Ring.OFF)
        val rest = UserAlarmCore.nextOfAll(v.list, now)
        val wake = (0L..7L).map { now.toLocalDate().plusDays(it) }.filter { wakes(v, it) }
            .map { it.atStartOfDay().plusMinutes(v.wakeMin.toLong()) }.firstOrNull { it.isAfter(now) }
            ?.let { UserAlarm(WAKE_ID, v.wakeMin, v.wakeDays, label = "Wake alarm") to it }
        val all = listOfNotNull(wake, rest).sortedBy { it.second }
        val (a, at) = all.firstOrNull() ?: return NextAlarm(if (v.wakeMin < 0) Ring.NONE_SENT else Ring.NONE)
        return NextAlarm(Ring.SET, a, at, all.getOrNull(1))
    }

    /** What the Night Lock card can answer: an exam night, or more time for the night. Oldest first. */
    fun nightAsks(requests: List<Request>): List<Request> =
        requests.filter { it.kind == RKind.EXAM || it.more == Request.MORE_NIGHT }.sortedBy { it.at }

    /**
     * An exam night I approved for [morning] that their phone hasn't said it applied: its cutoff in minutes, or -1.
     * Until then the card still shows the start their phone uses.
     */
    fun approved(requests: List<Request>, decisions: List<Decision>, morning: String): Int {
        val r = requests.lastOrNull { it.kind == RKind.EXAM && it.day == morning && it.status == RStatus.PENDING } ?: return -1
        return decisions.lastOrNull { it.targetId == r.id }?.takeIf { it.approve }?.cutoffMin ?: -1
    }

    /** "Manage Meera's phone", "Manage partner's phone" while no name is known. */
    fun owner(name: String, unnamed: String): String = if (name == unnamed || name.isBlank()) "partner" else name.trim()
}
