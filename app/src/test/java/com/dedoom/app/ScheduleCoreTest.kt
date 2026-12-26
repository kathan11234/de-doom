package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** The weekly schedule, early wake and what a partner sees (0.3.9). Pure logic, no Android. */
class ScheduleCoreTest {
    private val mon = LocalDate.of(2026, 12, 14) // a Monday
    private fun at(d: LocalDate, h: Int, m: Int = 0): LocalDateTime = d.atTime(h, m)

    @Test fun timesAndDaysReadLikeTheMockups() {
        assertEquals("7:00 am", SchedCore.fmt(7 * 60))
        assertEquals("12:00 pm", SchedCore.fmt(12 * 60))
        assertEquals("12:30 am", SchedCore.fmt(30))
        assertEquals("6:00–7:00 pm", SchedCore.timeText(18 * 60, 19 * 60))
        assertEquals("8:00 am–2:00 pm", SchedCore.timeText(8 * 60, 14 * 60))
        assertEquals("11:00 pm–7:00 am", SchedCore.timeText(23 * 60, 7 * 60))
        assertEquals("12:30 am–9:00 am", SchedCore.timeText(30, 9 * 60))
        assertEquals("7:00 am", SchedCore.timeText(7 * 60, DayGroup.NO_END))
        assertEquals("Every day", SchedCore.daysText((1..7).toList()))
        assertEquals("Mon–Fri", SchedCore.daysText(listOf(5, 4, 3, 2, 1)))
        assertEquals("Mon, Wed, Fri", SchedCore.daysText(listOf(1, 3, 5)))
        assertEquals("Sat, Sun", SchedCore.daysText(listOf(6, 7)))
        assertEquals("Mon, Tue, Thu–Sun", SchedCore.daysText(listOf(1, 2, 4, 5, 6, 7)))
        assertEquals("Not scheduled", SchedCore.summary(emptyList()))
        assertEquals(
            "Mon–Fri · 6:00–7:00 pm; Sat · 10:00–11:00 am",
            SchedCore.summary(listOf(DayGroup(listOf(1, 2, 3, 4, 5), 18 * 60, 19 * 60), DayGroup(listOf(6), 600, 660))),
        )
    }

    @Test fun normalizeKeepsEachDayInOneGroupAndDropsEmptyOnes() {
        val g = SchedCore.normalize(
            listOf(
                DayGroup(listOf(6, 1, 1), 600, 660),
                DayGroup(listOf(1, 2), 18 * 60, 19 * 60), // Monday already taken above
                DayGroup(emptyList(), 0, 60),
                DayGroup(listOf(9, 0), 0, 60),
                DayGroup(listOf(3), 5000, -1),
            ),
        )
        assertEquals(listOf(listOf(1, 6), listOf(2), listOf(3)), g.map { it.days })
        assertEquals(DayGroup.LAST, g[2].start) // after midnight of its night at most (NightDays.sleep)
        assertEquals(DayGroup.NO_END, g[2].end)
        assertEquals(listOf(4, 5, 7), SchedCore.unscheduled(g))
    }

    @Test fun overnightSleepEndsTheNextMorning() {
        val sleep = listOf(DayGroup(SchedCore.ALL_DAYS, 23 * 60, 7 * 60))
        assertTrue(sleep[0].overnight)
        val o = SchedCore.occurrence(RoutineId.SLEEP, sleep, mon)!!
        assertEquals(at(mon, 23), o.start)
        assertEquals(at(mon.plusDays(1), 7), o.end)
        assertEquals(at(mon.plusDays(1), 7), SchedCore.wakeOn(sleep, mon.plusDays(1)))
        // A sleep starting after midnight ends the same morning.
        val late = listOf(DayGroup(SchedCore.ALL_DAYS, 30, 8 * 60))
        assertEquals(at(mon, 8), SchedCore.wakeOn(late, mon))
        // Days without sleep scheduled have no wake time.
        assertNull(SchedCore.wakeOn(listOf(DayGroup(listOf(1), 23 * 60, 7 * 60)), mon.plusDays(3)))
        assertNull(SchedCore.wakeOn(listOf(DayGroup(SchedCore.ALL_DAYS, 23 * 60)), mon))
    }

    @Test fun overlapsAreFoundIncludingLastNightsSleep() {
        val all = mapOf(
            RoutineId.SLEEP to listOf(DayGroup(SchedCore.ALL_DAYS, 23 * 60, 7 * 60)),
            RoutineId.WORKOUT to listOf(DayGroup(listOf(1), 6 * 60 + 30)), // inside the night before's sleep
            RoutineId.SCHOOL to listOf(DayGroup(listOf(1, 2), 8 * 60, 14 * 60)),
            RoutineId.STUDY to listOf(DayGroup(listOf(1), 14 * 60, 15 * 60), DayGroup(listOf(2), 13 * 60, 15 * 60)),
        )
        val monday = SchedCore.overlaps(all, mon).map { it.first.routine to it.second.routine }.toSet()
        assertEquals(setOf(RoutineId.SLEEP to RoutineId.WORKOUT), monday) // school→study touch, no overlap
        val tuesday = SchedCore.overlaps(all, mon.plusDays(1)).map { setOf(it.first.routine, it.second.routine) }
        assertEquals(listOf(setOf(RoutineId.SCHOOL, RoutineId.STUDY)), tuesday)
        // The day list is in time order.
        assertEquals(
            listOf(RoutineId.WORKOUT, RoutineId.SCHOOL, RoutineId.STUDY, RoutineId.SLEEP),
            SchedCore.day(all, mon).map { it.routine },
        )
    }

    @Test fun earlyWakeOpensOnlyInTheHoursBeforeTheWakeTime() {
        val wake = at(mon, 7)
        assertTrue(SchedCore.earlyWakeOpen(wake, at(mon, 6, 15)))
        assertTrue(SchedCore.earlyWakeOpen(wake, at(mon, 3)))
        assertFalse(SchedCore.earlyWakeOpen(wake, at(mon, 2, 59)))
        assertFalse(SchedCore.earlyWakeOpen(wake, at(mon, 7)))
        assertFalse(SchedCore.earlyWakeOpen(wake, at(mon, 9)))
    }

    @Test fun partnerStatusIsNeverInferredAsMissed() {
        // Excused wins; done next; missed only when the rules said so and the window has closed.
        assertEquals(SharedStatus.EXCUSED, ShareCore.status(done = true, excused = true, ruleMissed = true, windowClosed = true))
        assertEquals(SharedStatus.DONE, ShareCore.status(done = true, excused = false, ruleMissed = false, windowClosed = false))
        assertEquals(SharedStatus.UPCOMING, ShareCore.status(done = false, excused = false, ruleMissed = true, windowClosed = false))
        assertEquals(SharedStatus.MISSED, ShareCore.status(done = false, excused = false, ruleMissed = true, windowClosed = true))
        assertEquals(SharedStatus.NOT_LOGGED, ShareCore.status(done = false, excused = false, ruleMissed = false, windowClosed = true))
        // A word from a newer app, or a stale Upcoming from a day that is over: not logged, never missed.
        assertEquals(SharedStatus.NOT_LOGGED, SharedStatus.of("something-new"))
        val stale = SharedRoutine(mon.toString(), "workout", "upcoming", start = 18 * 60)
        assertEquals(SharedStatus.UPCOMING, ShareCore.shown(stale, mon))
        assertEquals(SharedStatus.NOT_LOGGED, ShareCore.shown(stale, mon.plusDays(1)))
    }

    @Test fun partnerDayShowsOnlySharedRoutinesInOrder() {
        val d = mon.toString()
        val sent = listOf(
            SharedRoutine(d, "sleep", "upcoming", start = 23 * 60, end = 7 * 60),
            SharedRoutine(d, "workout", "done", at = 1_000, start = 7 * 60),
            SharedRoutine(d, "study", "excused", start = 18 * 60),
            SharedRoutine(d, "school", "missed", start = 8 * 60 + 30),
            SharedRoutine(mon.plusDays(1).toString(), "workout", "upcoming", start = 7 * 60),
            SharedRoutine(d, "tasks", "done"), // not a routine: never shown
        )
        val shown = ShareCore.forDay(sent, listOf("workout", "school", "study", "sleep"), mon)
        assertEquals(listOf("workout", "school", "study", "sleep"), shown.map { it.id })
        // Sharing turned off for a routine: it disappears even if old data still has it.
        assertEquals(listOf("workout", "school", "sleep"), ShareCore.forDay(sent, listOf("workout", "school", "sleep"), mon).map { it.id })
        val fmt: (Long) -> String = { "7:12 am" }
        assertEquals(listOf("Done · 7:12 am", "Missed · 8:30 am", "Excused", "Upcoming · 11:00 pm"), shown.map { ShareCore.line(it, fmt) })
        assertEquals("Upcoming · due 11:00 pm", ShareCore.line(SharedRoutine(d, "workout", "upcoming", start = 23 * 60, due = true), fmt))
        assertEquals("Done", ShareCore.line(SharedRoutine(d, "workout", "done"), fmt))
    }

    @Test fun olderAppsIgnoreTheNewFieldsAndNewAppsReadOldMessages() {
        // An old message has no sharing: nothing to show, nothing inferred.
        val old = JsonCfg.decodeFromString(Wire.serializer(), """{"from":{"id":"a","name":"Sam"},"ts":1}""")
        assertTrue(old.sharing.isEmpty() && old.routines.isEmpty())
        // Nothing new is sent while sharing is off (defaults are not written).
        val plain = JsonCfg.encodeToString(Wire.serializer(), old)
        assertFalse(plain.contains("sharing") || plain.contains("routines"))
    }

    @Test fun backupKeepsTheScheduleButNeverReasonsOrSharing() {
        assertEquals(BackupSchema.Kind.ROUTINE, BackupSchema.kind(BackupSchema.DB, "sched_sleep"))
        assertEquals(BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.DB, "woke_2026-12-14"))
        assertEquals(BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.DB, "done_at_workout_2026-12-14"))
        assertNull(BackupSchema.kind(BackupSchema.DB, "excuse_2026-12-14"))
        assertNull(BackupSchema.kind(BackupSchema.DB, "share_routines"))
        assertNull(BackupSchema.kind(BackupSchema.DB, "sched_tasks"))
    }

    // ---------------- Adjust today and the rules ----------------

    /** A day after bedtime: workout not done, study day with study not done, wake check missed, late at college. */
    private val missedDay = DayFacts(wakeMissed = true, collegeLate = true, bedtimePassed = true, workoutDone = false, studyDay = true, studyDone = false)

    @Test fun anExcusedRoutineRecordsNoBreakAfterItsWindowCloses() {
        // Nothing excused: the existing rules, unchanged.
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY), JudgeCore.broken(missedDay, sickDay = false, excused = emptySet()))
        // Workout excused: its window (bedtime) has closed and it wasn't done, yet no break; the
        // unexcused study, wake check and college check-in still break as before.
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE, Rule.STUDY), JudgeCore.broken(missedDay, sickDay = false, excused = setOf(RoutineId.WORKOUT)))
        // Each routine covers only its own rule.
        assertEquals(listOf(Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY), JudgeCore.broken(missedDay, false, setOf(RoutineId.SLEEP)))
        assertEquals(listOf(Rule.WAKE, Rule.WORKOUT, Rule.STUDY), JudgeCore.broken(missedDay, false, setOf(RoutineId.SCHOOL)))
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT), JudgeCore.broken(missedDay, false, setOf(RoutineId.STUDY)))
        // All routines: nothing to judge that day.
        assertTrue(JudgeCore.broken(missedDay, false, RoutineId.entries.toSet()).isEmpty())
        // A late wake check is excused like a missed one.
        assertTrue(JudgeCore.broken(DayFacts(wakeLate = true), false, setOf(RoutineId.SLEEP)).isEmpty())
        // Sick days still excuse everything, as before.
        assertTrue(JudgeCore.broken(missedDay, sickDay = true, excused = emptySet()).isEmpty())
    }

    @Test fun anExcuseDoesNotCountAsDoneOrCarryOver() {
        // Before bedtime nothing is judged, excused or not: an excuse never makes a routine "done".
        val before = missedDay.copy(bedtimePassed = false)
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE), JudgeCore.broken(before, false, emptySet()))
        // Undone (the next day, or the excuse taken back): the normal rules apply again.
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY), JudgeCore.broken(missedDay, false, emptySet()))
        // Done routines are never broken, excused or not.
        val done = missedDay.copy(workoutDone = true, studyDone = true)
        assertEquals(listOf(Rule.WAKE, Rule.COLLEGE), JudgeCore.broken(done, false, setOf(RoutineId.WORKOUT)))
        assertEquals(Rule.WAKE, JudgeCore.ruleOf(RoutineId.SLEEP))
        assertEquals(Rule.COLLEGE, JudgeCore.ruleOf(RoutineId.SCHOOL))
    }

    @Test fun aPartnerSeesExcusedOnlyForSharedRoutinesAndNeverTheReason() {
        val d = mon.toString()
        val sent = listOf(SharedRoutine(d, "workout", "excused", start = 7 * 60), SharedRoutine(d, "study", "excused", start = 18 * 60))
        assertEquals(listOf("workout"), ShareCore.forDay(sent, listOf("workout"), mon).map { it.id })
        assertEquals("Excused", ShareCore.line(sent[0], { "" }))
        // Excused wins over a missed judgement; the shared record has no field for a reason.
        assertEquals(SharedStatus.EXCUSED, ShareCore.status(done = false, excused = true, ruleMissed = true, windowClosed = true))
        val json = JsonCfg.encodeToString(SharedRoutine.serializer(), sent[0])
        assertFalse(json.contains("SICK") || json.contains("reason"))
    }

    @Test fun aDayStaysAsItWasJudgedOnceItsWindowsClose() {
        val bed = mon.plusDays(1).atTime(0, 30)
        // Before noon nothing is settled; after noon the wake check is; from bedtime everything is.
        assertEquals(emptySet<Rule>(), JudgeCore.closed(mon, at(mon, 9), bed))
        assertEquals(setOf(Rule.WAKE), JudgeCore.closed(mon, at(mon, 12), bed))
        assertEquals(setOf(Rule.WAKE, Rule.COLLEGE, Rule.WORKOUT, Rule.STUDY), JudgeCore.closed(mon, bed, bed))
        val all = setOf(Rule.STUDY, Rule.WAKE)
        assertEquals("WAKE,STUDY", JudgeCore.encodeSettled(all))
        assertEquals(all, JudgeCore.decodeSettled(JudgeCore.encodeSettled(all)))
        assertEquals(emptySet<Rule>(), JudgeCore.decodeSettled(""))
        assertEquals(setOf(Rule.WAKE), JudgeCore.decodeSettled("WAKE,NOT_A_RULE"))
    }
    @Test fun timesWithoutDaysHoldUpSaveInsteadOfVanishing() {
        val full = DayGroup(listOf(1, 2), 600, 660)
        val empty = DayGroup(emptyList(), 700, 760)
        assertEquals(null, SchedCore.saveProblem(emptyList()))
        assertEquals(null, SchedCore.saveProblem(listOf(full)))
        assertEquals(listOf(1), SchedCore.incomplete(listOf(full, empty)))
        assertTrue(SchedCore.saveProblem(listOf(full, empty)) != null)
        assertFalse(DayTimes.validGroups(listOf(full, empty)))
        // Given days, or removed: it can be saved.
        assertEquals(null, SchedCore.saveProblem(listOf(full, empty.copy(days = listOf(5)))))
    }

    @Test fun aRestDayIsNeverBroken() {
        val f = DayFacts(bedtimePassed = true, workoutDay = false)
        assertEquals(emptySet<Rule>(), JudgeCore.broken(f, sickDay = false, excused = emptySet()).toSet())
        assertTrue(Rule.WORKOUT in JudgeCore.broken(f.copy(workoutDay = true), sickDay = false, excused = emptySet()))
    }

    /** H14: moving the start keeps the length. */
    @Test fun aNewStartMovesTheEndAlong() {
        val g = DayGroup(listOf(1), 18 * 60, 19 * 60)
        assertEquals(DayGroup(listOf(1), 20 * 60, 21 * 60), SchedCore.withStart(g, 20 * 60))
        assertEquals(DayGroup(listOf(1), 23 * 60 + 30, 30), SchedCore.withStart(g, 23 * 60 + 30))
        val sleep = DayGroup(listOf(1), 23 * 60, 7 * 60)
        assertEquals(DayGroup(listOf(1), 30, 8 * 60 + 30), SchedCore.withStart(sleep, 30))
        val open = DayGroup(listOf(1), 600)
        assertEquals(DayGroup.NO_END, SchedCore.withStart(open, 700).end)
    }

    /** H14: the preview sees a change made for one day. */
    @Test fun aDayMovedOnceShowsThereOnly() {
        val g = listOf(DayGroup(listOf(1, 2), 18 * 60, 19 * 60))
        val once = RoutineOnce(mon.toString(), RoutineId.WORKOUT.key, CtlCore.Once.MOVE, 20 * 60)
        val times = { r: RoutineId, d: LocalDate ->
            if (r == RoutineId.WORKOUT) OnceCore.moved(SchedCore.occurrence(r, g, d), once.takeIf { it.day == d.toString() }, d) else null
        }
        assertEquals(listOf(at(mon, 20)), SchedCore.day(times, mon).map { it.start })
        assertEquals(listOf(at(mon.plusDays(1), 18)), SchedCore.day(times, mon.plusDays(1)).map { it.start })
        assertTrue(SchedCore.overlaps(times, mon).isEmpty())
    }
}
