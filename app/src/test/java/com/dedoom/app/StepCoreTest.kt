package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Test

class StepCoreTest {
    private val t0 = 1_000_000_000L * 60_000L // a whole minute

    /** Readings every 10 s with [perMin] steps a minute, for [minutes]. */
    private fun walk(s0: StepState, from: Long, start: Long, perMin: Int, minutes: Int, jog: Boolean = true): Triple<StepState, Long, Int> {
        var s = s0
        var steps = 0L
        var jogMin = 0
        var v = start
        for (i in 1..minutes * 6) {
            v += perMin / 6
            val r = StepCore.add(s, v, from + i * 10_000L, jog)
            s = r.state
            steps += r.steps
            jogMin += r.jogMin
        }
        return Triple(s, steps, jogMin)
    }

    @Test fun firstReadingOnlySetsTheStart() {
        val r = StepCore.add(StepState(), 5000, t0)
        assertEquals(0L, r.steps)
        assertEquals(5000L, r.state.last)
    }

    @Test fun stepsAddUpAndJoggingMinutesCount() {
        val s = StepCore.add(StepState(), 1000, t0).state
        val (_, steps, jog) = walk(s, t0, 1000, 150, 10)
        assertEquals(1500L, steps)
        // Readings from 0:10 to 10:00: the first minute only had 50 s of it, and the minute that began
        // at 10:00 is still open, so minutes 1 to 9 count.
        assertEquals(9, jog)
    }

    @Test fun walkingIsStepsButNotJogMinutes() {
        val s = StepCore.add(StepState(), 0, t0).state
        val (_, steps, jog) = walk(s, t0, 0, 90, 10)
        assertEquals(900L, steps)
        assertEquals(0, jog)
    }

    @Test fun noJogMinutesDuringAWorkoutSession() {
        val s = StepCore.add(StepState(), 0, t0).state
        val (_, steps, jog) = walk(s, t0, 0, 150, 5, jog = false)
        assertEquals(750L, steps)
        assertEquals(0, jog)
    }

    @Test fun aGapCountsByItsAveragePace() {
        val s = StepCore.add(StepState(), 0, t0).state
        // 20 minutes held back, 3,200 steps: 160 a minute, so 20 jog minutes.
        val r = StepCore.add(s, 3200, t0 + 20 * 60_000L)
        assertEquals(3200L, r.steps)
        assertEquals(20, r.jogMin)
        // 60 minutes, 3,000 steps: 50 a minute, no jog minutes (the steps still count).
        val r2 = StepCore.add(r.state, 6200, t0 + 80 * 60_000L)
        assertEquals(3000L, r2.steps)
        assertEquals(0, r2.jogMin)
    }

    @Test fun restartAndGlitches() {
        val s = StepCore.add(StepState(), 8000, t0).state
        // The phone restarted: the counter starts again from 0.
        val r = StepCore.add(s, 40, t0 + 30_000L)
        assertEquals(40L, r.steps)
        // A huge jump is a glitch: nothing counts, it becomes the new start.
        val g = StepCore.add(r.state, 500_000, t0 + 60_000L)
        assertEquals(0L, g.steps)
        assertEquals(500_000L, g.state.last)
        // The clock set back: a new start.
        assertEquals(0L, StepCore.add(g.state, 500_100, t0).steps)
    }

    /** H8: a day is judged only once the sensor has handed over the steps from before its deadline. */
    @Test fun judgingWaitsForTheSensorButNotForEver() {
        val d = 1_000_000L
        org.junit.Assert.assertTrue("never asked", StepCore.waitForSensor(d, 0, null))
        org.junit.Assert.assertTrue("asked, no answer yet", StepCore.waitForSensor(d, d - 1, 2_000))
        org.junit.Assert.assertFalse("all in", StepCore.waitForSensor(d, d, null))
        org.junit.Assert.assertFalse("no answer", StepCore.waitForSensor(d, 0, StepCore.SENSOR_WAIT_MS))
    }
}
