package com.dedoom.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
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
    }

    fun appName(c: Context) = if (on(c)) "Planner" else "de-doom"

    private fun hash(pin: String) =
        MessageDigest.getInstance("SHA-256").digest("dedoom-pin:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    fun hasPin(c: Context) = Db.str(c, "pin_hash").isNotEmpty()
    fun setPin(c: Context, pin: String) = Db.setStr(c, "pin_hash", if (pin.isEmpty()) "" else hash(pin))
    fun checkPin(c: Context, pin: String) = hash(pin) == Db.str(c, "pin_hash")
}
