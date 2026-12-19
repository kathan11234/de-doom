package com.dedoom.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build

/*
 * Live countdowns (Dec 2026): ongoing notifications with a running clock, which Android 16 shows as Live
 * Updates (a status bar chip and the lock screen; Samsung's Now Bar and OnePlus Live Alerts show the
 * same ones). On older Android they are plain ongoing notifications.
 *
 *  - Night Lock in N min: from 30 minutes before tonight's lock (the wind-down reminder), counting down.
 *  - Studying: a running session, counting down to its end, with how far along it is.
 *  - Quick pass / peek: the minutes left before the lock comes back.
 *
 * Refreshed on the guard's minute beat and whenever one starts; each ends by itself at its time. In
 * discreet mode they keep the planner's name and neutral words. Never the wake check.
 */
object LiveNow {
    const val WIND_DOWN_MS = 30 * 60_000L

    private const val ID_NIGHT_SOON = 30
    private const val ID_PASS = 31

    /** Puts up, updates or clears every live countdown to match now. */
    fun refresh(c: Context) {
        runCatching { nightSoon(c) }
        runCatching { pass(c) }
        runCatching { study(c) }
    }

    private fun nightSoon(c: Context) {
        val now = Clock.ms()
        val night = Night.isNight(c)
        val start = Night.millis(Night.nightStart(c, Night.morningOf(Night.now())))
        if (night || start <= now || start - now > WIND_DOWN_MS || Night.examNight(c)) return Notif.cancel(c, ID_NIGHT_SOON)
        val at = Night.fmtTime(start)
        post(
            c, ID_NIGHT_SOON,
            title = "🌙 Night Lock at $at",
            text = "Time to wind down. Apps lock at $at.",
            discreet = "Evening reminder at $at.",
            endsAt = start,
        )
    }

    private fun pass(c: Context) {
        val now = Clock.ms()
        val passEnd = if (Night.passActive(c)) Store.passUntil(c) else 0L
        val peek = Limits.peek(c)
        val peekEnd = if (peek.running) peek.untilMs else 0L
        val end = maxOf(passEnd, peekEnd)
        if (end <= now) return Notif.cancel(c, ID_PASS)
        val isPass = passEnd >= peekEnd
        post(
            c, ID_PASS,
            title = if (isPass) "⏱️ Quick pass" else "👀 Peek",
            text = "Locks again at ${Night.fmtTime(end)}.",
            discreet = "Timer until ${Night.fmtTime(end)}.",
            endsAt = end,
        )
    }

    /** The running session's notification ([Notif.ID_STUDY]), with its progress; Study clears it when it ends. */
    private fun study(c: Context) {
        if (!Study.active(c)) return
        val start = Study.startedAt(c)
        val end = Study.until(c)
        if (start <= 0 || end <= start) return
        val at = Night.fmtTime(end)
        post(
            c, Notif.ID_STUDY,
            title = "📚 Studying",
            text = "Distractions are locked until $at.",
            discreet = "Focus session until $at.",
            endsAt = end,
            progress = ((Clock.ms() - start).toFloat() / (end - start)).coerceIn(0f, 1f),
        )
    }

    /** One live countdown to [endsAt]; [progress] 0..1 adds a bar. */
    private fun post(c: Context, id: Int, title: String, text: String, discreet: String, endsAt: Long, progress: Float? = null) {
        Notif.ensureChannels(c)
        val hide = Discreet.on(c)
        val b = Notification.Builder(c, Notif.CH_LIVE)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(if (hide) Notif.DISCREET_TITLE else title)
            .setContentText(if (hide) discreet else text)
            .setContentIntent(Notif.openApp(c))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setWhen(endsAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            // Gone by itself at its time, even if no beat comes to clear it.
            .setTimeoutAfter((endsAt - Clock.ms()).coerceAtLeast(1_000L))
        if (Build.VERSION.SDK_INT >= 36) {
            // Asks for a Live Update (the platform's EXTRA_REQUEST_PROMOTED_ONGOING; its setter came after API 36).
            b.addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            if (progress != null) {
                b.setStyle(
                    Notification.ProgressStyle()
                        .setProgressSegments(listOf(Notification.ProgressStyle.Segment(100)))
                        .setProgress((progress * 100).toInt()),
                )
            }
        } else if (progress != null) {
            b.setProgress(100, (progress * 100).toInt(), false)
        }
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, b.build())
        } catch (_: SecurityException) {
            // Notifications not allowed yet; the Setup tab asks for it.
        }
    }
}
