package com.dedoom.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

// What Setup asks for, and whether each is granted. No UI here: Setup, Home and the guard all read it.

enum class SetupId { GUARD, NOTIFS, ACTIVITY, OVERLAY, FULL_SCREEN, EXACT, BATTERY, CALLS, GRAY }

data class SetupCheck(
    val id: SetupId,
    val title: String,
    val short: String,
    val done: Boolean,
    val optional: Boolean = false,
    val skipped: Boolean = false,
)

/** The same checks as v0.1.2 Setup. Black & white counts as done when granted or skipped. */
fun setupChecks(c: Context): List<SetupCheck> {
    val nm = c.getSystemService(NotificationManager::class.java)
    val am = c.getSystemService(AlarmManager::class.java)
    val pm = c.getSystemService(PowerManager::class.java)
    val grayOk = Grayscale.canControl(c)
    val skipGray = Store.flag(c, "skip_gray")
    return buildList {
        add(SetupCheck(SetupId.GUARD, "Lock guard (Accessibility)", "Lock guard", guardEnabled(c)))
        add(SetupCheck(SetupId.NOTIFS, "Notifications", "Notifications", nm.areNotificationsEnabled()))
        add(
            SetupCheck(
                SetupId.ACTIVITY, "Physical activity", "Physical activity",
                c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED,
            )
        )
        add(SetupCheck(SetupId.OVERLAY, "Show on top of other apps", "Show on top", Settings.canDrawOverlays(c)))
        if (Build.VERSION.SDK_INT >= 34) {
            add(SetupCheck(SetupId.FULL_SCREEN, "Full-screen alarm", "Full-screen alarm", nm.canUseFullScreenIntent()))
        }
        add(SetupCheck(SetupId.EXACT, "Exact alarms", "Exact alarms", Scheduler.canExact(am)))
        add(
            SetupCheck(
                SetupId.BATTERY, "Battery: unrestricted", "Battery",
                pm.isIgnoringBatteryOptimizations(c.packageName),
            )
        )
        add(
            SetupCheck(
                SetupId.CALLS, "Call penalties", "Call penalties",
                Calls.rolesHeld(c) && c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
                optional = true,
            )
        )
        add(
            SetupCheck(
                SetupId.GRAY, "Black & white", "Black & white",
                done = grayOk || skipGray, optional = true, skipped = !grayOk && skipGray,
            )
        )
    }
}

fun guardEnabled(c: Context): Boolean {
    val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val me = ComponentName(c, GuardService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}
