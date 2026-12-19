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
    const val ACTION_STUDY_END = "com.dedoom.app.STUDY_END"
    const val EXTRA_TEST = "test"

    /**
     * Sets the next cutoff, and (only while the Alarms switch is on) the next morning alarm and leave
     * reminder; with alarms off it cancels those two instead (AlarmPlan). Every reschedule goes through
     * here: app start, settings changes, each alarm, restart, app update, clock change and restore.
     */
    fun scheduleAll(c: Context) {
        if (Clock.fixture(c)) return // test builds in fixture mode: no real alarms
        val now = Night.now()
        AlarmPlan.schedule(
            port(c),
            alarmsOn = Alarms.on(c),
            wake = nextWake(c, now)?.let { Night.millis(it) },
            // The cutoff alarm is only a backup: the lock guard switches night mode on by itself
            // the moment the phone is used after the cutoff.
            night = nextNightStart(c, now)?.let { Night.millis(it) },
            // A user-facing alarm clock is the one kind of alarm every phone fires on the minute.
            leave = nextLeave(c, now)?.let { Night.millis(it) },
        )
        // Alarms of one's own (build 61): set only with the Alarms switch on, else cancelled.
        runCatching { UserAlarms.schedule(c) }
    }

    /** AlarmManager, or nothing at all in fixture mode. */
    internal fun port(c: Context): AlarmPort = if (Clock.fixture(c)) NoAlarmPort else AndroidAlarmPort(c)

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
            val s = Night.nightStart(c, first.plusDays(i.toLong()))
            if (s.isAfter(now)) return s
        }
        return null
    }

    fun nextLeave(c: Context, now: LocalDateTime): LocalDateTime? {
        for (i in 0..7) {
            val d: LocalDate = now.toLocalDate().plusDays(i.toLong())
            if (!Night.isAlarmDay(c, d)) continue
            val t = d.atStartOfDay().plusMinutes(Store.leaveMin(c).toLong())
            if (t.isAfter(now)) return t
        }
        return null
    }

    /** End of a study session: an alarm clock entry, so it fires on time even in deep sleep. Not an alarm. */
    fun studyEnd(c: Context, at: Long) {
        if (Clock.fixture(c)) return
        val am = c.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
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
