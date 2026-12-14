package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * Debug builds only (release builds get a stub that does nothing): serve the update list from synthetic
 * files in the app's private folder instead of the server, so the whole check → download → verify →
 * Android installer path can be tried on a device without publishing anything. A server address must be
 * set (Partner link; any https:// address will do), and the addresses are still checked against it;
 * only the transport is replaced.
 *
 *   files/update_fixture/de-doom-update.json   answer for the update list
 *   files/update_fixture/<apk name>            answer for the APK it lists
 *   files/update_fixture/<name>.redirect       answer 302 to the address inside
 *   files/update_fixture/<name>.status         first line: HTTP code; then "header: value" lines
 *   files/update_fixture/OFFLINE               every request fails like a dropped connection
 *
 *   am start -n <pkg>/com.dedoom.app.MainActivity --ez update_fixture true --es update_run reset|check|install|auto
 *   --ez update_force_prompt true   auto-update asks for Android's confirmation (tests that path)
 */
object UpdateDebug {
    private const val PREFS = "update_debug"

    fun hop(c: Context): Hop? {
        val on = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("fixture", false)
        return if (on) FileHop(File(c.filesDir, "update_fixture")) else null
    }

    /** Test only: auto-update asks for Android's confirmation even where it could go through without it. */
    fun forcePrompt(c: Context): Boolean =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("force_prompt", false)

    fun read(c: Context, intent: Intent?) {
        intent ?: return
        if (intent.hasExtra("update_force_prompt")) {
            c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("force_prompt", intent.getBooleanExtra("update_force_prompt", false)).apply()
        }
        if (intent.hasExtra("update_fixture")) {
            c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("fixture", intent.getBooleanExtra("update_fixture", false)).apply()
        }
        when (intent.getStringExtra("update_run")) {
            // Forget timers and offers; the automatic check then runs on resume.
            "reset" -> {
                c.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().clear().apply()
                null
            }
            "check" -> Updater.checkNow(c)
            // Auto-update on, then an automatic check (no notification, no update screen).
            "auto" -> {
                Updater.setAuto(c, true)
                null
            }
            "install" -> Updater.checkNow(c, thenInstall = true)
            else -> null
        }?.let { Log.i("DeDoomUpdate", "manual check not started: $it") }
    }

    private class FileHop(private val dir: File) : Hop {
        override fun open(url: String, accept: String): HopResponse {
            if (File(dir, "OFFLINE").exists()) throw IOException("fixture: offline")
            val u = URI(url)
            val name = u.path.substringAfterLast('/')
            File(dir, "$name.redirect").takeIf { it.isFile }?.let {
                return HopResponse(302, mapOf("Location" to it.readText().trim()), null)
            }
            File(dir, "$name.status").takeIf { it.isFile }?.let { f ->
                val lines = f.readLines().filter { it.isNotBlank() }
                val headers = lines.drop(1).associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
                return HopResponse(lines.firstOrNull()?.trim()?.toIntOrNull() ?: 500, headers, null)
            }
            val f = File(dir, name)
            if (!f.isFile) return HopResponse(404, emptyMap(), null)
            val s = f.inputStream()
            return HopResponse(200, emptyMap(), s) { s.close() }
        }
    }
}
