package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Black & white screen, using Android's own colour-correction setting
 * (the same switch as Settings > Accessibility > Colour correction > Greyscale).
 * Needs WRITE_SECURE_SETTINGS, which is granted once over USB with:
 *   adb shell pm grant com.dedoom.app android.permission.WRITE_SECURE_SETTINGS
 */
object Grayscale {
    private const val ENABLED = "accessibility_display_daltonizer_enabled"
    private const val MODE = "accessibility_display_daltonizer"
    private const val MONOCHROME = 0

    /** Uses this build's own app id: test builds (e.g. com.dedoom.app.spaceqa) have a different one. */
    fun adbCommand(c: Context) = "adb shell pm grant ${c.packageName} android.permission.WRITE_SECURE_SETTINGS"

    fun canControl(c: Context) = !Clock.fixture(c) &&
        c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isOn(c: Context): Boolean {
        val cr = c.contentResolver
        return Settings.Secure.getInt(cr, ENABLED, 0) == 1 && Settings.Secure.getInt(cr, MODE, -1) == MONOCHROME
    }

    fun set(c: Context, on: Boolean): Boolean = try {
        val cr = c.contentResolver
        if (on) Settings.Secure.putInt(cr, MODE, MONOCHROME)
        Settings.Secure.putInt(cr, ENABLED, if (on) 1 else 0)
        true
    } catch (e: Exception) {
        false
    }
}
