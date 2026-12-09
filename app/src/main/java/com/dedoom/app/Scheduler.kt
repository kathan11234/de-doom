package com.dedoom.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDate
import java.time.LocalDateTime

/** Sets the next morning alarm, the next cutoff and the next "leave now" reminder. */
object Scheduler {
    const val ACTION_WAKE = "com.dedoom.app.WAKE"
    const val ACTION_NIGHT = "com.dedoom.app.NIGHT"
    const val ACTION_LEAVE = "com.dedoom.app.LEAVE"
    const val ACTION_STUDY_END = "com.dedoom.app.STUDY_END"
    const val EXTRA_TEST = "test"

    fun scheduleAll(c: Context) {
        if (Clock.fixture(c)) return // test builds in fixture mode: no real alarms
        val now = Night.now()
        nextWake(c, now)?.let { setAlarmClock(c, Night.millis(it), ACTION_WAKE, 1) }
        // The cutoff alarm is only a backup: the lock guard switches night mode on by itself
        // the moment the phone is used after the cutoff.
        nextNightStart(c, now)?.let { setExact(c, Night.millis(it), ACTION_NIGHT, 2) }
        // A user-facing alarm clock is the one kind of alarm every phone fires on the minute.
        nextLeave(c, now)?.let { setAlarmClock(c, Night.millis(it), ACTION_LEAVE, 3) }
    }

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

    private fun nextLeave(c: Context, now: LocalDateTime): LocalDateTime? {
        for (i in 0..7) {
            val d: LocalDate = now.toLocalDate().plusDays(i.toLong())
            if (!Night.isAlarmDay(c, d)) continue
            val t = d.atStartOfDay().plusMinutes(Store.leaveMin(c).toLong())
            if (t.isAfter(now)) return t
        }
        return null
    }

    /** End of a study session: an alarm clock entry, so it fires on time even in deep sleep. */
    fun studyEnd(c: Context, at: Long) = setAlarmClock(c, at, ACTION_STUDY_END, 5)

    fun testAlarmIn(c: Context, ms: Long) {
        val pi = broadcast(c, ACTION_WAKE, 4, test = true)
        exact(c, Clock.ms() + ms, pi)
    }

    private fun broadcast(c: Context, action: String, req: Int, test: Boolean = false): PendingIntent {
        val i = Intent(c, AlarmReceiver::class.java).setAction(action).putExtra(EXTRA_TEST, test)
        return PendingIntent.getBroadcast(
            c, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun setAlarmClock(c: Context, at: Long, action: String, req: Int) {
        if (Clock.fixture(c)) return
        val am = c.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val pi = broadcast(c, action, req)
        if (canExact(am)) am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun setExact(c: Context, at: Long, action: String, req: Int) =
        exact(c, at, broadcast(c, action, req))

    private fun exact(c: Context, at: Long, pi: PendingIntent) {
        if (Clock.fixture(c)) return
        val am = c.getSystemService(AlarmManager::class.java)
        if (canExact(am)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    fun canExact(am: AlarmManager) = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
}
