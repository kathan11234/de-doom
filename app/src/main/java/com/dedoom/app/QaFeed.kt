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
 *   <dir>/<name>.drop           the answer stops after the number of bytes inside, like a connection
 *                               dropped mid-download (remove it to let the next try finish)
 *
 *   am start -n <pkg>/com.dedoom.app.MainActivity --activity-clear-task --ez update_fixture true
 *       --es update_run reset|check|install|auto  [--ez update_force_prompt true]
 *
 * Test data on a test account (same QA builds only):
 *   --es qa_void_request ID   that request of mine counts as declined (frees its day for a new one)
 *   --ei qa_sick_used N       taken sick days for the first days of this month (never today), up to N in
 *                             all, so the next sick day needs the partner's OK
 *   --ez qa_limit true        a used-up "15 min a day" limit on a made-up app (seedLimit below), to ask
 *                             for more app time for one app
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
        intent.getStringExtra("qa_void_request")?.let { id ->
            Db.update(c, Db.K_REQUESTS, Request.serializer()) { l -> l.map { if (it.id == id) it.copy(status = RStatus.DENIED, reason = it.reason + " (QA void)") else it } }
            Log.i("DeDoomUpdate", "qa: request $id voided")
            Sync.changed(c)
        }
        intent.getIntExtra("qa_sick_used", -1).takeIf { it > 0 }?.let { seedSick(c, it) }
        if (intent.getBooleanExtra("qa_limit", false)) {
            seedLimit(c)
            Log.i("DeDoomUpdate", "qa: limit on $LIMITED_PKG added")
            Sync.changed(c)
        }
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

    private const val LIMITED_PKG = "com.dedoom.fixture.limited"

    /** A used-up "15 min a day" limit on a made-up package: nothing real is locked. */
    private fun seedLimit(c: Context) {
        val now = Clock.ms()
        val opt = PenaltyOption("fx_limit", PType.APP_LIMIT, "Limited app: 15 min a day", pkg = LIMITED_PKG, minutes = 15)
        Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
            l.filter { it.option.pkg != LIMITED_PKG } +
                ActivePenalty("fx_pen", "fx_break", opt, pickedAt = now, from = now, until = now + Penalties.DAY_MS, accepted = true)
        }
        Db.setInt(c, "use_${Rules.activityDay()}_$LIMITED_PKG", 15 * 60)
    }

    private fun seedSick(c: Context, n: Int) {
        val today = Rules.activityDay()
        val month = today.withDayOfMonth(1)
        var have = Rules.sickUsedThisMonth(c, today)
        var d = month
        val add = mutableListOf<Request>()
        while (have < n && d.isBefore(today)) {
            if (Rules.sickFor(c, d) == null) {
                add += Request(Db.newId(), RKind.SICK, Clock.ms(), "QA seed", day = d.toString(), status = RStatus.AUTO)
                have++
            }
            d = d.plusDays(1)
        }
        if (add.isEmpty()) return
        Db.update(c, Db.K_REQUESTS, Request.serializer()) { it + add }
        Log.i("DeDoomUpdate", "qa: ${add.size} sick days added (${add.joinToString { it.day }})")
        Sync.changed(c)
    }

    /** Ends with an IOException after [left] bytes, like a connection dropped mid-download. */
    private class DropAfter(s: java.io.InputStream, private var left: Long) : java.io.FilterInputStream(s) {
        override fun read(): Int {
            if (left <= 0) throw IOException("fixture: connection dropped")
            left--
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) throw IOException("fixture: connection dropped")
            val n = super.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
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
            val drop = File(dir, "$name.drop").takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            val s = f.inputStream().let { if (drop != null) DropAfter(it, drop) else it }
            return HopResponse(200, emptyMap(), s) { s.close() }
        }
    }
}
