package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Update rules against synthetic GitHub-shaped fixtures. No network (except the opt-in live test). */
class UpdateCoreTest {
    private val pkg = "com.dedoom.app.pillqa"
    private val signer = "a1".repeat(32)
    private val otherSigner = "b2".repeat(32)
    private val app = InstalledApp(pkg, 12, setOf(signer))
    private val apkBytes = ByteArray(5000) { (it * 31 + 7).toByte() }
    private val apkSha = sha(apkBytes)
    private val now = 1_800_000_000_000L
    private val dl = "https://github.com/kathan11234/de-doom/releases/download"

    // ---------------- fixtures ----------------

    private fun sha(b: ByteArray) = UpdateFeed.hex(MessageDigest.getInstance("SHA-256").digest(b))

    private fun asset(tag: String, name: String, size: Long, digest: String? = null, url: String = "$dl/$tag/$name") =
        """{"name":"$name","browser_download_url":"$url","size":$size,"state":"uploaded",
           "digest":${digest?.let { "\"sha256:$it\"" } ?: "null"}}"""

    private fun release(tag: String, vararg assets: String, draft: Boolean = false) =
        """{"tag_name":"$tag","name":"Test $tag","draft":$draft,"prerelease":true,"body":"x","assets":[${assets.joinToString(",")}]}"""

    private fun entry(
        p: String = pkg, vc: Any = 13, file: String = "app.apk", size: Any = apkBytes.size,
        sha: String = apkSha, sig: String = signer, vn: String = "0.2.0-test.8",
    ) = """{"package":"$p","versionCode":$vc,"versionName":"$vn","file":"$file","size":$size,"sha256":"$sha","signer":"$sig"}"""

    private fun manifest(vararg e: String) = """{"format":1,"apks":[${e.joinToString(",")}]}"""

    /** Like GitHub: github.com download addresses answer 302 to release-assets.githubusercontent.com. */
    private inner class FakeGitHub(val feed: String, files: Map<String, ByteArray>) : Hop {
        val cdn = files.mapKeys { "https://release-assets.githubusercontent.com/x/${it.key.substringAfter("/download/")}" }
        val seen = mutableListOf<Pair<String, String>>()
        override fun open(url: String, accept: String): HopResponse {
            seen += url to accept
            if (url == UpdateFeed.FEED_URL) return ok(feed.toByteArray())
            if (url.startsWith("$dl/")) {
                return HopResponse(302, mapOf("Location" to "https://release-assets.githubusercontent.com/x/${url.substringAfter("/download/")}"), null)
            }
            cdn[url]?.let { return ok(it) }
            return HopResponse(404, emptyMap(), null)
        }
    }

    private fun ok(b: ByteArray) = HopResponse(200, emptyMap(), ByteArrayInputStream(b))

    private fun gh(feed: String, vararg files: Pair<String, Any>) =
        FakeGitHub(feed, files.associate { (k, v) -> "$dl/$k" to (if (v is String) v.toByteArray() else v as ByteArray) })

    private fun fails(kind: UpdateFail, block: () -> Unit): UpdateError {
        try {
            block()
        } catch (e: UpdateError) {
            assertEquals(e.message, kind, e.kind)
            return e
        }
        fail("expected $kind")
        throw AssertionError()
    }

    private fun standard(m: String = manifest(entry()), apkDigest: String? = apkSha, apkSize: Long = apkBytes.size.toLong()) = gh(
        "[" + release(
            "v0.2.0-test.8",
            asset("v0.2.0-test.8", "app.apk", apkSize, apkDigest),
            asset("v0.2.0-test.8", UpdateFeed.MANIFEST, m.length.toLong()),
        ) + "]",
        "v0.2.0-test.8/${UpdateFeed.MANIFEST}" to m,
        "v0.2.0-test.8/app.apk" to apkBytes,
    )

    // ---------------- normal responses ----------------

    @Test fun newerVersionIsOffered() {
        val hub = standard()
        val r = UpdateFeed.check(hub, app, now)
        assertTrue(r is CheckResult.Available)
        val o = (r as CheckResult.Available).offer
        assertEquals(13L, o.versionCode)
        assertEquals("$dl/v0.2.0-test.8/app.apk", o.apkUrl)
        assertEquals(apkSha, o.sha256)
        assertEquals(apkBytes.size.toLong(), o.size)
        // The feed with the GitHub JSON type, the manifest through the redirect; nothing else fetched.
        assertEquals(UpdateFeed.FEED_URL to UpdateFeed.ACCEPT_JSON, hub.seen[0])
        assertEquals(3, hub.seen.size)
        assertTrue(hub.seen.all { UpdateNet.trusted(it.first) })
    }

    @Test fun sameOrOlderVersionIsUpToDate() {
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(vc = 12))), app, now))
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(vc = 11))), app, now))
    }

    @Test fun emptyFeedAndReleasesWithoutManifestAreUpToDate() {
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(gh("[]"), app, now))
        // Like every release published so far (test.6 included): an APK but no update list.
        val legacy = "[" + release("v0.2.0-test.6", asset("v0.2.0-test.6", "de-doom-pill-drag-fix.apk", 22098609, "c".repeat(64))) + "]"
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(gh(legacy), app, now))
    }

    @Test fun newestReleaseForThisPackageDecides() {
        val mOther = manifest(entry(p = "com.dedoom.app", vc = 99))
        val mOurs = manifest(entry(vc = 13))
        val feed = "[" +
            release("v0.3.0", asset("v0.3.0", UpdateFeed.MANIFEST, 1)) + "," +
            release("v0.2.0-test.8", asset("v0.2.0-test.8", "app.apk", apkBytes.size.toLong(), apkSha), asset("v0.2.0-test.8", UpdateFeed.MANIFEST, 1)) +
            "]"
        val hub = gh(feed, "v0.3.0/${UpdateFeed.MANIFEST}" to mOther, "v0.2.0-test.8/${UpdateFeed.MANIFEST}" to mOurs)
        val r = UpdateFeed.check(hub, app, now) as CheckResult.Available
        assertEquals("v0.2.0-test.8", r.offer.tag)
    }

    /** The SpaceQA release sits on top of the older pillqa releases: it may update SpaceQA only. */
    @Test fun spaceQaReleaseUpdatesOnlySpaceQa() {
        val sq = "com.dedoom.app.spaceqa"
        val feed = "[" +
            release("v0.2.0-test.12", asset("v0.2.0-test.12", "sq.apk", apkBytes.size.toLong(), apkSha), asset("v0.2.0-test.12", UpdateFeed.MANIFEST, 1)) + "," +
            release("v0.2.0-test.11", asset("v0.2.0-test.11", "pq.apk", apkBytes.size.toLong(), apkSha), asset("v0.2.0-test.11", UpdateFeed.MANIFEST, 1)) +
            "]"
        fun hub() = gh(
            feed,
            "v0.2.0-test.12/${UpdateFeed.MANIFEST}" to manifest(entry(p = sq, vc = 17, file = "sq.apk")),
            "v0.2.0-test.11/${UpdateFeed.MANIFEST}" to manifest(entry(p = pkg, vc = 16, file = "pq.apk")),
        )
        val forSpaceQa = UpdateFeed.check(hub(), InstalledApp(sq, 14, setOf(signer)), now) as CheckResult.Available
        assertEquals("v0.2.0-test.12" to 17L, forSpaceQa.offer.tag to forSpaceQa.offer.versionCode)
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hub(), InstalledApp(sq, 17, setOf(signer)), now))
        // pillqa never gets the SpaceQA APK: it skips that list and keeps its own (older) release.
        val forPillQa = UpdateFeed.check(hub(), InstalledApp(pkg, 14, setOf(signer)), now) as CheckResult.Available
        assertEquals("v0.2.0-test.11" to "pq.apk", forPillQa.offer.tag to forPillQa.offer.apkName)
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hub(), InstalledApp(pkg, 16, setOf(signer)), now))
        // The original package is listed nowhere: nothing is offered.
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hub(), InstalledApp("com.dedoom.app", 3, setOf(signer)), now))
        // Same package, other key: refused.
        fails(UpdateFail.INVALID) { UpdateFeed.check(hub(), InstalledApp(sq, 14, setOf(otherSigner)), now) }
    }

    @Test fun draftsAreIgnored() {
        val m = manifest(entry())
        val feed = "[" + release("v9", asset("v9", "app.apk", apkBytes.size.toLong()), asset("v9", UpdateFeed.MANIFEST, 1), draft = true) + "]"
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(gh(feed, "v9/${UpdateFeed.MANIFEST}" to m), app, now))
    }

    @Test fun onlyAFewManifestsAreRead() {
        val feed = "[" + (1..8).joinToString(",") { release("v$it", asset("v$it", UpdateFeed.MANIFEST, 1)) } + "]"
        val hub = gh(feed, *(1..8).map { "v$it/${UpdateFeed.MANIFEST}" to manifest(entry(p = "com.other.app")) }.toTypedArray())
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hub, app, now))
        val manifestsRead = hub.seen.count { it.first.startsWith("https://release-assets") }
        assertEquals(UpdateFeed.MAX_MANIFESTS, manifestsRead)
    }

    // ---------------- invalid responses ----------------

    @Test fun malformedFeedIsRejected() {
        fails(UpdateFail.INVALID) { UpdateFeed.check(gh("<html>rate limited</html>"), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(gh("""{"message":"Not Found"}"""), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(gh(""), app, now) }
        // Odd entries are skipped, not fatal.
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(gh("""[1, "x", null, {"tag_name": 5}, {"tag_name":"../x","draft":false}]"""), app, now))
    }

    @Test fun badManifestsAreSkipped() {
        val bad = listOf(
            "not json",
            """{"format":2,"apks":[${entry()}]}""",
            manifest(entry(sha = "XYZ")),
            manifest(entry(sha = "a".repeat(63))),
            manifest(entry(vc = "\"13\"")),
            manifest(entry(vc = -1)),
            manifest(entry(vc = 0)),
            manifest(entry(p = "not a package")),
            manifest(entry(file = "../evil.apk")),
            manifest(entry(file = "app.exe")),
            manifest(entry(size = 0)),
            manifest(entry(size = UpdateFeed.MAX_APK_BYTES + 1)),
            manifest(entry(sig = "short")),
            """{"format":1,"apks":[{"package":"$pkg","versionCode":13}]}""",
        )
        for (m in bad) {
            fails(UpdateFail.INVALID) { UpdateFeed.parseManifest(m) }
            assertEquals(m, CheckResult.UpToDate, UpdateFeed.check(standard(m), app, now))
        }
    }

    @Test fun checksumSizeAndSignerMustAgreeBeforeOffering() {
        fails(UpdateFail.INVALID) { UpdateFeed.check(standard(apkDigest = "d".repeat(64)), app, now) } // GitHub's digest differs
        fails(UpdateFail.INVALID) { UpdateFeed.check(standard(apkSize = 4999), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(standard(manifest(entry(sig = otherSigner))), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(standard(manifest(entry(file = "missing.apk"))), app, now) }
        // No GitHub digest on older assets: the manifest checksum is still enforced at download time.
        assertTrue(UpdateFeed.check(standard(apkDigest = null), app, now) is CheckResult.Available)
    }

    @Test fun assetsMustComeFromTheOfficialRelease() {
        val m = manifest(entry())
        val tag = "v0.2.0-test.8"
        fun feedWith(apkUrl: String, manUrl: String = "$dl/$tag/${UpdateFeed.MANIFEST}") = gh(
            "[" + release(tag, asset(tag, "app.apk", apkBytes.size.toLong(), apkSha, apkUrl), asset(tag, UpdateFeed.MANIFEST, 1, url = manUrl)) + "]",
            "$tag/${UpdateFeed.MANIFEST}" to m,
        )
        fails(UpdateFail.INVALID) { UpdateFeed.check(feedWith("https://github.com/someone/fork/releases/download/$tag/app.apk"), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(feedWith("http://github.com/kathan11234/de-doom/releases/download/$tag/app.apk"), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(feedWith("$dl/v0.1.0/app.apk"), app, now) }
        // A manifest from somewhere else is never read.
        val hub = feedWith("$dl/$tag/app.apk", manUrl = "https://evil.example/${UpdateFeed.MANIFEST}")
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hub, app, now))
        assertTrue(hub.seen.none { "evil" in it.first })
    }

    @Test fun onlyHttpsToGitHubHostsIsTrusted() {
        assertTrue(UpdateNet.trusted(UpdateFeed.FEED_URL))
        assertTrue(UpdateNet.trusted("$dl/v1/a.apk"))
        assertTrue(UpdateNet.trusted("https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sig=x"))
        listOf(
            "http://api.github.com/repos/kathan11234/de-doom/releases",
            "https://evil.example/a.apk",
            "https://github.com.evil.example/a.apk",
            "https://evilgithub.com/a.apk",
            "https://user:pw@github.com/a.apk",
            "https://github.com:8443/a.apk",
            "ftp://github.com/a.apk",
            "file:///sdcard/a.apk",
            "javascript:alert(1)",
            "not a url",
        ).forEach { assertFalse(it, UpdateNet.trusted(it)) }
    }

    @Test fun redirectsAreCheckedAtEveryHop() {
        fun hop(to: String) = Hop { u, _ -> if (u == UpdateFeed.FEED_URL) HopResponse(302, mapOf("location" to to), null) else ok("[]".toByteArray()) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(hop("https://evil.example/feed"), app, now) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(hop("http://api.github.com/repos/kathan11234/de-doom/releases"), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(302, emptyMap(), null) }, app, now) }
        val loop = Hop { _, _ -> HopResponse(302, mapOf("Location" to UpdateFeed.FEED_URL), null) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(loop, app, now) }
        // A relative redirect on a trusted host is fine.
        val rel = Hop { u, _ -> if (u == UpdateFeed.FEED_URL) HopResponse(301, mapOf("Location" to "/repositories/1/releases"), null) else ok("[]".toByteArray()) }
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(rel, app, now))
    }

    @Test fun rateLimitsAndServerErrors() {
        fun status(code: Int, h: Map<String, String> = emptyMap()) = Hop { _, _ -> HopResponse(code, h, null) }
        val reset = now / 1000 + 1800
        val e1 = fails(UpdateFail.RATE_LIMITED) {
            UpdateFeed.check(status(403, mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "$reset")), app, now)
        }
        assertEquals(reset * 1000, e1.retryAt)
        val e2 = fails(UpdateFail.RATE_LIMITED) { UpdateFeed.check(status(429, mapOf("Retry-After" to "120")), app, now) }
        assertEquals(now + 120_000, e2.retryAt)
        fails(UpdateFail.RATE_LIMITED) { UpdateFeed.check(status(429), app, now) }
        fails(UpdateFail.HTTP) { UpdateFeed.check(status(403), app, now) }
        fails(UpdateFail.HTTP) { UpdateFeed.check(status(404), app, now) }
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(status(503), app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), null) }, app, now) }
    }

    @Test fun oversizedAnswersAreCutOff() {
        val huge = object : InputStream() { override fun read() = ' '.code }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), huge) }, app, now) }
    }

    // ---------------- offline ----------------

    @Test fun offlineIsReportedNotThrown() {
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> throw IOException("Unable to resolve host") }, app, now) }
        val drops = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 10) '['.code else throw IOException("reset")
        }
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), drops) }, app, now) }
        // Offline while reading a manifest fails the check (it doesn't silently skip to an older release).
        val m = manifest(entry())
        val feed = "[" + release("v8", asset("v8", UpdateFeed.MANIFEST, m.length.toLong())) + "]"
        val half = Hop { u, _ -> if (u == UpdateFeed.FEED_URL) ok(feed.toByteArray()) else throw IOException("timeout") }
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(half, app, now) }
    }

    // ---------------- download ----------------

    @Test fun downloadThroughRedirectIsVerified() {
        val hub = standard()
        val o = (UpdateFeed.check(hub, app, now) as CheckResult.Available).offer
        val out = ByteArrayOutputStream()
        UpdateNet.get(hub, o.apkUrl, UpdateFeed.ACCEPT_FILE, o.size, now) { UpdateFeed.copyVerified(it, out, o.size, o.sha256) }
        assertTrue(apkBytes.contentEquals(out.toByteArray()))
    }

    @Test fun tamperedOrTruncatedDownloadsAreRejected() {
        val tampered = apkBytes.copyOf().also { it[1234] = (it[1234] + 1).toByte() }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(tampered), ByteArrayOutputStream(), 5000, apkSha) }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes.copyOf(4000)), ByteArrayOutputStream(), 5000, apkSha) }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes + 1), ByteArrayOutputStream(), 5000, apkSha) }
        UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes), ByteArrayOutputStream(), 5000, apkSha)
    }

    @Test fun downloadedApkMustBeThisAppNewerAndSameSigner() {
        val o = UpdateOffer("v8", 13, "x", "$dl/v8/app.apk", "app.apk", 5000, apkSha, signer)
        fun v(p: String? = pkg, vc: Long = 13, cur: Set<String> = setOf(signer), hist: List<String> = listOf(signer)) =
            UpdateFeed.verifyApk(o, app, p, vc, cur, hist)
        assertEquals(null, v())
        assertTrue(v(p = "com.dedoom.app")!!.contains("different app"))
        assertTrue(v(p = null) != null)
        assertTrue(v(vc = 14)!!.contains("isn't the one listed"))
        assertTrue(UpdateFeed.verifyApk(o.copy(versionCode = 12), app, pkg, 12, setOf(signer), listOf(signer))!!.contains("isn't newer"))
        assertTrue(v(cur = setOf(otherSigner), hist = listOf(otherSigner))!!.contains("different key"))
        assertTrue(v(cur = emptySet(), hist = emptyList())!!.contains("different key"))
    }

    @Test fun signerRules() {
        assertTrue(UpdateFeed.signersCompatible(setOf(signer), setOf(signer), listOf(signer)))
        // Key rotation: the new APK proves it descends from the installed key.
        assertTrue(UpdateFeed.signersCompatible(setOf(signer), setOf(otherSigner), listOf(signer, otherSigner)))
        assertFalse(UpdateFeed.signersCompatible(setOf(signer), setOf(otherSigner), listOf(otherSigner)))
        assertTrue(UpdateFeed.signersCompatible(setOf(signer, otherSigner), setOf(otherSigner, signer), emptyList()))
        assertFalse(UpdateFeed.signersCompatible(setOf(signer, otherSigner), setOf(signer), listOf(signer)))
        assertFalse(UpdateFeed.signersCompatible(emptySet(), emptySet(), emptyList()))
    }

    // ---------------- schedule ----------------

    @Test fun automaticChecksAreRateLimited() {
        val h = 3600_000L
        assertTrue(UpdateSchedule.autoDue(now, 0L)) // never checked
        val next = UpdateSchedule.nextAuto(now, null)
        assertEquals(now + 12 * h, next)
        assertFalse(UpdateSchedule.autoDue(now + 11 * h, next))
        assertTrue(UpdateSchedule.autoDue(now + 12 * h, next))
        assertEquals(now + h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.OFFLINE, "x")))
        assertEquals(now + 12 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.INVALID, "x")))
        // GitHub's wait is honoured, but kept within a minute and a day.
        assertEquals(now + 2 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now + 2 * h)))
        assertEquals(now + 60_000, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now - h)))
        assertEquals(now + 24 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now + 900 * h)))
        // Clock moved back by days: don't wait forever.
        assertTrue(UpdateSchedule.autoDue(now - 30 * 24 * h, next))
    }

    @Test fun manualChecksHaveAShortGapAndRespectGitHub() {
        assertEquals(0L, UpdateSchedule.manualWait(now, 0L, 0L))
        assertEquals(20_000L, UpdateSchedule.manualWait(now, now - 10_000, 0L))
        assertEquals(0L, UpdateSchedule.manualWait(now, now - 30_000, 0L))
        assertEquals(600_000L, UpdateSchedule.manualWait(now, 0L, now + 600_000))
        assertEquals(0L, UpdateSchedule.manualWait(now, now + 99_999_999, 0L)) // clock moved back
        assertEquals(0L, UpdateSchedule.manualWait(now, 0L, now + 90L * 24 * 3600_000)) // stale block
    }

    // ---------------- live (opt-in: DEDOOM_LIVE_FEED=1) ----------------

    /** Reads the real public feed over HTTPS, anonymously. Read-only; one API request. */
    @Test fun liveFeedParses() {
        assumeTrue(System.getenv("DEDOOM_LIVE_FEED") == "1")
        val body = UpdateNet.getText(HttpsHop, UpdateFeed.FEED_URL, UpdateFeed.ACCEPT_JSON, UpdateFeed.MAX_FEED_BYTES, System.currentTimeMillis())
        val releases = UpdateFeed.parseFeed(body)
        println("live feed: ${releases.size} releases: " + releases.joinToString { "${it.tag}(${it.assets.size})" })
        assertTrue(releases.any { it.tag == "v0.2.0-test.6" })
        val test6 = releases.first { it.tag == "v0.2.0-test.6" }.assets.first()
        assertEquals("904d8cc8c73d1d0f91519d2d8ee562bb33c25fde83ab2016b4ae0228ca6d30c4", test6.sha256)
        assertTrue(UpdateFeed.officialAssetUrl(test6.url, "v0.2.0-test.6", test6.name))
    }

    /**
     * The published release channel, end to end over HTTPS (opt-in: DEDOOM_LIVE_FEED=1): each installed
     * package is offered only its own APK, signed with the release key. Read-only; a few requests.
     */
    @Test fun liveFeedOffersEachPackageOnlyItsOwnApk() {
        assumeTrue(System.getenv("DEDOOM_LIVE_FEED") == "1")
        val key = "81662b87ca9e0d7a781635831f401bd285988c932f4c273e0c79fabf34271941"
        val t = System.currentTimeMillis()
        val sq = UpdateFeed.check(HttpsHop, InstalledApp("com.dedoom.app.spaceqa", 14, setOf(key)), t) as CheckResult.Available
        println("spaceqa 14 -> ${sq.offer.tag} ${sq.offer.versionCode} ${sq.offer.apkName} ${sq.offer.sha256}")
        assertEquals("v0.2.0-test.12", sq.offer.tag)
        assertEquals(17L, sq.offer.versionCode)
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(HttpsHop, InstalledApp("com.dedoom.app.spaceqa", 17, setOf(key)), t))
        // Other packages: whatever they were offered before the SpaceQA release, they are offered now,
        // and never the SpaceQA APK. (GitHub lists test.11 after test.9, so pillqa 14 already stopped at
        // test.9's list before this release.)
        val all = UpdateFeed.parseFeed(UpdateNet.getText(HttpsHop, UpdateFeed.FEED_URL, UpdateFeed.ACCEPT_JSON, UpdateFeed.MAX_FEED_BYTES, t))
        val without = all.filter { it.tag != "v0.2.0-test.12" }
        val read: (ReleaseAsset) -> String = { UpdateNet.getText(HttpsHop, it.url, UpdateFeed.ACCEPT_FILE, UpdateFeed.MAX_MANIFEST_BYTES, t) }
        for ((p, vc) in listOf("com.dedoom.app.pillqa" to 11L, "com.dedoom.app.pillqa" to 14L, "com.dedoom.app.pillqa" to 16L, "com.dedoom.app" to 3L, "com.dedoom.app" to 11L)) {
            val app = InstalledApp(p, vc, setOf(key))
            val now = UpdateFeed.choose(all, app, read)
            val before = UpdateFeed.choose(without, app, read)
            println("$p $vc -> now ${desc(now)} / without test.12 ${desc(before)}")
            assertEquals(before, now)
            assertFalse(now is CheckResult.Available && now.offer.tag == "v0.2.0-test.12")
        }
    }

    private fun desc(r: CheckResult) = if (r is CheckResult.Available) "offer ${r.offer.tag} ${r.offer.versionCode}" else "up to date"
}
