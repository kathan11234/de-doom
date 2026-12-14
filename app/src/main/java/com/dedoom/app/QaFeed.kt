package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * Test feed for updates, so the whole check → download → verify → install path (auto-update included)
 * can be tried on a device without publishing anything or touching the real update list. Only the
 * transport is replaced; every address is still checked against the server address, and every file
 * still has to pass the normal checks.
 *
 * Debug builds read [dir] = files/update_fixture (UpdateDebug in src/debug). Release builds never
 * do, except a QA build made with -Pdedoom.qaFeed=true (BuildConfig.QA_FEED; never published), which
 * reads <external app files>/update_fixture so adb can place the files without run-as.
 *
 *   <dir>/de-doom-update.json   answer for the update list
 *   <dir>/<apk name>            answer for the APK it lists
 *   <dir>/<name>.redirect       answer 302 to the address inside
 *   <dir>/<name>.status         first line: HTTP code; then "header: value" lines
 *   <dir>/OFFLINE               every request fails like a dropped connection
 *
 *   am start -n <pkg>/com.dedoom.app.MainActivity --activity-clear-task --ez update_fixture true
 *       --es update_run reset|check|install|auto  [--ez update_force_prompt true]
 */
object QaFeed {
    private const val PREFS = "update_debug"

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hop(c: Context, dir: File): Hop? = if (sp(c).getBoolean("fixture", false)) FileHop(dir) else null

    fun forcePrompt(c: Context): Boolean = sp(c).getBoolean("force_prompt", false)

    fun read(c: Context, intent: Intent?) {
        intent ?: return
        if (intent.hasExtra("update_force_prompt")) sp(c).edit().putBoolean("force_prompt", intent.getBooleanExtra("update_force_prompt", false)).apply()
        if (intent.hasExtra("update_fixture")) sp(c).edit().putBoolean("fixture", intent.getBooleanExtra("update_fixture", false)).apply()
        when (intent.getStringExtra("update_run")) {
            // Forget timers and offers; the automatic check then runs on resume.
            "reset" -> {
                c.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().clear().apply()
                null
            }
            "check" -> Updater.checkNow(c)
            "install" -> Updater.checkNow(c, thenInstall = true)
            // Auto-update on, then an automatic check (no notification, no update screen).
            "auto" -> {
                Updater.setAuto(c, true)
                null
            }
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
