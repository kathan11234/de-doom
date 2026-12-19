package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Black & white mode is gone (build 64). Older versions turned on Android's greyscale colour correction
 * at night and noted it ("gray_by_us"). This turns it off once after the update, using the old
 * WRITE_SECURE_SETTINGS grant (still declared in the manifest only for this), and never touches a colour
 * correction the user set themselves. Remove this file and the manifest line once no phone runs build 63.
 */
object GreyCleanup {
    private const val ENABLED = "accessibility_display_daltonizer_enabled"

    fun run(c: Context) {
        val granted = c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        val off = granted && runCatching { Settings.Secure.putInt(c.contentResolver, ENABLED, 0) }.getOrDefault(false)
        Store.setGrayByUs(c, false)
        Store.clearFlag(c, "skip_gray")
        Store.logTech(
            c, "GREY_OFF",
            if (off) "Black & white mode was removed; the screen is back in colour."
            else "Black & white mode was removed. If the screen is still grey, turn off Colour correction in Settings → Accessibility.",
        )
    }
}
