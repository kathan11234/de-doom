package com.dedoom.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime

/** Sets the next cutoff and, with the Alarms switch on, the next morning alarm and "leave now" reminder. */
object Scheduler {
    const val ACTION_WAKE = "com.dedoom.app.WAKE"
    const val ACTION_NIGHT = "com.dedoom.app.NIGHT"
    const val ACTION_LEAVE = "com.dedoom.app.LEAVE"
    const val ACTION_WAKE_NOTE = "com.dedoom.app.WAKE_NOTE"
    const val ACTION_STUDY_END = "com.dedoom.app.STUDY_END"
    const val EXTRA_TEST = "test"

    /**
     * Sets the next cutoff, and (only while the Alarms switch is on) the next morning alarm and leave
     * reminder; with alarms off it cancels those two instead (AlarmPlan). Every reschedule goes through
     * here: app start, settings changes, each alarm, restart, app update, clock change and restore.
     */
    fun scheduleAll(c: Context) {
        val now = Night.now()
        val wake = nextWake(c, now)?.let { Night.millis(it) }
        // Kept where it can be read before the first unlock after a restart (LockedBoot); the normal alarm
        // below replaces one set that way.
        runCatching {
            LockedBoot.save(c, if (AlarmPlan.mayRing(Alarms.on(c))) wake ?: 0L else 0L)
            LockedBoot.cancel(c)
        }
        AlarmPlan.schedule(
            port(c),
            alarmsOn = Alarms.on(c),
            wake = wake,
            // The cutoff alarm is only a backup: the lock guard switches night mode on by itself
            // the moment the phone is used after the cutoff.
            night = nextNightStart(c, now)?.let { Night.millis(it) },
            // A user-facing alarm clock is the one kind of alarm every phone fires on the minute.
            leave = nextLeave(c, now)?.let { Night.millis(it) },
        )
        // Alarms of one's own (build 61): set only with the Alarms switch on, else cancelled.
        runCatching { UserAlarms.schedule(c) }
        // A running session's end, after a restart or a clock change.
        runCatching { Study.rearm(c) }
    }

    internal fun port(c: Context): AlarmPort = AndroidAlarmPort(c)

    fun nextWake(c: Context, now: LocalDateTime): LocalDateTime? {
        for (i in 0..7) {
            val d = now.toLocalDate().plusDays(i.toLong())
            if (!Night.isAlarmDay(c, d) || Store.wakeDoneAt(c, d) != null) continue
            val t = Night.alarmTime(c, d)
            if (t.isAfter(now)) return t
        }
        return null
    }

    fun nextNightStart(c: Context, now: LocalDateTime): LocalDateTime? {
        val first = Night.morningOf(now)
        for (i in 0..2) {
            val m = first.plusDays(i.toLong())
            val s = Night.nightStart(c, m)
            // A night turned off before it starts never locks.
            if (s.isAfter(now) && !NightShareCore.offBefore(NightShare.over(c, m), Night.millis(s))) return s
        }
        return null
    }

    /** The next time to leave for college (also what Home shows): only days with college ([ComingUp.collegeDay]). */
    fun nextLeave(c: Context, now: LocalDateTime): LocalDateTime? =
        AlarmPlan.nextLeave(now, Store.leaveMin(c)) { ComingUp.collegeDay(c, it) }

    /** End of a study session: an alarm clock entry, so it fires on time even in deep sleep. Not an alarm. */
    fun studyEnd(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        val show = Notif.openApp(c, LiveNow.Go.STUDY)
        val pi = PendingIntent.getBroadcast(
            c, 5, Intent(c, AlarmReceiver::class.java).setAction(ACTION_STUDY_END).putExtra(EXTRA_TEST, false),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (canExact(am)) am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** A session stopped early: its end needs no wake-up (and no alarm icon in the status bar). */
    fun cancelStudyEnd(c: Context) {
        val pi = PendingIntent.getBroadcast(
            c, 5, Intent(c, AlarmReceiver::class.java).setAction(ACTION_STUDY_END).putExtra(EXTRA_TEST, false),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        c.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    fun canExact(am: AlarmManager) = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
}
