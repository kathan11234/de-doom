package com.dedoom.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest

/*
 * App updates from the de-doom server: the same address the phone already uses for the partner link
 * (Link.server). Everything in this file is plain Kotlin (no Android), so the rules are unit-tested on
 * the JVM (UpdateCoreTest). Updater.kt does the Android part.
 *
 * tools/publish_apk.sh puts the APK and a small update list next to each other on the server:
 *   <server>/download/de-doom-update.json
 *   { "format": 1, "apks": [ { "package": "com.dedoom.app.spaceqa", "versionCode": 20, "versionName": "0.2.1",
 *       "file": "de-doom-0.2.1.apk", "size": 123, "sha256": "<64 hex>", "signer": "<64 hex cert SHA-256>",
 *       "signers": [ "<64 hex>", ... ] } ] }
 * (the server writes it when it signs the upload: tools/publish_apk.sh, server/apk-signing/.)
 * "signers" is the APK's signing history, oldest key first: the release key was rotated from the old
 * debug key, so phones on either key are offered the update. "signer" is the oldest key, which is all
 * that apps up to 0.2.4 read; "signers" is optional (absent = just "signer").
 *
 * The server is not trusted blindly: an APK is offered only if it is signed with this app's own key,
 * and the download must match the listed size and checksum. Android's installer checks the key again.
 */

enum class UpdateFail { OFFLINE, RATE_LIMITED, HTTP, INVALID, UNTRUSTED, NO_SERVER, STORAGE }

/**
 * A check or download that stopped. [retryAt] (epoch ms) is set when the server asked us to wait.
 * [answered]: the server did answer, with a fault of its own (retried like a dropped connection).
 */
class UpdateError(val kind: UpdateFail, message: String, val retryAt: Long = 0L, val answered: Boolean = false) : RuntimeException(message)

/**
 * What the person sees when a check or install stops. The detailed reason (addresses, HTTP codes,
 * hashes, signers, version codes) goes to the log only; the screen gets a plain next step.
 */
object UpdateText {
    const val GAVE_UP = "Couldn't update by itself. Tap Download and install."
    const val NO_SPACE = "Not enough storage. Free some space and try again."
    private const val SERVER_DOWN = "Can't reach the update server. Try again later."

    /** [online]: this phone has internet, so a missing answer is the server's fault. */
    fun forUser(e: UpdateError, installing: Boolean, online: Boolean, serverEditable: Boolean): String = when (e.kind) {
        UpdateFail.OFFLINE -> if (e.answered || online) SERVER_DOWN else "Couldn't connect. Check your internet and try again."
        UpdateFail.RATE_LIMITED -> "Too many checks. Try again later."
        UpdateFail.INVALID, UpdateFail.UNTRUSTED ->
            if (installing) "This update couldn't be verified. Try again later." else "Couldn't check for updates. Try again later."
        UpdateFail.NO_SERVER -> if (serverEditable) e.message ?: "Couldn't check for updates." else "Couldn't check for updates. Try again later."
        UpdateFail.HTTP ->
            if (installing) "Couldn't download the update. Try again later." else "Couldn't check for updates. Try again later."
        UpdateFail.STORAGE -> e.message ?: NO_SPACE
    }

    /** Null when [free] bytes are enough to download an update of [size] and for Android to install it. */
    fun space(size: Long, free: Long): UpdateError? {
        val missing = 2 * size + (20L shl 20) - free
        if (missing <= 0) return null
        return UpdateError(UpdateFail.STORAGE, "Not enough storage. Free about ${(missing + (1L shl 20) - 1) shr 20} MB and try again.")
    }
}

@Serializable
data class UpdateOffer(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val apkName: String,
    val size: Long,
    val sha256: String,
    val signer: String,
)

/** This app as installed: package, version and SHA-256 of its current signing certificate(s). */
data class InstalledApp(val pkg: String, val versionCode: Long, val signers: Set<String>)

sealed interface CheckResult {
    data object UpToDate : CheckResult
    data class Available(val offer: UpdateOffer) : CheckResult
}

data class ManifestEntry(
    val pkg: String,
    val versionCode: Long,
    val versionName: String,
    val file: String,
    val size: Long,
    val sha256: String,
    val signer: String,
    /** Every key in the APK's signing history, oldest first ([signer] is one of them). */
    val signers: List<String> = listOf(signer),
)

object UpdateFeed {
    const val MANIFEST = "de-doom-update.json"
    private const val DOWNLOAD_DIR = "download"

    const val MAX_MANIFEST_BYTES = 64L shl 10
    const val MAX_APK_BYTES = 150L shl 20

    const val ACCEPT_JSON = "application/json"
    const val ACCEPT_FILE = "application/octet-stream"

    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The folder the server publishes updates in, ending in "/", or null when [server] can't be used:
     * it must be an https:// address with a host and nothing after the path (no ?query, #part or user:pw@).
     */
    fun downloadBase(server: String): String? {
        val s = server.trim().trimEnd('/')
        val u = runCatching { URI(s) }.getOrNull() ?: return null
        if (u.scheme != "https" || u.host.isNullOrEmpty() || u.rawUserInfo != null) return null
        if (u.rawQuery != null || u.rawFragment != null) return null
        return "$s/$DOWNLOAD_DIR/"
    }

    /** One full check: read the update list on [server] and decide. */
    fun check(hop: Hop, server: String, app: InstalledApp, now: Long): CheckResult {
        if (server.isBlank()) throw UpdateError(UpdateFail.NO_SERVER, "No server address yet. Add it in Partner link.")
        val base = downloadBase(server)
            ?: throw UpdateError(UpdateFail.NO_SERVER, "Updates need an https:// server address (Partner link).")
        val body = UpdateNet.getText(hop, base + MANIFEST, base, ACCEPT_JSON, MAX_MANIFEST_BYTES, now)
        return choose(parseManifest(body), base, app)
    }

    fun parseManifest(body: String): List<ManifestEntry> {
        fun bad(why: String): Nothing = throw UpdateError(UpdateFail.INVALID, "Update list rejected: $why")
        val o = try {
            json.parseToJsonElement(body) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: bad("not JSON")
        if ((o["format"] as? JsonPrimitive)?.longOrNull != 1L) bad("unknown format")
        val apks = o["apks"] as? JsonArray ?: bad("no apks")
        return apks.map { el ->
            val e = el as? JsonObject ?: bad("entry is not an object")
            val pkg = e.str("package")?.takeIf { PKG.matches(it) } ?: bad("package")
            val vc = (e["versionCode"] as? JsonPrimitive)?.takeIf { it.isString.not() }?.longOrNull
                ?.takeIf { it in 1..Int.MAX_VALUE.toLong() } ?: bad("versionCode")
            val vn = e.str("versionName")?.takeIf { it.isNotBlank() && it.length <= 64 } ?: bad("versionName")
            val file = e.str("file")?.takeIf { SAFE_NAME.matches(it) && it.endsWith(".apk") } ?: bad("file")
            val size = (e["size"] as? JsonPrimitive)?.takeIf { it.isString.not() }?.longOrNull
                ?.takeIf { it in 1..MAX_APK_BYTES } ?: bad("size")
            val sha = e.str("sha256")?.lowercase()?.takeIf { HEX64.matches(it) } ?: bad("sha256")
            val signer = e.str("signer")?.lowercase()?.takeIf { HEX64.matches(it) } ?: bad("signer")
            val history = when (val h = e["signers"]) {
                null, JsonNull -> listOf(signer)
                is JsonArray -> h.map { k ->
                    (k as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()?.takeIf { HEX64.matches(it) } ?: bad("signers")
                }.takeIf { it.isNotEmpty() && it.size <= 8 && signer in it } ?: bad("signers")
                else -> bad("signers")
            }
            ManifestEntry(pkg, vc, vn, file, size, sha, signer, history)
        }
    }

    /**
     * The entry for this package decides. A newer versionCode is offered only if the installed app's key
     * is in the APK's signing history (the same key, or one it was rotated from); its APK is the listed
     * file in the same server folder as the list. [verifyApk] checks the downloaded APK itself.
     */
    fun choose(entries: List<ManifestEntry>, base: String, app: InstalledApp): CheckResult {
        val e = entries.firstOrNull { it.pkg == app.pkg } ?: return CheckResult.UpToDate
        if (e.versionCode <= app.versionCode) return CheckResult.UpToDate
        if (e.signers.none { it in app.signers }) {
            throw UpdateError(UpdateFail.INVALID, "Update ${e.versionName} is signed by a different key. It was not offered.")
        }
        return CheckResult.Available(UpdateOffer(e.versionCode, e.versionName, base + e.file, e.file, e.size, e.sha256, e.signer))
    }

    /**
     * Copies a download while checking it: never more than [size] bytes, exactly [size] in the end,
     * and the SHA-256 must match. Throws [UpdateError] (INVALID) otherwise.
     */
    fun copyVerified(input: InputStream, out: OutputStream, size: Long, sha256: String, progress: (Long) -> Unit = {}) {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > size) throw UpdateError(UpdateFail.INVALID, "The download is larger than the update list says")
            md.update(buf, 0, n)
            try {
                out.write(buf, 0, n)
            } catch (e: IOException) { // not the connection: this phone couldn't store it
                throw UpdateError(UpdateFail.STORAGE, UpdateText.NO_SPACE)
            }
            progress(total)
        }
        if (total != size) throw UpdateError(UpdateFail.INVALID, "The download was incomplete")
        if (hex(md.digest()) != sha256) throw UpdateError(UpdateFail.INVALID, "The download's checksum doesn't match")
    }

    /**
     * Final check of the downloaded APK (as read by Android). Returns null when it may be handed to the
     * system installer, otherwise the reason it may not.
     */
    fun verifyApk(
        offer: UpdateOffer,
        app: InstalledApp,
        apkPkg: String?,
        apkVersionCode: Long,
        apkSigners: Set<String>,
        apkSignerHistory: List<String>,
    ): String? = when {
        apkPkg != app.pkg -> "the APK is a different app ($apkPkg)"
        apkVersionCode != offer.versionCode -> "the APK's version ($apkVersionCode) isn't the one listed (${offer.versionCode})"
        apkVersionCode <= app.versionCode -> "the APK isn't newer than the installed app"
        !signersCompatible(app.signers, apkSigners, apkSignerHistory) -> "the APK is signed by a different key"
        else -> null
    }

    /**
     * Same signer set, or (single signer) the APK proves rotation from the installed key. Android's
     * installer enforces this too; checking first gives a clear message and never shows a doomed prompt.
     */
    fun signersCompatible(installed: Set<String>, apkCurrent: Set<String>, apkHistory: List<String>): Boolean {
        if (installed.isEmpty() || apkCurrent.isEmpty()) return false
        if (apkCurrent == installed) return true
        return installed.size == 1 && apkCurrent.size == 1 && installed.first() in apkHistory
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
}

/** One HTTP request, no redirects followed. The real one is [HttpsHop]; tests use fakes. */
fun interface Hop {
    fun open(url: String, accept: String): HopResponse
}

class HopResponse(val code: Int, headers: Map<String, String>, val body: InputStream?, val close: () -> Unit = {}) {
    val headers: Map<String, String> = headers.mapKeys { it.key.lowercase() }
}

object UpdateNet {
    private const val MAX_HOPS = 5

    /** HTTPS, no user:pw@, and the same host and port as [base] (the server's download folder). */
    fun trusted(url: String, base: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val b = runCatching { URI(base) }.getOrNull() ?: return false
        if (u.scheme != "https" || b.scheme != "https" || u.rawUserInfo != null) return false
        val host = u.host?.lowercase() ?: return false
        return host == b.host?.lowercase() && port(u) == port(b)
    }

    private fun port(u: URI) = if (u.port == -1) 443 else u.port

    fun getText(hop: Hop, url: String, base: String, accept: String, max: Long, now: Long): String =
        get(hop, url, base, accept, max, now) { String(it.readBytes(), Charsets.UTF_8) }

    /**
     * GET with redirects followed by hand: every address, the first and each redirect, must be
     * [trusted] against [base]. [read] gets the body, cut off with an error past [max] bytes.
     */
    fun <T> get(hop: Hop, url: String, base: String, accept: String, max: Long, now: Long, read: (InputStream) -> T): T {
        var u = url
        repeat(MAX_HOPS + 1) {
            if (!trusted(u, base)) throw UpdateError(UpdateFail.UNTRUSTED, "Refused an address off the server (${hostOf(u)})")
            val r = try {
                hop.open(u, accept)
            } catch (e: IOException) {
                throw UpdateError(UpdateFail.OFFLINE, "Couldn't reach the server. Check your internet connection.")
            }
            try {
                when (r.code) {
                    200 -> {
                        val body = r.body ?: throw UpdateError(UpdateFail.INVALID, "Empty answer from the server")
                        return try {
                            read(Capped(body, max))
                        } catch (e: IOException) {
                            throw UpdateError(UpdateFail.OFFLINE, "The connection dropped. Try again.")
                        }
                    }
                    301, 302, 303, 307, 308 -> {
                        val loc = r.headers["location"] ?: throw UpdateError(UpdateFail.INVALID, "Redirect without an address")
                        u = runCatching { URI(u).resolve(loc).toString() }.getOrElse {
                            throw UpdateError(UpdateFail.UNTRUSTED, "Refused a malformed redirect")
                        }
                    }
                    404 -> throw UpdateError(UpdateFail.HTTP, "No update is published on the server yet.")
                    429 -> throw rateLimit(r, now)
                    else -> throw UpdateError(
                        if (r.code >= 500) UpdateFail.OFFLINE else UpdateFail.HTTP,
                        "The server answered ${r.code}. Try again later.", answered = true,
                    )
                }
            } finally {
                r.close()
            }
        }
        throw UpdateError(UpdateFail.UNTRUSTED, "Too many redirects")
    }

    private fun rateLimit(r: HopResponse, now: Long): UpdateError {
        val at = r.headers["retry-after"]?.trim()?.toLongOrNull()?.let { now + it * 1000 } ?: (now + 3600_000L)
        return UpdateError(UpdateFail.RATE_LIMITED, "The server asked the app to wait before checking again.", at)
    }

    private fun hostOf(u: String) = runCatching { URI(u).let { "${it.scheme}://${it.host}" } }.getOrNull() ?: "?"

    /** Throws once more than [max] bytes have been read. */
    private class Capped(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var count = 0L
        private fun add(n: Int): Int {
            if (n > 0) {
                count += n
                if (count > max) throw UpdateError(UpdateFail.INVALID, "The answer from the server was too large")
            }
            return n
        }
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = add(super.read(b, off, len))
    }
}

/** The real transport: HTTPS only, system trust store, no redirects, no cookies, no credentials. */
object HttpsHop : Hop {
    override fun open(url: String, accept: String): HopResponse {
        val conn = URL(url).openConnection() as? HttpsURLConnection ?: throw IOException("HTTPS only")
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("Cache-Control", "no-cache")
        conn.setRequestProperty("User-Agent", "de-doom-updater")
        val code = conn.responseCode
        val headers = conn.headerFields.entries
            .filter { it.key != null && it.value.isNotEmpty() }
            .associate { it.key to it.value.first() }
        val body = if (code == 200) conn.inputStream else null
        return HopResponse(code, headers, body) {
            runCatching { body?.close() }
            conn.disconnect()
        }
    }
}

/** When automatic checks may run. Times are real epoch ms (never the test clock). */
object UpdateSchedule {
    /** The lock guard's background check, a few times a day. (Opening the app checks every time: Updater.checkOnOpen.) */
    const val AUTO_EVERY_MS = 6 * 3600_000L
    const val RETRY_OFFLINE_MS = 3600_000L
    const val MANUAL_GAP_MS = 30_000L
    private const val MAX_WAIT_MS = 24 * 3600_000L

    /** Due when the planned time has come, or the plan is implausibly far away (the clock was moved back). */
    fun autoDue(now: Long, nextAuto: Long): Boolean = now >= nextAuto || nextAuto - now > MAX_WAIT_MS

    /** The next automatic check after one that ended with [fail] (null = success). */
    fun nextAuto(now: Long, fail: UpdateError?): Long {
        if (fail == null) return now + AUTO_EVERY_MS
        return when (fail.kind) {
            UpdateFail.INVALID, UpdateFail.UNTRUSTED, UpdateFail.HTTP, UpdateFail.STORAGE -> now + AUTO_EVERY_MS
            // No server yet, or a dropped connection: look again soon, it costs nothing.
            UpdateFail.OFFLINE, UpdateFail.NO_SERVER -> now + RETRY_OFFLINE_MS
            UpdateFail.RATE_LIMITED -> blockedUntil(now, fail)
        }
    }

    /** The server's own "wait until", kept between one minute and one day from now. */
    fun blockedUntil(now: Long, fail: UpdateError): Long =
        fail.retryAt.coerceIn(now + 60_000L, now + MAX_WAIT_MS)

    /** Milliseconds to wait before a manual check is allowed (0 = go). */
    fun manualWait(now: Long, lastManual: Long, blockedUntil: Long): Long {
        val block = (blockedUntil - now).takeIf { it in 1..MAX_WAIT_MS } ?: 0L
        val since = now - lastManual
        val gap = if (since in 0 until MANUAL_GAP_MS) MANUAL_GAP_MS - since else 0L
        return maxOf(block, gap)
    }
}

/**
 * Auto-update (0.3.11): when a downloaded, verified update may be handed to Android. Installing replaces
 * the running app, so it waits until de-doom isn't in use and nothing time-sensitive is under way.
 */
object UpdateWindow {
    /** No install this close to the morning alarm (it must ring from the installed app). */
    const val ALARM_GUARD_MS = 30 * 60_000L

    data class Now(
        val appVisible: Boolean,
        val studying: Boolean,
        val workout: Boolean,
        val inCall: Boolean,
        /** Milliseconds until the next morning alarm, or null when none is set. */
        val alarmInMs: Long?,
    )

    /** Why it must wait now, or null when the install may go ahead. */
    fun blocker(n: Now): String? = when {
        n.appVisible -> "de-doom is open"
        n.studying -> "a study session is running"
        n.workout -> "a workout is running"
        n.inCall -> "a call is on"
        n.alarmInMs != null && n.alarmInMs in 0..ALARM_GUARD_MS -> "the morning alarm is due soon"
        else -> null
    }

    /** Transient failures (download, storage, installer error) are retried this many times per version. */
    const val MAX_FAILS = 4

    /** Wait after the [fails]th transient failure: 15 min, 1 h, 3 h, then 6 h. */
    fun retryMs(fails: Int): Long = when {
        fails <= 1 -> 15 * 60_000L
        fails == 2 -> 3600_000L
        fails == 3 -> 3 * 3600_000L
        else -> 6 * 3600_000L
    }

    /** With auto-update on, a stuck update still gets the full update screen after this long (app-standard.md). */
    const val GATE_AFTER_MS = 7 * 24 * 3600_000L

    /** Whether the update screen covers the app for an available update first seen at [firstSeen]. */
    fun gate(autoOn: Boolean, firstSeen: Long, now: Long): Boolean =
        !autoOn || (firstSeen > 0 && now - firstSeen >= GATE_AFTER_MS)
}
