package com.dedoom.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Brings the phone in line with the rules: black & white on at night, off after the wake check. */
object Enforcer {
    fun apply(c: Context) {
        val night = Night.isNight(c)

        if (Grayscale.canControl(c)) {
            if (night && !Grayscale.isOn(c)) {
                if (Grayscale.set(c, true)) Store.setGrayByUs(c, true)
            } else if (!night && Store.grayByUs(c)) {
                Grayscale.set(c, false)
                Store.setGrayByUs(c, false)
            }
        }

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
                    } ?: "Cutoff ${Night.fmtMin(Night.cutoffMin(c, morning))}",
                )
                Notif.show(
                    c, Notif.ID_NIGHT, Notif.CH_NIGHT,
                    "🌙 Night mode is on",
                    "Colour and your apps come back after your morning check.",
                    tap = PendingIntent.getActivity(
                        c, 11, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                    ),
                )
            }
        }
    }
}
