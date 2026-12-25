package com.dedoom.app

import kotlinx.serialization.Serializable

/*
 * Steps and jog minutes counted all day, with no session (build 67). Plain Kotlin, unit-tested in
 * StepCoreTest. Android's step counter gives a running total since the phone started; each reading adds
 * what changed since the last one.
 *  - Steps: every step counts on the activity day it was taken (the day turns over at 5:00 am).
 *  - Jog minutes: a clock minute with [JOG_STEPS]+ steps, the same rule as a jog session. While readings
 *    arrive one after another, steps go to the minute they were taken. After a gap (the phone held its
 *    readings back), the steps of the gap count as jog minutes only if their average over the gap was a
 *    jogging pace, so a gap never counts more minutes than it lasted.
 */

@Serializable
data class StepState(
    /** The step counter's last reading, and when (epoch ms). -1: none yet. */
    val last: Long = -1,
    val lastAt: Long = 0,
    /** The clock minute being filled (epoch minute), and its steps so far. */
    val minute: Long = 0,
    val minuteSteps: Long = 0,
)

/** What a reading added: [steps] and [jogMin] for the day [dayOf] gave; [state] to keep. */
data class StepAdd(val state: StepState, val steps: Long, val jogMin: Int, val minuteDone: Long?)

object StepCore {
    const val JOG_STEPS = 140
    /** Readings closer together than this are one stream. */
    const val STREAM_MS = 90_000L
    /** A longer gap than this isn't read as jogging at all. */
    const val MAX_GAP_MS = 2 * 3600_000L
    /** A jump bigger than this between two readings is a counter glitch, not steps. */
    const val MAX_JUMP = 60_000L

    /** The sensor gets this long to hand over what it holds before a day is judged without it. */
    const val SENSOR_WAIT_MS = 10_000L

    /**
     * Whether judging a day whose [deadline] has passed must still wait for steps the sensor holds back.
     * [syncedAt]: the time up to which every reading is known to be in (0: never); [askedFor]: how long ago
     * the sensor was asked and hasn't answered (null: not asked).
     */
    fun waitForSensor(deadline: Long, syncedAt: Long, askedFor: Long?): Boolean =
        syncedAt < deadline && (askedFor == null || askedFor < SENSOR_WAIT_MS)

    /**
     * Adds the reading [value] taken at [at]. [jog]: whether jog minutes may count now (not while a workout
     * session counts its own). The first reading only sets the starting point; a reading lower than the last
     * means the phone restarted (the counter starts again from zero).
     */
    fun add(s: StepState, value: Long, at: Long, jog: Boolean = true): StepAdd {
        if (value < 0) return StepAdd(s, 0, 0, null)
        if (s.last < 0 || at < s.lastAt) return StepAdd(StepState(value, at, at / 60_000L, 0), 0, 0, null)
        val delta = if (value < s.last) value else value - s.last
        if (delta > MAX_JUMP) return StepAdd(StepState(value, at, at / 60_000L, 0), 0, 0, null)
        val gap = at - s.lastAt
        val min = at / 60_000L
        var jogMin = 0
        var minute = s.minute
        var minuteSteps = s.minuteSteps
        var done: Long? = null
        if (gap <= STREAM_MS) {
            if (min != minute) {
                if (minuteSteps >= JOG_STEPS && jog) { jogMin++; done = minute }
                minute = min
                minuteSteps = 0
            }
            minuteSteps += delta
        } else {
            // The minute being filled closes; the gap's steps are judged by their average pace.
            if (minuteSteps >= JOG_STEPS && jog) { jogMin++; done = minute }
            val gapMin = gap / 60_000L
            if (jog && gap <= MAX_GAP_MS && gapMin > 0 && delta / gapMin >= JOG_STEPS) jogMin += gapMin.toInt()
            minute = min
            minuteSteps = 0
        }
        return StepAdd(StepState(value, at, minute, minuteSteps), delta, jogMin, done)
    }
}
