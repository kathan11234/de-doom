package com.dedoom.app

import java.time.LocalDate
import java.time.LocalDateTime

/*
 * Night Lock's morning end ("Lock ends at"). Plain Kotlin (no Android), unit-tested in NightEndCoreTest.
 *
 * Without a saved end time a night ends as it always has: by the wake check, or by itself at noon on alarm days
 * and at the no-alarm unlock time (Settings › Routines) on other days. Once an end time is saved it is the one
 * automatic unlock, every morning, alarm or not; the wake check can still end the night earlier. It is never an
 * alarm and never changes how the wake check is judged.
 *
 * A night runs from noon to noon ([Night.morningOf]); a start from noon on is the evening before its morning, an
 * earlier one is on the morning itself (12:30 am is after 11:30 pm). The end is always on the morning, so it has
 * to come after every start it applies to.
 *
 * A schedule edit (the weekly plan, the end time, the no-alarm unlock, alarm days) never shortens or stretches a
 * night that has already begun: that night keeps the start and end it had ([Hold]), and the edit counts from the
 * next one.
 */
object NightEnd {
    /** The end can be from 4:00 am (when the wake check opens) to 12:00 pm (when the night is over). */
    const val EARLIEST = 4 * 60
    const val LATEST = 12 * 60
    const val NOT_SET = -1
    const val TEXT = "The lock can end from 4:00 am to 12:00 pm."

    fun allowed(min: Int): Boolean = min in EARLIEST..LATEST

    /** Where a start time of day falls within its night: minutes after the noon before (9:00 pm = 540, 12:30 am = 750). */
    fun startPos(min: Int): Int = if (min >= 12 * 60) min - 12 * 60 else min + 12 * 60

    /** Where an end time (always on the morning) falls within its night: 6:30 am = 1110, 12:00 pm = 1440. */
    fun endPos(min: Int): Int = min + 12 * 60

    /** The first of [starts] (minutes after midnight) at or after [endMin], or null when all come before it. */
    fun clash(endMin: Int, starts: Iterable<Int>): Int? =
        if (endMin < 0) null else starts.firstOrNull { it in 0 until 24 * 60 && startPos(it) >= endPos(endMin) }

    /**
     * When night [morning] ends by itself: the saved [endMin] every morning, or without one, noon on alarm days and
     * [noAlarmMin] on other days (as before build 62).
     */
    fun autoEnd(morning: LocalDate, endMin: Int, alarmDay: Boolean, noAlarmMin: Int): LocalDateTime = when {
        endMin >= 0 -> morning.atStartOfDay().plusMinutes(endMin.toLong())
        alarmDay -> morning.atTime(12, 0)
        else -> morning.atStartOfDay().plusMinutes(noAlarmMin.toLong())
    }

    /** Why an end time can't be saved. */
    sealed class No {
        /** Outside 4:00 am to 12:00 pm. */
        object Range : No()
        /** A start it would apply to ([startMin]) is at or after it; [place]: its place in the weekly plan (1-based), 0: tonight's own start. */
        data class Start(val startMin: Int, val place: Int) : No()
    }

    /**
     * Whether [endMin] can be saved, given the weekly plan's [starts] and, when the end would apply tonight, tonight's
     * start if it differs from the plan ([tonightStartMin], -1: none).
     */
    fun check(endMin: Int, starts: List<Int>, tonightStartMin: Int = -1): No? {
        if (!allowed(endMin)) return No.Range
        starts.forEachIndexed { i, s -> if (clash(endMin, listOf(s)) != null) return No.Start(s, i + 1) }
        if (tonightStartMin >= 0 && clash(endMin, listOf(tonightStartMin)) != null) return No.Start(tonightStartMin, 0)
        return null
    }

    /**
     * A weekly plan edit against a saved [endMin]: the index of the first start changed from [old] that would start at
     * or after the end, or null. Starts left as they were pass (they were checked when the end was saved).
     */
    fun planClash(endMin: Int, old: List<Int>, new: List<Int>): Int? =
        if (endMin < 0) null else new.indices.firstOrNull { i -> old.getOrNull(i) != new[i] && clash(endMin, listOf(new[i])) != null }

    /**
     * A night kept as it was when a schedule edit came after it had begun: [start] the planned start it had (the
     * weekly plan with any penalty, epoch ms) and [end] its automatic end (epoch ms). [since]: an exam night opened
     * this kept night then, until [start] (epoch ms; 0: none did).
     */
    data class Hold(val morning: LocalDate, val start: Long, val end: Long, val since: Long = 0) {
        fun encode() = "$morning,$start,$end" + if (since > 0) ",$since" else ""

        companion object {
            fun decode(s: String?): Hold? = runCatching {
                val p = s!!.split(",")
                Hold(LocalDate.parse(p[0]), p[1].toLong(), p[2].toLong(), p.getOrNull(3)?.toLong() ?: 0).takeIf { it.start > 0 && it.end >= it.start }
            }.getOrNull()
        }
    }

    /**
     * Whether a schedule edit made at [now] has to keep night [morning] as it is: it has begun ([now] at or after its
     * actual start [start], partner changes included). Then it is either locked now, or it already ended (wake check
     * or its end time) and must not come back.
     */
    fun mustHold(now: Long, start: Long): Boolean = now >= start

    /** Whether [h] still counts at [now]: its night has begun, at its one-night start [own] (0: none) or its planned one. */
    fun holds(h: Hold, own: Long, now: Long): Boolean = mustHold(now, if (h.since > 0) h.since else if (own > 0) own else h.start)

    /**
     * Whether an exam night approved at [now] sets tonight's start to [until]: the night hasn't begun ([begun]), or it
     * is [locked] and [until] is still ahead, so the lock opens and comes back then. Never once [until] has passed, nor
     * for a night that already ended.
     */
    fun examCounts(begun: Boolean, locked: Boolean, now: Long, until: Long): Boolean = !begun || locked && now < until
}
