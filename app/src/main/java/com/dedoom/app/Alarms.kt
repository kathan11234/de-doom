package com.dedoom.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableIntStateOf
import java.lang.ref.WeakReference

/**
 * The Alarms switch on this phone (rules in AlarmsCore.kt). Its value lives in a preferences file of its
 * own: it is not one of the files a backup holds or restores (BackupSchema.FILES), and Android's own
 * backup is off for the app (allowBackup="false"), so no backup or restore can carry it. The only code
 * that turns it on is the switch in Settings › Routines › Morning ([switchOn]).
 */
object Alarms {
    private const val FILE = "dedoom_alarms"
    private const val KEY = "on"

    /** Bumped when the switch changes, so screens that show alarm times refresh. */
    val version = mutableIntStateOf(0)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** True only after the switch was turned on by hand on this phone. */
    fun on(c: Context): Boolean {
        val p = prefs(c)
        return AlarmPlan.read(if (p.contains(KEY)) p.getBoolean(KEY, false) else null)
    }

    // commit(), not apply(): Off is on disk before anything else happens.
    private fun save(c: Context, v: Boolean) {
        prefs(c).edit().putBoolean(KEY, v).commit()
        version.intValue++
    }

    /** Settings switch, turned on by the person: alarms are scheduled again from the saved times and days. */
    fun switchOn(c: Context) {
        AlarmPlan.turnOn({ save(c, it) }) { Scheduler.scheduleAll(c) }
        Store.log(c, "ALARMS_ON", "Alarms turned on")
    }

    /** Settings switch, turned off: a ringing alarm stops now, and nothing pending can fire. */
    fun switchOff(c: Context) {
        AlarmPlan.turnOff({ save(c, it) }, Silencer(c), Scheduler.port(c))
        // Alarms of one's own are cancelled too (the switch is off now, so nothing is set).
        runCatching { UserAlarms.schedule(c) }
        Store.log(c, "ALARMS_OFF", "Alarms turned off")
    }

    // ---- the alarm screen while it rings

    private var ringing: WeakReference<AlarmActivity>? = null

    /** The alarm screen registers itself while it rings (main thread). */
    internal fun ringingStarted(a: AlarmActivity) { ringing = WeakReference(a) }

    internal fun ringingEnded(a: AlarmActivity) { if (ringing?.get() === a) ringing = null }

    private class Silencer(private val c: Context) : AlarmSilencer {
        override fun stopRinging() {
            ringing?.get()?.let { a -> a.runOnUiThread { a.silence() } }
        }

        override fun dismissNotifications() {
            Notif.cancel(c, Notif.ID_ALARM)
            Notif.cancel(c, Notif.ID_LEAVE)
        }
    }
}

/** [AlarmPort] on AlarmManager, with the same PendingIntents 0.3.5 used (so Off cancels theirs too). */
internal class AndroidAlarmPort(private val c: Context) : AlarmPort {
    private val am get() = c.getSystemService(AlarmManager::class.java)

    private fun action(a: DeDoomAlarm) = when (a) {
        DeDoomAlarm.WAKE, DeDoomAlarm.TEST_WAKE -> Scheduler.ACTION_WAKE
        DeDoomAlarm.NIGHT -> Scheduler.ACTION_NIGHT
        DeDoomAlarm.LEAVE -> Scheduler.ACTION_LEAVE
    }

    // Extras don't take part in PendingIntent matching, so this also finds the one that carried the test flag.
    private fun intent(a: DeDoomAlarm) = Intent(c, AlarmReceiver::class.java)
        .setAction(action(a))
        .putExtra(Scheduler.EXTRA_TEST, a == DeDoomAlarm.TEST_WAKE)

    private fun pending(a: DeDoomAlarm): PendingIntent = PendingIntent.getBroadcast(
        c, a.request, intent(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun setAlarmClock(alarm: DeDoomAlarm, atMs: Long) {
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pi = pending(alarm)
        if (Scheduler.canExact(am)) am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, show), pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
    }

    override fun setExact(alarm: DeDoomAlarm, atMs: Long) {
        val pi = pending(alarm)
        if (Scheduler.canExact(am)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
    }

    override fun cancel(alarm: DeDoomAlarm) {
        val pi = PendingIntent.getBroadcast(
            c, alarm.request, intent(alarm), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        am.cancel(pi)
        pi.cancel()
    }
}

/** Test builds in fixture mode: no real alarm is ever set or cancelled. */
internal object NoAlarmPort : AlarmPort {
    override fun setAlarmClock(alarm: DeDoomAlarm, atMs: Long) {}
    override fun setExact(alarm: DeDoomAlarm, atMs: Long) {}
    override fun cancel(alarm: DeDoomAlarm) {}
}
