package com.dedoom.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate

/** Our own alarms: morning alarm, cutoff, leave reminder. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val test = intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)
        val today = LocalDate.now()
        when (intent.action) {
            Scheduler.ACTION_WAKE -> {
                if (test || (Night.isAlarmDay(c, today) && Store.wakeDoneAt(c, today) == null)) {
                    ring(c, test)
                }
            }
            Scheduler.ACTION_NIGHT -> {
                Enforcer.apply(c)
                if (Night.isNight(c)) {
                    Notif.show(
                        c, Notif.ID_NIGHT, Notif.CH_NIGHT,
                        "🌙 Night mode is on",
                        "Colour and your apps come back after your morning check.",
                        tap = openApp(c),
                    )
                }
            }
            Scheduler.ACTION_LEAVE -> {
                if (Night.isAlarmDay(c, today)) {
                    Notif.show(
                        c, Notif.ID_LEAVE, Notif.CH_REMIND,
                        "🚪 Leave now",
                        "Leave now to make your first lecture on time.",
                        tap = openApp(c),
                    )
                }
            }
        }
        Scheduler.scheduleAll(c)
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

/** Phone restarted, app updated or clock changed: set everything up again. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            Store.log(c, "CLOCK_CHANGED", "Phone time or time zone was changed")
        }
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
}
