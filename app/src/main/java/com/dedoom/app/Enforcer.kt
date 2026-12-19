package com.dedoom.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Brings the phone in line with the rules: logs the night's start and shows the lock where needed. */
object Enforcer {
    fun apply(c: Context) {
        val night = Night.isNight(c)

        // Black & white was removed (build 64). If the old version left the screen grey, switch it back once.
        if (Store.grayByUs(c)) GreyCleanup.run(c)

        if (night && Clock.ms() >= Store.testNightUntil(c)) {
            val morning = Night.morningOf(Night.now())
            val key = "night_logged_${morning.toEpochDay()}"
            if (!Store.flag(c, key)) {
                Store.setFlag(c, key)
                Store.log(
                    c, "NIGHT_START",
                    NightShare.over(c, morning)?.takeIf { it.start > 0 }?.let { o ->
                        "Started at ${Night.fmtTime(Night.millis(Night.nightStart(c, morning)))}, set by " +
                            if (NightShareCore.bySelf(o)) "you for tonight" else Roles.PARTNER_MID
                    } ?: Night.examMin(c, morning)?.let { "Exam night: cutoff ${Night.fmtMin(it)}, set by ${Roles.PARTNER_MID}" }
                        ?: "Cutoff ${Night.fmtMin(Night.cutoffMin(c, morning))}",
                )
                Notif.show(
                    c, Notif.ID_NIGHT, Notif.CH_NIGHT,
                    "🌙 Night mode is on",
                    "Your apps come back after your morning check.",
                    discreet = "Evening routine started.",
                    tap = PendingIntent.getActivity(
                        c, 11, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                    ),
                )
            }
        }
    }
}
