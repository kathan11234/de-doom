package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Workout, fitness and goal texts (H20, H22, H23). */
class WorkoutTextTest {
    private val plan = WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(20, 25))))

    @Test fun aPlanChangeSaysWhatItWas() {
        assertNull(WorkoutCore.changeText(plan, plan, 0))
        assertEquals("20 push-ups → 10 push-ups", WorkoutCore.changeText(plan, WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(10)))), 0))
        assertEquals("20 push-ups, changed for later weeks", WorkoutCore.changeText(plan, WorkoutPlan(false, listOf(WItem(WType.PUSHUPS, listOf(20, 30)))), 0))
    }

    @Test fun anEmptyFitnessResultIsLeftOut() {
        assertEquals("30 push-ups", WorkoutCore.fitnessText(FitnessEntry("2026-12", pushups = 30)))
        assertEquals("30 push-ups · 12 min jog", WorkoutCore.fitnessText(FitnessEntry("2026-12", 30, 0, 12)))
    }

    @Test fun progressReadsInOrder() {
        assertEquals("12 of 20 push-ups", Workout.ofGoal(WType.PUSHUPS, 12, 20))
        assertEquals("8 of 15 min jog", Workout.ofGoal(WType.JOG, 8, 15))
    }

    @Test fun goalsReadTheSameOnBothPages() {
        assertEquals(listOf("30 min", "45 min", "1 h", "1 h 30", "2 h", "3 h", "4 h", "6 h"), Study.GOALS.map { Study.goalText(it) })
    }
}
