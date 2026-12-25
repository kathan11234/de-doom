package com.dedoom.app

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Alarms switch, against a fake scheduler: nothing here touches AlarmManager, and no real alarm or
 * reminder is ever set or rung.
 */
class AlarmsCoreTest {
    /** Records every call; [pending] is what a real AlarmManager would still hold. */
    private class FakeScheduler : AlarmPort {
        val calls = mutableListOf<String>()
        val pending = mutableMapOf<DeDoomAlarm, Long>()
        override fun setAlarmClock(alarm: DeDoomAlarm, atMs: Long) { calls += "clock $alarm $atMs"; pending[alarm] = atMs }
        override fun setExact(alarm: DeDoomAlarm, atMs: Long) { calls += "exact $alarm $atMs"; pending[alarm] = atMs }
        override fun cancel(alarm: DeDoomAlarm) { calls += "cancel $alarm"; pending.remove(alarm) }
    }

    /** A phone with its switch, its alarm screen and its notifications, all in memory. */
    private class Phone(initial: Boolean? = null) {
        val port = FakeScheduler()
        var stored: Boolean? = initial
        val on get() = AlarmPlan.read(stored)
        var ringing = false
        val shown = mutableSetOf("alarm", "leave")
        val order = mutableListOf<String>()
        val silencer = object : AlarmSilencer {
            override fun stopRinging() { order += "stop"; ringing = false }
            override fun dismissNotifications() { order += "dismiss"; shown.clear() }
        }
        val save: (Boolean) -> Unit = { order += "save $it"; stored = it }

        /** One Scheduler.scheduleAll pass, with the next times a typical week gives. */
        fun reschedule() = AlarmPlan.schedule(port, on, wake = WAKE_AT, night = NIGHT_AT, leave = LEAVE_AT)

        /** AlarmReceiver for the wake alarm, on an alarm day not yet checked. */
        fun wakeFires(test: Boolean = false) {
            if (AlarmPlan.shouldRing(on, test, alarmDay = true, wakeDone = false) && AlarmPlan.mayRing(on)) ringing = true
            reschedule()
        }

        fun leaveFires(): Boolean = AlarmPlan.shouldRemindLeave(on, college = true).also { reschedule() }
    }

    companion object {
        const val WAKE_AT = 1_000L
        const val NIGHT_AT = 2_000L
        const val LEAVE_AT = 3_000L
    }

    @Test fun offByDefaultForNewInstallsAndUpdates() {
        // Nothing stored: a new install, or a phone updating from 0.3.5 (which never had the switch).
        assertFalse(AlarmPlan.read(null))
        assertFalse(AlarmPlan.read(false))
        assertTrue(AlarmPlan.read(true))
    }

    @Test fun offNeverSchedulesAWakeAlarmOrReminder() {
        val p = Phone()
        p.reschedule()
        assertEquals(mapOf(DeDoomAlarm.NIGHT to NIGHT_AT, DeDoomAlarm.WAKE_NOTE to WAKE_AT), p.port.pending.toMap())
        assertTrue(p.port.calls.none { it.startsWith("clock") })
        assertTrue("cancel WAKE" in p.port.calls && "cancel LEAVE" in p.port.calls)
    }

    @Test fun updatingFrom035CancelsAlarmsItLeftBehind() {
        val p = Phone()
        // 0.3.5 had set these; the update's first pass (MY_PACKAGE_REPLACED) runs with the switch Off.
        p.port.pending += mapOf(DeDoomAlarm.WAKE to 1L, DeDoomAlarm.LEAVE to 3L, DeDoomAlarm.NIGHT to 2L)
        p.reschedule()
        assertEquals(mapOf(DeDoomAlarm.NIGHT to NIGHT_AT, DeDoomAlarm.WAKE_NOTE to WAKE_AT), p.port.pending.toMap())
    }

    @Test fun offLeavesOnlyAQuietWakeNoteAndOnRemovesIt() {
        // Off: no alarm and no sound, only the quiet note at the wake time (the wake check is still judged).
        assertTrue(AlarmPlan.shouldNoteWake(alarmsOn = false, alarmDay = true, wakeDone = false))
        assertFalse(AlarmPlan.shouldNoteWake(alarmsOn = false, alarmDay = true, wakeDone = true))
        assertFalse(AlarmPlan.shouldNoteWake(alarmsOn = true, alarmDay = true, wakeDone = false))
        val p = Phone()
        p.reschedule()
        AlarmPlan.turnOn(p.save) { p.reschedule() }
        assertFalse(DeDoomAlarm.WAKE_NOTE in p.port.pending)
    }

    @Test fun onSchedulesWithTheSavedTimes() {
        val p = Phone(initial = true)
        p.reschedule()
        assertEquals(mapOf(DeDoomAlarm.WAKE to WAKE_AT, DeDoomAlarm.NIGHT to NIGHT_AT, DeDoomAlarm.LEAVE to LEAVE_AT), p.port.pending.toMap())
    }

    @Test fun turningOffStopsTheRingingAlarmAndCancelsEverythingPending() {
        val p = Phone(initial = true)
        p.reschedule()
        p.wakeFires()
        assertTrue(p.ringing)
        AlarmPlan.turnOff(p.save, p.silencer, p.port)
        assertFalse(p.ringing)
        assertTrue(p.shown.isEmpty())
        assertEquals(mapOf(DeDoomAlarm.NIGHT to NIGHT_AT), p.port.pending.toMap())
        // Off is saved before anything else, so nothing running meanwhile can ring.
        assertEquals("save false", p.order.first())
        assertEquals(false, p.stored)
    }

    @Test fun whileOffNothingFiresOrComesBack() {
        val p = Phone(initial = true)
        p.reschedule()
        AlarmPlan.turnOff(p.save, p.silencer, p.port)
        // An alarm already queued in the system still arrives: it must not ring, and must not reschedule.
        p.wakeFires()
        p.wakeFires(test = true)
        assertFalse(p.ringing)
        assertFalse(p.leaveFires())
        assertEquals(mapOf(DeDoomAlarm.NIGHT to NIGHT_AT, DeDoomAlarm.WAKE_NOTE to WAKE_AT), p.port.pending.toMap())
        // Restart, reboot, app update, clock change, restore: each is one more pass. Still nothing.
        repeat(5) { p.reschedule() }
        assertEquals(mapOf(DeDoomAlarm.NIGHT to NIGHT_AT, DeDoomAlarm.WAKE_NOTE to WAKE_AT), p.port.pending.toMap())
        // The alarm screen opened from a stale notification stays silent.
        assertFalse(AlarmPlan.mayRing(p.on))
    }

    @Test fun nightLockKeepsItsOwnScheduleEitherWay() {
        for (stored in listOf(null, false, true)) {
            val p = Phone(stored)
            p.reschedule()
            assertEquals(NIGHT_AT, p.port.pending[DeDoomAlarm.NIGHT])
        }
        val p = Phone(initial = true)
        AlarmPlan.turnOff(p.save, p.silencer, p.port.also { it.pending[DeDoomAlarm.NIGHT] = NIGHT_AT })
        assertEquals(NIGHT_AT, p.port.pending[DeDoomAlarm.NIGHT])
        assertTrue(p.port.calls.none { it == "cancel NIGHT" })
    }

    @Test fun onlyTheSwitchTurnsThemOnAgain() {
        val p = Phone()
        AlarmPlan.turnOn(p.save) { p.reschedule() }
        assertEquals(true, p.stored)
        assertEquals(WAKE_AT, p.port.pending[DeDoomAlarm.WAKE])
        assertEquals(LEAVE_AT, p.port.pending[DeDoomAlarm.LEAVE])
    }

    @Test fun ringingRulesWhenOn() {
        assertTrue(AlarmPlan.shouldRing(true, test = false, alarmDay = true, wakeDone = false))
        assertFalse(AlarmPlan.shouldRing(true, test = false, alarmDay = false, wakeDone = false))
        assertFalse(AlarmPlan.shouldRing(true, test = false, alarmDay = true, wakeDone = true))
        assertFalse(AlarmPlan.shouldRemindLeave(true, college = false))
        assertTrue(AlarmPlan.shouldRemindLeave(true, college = true))
        assertFalse(AlarmPlan.shouldRemindLeave(false, college = true))
    }

    // ---------------------------------------------------------------- no college today

    private val monday = java.time.LocalDate.of(2026, 12, 21)
    private val school = { d: java.time.LocalDate -> d.dayOfWeek.value <= 5 }

    @Test fun noCollegeTodayMovesTheLeaveReminderAndUndoBringsItBack() {
        val now = monday.atTime(6, 0)
        assertEquals(monday.atTime(8, 0), AlarmPlan.nextLeave(now, 8 * 60, school))
        assertEquals(monday.plusDays(1).atTime(8, 0), AlarmPlan.nextLeave(now, 8 * 60) { school(it) && it != monday })
        // Undone after the time to leave: today's is no longer relevant.
        assertEquals(monday.plusDays(1).atTime(8, 0), AlarmPlan.nextLeave(monday.atTime(9, 0), 8 * 60, school))
        assertEquals(null, AlarmPlan.nextLeave(now, 8 * 60) { false })
    }

    @Test fun aLeaveReminderSetBeforeIsCancelledAndTheWakeAlarmStays() {
        val p = Phone()
        AlarmPlan.turnOn(p.save) { p.reschedule() }
        AlarmPlan.schedule(p.port, true, wake = WAKE_AT, night = NIGHT_AT, leave = null)
        assertFalse(DeDoomAlarm.LEAVE in p.port.pending)
        assertEquals(WAKE_AT, p.port.pending[DeDoomAlarm.WAKE])
        p.reschedule()
        assertEquals(LEAVE_AT, p.port.pending[DeDoomAlarm.LEAVE])
    }

    @Test fun withNoAlarmDaysTheWakeAlarmSetBeforeIsCancelled() {
        val p = Phone(initial = true)
        p.reschedule()
        AlarmPlan.schedule(p.port, true, wake = null, night = NIGHT_AT, leave = null)
        assertFalse(DeDoomAlarm.WAKE in p.port.pending)
    }

    @Test fun theTextAndTheButtonNameTheSameBlock() {
        assertEquals(UserAlarms.Block.OFF, UserAlarms.block(on = false, exact = false, notify = false, fullScreen = false))
        assertEquals(UserAlarms.Block.NOTIFY, UserAlarms.block(on = true, exact = false, notify = false, fullScreen = false))
        assertEquals(UserAlarms.Block.EXACT, UserAlarms.block(on = true, exact = false, notify = true, fullScreen = false))
        assertNull(UserAlarms.block(on = true, exact = true, notify = true, fullScreen = true))
        assertTrue(UserAlarms.blocker(on = false, exact = true, notify = false, fullScreen = true)!!.startsWith("Alarms are off"))
    }

    @Test fun theSwitchSaysTheWakeCheckMayStillBeDue() {
        assertTrue("wake check may still be due" in AlarmPlan.switchText(true))
        assertTrue("wake check may still be due" in AlarmPlan.switchText(false))
    }

    // ---------------------------------------------------------------- backups

    /** A backup made elsewhere (or edited) that tries to carry the switch, in every place it could. */
    private fun sneakyBackup(): String = buildJsonObject {
        put("format", BackupSchema.FORMAT)
        put("app", "de-doom")
        put("created", 42L)
        put(
            "files",
            BackupSchema.encodeFiles(
                mapOf(
                    "dedoom_alarms" to mapOf("on" to PV.B(true)),
                    BackupSchema.STORE to mapOf("on" to PV.B(true), "alarms_on" to PV.B(true), "wake_min" to PV.I(380)),
                    BackupSchema.DB to mapOf("alarms_on" to PV.B(true)),
                ),
            ),
        )
    }.toString()

    @Test fun theSwitchIsNeverInABackup() {
        assertFalse("dedoom_alarms" in BackupSchema.FILES)
        assertNull(BackupSchema.kind("dedoom_alarms", "on"))
        for (f in BackupSchema.FILES) for (k in listOf("on", "alarms_on")) assertNull(BackupSchema.kind(f, k))
        val made = BackupSchema.parse(
            BackupSchema.snapshot(mapOf("dedoom_alarms" to mapOf("on" to PV.B(true)), BackupSchema.STORE to mapOf("on" to PV.B(true))), 1),
        )!!
        assertTrue(made.files.values.all { it.isEmpty() })
    }

    private class MapKv(init: Map<String, PV> = emptyMap()) : KvFile {
        val m = init.toMutableMap()
        override fun all(): Map<String, PV> = m.toMap()
        override fun commit(put: Map<String, PV>, remove: Collection<String>): Boolean {
            remove.forEach { m.remove(it) }
            m.putAll(put)
            return true
        }
    }

    @Test fun aRestoreAndTurnOnNeverTurnAlarmsOn() {
        val store = MapKv(mapOf("install_day" to PV.L(20500)))
        val db = MapKv()
        val acct = MapKv(mapOf("rev" to PV.L(0)))
        val engine = RestoreEngine(mapOf(BackupSchema.STORE to store, BackupSchema.DB to db), acct, { 20500L }, { 1000L })
        val parsed = BackupSchema.parse(sneakyBackup())!!
        assertEquals(setOf("wake_min"), parsed.files.values.flatMap { it.keys }.toSet())
        engine.begin(sneakyBackup(), 1, "sam")
        engine.finish()
        engine.turnOn()
        // The alarm time comes back (held, then turned on); the switch does not exist anywhere.
        assertEquals(PV.I(380), store.m["wake_min"])
        for (m in listOf(store.m, db.m, acct.m)) assertTrue(m.keys.none { it == "on" || it == "alarms_on" })
        assertFalse(engine.backupFiles().containsKey("dedoom_alarms"))
        // And with the switch stored Off on this phone, the next pass still schedules nothing that rings.
        val p = Phone(initial = false)
        p.reschedule()
        assertNull(p.port.pending[DeDoomAlarm.WAKE])
        assertNull(p.port.pending[DeDoomAlarm.LEAVE])
    }
}
