package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The weekly plan's Mon–Fri and Sat–Sun starts. */
class NightDaysTest {
    private val mon = LocalDate.of(2026, 12, 21)
    private val alarm = setOf(1, 2, 3, 4, 5, 6)

    @Test fun aNightGoesByItsEvening() {
        // Mornings Mon..Sun: Monday's night began on Sunday.
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 1), (0L..6L).map { NightDays.of(mon.plusDays(it)) })
    }

    @Test fun onlyTwoRealTimesAreRead() {
        assertEquals(listOf(1290, 30), NightDays.decode(NightDays.encode(listOf(1290, 30))))
        for (s in listOf(null, "", "1290", "1290,1350,0", "1290,1440", "x,5")) assertNull("$s", NightDays.decode(s))
    }

    @Test fun bedtimeFollowsBothStarts() {
        assertEquals(
            listOf(DayGroup(listOf(1, 2, 3, 4, 5), 1290, 380), DayGroup(listOf(6), 1350, 540), DayGroup(listOf(7), 1350, 380)),
            NightDays.sleep(listOf(1290, 1350), alarm, 380, 540),
        )
        // Both after midnight: the days they really start on, as before.
        assertEquals(listOf(DayGroup((1..6).toList(), 30, 380), DayGroup(listOf(7), 30, 540)), NightDays.sleep(listOf(30, 30), alarm, 380, 540))
    }

    @Test fun oneStartAfterMidnightLosesNoNight() {
        val g = NightDays.sleep(listOf(1380, 30), alarm, 380, 540)
        assertTrue(DayTimes.validGroups(g)); assertEquals(g, SchedCore.normalize(g))
        val nights = (0L..6L).map { SchedCore.occurrence(RoutineId.SLEEP, g, mon.plusDays(it))!! }
        assertEquals(mon.atTime(23, 0), nights[0].start)
        assertEquals(mon.plusDays(6).atTime(0, 30), nights[5].start); assertEquals(mon.plusDays(6).atTime(9, 0), nights[5].end)
        assertEquals(mon.plusDays(7).atTime(0, 30), nights[6].start); assertEquals(mon.plusDays(7).atTime(6, 20), nights[6].end)
        assertEquals("12:30 am–6:20 am", SchedCore.timeText(g.last().start, g.last().end))
    }

    @Test fun theChangeReadsPlainlyAndOlderPhonesSendNone() {
        assertEquals("Night Lock weekly plan: Mon – Fri 9:30 pm, Sat – Sun 10:30 pm", CtlCore.what(CtlCore.Op.NIGHT_PLAN, CtlData(days = listOf(1290, 1350)), mon) { mon.atStartOfDay() })
        assertEquals("Night Lock weekly plan: week 1 12:30 am, week 2+ 11:00 pm", CtlCore.what(CtlCore.Op.NIGHT_PLAN, CtlData(ramp = listOf(30, 1380)), mon) { mon.atStartOfDay() })
        val old = JsonCfg.decodeFromString(NightView.serializer(), "{\"ramp\":[1380],\"rampStart\":\"2026-12-01\"}")
        assertTrue(old.days.isEmpty()); assertEquals(-1, old.movingTo)
        assertEquals(-1, JsonCfg.decodeFromString(AlarmsView.serializer(), "{\"on\":true}").wakeMin)
        assertEquals(BackupSchema.Kind.ROUTINE, BackupSchema.kind(BackupSchema.STORE, "night_days"))
    }
}
