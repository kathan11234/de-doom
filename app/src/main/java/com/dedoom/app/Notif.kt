package com.dedoom.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notif {
    const val CH_ALARM = "alarm"
    const val CH_NIGHT = "night"
    const val CH_REMIND = "remind"
    const val CH_PARTNER = "partner"
    const val CH_UPDATE = "app_update"

    const val ID_ALARM = 1
    const val ID_NIGHT = 2
    const val ID_LEAVE = 3
    const val ID_PARTNER = 20
    const val ID_ME = 21
    const val ID_STUDY = 22
    const val ID_WORKOUT = 23
    const val ID_CALL = 24
    const val ID_REWARD = 25
    const val ID_UPDATE = 26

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
        nm.createNotificationChannel(
            NotificationChannel(CH_PARTNER, "Updates", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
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
        // Test builds in fixture mode: nothing is posted; the text goes to the Log instead.
        if (Clock.fixture(c)) {
            Store.log(c, "NOTIF", "$title · $text")
            return
        }
        ensureChannels(c)
        val b = Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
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

    /** Partner news. In discreet mode nothing personal shows on the lock screen. */
    fun partner(c: Context, title: String, text: String) {
        if (Discreet.on(c)) show(c, ID_PARTNER, CH_PARTNER, "Daily Planner", "1 new update", tap = openApp(c))
        else show(c, ID_PARTNER, CH_PARTNER, title, text, tap = openApp(c))
    }

    /** A newer version is on the server (found in the background). Tapping opens the app, where the update screen waits. */
    fun update(c: Context, versionName: String) {
        val tap = PendingIntent.getActivity(
            c, 12,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Updater.EXTRA_OPEN, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (Discreet.on(c)) show(c, ID_UPDATE, CH_UPDATE, "Daily Planner", "An app update is available", tap = tap)
        else show(c, ID_UPDATE, CH_UPDATE, "de-doom update ready", "Version $versionName is ready. Tap to install.", tap = tap)
    }

    /**
     * Auto-update needs the person's OK (Android asked): one notification that opens Android's own
     * install confirmation. Posted once per version.
     */
    fun installUpdate(c: Context, versionName: String, confirm: Intent) {
        val tap = PendingIntent.getActivity(
            c, 13, Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (Discreet.on(c)) show(c, ID_UPDATE, CH_UPDATE, "Daily Planner", "Install update", tap = tap)
        else show(c, ID_UPDATE, CH_UPDATE, "Install update", "de-doom $versionName is downloaded and checked. Tap to install.", tap = tap)
    }

    fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 11, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
    )

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)
}
