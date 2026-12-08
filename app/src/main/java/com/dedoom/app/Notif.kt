package com.dedoom.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context

object Notif {
    const val CH_ALARM = "alarm"
    const val CH_NIGHT = "night"
    const val CH_REMIND = "remind"

    const val ID_ALARM = 1
    const val ID_NIGHT = 2
    const val ID_LEAVE = 3

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "Morning alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                // The alarm screen plays its own quiet sound.
                setSound(null, null)
                enableVibration(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_NIGHT, "Night mode", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_REMIND, "Reminders", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun show(
        c: Context,
        id: Int,
        channel: String,
        title: String,
        text: String,
        tap: PendingIntent? = null,
        fullScreen: PendingIntent? = null,
        ongoing: Boolean = false,
    ) {
        ensureChannels(c)
        val b = Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
        if (tap != null) b.setContentIntent(tap)
        if (fullScreen != null) {
            b.setFullScreenIntent(fullScreen, true)
            b.setCategory(Notification.CATEGORY_ALARM)
        }
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, b.build())
        } catch (e: SecurityException) {
            // Notifications not allowed yet; the Setup tab asks for it.
        }
    }

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)
}
