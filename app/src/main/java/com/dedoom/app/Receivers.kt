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
            Scheduler.ACTION_WAKE_NOTE -> {
                if (AlarmPlan.shouldNoteWake(Alarms.on(c), Night.isAlarmDay(c, today), Store.wakeDoneAt(c, today) != null)) {
                    WakeNote.show(c)
                }
            }
            // Enforcer shows the "Night Lock is on" notification once per night.
            Scheduler.ACTION_NIGHT -> Enforcer.apply(c)
            Scheduler.ACTION_STUDY_END -> Study.finishIfDue(c)
            // An alarm of one's own (build 61): rings only with the Alarms switch on; no wake check after it.
            UserAlarms.ACTION -> intent.getStringExtra(UserAlarms.EXTRA_ID)?.let { UserAlarms.fired(c, it) }
            Scheduler.ACTION_LEAVE -> {
                if (AlarmPlan.shouldRemindLeave(Alarms.on(c), ComingUp.collegeDay(c, today))) {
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
        runCatching { LiveNow.refresh(c) }
    }

    private fun ring(c: Context, test: Boolean) {
        if (!test) Night.noteRang(c)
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
            inbox = if (test) emptyList() else listOf("Wake alarm" to "Rang at ${Night.fmtTime(Clock.ms())}"),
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

/**
 * The quiet "Wake check open" note: at the alarm time while Alarms are off, and after a restart in the night once the
 * phone is unlocked. Gone when the check is done, and at noon.
 */
object WakeNote {
    const val ID = 45

    fun show(c: Context) {
        val d = Clock.today()
        Notif.show(
            c, ID, Notif.CH_QUIET,
            "☀️ Wake check open",
            "Walk ${Night.STEPS_NEEDED} steps by ${Night.fmtTime(Night.wakeDeadline(c, d))} to be on time.",
            tap = PendingIntent.getActivity(c, 13, Intent(c, WakeCheckActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE),
            discreet = "Morning check is open.",
            goneAfterMs = (Night.millis(d.atTime(12, 0)) - Clock.ms()).coerceAtLeast(1_000L),
        )
    }

    fun cancel(c: Context) = Notif.cancel(c, ID)
}

/** Phone restarted, app updated or clock changed: set everything up again (Off cancels any old alarm). */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        runCatching { ClockWatch.onSystem(c, intent.action) }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) runCatching { LockedBoot.afterUnlock(c) }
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
