package com.dedoom.app

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Settings › Notifications (Dec 2026): normal notifications, live alerts and the Now Bar in one place,
 * each with what's on and, when something isn't, the one step that sets it up. Live alerts need three
 * things: de-doom's own switch (on by default), the "Live countdowns" category on in Android, and on
 * Android 16 Android's Live Updates permission for de-doom (status bar chip, lock screen; Samsung's Now
 * Bar shows the same ones).
 */
object NotifStatus {
    private const val K_LIVE = "live_alerts_on"

    /** De-doom's own switch for live alerts (on by default). */
    fun liveOn(c: Context) = Db.bool(c, K_LIVE, true)

    fun setLiveOn(c: Context, on: Boolean) {
        Db.setBool(c, K_LIVE, on)
        LiveNow.refresh(c)
        SettingRows.changed()
    }

    fun notifsOn(c: Context) = c.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /** The "Live countdowns" category isn't switched off in Android. */
    fun channelOn(c: Context): Boolean {
        Notif.ensureChannels(c)
        val ch = c.getSystemService(NotificationManager::class.java).getNotificationChannel(Notif.CH_LIVE) ?: return true
        return ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Android 16's Live Updates allowed for de-doom; null below Android 16 (no Live Updates there). */
    fun promotedOn(c: Context): Boolean? =
        if (Build.VERSION.SDK_INT >= 36) runCatching { c.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }.getOrDefault(true)
        else null

    fun samsung() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** Everything a live alert needs is on. */
    fun ready(c: Context) = notifsOn(c) && liveOn(c) && channelOn(c) && promotedOn(c) != false

    /** The Settings row's status line. */
    fun summary(c: Context): String = when {
        !notifsOn(c) -> "Notifications are off"
        !liveOn(c) -> "On · live alerts off"
        !channelOn(c) || promotedOn(c) == false -> "On · live alerts not set up"
        promotedOn(c) == true && samsung() -> "On · live alerts and Now Bar"
        else -> "On · live alerts on"
    }

    fun setupLabel() = if (samsung()) "Set up live alerts & Now Bar" else "Set up live alerts"

    fun openAppSettings(c: Context) = open(c, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName))

    fun openChannel(c: Context) = open(
        c,
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, Notif.CH_LIVE),
    )

    /** Android 16's Live Updates page for de-doom (on One UI 8, the same switch feeds the Now Bar). */
    fun openPromotion(c: Context) {
        if (Build.VERSION.SDK_INT >= 36) {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            if (open(c, i)) return
        }
        openAppSettings(c)
    }

    private fun open(c: Context, i: Intent): Boolean {
        if (c !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { c.startActivity(i) }.isSuccess
    }
}

/**
 * The one step that sets up whatever is missing first: notifications (Android's prompt, or its settings),
 * de-doom's own switch, the Live countdowns category, then Android 16's Live Updates permission.
 * [changed] runs after a step taken in the app, so the caller redraws.
 */
@Composable
internal fun rememberNotifSetup(changed: () -> Unit): () -> Unit {
    val c = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // Android won't ask again (or it is off in its settings): its page instead. A first "no" is just a no.
        val again = (c as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
        if (if (ok) !NotifStatus.notifsOn(c) else !again) NotifStatus.openAppSettings(c)
        changed()
    }
    return {
        when {
            !NotifStatus.notifsOn(c) ->
                if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else NotifStatus.openAppSettings(c)
            !NotifStatus.liveOn(c) -> {
                NotifStatus.setLiveOn(c, true)
                changed()
                // Still something to do in Android: straight on to it.
                if (!NotifStatus.channelOn(c)) NotifStatus.openChannel(c)
                else if (NotifStatus.promotedOn(c) == false) NotifStatus.openPromotion(c)
            }
            !NotifStatus.channelOn(c) -> NotifStatus.openChannel(c)
            NotifStatus.promotedOn(c) == false -> NotifStatus.openPromotion(c)
            else -> changed()
        }
    }
}

@Composable
fun NotificationsPage(resume: Int, bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    // Back from Android's settings (resume) or a change here: read everything again.
    val key = resume to v
    val notifs = remember(key) { NotifStatus.notifsOn(c) }
    val live = remember(key) { NotifStatus.liveOn(c) }
    val channel = remember(key) { NotifStatus.channelOn(c) }
    val promoted = remember(key) { NotifStatus.promotedOn(c) }
    val samsung = NotifStatus.samsung()
    val setup = rememberNotifSetup { v++ }

    PageColumn(bottom) {
        TideGroup("Notifications") {
            TideRow(
                "Notifications",
                subtitle = if (notifs) "On: the alarm, reminders, breaks and partner news." else "Off: no alarm, reminders or partner news can show.",
                subtitleColor = if (notifs) Pal.dim else Pal.attention,
            ) { StatusPill(if (notifs) "On" else "Off", if (notifs) Pal.greenInk else Pal.attention) }
            if (!notifs) {
                Row(Modifier.padding(start = Dimens.inset, end = Dimens.inset, bottom = 14.dp)) {
                    TideButton("Turn on notifications", style = TideButtonStyle.PRIMARY) { setup() }
                }
            }
            TideDivider()
            TideRow(
                "Sound and pop-ups",
                subtitle = "Each kind (alarm, reminders, updates, live countdowns) in Android settings.",
                onClick = { NotifStatus.openAppSettings(c) },
                onClickLabel = "Open notification settings",
            ) { Chevron() }
        }

        TideGroup("Live alerts") {
            SwitchRow(
                "Show live alerts",
                "Countdowns and counts that stay at the top: study, quick passes, unlocks, app limits, lock windows, workouts, the wake check and college mornings.",
                live,
            ) {
                NotifStatus.setLiveOn(c, it)
                v++
            }
            if (live) {
                TideDivider()
                val androidOk = notifs && channel && promoted != false
                TideRow(
                    if (promoted != null) "Live Updates in Android" else "On this phone",
                    subtitle = when {
                        !notifs -> "Nothing shows while notifications are off."
                        !channel -> "The “Live countdowns” category is off in Android, so they don't show."
                        promoted == false -> "Off in Android: they show only in the notification list, not in the status bar or on the lock screen."
                        promoted == true -> "Allowed: they show in the status bar chip and on the lock screen."
                        else -> "Shown as ongoing notifications. The status bar chip and lock screen need Android 16."
                    },
                    subtitleColor = if (androidOk) Pal.dim else Pal.attention,
                ) {
                    if (promoted != null || !channel) StatusPill(if (androidOk) "On" else "Off", if (androidOk) Pal.greenInk else Pal.attention)
                }
                if (!androidOk && notifs) {
                    Row(Modifier.padding(start = Dimens.inset, end = Dimens.inset, bottom = 14.dp)) {
                        TideButton("Set up live alerts", style = TideButtonStyle.PRIMARY) { setup() }
                    }
                }
            }
        }

        // Samsung's own; other phones have nothing to set here.
        if (samsung) TideGroup("Now Bar") {
            val nowBar = when {
                Build.VERSION.SDK_INT < 36 -> false
                else -> notifs && live && channel && promoted == true
            }
            TideRow(
                "Now Bar",
                subtitle = when {
                    Build.VERSION.SDK_INT < 36 -> "Needs One UI 8 (Android 16). Until then live alerts show as ongoing notifications."
                    nowBar -> "Live alerts can show in the Now Bar on the lock screen. Not there? Turn on de-doom in Settings › Notifications › Live notifications."
                    else -> "Off until live alerts are set up above."
                },
                subtitleColor = if (!nowBar && Build.VERSION.SDK_INT >= 36) Pal.attention else Pal.dim,
            ) {
                StatusPill(if (nowBar) "Ready" else "Off", if (nowBar) Pal.greenInk else Pal.attention)
            }
            if (Build.VERSION.SDK_INT >= 36) {
                Row(Modifier.padding(start = Dimens.inset, end = Dimens.inset, bottom = 14.dp)) {
                    TideButton(
                        if (nowBar) "Now Bar settings" else "Set up Now Bar",
                        style = if (nowBar) TideButtonStyle.SECONDARY else TideButtonStyle.PRIMARY,
                    ) { if (nowBar) NotifStatus.openPromotion(c) else setup() }
                }
            }
        }
        TideNote("Whether a live alert reaches the status bar chip, the lock screen or the Now Bar is up to the phone. Discreet mode keeps their words neutral.")
    }
}
