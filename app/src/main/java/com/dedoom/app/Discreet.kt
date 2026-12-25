package com.dedoom.app

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import java.security.MessageDigest

/**
 * Discreet mode: the app shows as "Daily Planner" with a plain icon, partner news never names
 * anyone on the lock screen, and an optional PIN guards the app.
 */
object Discreet {
    private const val NORMAL = "com.dedoom.app.Home"
    private const val PLANNER = "com.dedoom.app.HomePlanner"

    fun on(c: Context) = Db.bool(c, "discreet")

    fun set(c: Context, on: Boolean) {
        Db.setBool(c, "discreet", on)
        val pm = c.packageManager
        val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        pm.setComponentEnabledSetting(ComponentName(c, PLANNER), if (on) enable else disable, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(ComponentName(c, NORMAL), if (on) disable else enable, PackageManager.DONT_KILL_APP)
        SettingRows.changed()
    }

    /**
     * The recent apps view: no picture of the app while a PIN is set, and the planner's name and icon in
     * discreet mode. Before Android 13 the only way is a secure window; only while leaving ([leaving]), so
     * screenshots inside the app keep working.
     */
    fun hideInRecents(a: Activity, leaving: Boolean = false) {
        val pin = hasPin(a)
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!pin)
        else if (pin && leaving) a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        @Suppress("DEPRECATION")
        a.setTaskDescription(
            if (on(a)) ActivityManager.TaskDescription("Daily Planner", R.mipmap.ic_planner) else ActivityManager.TaskDescription(),
        )
    }

    fun appName(c: Context) = if (on(c)) "Planner" else "de-doom"

    private fun hash(pin: String) =
        MessageDigest.getInstance("SHA-256").digest("dedoom-pin:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    fun hasPin(c: Context) = Db.str(c, "pin_hash").isNotEmpty()
    fun setPin(c: Context, pin: String) {
        Db.setStr(c, "pin_hash", if (pin.isEmpty()) "" else hash(pin))
        SettingRows.changed()
    }
    fun checkPin(c: Context, pin: String) = hash(pin) == Db.str(c, "pin_hash")
}

/** When the app asks for the PIN. Plain Kotlin, unit-tested in PinLockTest. */
object PinLock {
    /** Away for up to this long, the app opens without asking again. */
    const val GRACE_MS = 30_000L

    /**
     * [open]: the PIN was already entered (or there was none). [stoppedAt] and [now] count from the phone's
     * start, so changing the clock can't keep the app open; after a restart they run backwards: ask.
     * [stoppedAt] 0: not left since.
     */
    fun ask(hasPin: Boolean, open: Boolean, stoppedAt: Long, now: Long): Boolean =
        hasPin && (!open || (stoppedAt > 0 && now - stoppedAt !in 0..GRACE_MS))
}
