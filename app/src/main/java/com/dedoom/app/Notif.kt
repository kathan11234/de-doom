package com.dedoom.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Which notifications go, and what they say. Plain Kotlin, unit-tested in NotifCoreTest. */
object NotifCore {
    /** The tag of one that waits for an answer: this, then the key of what waits ([Needs.open]). */
    const val REQUEST = "request:"
    /** Android refuses an app's 51st notification. Messages stop earlier, so alarms and countdowns always fit. */
    const val MAX_MESSAGES = 40

    /** A message Android shows now. */
    data class Posted(val tag: String, val id: Int, val at: Long)

    /** What makes room for one more: the oldest ordinary ones first, one that waits for an answer only if nothing else is left. */
    fun toDrop(shown: List<Posted>, max: Int = MAX_MESSAGES): List<Posted> =
        shown.sortedWith(compareBy({ it.tag.startsWith(REQUEST) }, { it.at })).take((shown.size + 1 - max).coerceAtLeast(0))

    /** Those whose request was answered or ended: not in [open] any more. */
    fun answered(shown: List<Posted>, open: Set<String>): List<Posted> =
        shown.filter { it.tag.startsWith(REQUEST) && it.tag.removePrefix(REQUEST) !in open }

    /** The nightly note. On a day without an alarm nothing has to be done for the apps to open. */
    fun nightText(alarmDay: Boolean, end: String): String =
        if (alarmDay) "Your apps come back after your morning check." else "Your apps open at $end, or sooner if you wake up early (from 4:00 am)."
}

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
    /** Messages about study; [ID_STUDY] is its countdown. */
    const val ID_STUDY_NOTE = 27
    const val ID_WEEK = 39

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

    /**
     * Shows one, and keeps it in the app's list. Each message has its own [tag] (a new one when none is given), so
     * none replaces another; the same tag again replaces itself. [request]: what it waits for ([Needs.open]); it
     * goes by itself once that is answered or over ([sweep]), the others stay until dismissed. Alarms and other
     * [ongoing] ones have one place each.
     */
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
        tag: String? = null,
        request: String? = null,
        /** Android removes it by itself after this long; 0: it stays. */
        goneAfterMs: Long = 0,
    ) {
        ensureChannels(c)
        // Kept in the app too ([Inbox], as [inbox] rows), whether or not Android may show it. An alarm was
        // answered on its own screen, and the nightly note is the app's own routine: neither is new there.
        runCatching { Inbox.add(c, inbox, seen = channel == CH_ALARM || id == ID_NIGHT, icon = glyph(id), needs = needs) }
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
        val nm = c.getSystemService(NotificationManager::class.java)
        val own = if (ongoing || fullScreen != null) null else request?.let { NotifCore.REQUEST + it } ?: tag ?: Db.newId()
        try {
            if (own != null) runCatching { NotifCore.toDrop(posted(nm).filter { it.tag != own || it.id != id }).forEach { nm.cancel(it.tag, it.id) } }
            nm.notify(own, id, b.build())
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
        ID_STUDY, ID_STUDY_NOTE -> Glyph.BOOK
        ID_CALL -> Glyph.PHONE
        ID_REWARD -> Glyph.STAR
        ID_UPDATE -> Glyph.SYNC
        ID_WEEK -> Glyph.CALENDAR
        else -> Glyph.BELL
    }

    const val DISCREET_TITLE = "Daily Planner"
    const val DISCREET_TEXT = "1 new update"

    /** Partner news. In discreet mode nothing personal shows on the lock screen. [inbox]: its rows in the app's list; [needs]: the titles
     * of those that wait for an answer there ([Need]). [to], [about]: where a tap leads ([openApp]); the list unless
     * given. [request]: see [show]. */
    fun partner(
        c: Context, title: String, text: String, inbox: List<Pair<String, String>> = listOf(title to text), needs: Set<String> = emptySet(),
        to: LiveNow.Go = LiveNow.Go.NOTICES, about: String = "", request: String? = null,
    ) = show(c, ID_PARTNER, CH_PARTNER, title, text, tap = openApp(c, to, about), inbox = inbox, needs = needs, request = request)

    /** A newer version is on the server (found in the background). Tapping opens the app, where the update screen waits. */
    fun update(c: Context, versionName: String) {
        // One place: a newer version makes the last message about an older one pointless.
        show(c, ID_UPDATE, CH_UPDATE, "de-doom update ready", "Version $versionName is ready. Tap to install.", tap = openApp(c, LiveNow.Go.SETTINGS), tag = "update", discreet = "An app update is available",
            inbox = listOf("de-doom update ready" to "Version $versionName. Install it in Settings › Updates."))
    }

    private const val SCHEME = "dedoom"

    /**
     * Opens the app, at [to] (its page, tab or list; [about]: which request, for [LiveNow.Go.REQUEST]) or, without
     * it, as it was left. The place is the intent's address: extras alone wouldn't make two PendingIntents different.
     */
    fun openApp(c: Context, to: LiveNow.Go? = null, about: String = ""): PendingIntent {
        val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (to != null) i.data = Uri.fromParts(SCHEME, to.name, about.ifEmpty { null })
        return PendingIntent.getActivity(c, 11, i, PendingIntent.FLAG_IMMUTABLE)
    }

    /** Where the notification behind [i] leads, or null. An intent Android replays from the recent apps list was dealt with before. */
    fun target(i: Intent?): LiveNow.Go? {
        if (i == null || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        if (i.getBooleanExtra(Updater.EXTRA_OPEN, false)) return LiveNow.Go.SETTINGS // shown by a version before 0.6.1
        val u = i.data?.takeIf { it.scheme == SCHEME } ?: return null
        val to = LiveNow.Go.entries.firstOrNull { it.name == u.schemeSpecificPart }
        if (to == LiveNow.Go.REQUEST) RequestNav.id.value = u.fragment.orEmpty()
        return to
    }

    /** The messages Android shows now (alarms and countdowns have no tag). */
    private fun posted(nm: NotificationManager): List<NotifCore.Posted> =
        nm.activeNotifications.mapNotNull { n -> n.tag?.let { NotifCore.Posted(it, n.id, n.postTime) } }

    /** Removes the notifications whose request was answered, here or by the other phone, or is over. */
    fun sweep(c: Context) {
        runCatching {
            val nm = c.getSystemService(NotificationManager::class.java)
            val shown = posted(nm).filter { it.tag.startsWith(NotifCore.REQUEST) }
            if (shown.isNotEmpty()) NotifCore.answered(shown, Needs.open(c)).forEach { nm.cancel(it.tag, it.id) }
        }
    }

    /** Every one with [id], whatever its tag. */
    fun cancel(c: Context, id: Int) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.cancel(id)
        runCatching { posted(nm).filter { it.id == id }.forEach { nm.cancel(it.tag, id) } }
    }
}
