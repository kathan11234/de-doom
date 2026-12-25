package com.dedoom.app

/*
 * The Alarms switch (Settings › Routines › Morning), as plain logic with no Android types, so tests can
 * drive it with a fake scheduler (AlarmsCoreTest). Alarms.kt connects it to AlarmManager, the alarm
 * screen and the switch's own preferences file.
 *
 * Off (the default for new installs and for phones updating from 0.3.5): no de-doom wake alarm and no
 * leave-now reminder is scheduled, rings or is shown; saved times and days stay as they are. The Night
 * Lock cutoff, the study timer and every protection rule keep their own schedules either way. Only the
 * switch itself, turned on by hand on this phone, can turn alarms on: a backup, a restore or a partner
 * never does.
 */

/** The alarms de-doom sets. [request] is its PendingIntent request code (kept from 0.3.5). */
enum class DeDoomAlarm(val request: Int) {
    /** The morning alarm (rings the alarm screen). */
    WAKE(1),
    /** The Night Lock cutoff: a backup for the guard, never audible. Not governed by the switch. */
    NIGHT(2),
    /** The leave-now reminder (a notification). */
    LEAVE(3),
    /**
     * With alarms off (build 64): a quiet "Wake check open" notification at the alarm time, no sound and
     * no alarm screen, since the wake check is still judged. Set only while the switch is off.
     */
    WAKE_NOTE(4),
}

/** Where alarms are set and cancelled: AlarmManager on the phone, a fake in tests. */
interface AlarmPort {
    /** A user-visible alarm clock entry (fires on the minute, even in deep sleep). */
    fun setAlarmClock(alarm: DeDoomAlarm, atMs: Long)
    fun setExact(alarm: DeDoomAlarm, atMs: Long)
    fun cancel(alarm: DeDoomAlarm)
}

/** What turning the switch off must do straight away, besides cancelling. */
interface AlarmSilencer {
    /** Stops an alarm screen that is ringing right now (sound and vibration) and closes it. */
    fun stopRinging()
    /** Removes the alarm's and the leave reminder's notifications if they are showing. */
    fun dismissNotifications()
}

object AlarmPlan {
    /** The alarms the switch governs. */
    val GOVERNED = listOf(DeDoomAlarm.WAKE, DeDoomAlarm.LEAVE)

    /**
     * One scheduling pass (Scheduler.scheduleAll). [wake], [night] and [leave] are the next times, or null.
     * With alarms off the wake alarm and the leave reminder are cancelled, never set; the cutoff is set
     * either way.
     */
    fun schedule(port: AlarmPort, alarmsOn: Boolean, wake: Long?, night: Long?, leave: Long?) {
        if (alarmsOn) {
            // No alarm days any more: the one set before must go too.
            wake?.let { port.setAlarmClock(DeDoomAlarm.WAKE, it) } ?: port.cancel(DeDoomAlarm.WAKE)
            port.cancel(DeDoomAlarm.WAKE_NOTE)
        } else {
            port.cancel(DeDoomAlarm.WAKE)
            // The wake check is still judged with alarms off: a quiet note when it opens.
            wake?.let { port.setExact(DeDoomAlarm.WAKE_NOTE, it) } ?: port.cancel(DeDoomAlarm.WAKE_NOTE)
        }
        night?.let { port.setExact(DeDoomAlarm.NIGHT, it) }
        // Nothing to leave for any more ("No college today"): the one set before must go too.
        if (alarmsOn && leave != null) port.setAlarmClock(DeDoomAlarm.LEAVE, leave) else port.cancel(DeDoomAlarm.LEAVE)
    }

    /** The next time to leave: [leaveMin] on the first day still ahead with [college] ([ComingUp.collegeDay]). */
    fun nextLeave(now: java.time.LocalDateTime, leaveMin: Int, college: (java.time.LocalDate) -> Boolean): java.time.LocalDateTime? =
        (0L..7L).asSequence().map { now.toLocalDate().plusDays(it) }
            .filter { college(it) }
            .map { it.atStartOfDay().plusMinutes(leaveMin.toLong()) }
            .firstOrNull { it.isAfter(now) }

    /**
     * The switch turned off: [save] records Off first (so nothing that runs meanwhile can ring), then a
     * ringing alarm stops, shown notifications go and every pending wake alarm and reminder is cancelled.
     */
    fun turnOff(save: (Boolean) -> Unit, silencer: AlarmSilencer, port: AlarmPort) {
        save(false)
        silencer.stopRinging()
        silencer.dismissNotifications()
        GOVERNED.forEach { port.cancel(it) }
    }

    /** The switch turned on by hand: record it, then schedule ([reschedule] is one [schedule] pass). */
    fun turnOn(save: (Boolean) -> Unit, reschedule: () -> Unit) {
        save(true)
        reschedule()
    }

    /** A wake alarm fired: ring only with alarms on, and (unless it is a test) on an alarm day not yet checked. */
    fun shouldRing(alarmsOn: Boolean, test: Boolean, alarmDay: Boolean, wakeDone: Boolean): Boolean =
        alarmsOn && (test || (alarmDay && !wakeDone))

    /** The quiet wake note fired: show it only with alarms off, on an alarm day not yet checked. */
    fun shouldNoteWake(alarmsOn: Boolean, alarmDay: Boolean, wakeDone: Boolean): Boolean =
        !alarmsOn && alarmDay && !wakeDone

    /** The leave reminder fired: show it only with alarms on, on a day with [college] ([ComingUp.collegeDay]). */
    fun shouldRemindLeave(alarmsOn: Boolean, college: Boolean): Boolean = alarmsOn && college

    /** Under the Alarms switch: turning it off ends the ringing, not the wake check. */
    fun switchText(on: Boolean): String =
        if (on) "Every alarm below rings at its time. With alarms off, your wake check may still be due."
        else "Off: nothing below rings. Your wake check may still be due. Times and days are kept."

    /** The alarm screen is opening (from the alarm or a stale notification): it may ring only with alarms on. */
    fun mayRing(alarmsOn: Boolean): Boolean = alarmsOn

    /** What the stored value means: absent (new install, or 0.3.5 and older) is Off. */
    fun read(stored: Boolean?): Boolean = stored == true
}
