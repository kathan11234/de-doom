package com.dedoom.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate

/** Our own alarms: morning alarm and leave reminder (only with the Alarms switch on), cutoff, study end. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val test = intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)
        val today = Clock.today()
        when (intent.action) {
            // With the Alarms switch off nothing rings, even an alarm set before it was turned off.
            Scheduler.ACTION_WAKE -> {
                if (AlarmPlan.shouldRing(Alarms.on(c), test, Night.isAlarmDay(c, today), Store.wakeDoneAt(c, today) != null)) {
                    ring(c, test)
                }
            }
            // Enforcer shows the "night mode is on" notification once per night.
            Scheduler.ACTION_NIGHT -> Enforcer.apply(c)
            Scheduler.ACTION_STUDY_END -> Study.finishIfDue(c)
            // An alarm of one's own (build 61): rings only with the Alarms switch on; no wake check after it.
            UserAlarms.ACTION -> intent.getStringExtra(UserAlarms.EXTRA_ID)?.let { UserAlarms.fired(c, it) }
            Scheduler.ACTION_LEAVE -> {
                if (AlarmPlan.shouldRemindLeave(Alarms.on(c), Night.isAlarmDay(c, today))) {
                    Notif.show(
                        c, Notif.ID_LEAVE, Notif.CH_REMIND,
                        "🚪 Leave now",
                        "Leave now to make your first lecture.",
                        tap = openApp(c),
                        discreet = "Time to leave for your first lecture.",
                    )
                }
            }
        }
        Scheduler.scheduleAll(c)
        runCatching { Rules.evaluate(c) }
    }

    private fun ring(c: Context, test: Boolean) {
        val act = Intent(c, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Scheduler.EXTRA_TEST, test)
        val pi = PendingIntent.getActivity(
            c, 10, act, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        Notif.show(
            c, Notif.ID_ALARM, Notif.CH_ALARM,
            "Good morning ☀️",
            "Tap to stop, then walk ${Night.STEPS_NEEDED} steps.",
            tap = pi, fullScreen = pi, ongoing = true,
            discreet = "Good morning. Tap to stop.",
        )
        try {
            c.startActivity(act)
        } catch (e: Exception) {
            // The full-screen notification opens it instead.
        }
    }

    private fun openApp(c: Context) = PendingIntent.getActivity(
        c, 11, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )
}

/** Phone restarted, app updated or clock changed: set everything up again (Off cancels any old alarm). */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            Store.log(c, "CLOCK_CHANGED", "Phone time or time zone was changed")
        }
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
        Sync.start(c)
        Sync.changed(c)
        // The new version confirms an automatic update by reading the installed version back.
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { Updater.afterUpdate(c) }
            runCatching { Updater.noteVersion(c) }
        }
    }
}
