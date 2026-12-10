package com.dedoom.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
 * App updates from the official public GitHub release feed. Everything in this file is plain Kotlin
 * (no Android), so the rules are unit-tested on the JVM (UpdateCoreTest). Updater.kt does the Android part.
 *
 * A release offers an update only if it carries [UpdateFeed.MANIFEST], a small JSON file:
 *   { "format": 1, "apks": [ { "package": "com.dedoom.app", "versionCode": 12, "versionName": "0.2.1",
 *       "file": "de-doom.apk", "size": 123, "sha256": "<64 hex>", "signer": "<64 hex cert SHA-256>" } ] }
 * (tools/update_manifest.py writes it from a built APK.) Releases without it are ignored.
 * No credentials: the feed and assets are public and fetched anonymously.
 */

enum class UpdateFail { OFFLINE, RATE_LIMITED, HTTP, INVALID, UNTRUSTED }

/** A check or download that stopped. [retryAt] (epoch ms) is set when GitHub asked us to wait. */
class UpdateError(val kind: UpdateFail, message: String, val retryAt: Long = 0L) : RuntimeException(message)

@Serializable
data class UpdateOffer(
    val tag: String,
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

data class ReleaseAsset(val name: String, val url: String, val size: Long, val sha256: String?)
data class Release(val tag: String, val draft: Boolean, val assets: List<ReleaseAsset>)
data class ManifestEntry(
    val pkg: String,
    val versionCode: Long,
    val versionName: String,
    val file: String,
    val size: Long,
    val sha256: String,
    val signer: String,
)

object UpdateFeed {
    const val REPO = "kathan11234/de-doom"
    const val FEED_URL = "https://api.github.com/repos/$REPO/releases?per_page=10"
    const val MANIFEST = "de-doom-update.json"
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"

    /** Only these hosts, only over HTTPS on the default port. Downloads redirect github.com → release-assets. */
    val TRUSTED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com",
    )

    const val MAX_FEED_BYTES = 2L shl 20
    const val MAX_MANIFEST_BYTES = 64L shl 10
    const val MAX_APK_BYTES = 150L shl 20
    /** At most this many release manifests are read per check. */
    const val MAX_MANIFESTS = 4

    const val ACCEPT_JSON = "application/vnd.github+json"
    const val ACCEPT_FILE = "application/octet-stream"

    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")
    private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

    private val json = Json { ignoreUnknownKeys = true }

    /** One full check: read the feed, then the newest manifests until one lists this app. */
    fun check(hop: Hop, app: InstalledApp, now: Long): CheckResult {
        val feed = UpdateNet.getText(hop, FEED_URL, ACCEPT_JSON, MAX_FEED_BYTES, now)
        return choose(parseFeed(feed), app) { UpdateNet.getText(hop, it.url, ACCEPT_FILE, MAX_MANIFEST_BYTES, now) }
    }

    fun parseFeed(body: String): List<Release> {
        val root = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            throw UpdateError(UpdateFail.INVALID, "The release feed wasn't valid JSON")
        }
        val list = root as? JsonArray ?: throw UpdateError(UpdateFail.INVALID, "The release feed wasn't a list of releases")
        return list.mapNotNull { parseRelease(it) }
    }

    /** A release that doesn't have the expected shape is skipped, not fatal. */
    private fun parseRelease(el: JsonElement): Release? {
        val o = el as? JsonObject ?: return null
        val tag = o.str("tag_name") ?: return null
        if (!SAFE_NAME.matches(tag)) return null
        val draft = (o["draft"] as? JsonPrimitive)?.booleanOrNull ?: return null
        val assets = (o["assets"] as? JsonArray)?.mapNotNull { a ->
            val ao = a as? JsonObject ?: return@mapNotNull null
            val name = ao.str("name") ?: return@mapNotNull null
            val url = ao.str("browser_download_url") ?: return@mapNotNull null
            val size = (ao["size"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val digest = ao.str("digest")?.lowercase()
            val sha = digest?.removePrefix("sha256:")?.takeIf { digest.startsWith("sha256:") && HEX64.matches(it) }
            ReleaseAsset(name, url, size, sha)
        } ?: emptyList()
        return Release(tag, draft, assets)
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
            ManifestEntry(pkg, vc, vn, file, size, sha, signer)
        }
    }

    /**
     * Newest first (GitHub's order): the first manifest that lists this package decides. A newer
     * versionCode is offered only if its listed APK is an uploaded asset of the same release, at the
     * official download address, with matching size and checksum and the installed app's signer.
     */
    fun choose(releases: List<Release>, app: InstalledApp, readManifest: (ReleaseAsset) -> String): CheckResult {
        var read = 0
        for (r in releases) {
            if (r.draft) continue
            val m = r.assets.firstOrNull { it.name == MANIFEST } ?: continue
            if (read++ == MAX_MANIFESTS) break
            if (!officialAssetUrl(m.url, r.tag, m.name)) continue
            val entries = try {
                parseManifest(readManifest(m))
            } catch (e: UpdateError) {
                if (e.kind == UpdateFail.INVALID) continue else throw e
            }
            val e = entries.firstOrNull { it.pkg == app.pkg } ?: continue
            if (e.versionCode <= app.versionCode) return CheckResult.UpToDate
            fun reject(why: String): Nothing =
                throw UpdateError(UpdateFail.INVALID, "Update ${e.versionName} (${r.tag}) failed checks: $why. It was not offered.")
            val apk = r.assets.firstOrNull { it.name == e.file } ?: reject("its APK is missing from the release")
            if (!officialAssetUrl(apk.url, r.tag, apk.name)) reject("the APK address isn't the official release")
            if (apk.size != e.size) reject("the APK size doesn't match")
            if (apk.sha256 != null && apk.sha256 != e.sha256) reject("GitHub's checksum doesn't match the update list")
            if (e.signer !in app.signers) reject("it is signed by a different key")
            return CheckResult.Available(
                UpdateOffer(r.tag, e.versionCode, e.versionName, apk.url, apk.name, e.size, e.sha256, e.signer)
            )
        }
        return CheckResult.UpToDate
    }

    fun officialAssetUrl(url: String, tag: String, name: String): Boolean =
        SAFE_NAME.matches(tag) && SAFE_NAME.matches(name) && url == "$DOWNLOAD_PREFIX$tag/$name"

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
            out.write(buf, 0, n)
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

    fun trusted(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        return u.scheme == "https" && u.rawUserInfo == null && (u.port == -1 || u.port == 443) &&
            u.host?.lowercase() in UpdateFeed.TRUSTED_HOSTS
    }

    fun getText(hop: Hop, url: String, accept: String, max: Long, now: Long): String =
        get(hop, url, accept, max, now) { String(it.readBytes(), Charsets.UTF_8) }

    /**
     * GET with redirects followed by hand: every address, the first and each redirect, must be
     * HTTPS on a trusted host. [read] gets the body, cut off with an error past [max] bytes.
     */
    fun <T> get(hop: Hop, url: String, accept: String, max: Long, now: Long, read: (InputStream) -> T): T {
        var u = url
        repeat(MAX_HOPS + 1) {
            if (!trusted(u)) throw UpdateError(UpdateFail.UNTRUSTED, "Refused an untrusted address (${hostOf(u)})")
            val r = try {
                hop.open(u, accept)
            } catch (e: IOException) {
                throw UpdateError(UpdateFail.OFFLINE, "Couldn't reach GitHub. Check your internet connection.")
            }
            try {
                when (r.code) {
                    200 -> {
                        val body = r.body ?: throw UpdateError(UpdateFail.INVALID, "Empty answer from GitHub")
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
                    403, 429 -> throw rateLimit(r, now)
                    else -> throw UpdateError(
                        if (r.code >= 500) UpdateFail.OFFLINE else UpdateFail.HTTP,
                        "GitHub answered ${r.code}. Try again later.",
                    )
                }
            } finally {
                r.close()
            }
        }
        throw UpdateError(UpdateFail.UNTRUSTED, "Too many redirects")
    }

    private fun rateLimit(r: HopResponse, now: Long): UpdateError {
        val retry = r.headers["retry-after"]?.trim()?.toLongOrNull()?.let { now + it * 1000 }
        val reset = r.headers["x-ratelimit-reset"]?.trim()?.toLongOrNull()?.let { it * 1000 }
            ?.takeIf { r.headers["x-ratelimit-remaining"]?.trim() == "0" }
        val at = retry ?: reset
        return if (at != null || r.code == 429) {
            UpdateError(UpdateFail.RATE_LIMITED, "GitHub asked the app to wait before checking again.", at ?: (now + 3600_000L))
        } else {
            UpdateError(UpdateFail.HTTP, "GitHub answered ${r.code}. Try again later.")
        }
    }

    private fun hostOf(u: String) = runCatching { URI(u).let { "${it.scheme}://${it.host}" } }.getOrNull() ?: "?"

    /** Throws once more than [max] bytes have been read. */
    private class Capped(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var count = 0L
        private fun add(n: Int): Int {
            if (n > 0) {
                count += n
                if (count > max) throw UpdateError(UpdateFail.INVALID, "The answer from GitHub was too large")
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
        conn.setRequestProperty("User-Agent", "de-doom-updater")
        if (conn.url.host == "api.github.com") conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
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
    const val AUTO_EVERY_MS = 12 * 3600_000L
    const val RETRY_OFFLINE_MS = 3600_000L
    const val MANUAL_GAP_MS = 30_000L
    private const val MAX_WAIT_MS = 24 * 3600_000L

    /** Due when the planned time has come, or the plan is implausibly far away (the clock was moved back). */
    fun autoDue(now: Long, nextAuto: Long): Boolean = now >= nextAuto || nextAuto - now > MAX_WAIT_MS

    /** The next automatic check after one that ended with [fail] (null = success). */
    fun nextAuto(now: Long, fail: UpdateError?): Long {
        if (fail == null) return now + AUTO_EVERY_MS
        return when (fail.kind) {
            UpdateFail.INVALID, UpdateFail.UNTRUSTED, UpdateFail.HTTP -> now + AUTO_EVERY_MS
            UpdateFail.OFFLINE -> now + RETRY_OFFLINE_MS
            UpdateFail.RATE_LIMITED -> blockedUntil(now, fail)
        }
    }

    /** GitHub's own "wait until", kept between one minute and one day from now. */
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
