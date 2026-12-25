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
    /** No sound or vibration: the wake note when alarms are off. */
    const val CH_QUIET = "quiet"
    /** Live countdowns ([LiveNow]): Night Lock soon, study, quick pass and peek. Silent, but shown. */
    const val CH_LIVE = "live"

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
            NotificationChannel(CH_NIGHT, "Night Lock", NotificationManager.IMPORTANCE_DEFAULT)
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
        nm.createNotificationChannel(
            NotificationChannel(CH_LIVE, "Live countdowns", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_QUIET, "Quiet reminders", NotificationManager.IMPORTANCE_LOW)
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
        discreet: String? = null,
        inbox: List<Pair<String, String>> = listOf(title to text),
        needs: Set<String> = emptySet(),
        /** Android removes it by itself after this long; 0: it stays. */
        goneAfterMs: Long = 0,
    ) {
        ensureChannels(c)
        // Kept in the app too ([Inbox], as [inbox] rows), whether or not Android may show it. An alarm was
        // answered on its own screen, so it isn't new there.
        runCatching { Inbox.add(c, inbox, seen = channel == CH_ALARM, icon = glyph(id), needs = needs) }
        // Discreet mode: every notification poses as the planner, with [discreet] (or a plain line) as its text.
        val hide = Discreet.on(c)
        val shownTitle = if (hide) DISCREET_TITLE else title
        val shownText = if (hide) discreet ?: DISCREET_TEXT else text
        val b = Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(shownTitle)
            .setContentText(shownText)
            .setStyle(Notification.BigTextStyle().bigText(shownText))
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
        if (tap != null) b.setContentIntent(tap)
        if (goneAfterMs > 0) b.setTimeoutAfter(goneAfterMs)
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

    /** The icon of a kept notification in the app's list. */
    private fun glyph(id: Int): Glyph = when (id) {
        ID_ALARM, WakeNote.ID -> Glyph.ALARM
        ID_NIGHT -> Glyph.MOON
        ID_LEAVE -> Glyph.LEAVE
        ID_PARTNER -> Glyph.CHAT
        ID_ME -> Glyph.SHIELD
        ID_STUDY -> Glyph.BOOK
        ID_CALL -> Glyph.PHONE
        ID_REWARD -> Glyph.STAR
        ID_UPDATE -> Glyph.SYNC
        Weekly.ID -> Glyph.CALENDAR
        else -> Glyph.BELL
    }

    const val DISCREET_TITLE = "Daily Planner"
    const val DISCREET_TEXT = "1 new update"

    /** Partner news. In discreet mode nothing personal shows on the lock screen. [inbox]: its rows in the app's list; [needs]: the titles
     * of those that wait for an answer there ([Need]). */
    fun partner(c: Context, title: String, text: String, inbox: List<Pair<String, String>> = listOf(title to text), needs: Set<String> = emptySet()) =
        show(c, ID_PARTNER, CH_PARTNER, title, text, tap = openApp(c), inbox = inbox, needs = needs)

    /** A newer version is on the server (found in the background). Tapping opens the app, where the update screen waits. */
    fun update(c: Context, versionName: String) {
        val tap = PendingIntent.getActivity(
            c, 12,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Updater.EXTRA_OPEN, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        show(c, ID_UPDATE, CH_UPDATE, "de-doom update ready", "Version $versionName is ready. Tap to install.", tap = tap, discreet = "An app update is available",
            inbox = listOf("de-doom update ready" to "Version $versionName. Install it in Settings › Updates."))
    }

    fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 11, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
    )

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)
}
