package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Update rules against a synthetic de-doom server. No network (except the opt-in live test). */
class UpdateCoreTest {
    private val pkg = "com.dedoom.app.spaceqa"
    private val signer = "a1".repeat(32)
    private val otherSigner = "b2".repeat(32)
    private val app = InstalledApp(pkg, 19, setOf(signer))
    private val apkBytes = ByteArray(5000) { (it * 31 + 7).toByte() }
    private val apkSha = sha(apkBytes)
    private val now = 1_800_000_000_000L
    private val server = "https://dedoom.example.org/dedoom"
    private val base = "$server/download/"
    private val listUrl = base + UpdateFeed.MANIFEST

    // ---------------- fixtures ----------------

    private fun sha(b: ByteArray) = UpdateFeed.hex(MessageDigest.getInstance("SHA-256").digest(b))

    private fun entry(
        p: String = pkg, vc: Any = 20, file: String = "de-doom-0.2.1.apk", size: Any = apkBytes.size,
        sha: String = apkSha, sig: String = signer, vn: String = "0.2.1",
    ) = """{"package":"$p","versionCode":$vc,"versionName":"$vn","file":"$file","size":$size,"sha256":"$sha","signer":"$sig"}"""

    private fun manifest(vararg e: String) = """{"format":1,"apks":[${e.joinToString(",")}]}"""

    /** Serves files under [base] by name; anything else is 404. Records every request. */
    private inner class FakeServer(files: Map<String, ByteArray>) : Hop {
        val files = files.mapKeys { base + it.key }
        val seen = mutableListOf<Pair<String, String>>()
        override fun open(url: String, accept: String): HopResponse {
            seen += url to accept
            return this.files[url]?.let { ok(it) } ?: HopResponse(404, emptyMap(), null)
        }
    }

    private fun ok(b: ByteArray) = HopResponse(200, emptyMap(), ByteArrayInputStream(b))

    private fun serve(list: String?, vararg more: Pair<String, ByteArray>) = FakeServer(
        (listOfNotNull(list?.let { UpdateFeed.MANIFEST to it.toByteArray() }) + more).toMap()
    )

    private fun standard(m: String = manifest(entry())) = serve(m, "de-doom-0.2.1.apk" to apkBytes)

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

    // ---------------- normal responses ----------------

    @Test fun newerVersionIsOffered() {
        val srv = standard()
        val r = UpdateFeed.check(srv, server, app, now)
        assertTrue(r is CheckResult.Available)
        val o = (r as CheckResult.Available).offer
        assertEquals(20L, o.versionCode)
        assertEquals("0.2.1", o.versionName)
        assertEquals("${base}de-doom-0.2.1.apk", o.apkUrl)
        assertEquals(apkSha, o.sha256)
        assertEquals(apkBytes.size.toLong(), o.size)
        // Only the update list is fetched to check; the APK waits until the user taps install.
        assertEquals(listOf(listUrl to UpdateFeed.ACCEPT_JSON), srv.seen)
    }

    @Test fun trailingSlashOnTheServerAddressIsFine() {
        val r = UpdateFeed.check(standard(), "$server/", app, now) as CheckResult.Available
        assertEquals("${base}de-doom-0.2.1.apk", r.offer.apkUrl)
    }

    @Test fun sameOrOlderVersionIsUpToDate() {
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(vc = 19))), server, app, now))
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(vc = 11))), server, app, now))
    }

    @Test fun otherPackagesAreNeverOffered() {
        // The list names only another install (for example the original com.dedoom.app): nothing for us.
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(p = "com.dedoom.app", vc = 99))), server, app, now))
        // Several packages in one list: each gets its own.
        val both = manifest(entry(p = "com.dedoom.app", vc = 99, file = "orig.apk"), entry(vc = 20))
        val r = UpdateFeed.check(standard(both), server, app, now) as CheckResult.Available
        assertEquals("de-doom-0.2.1.apk", r.offer.apkName)
    }

    @Test fun nothingPublishedYetIsReportedNotOffered() {
        fails(UpdateFail.HTTP) { UpdateFeed.check(serve(null), server, app, now) }
    }

    // ---------------- server address ----------------

    @Test fun serverAddressMustBeHttps() {
        fails(UpdateFail.NO_SERVER) { UpdateFeed.check(standard(), "", app, now) }
        fails(UpdateFail.NO_SERVER) { UpdateFeed.check(standard(), "   ", app, now) }
        listOf(
            "http://dedoom.example.org/dedoom",
            "dedoom.example.org/dedoom",
            "https://user:pw@dedoom.example.org/dedoom",
            "https://dedoom.example.org/dedoom?x=1",
            "https://dedoom.example.org/dedoom#x",
            "ftp://dedoom.example.org/dedoom",
            "not a url",
        ).forEach {
            assertNull(it, UpdateFeed.downloadBase(it))
            fails(UpdateFail.NO_SERVER) { UpdateFeed.check(standard(), it, app, now) }
        }
        assertEquals("https://h.example:8443/dedoom/download/", UpdateFeed.downloadBase("https://h.example:8443/dedoom"))
    }

    @Test fun onlyTheSameServerIsTrusted() {
        assertTrue(UpdateNet.trusted(listUrl, base))
        assertTrue(UpdateNet.trusted("${base}a.apk", base))
        assertTrue(UpdateNet.trusted("https://DEDOOM.example.org:443/other/path", base))
        listOf(
            "http://dedoom.example.org/dedoom/download/a.apk",
            "https://evil.example/a.apk",
            "https://dedoom.example.org.evil.example/a.apk",
            "https://evil-dedoom.example.org/a.apk",
            "https://user:pw@dedoom.example.org/a.apk",
            "https://dedoom.example.org:8443/a.apk",
            "ftp://dedoom.example.org/a.apk",
            "file:///sdcard/a.apk",
            "javascript:alert(1)",
            "not a url",
        ).forEach { assertFalse(it, UpdateNet.trusted(it, base)) }
    }

    @Test fun redirectsAreCheckedAtEveryHop() {
        fun hop(to: String) = Hop { u, _ -> if (u == listUrl) HopResponse(302, mapOf("location" to to), null) else ok(manifest().toByteArray()) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(hop("https://evil.example/list.json"), server, app, now) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(hop("http://dedoom.example.org/dedoom/download/x.json"), server, app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(302, emptyMap(), null) }, server, app, now) }
        val loop = Hop { _, _ -> HopResponse(302, mapOf("Location" to listUrl), null) }
        fails(UpdateFail.UNTRUSTED) { UpdateFeed.check(loop, server, app, now) }
        // A relative redirect on the same server is fine.
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(hop("/elsewhere/list.json"), server, app, now))
    }

    // ---------------- invalid responses ----------------

    @Test fun badListsAreRejected() {
        val bad = listOf(
            "not json",
            "<html>502 Bad Gateway</html>",
            "",
            """{"format":2,"apks":[${entry()}]}""",
            manifest(entry(sha = "XYZ")),
            manifest(entry(sha = "a".repeat(63))),
            manifest(entry(vc = "\"20\"")),
            manifest(entry(vc = -1)),
            manifest(entry(vc = 0)),
            manifest(entry(p = "not a package")),
            manifest(entry(file = "../evil.apk")),
            manifest(entry(file = "app.exe")),
            manifest(entry(file = "https://evil.example/a.apk")),
            manifest(entry(size = 0)),
            manifest(entry(size = UpdateFeed.MAX_APK_BYTES + 1)),
            manifest(entry(sig = "short")),
            """{"format":1,"apks":[{"package":"$pkg","versionCode":20}]}""",
        )
        for (m in bad) {
            fails(UpdateFail.INVALID) { UpdateFeed.parseManifest(m) }
            fails(UpdateFail.INVALID) { UpdateFeed.check(standard(m), server, app, now) }
        }
    }

    @Test fun otherSigningKeyIsNeverOffered() {
        fails(UpdateFail.INVALID) { UpdateFeed.check(standard(manifest(entry(sig = otherSigner))), server, app, now) }
        // An older entry with another key is simply not newer: no error.
        assertEquals(CheckResult.UpToDate, UpdateFeed.check(standard(manifest(entry(vc = 18, sig = otherSigner))), server, app, now))
    }

    /** "signers" = the APK's key history (old debug key, then the release key it was rotated to). */
    private fun rotated(sig: String = signer, history: String = """["$signer","$otherSigner"]""") =
        entry(sig = sig).dropLast(1) + ""","signers":$history}"""

    @Test fun rotatedKeyIsOfferedToPhonesOnEitherKey() {
        // A phone still on the old key, and one already moved to the new key.
        for (installed in listOf(app, app.copy(signers = setOf(otherSigner)))) {
            val r = UpdateFeed.check(standard(manifest(rotated())), server, installed, now)
            assertTrue(r is CheckResult.Available)
        }
        // A key outside the history is still never offered.
        fails(UpdateFail.INVALID) {
            UpdateFeed.check(standard(manifest(rotated())), server, app.copy(signers = setOf("c3".repeat(32))), now)
        }
        assertEquals(listOf(signer, otherSigner), UpdateFeed.parseManifest(manifest(rotated())).single().signers)
        // No "signers": the history is just "signer" (lists written before key rotation).
        assertEquals(listOf(signer), UpdateFeed.parseManifest(manifest(entry())).single().signers)
    }

    @Test fun badSignerHistoriesAreRejected() {
        for (h in listOf("[]", "\"$signer\"", "[\"short\"]", "[1]", """["$otherSigner"]""", "[" + List(9) { "\"$signer\"" }.joinToString(",") + "]")) {
            fails(UpdateFail.INVALID) { UpdateFeed.parseManifest(manifest(rotated(history = h))) }
        }
    }

    @Test fun rateLimitsAndServerErrors() {
        fun status(code: Int, h: Map<String, String> = emptyMap()) = Hop { _, _ -> HopResponse(code, h, null) }
        val e1 = fails(UpdateFail.RATE_LIMITED) { UpdateFeed.check(status(429, mapOf("Retry-After" to "120")), server, app, now) }
        assertEquals(now + 120_000, e1.retryAt)
        val e2 = fails(UpdateFail.RATE_LIMITED) { UpdateFeed.check(status(429), server, app, now) }
        assertEquals(now + 3600_000, e2.retryAt)
        fails(UpdateFail.HTTP) { UpdateFeed.check(status(403), server, app, now) }
        fails(UpdateFail.HTTP) { UpdateFeed.check(status(404), server, app, now) }
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(status(502), server, app, now) }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), null) }, server, app, now) }
    }

    @Test fun oversizedAnswersAreCutOff() {
        val huge = object : InputStream() { override fun read() = ' '.code }
        fails(UpdateFail.INVALID) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), huge) }, server, app, now) }
    }

    // ---------------- offline ----------------

    @Test fun offlineIsReportedNotThrown() {
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> throw IOException("Unable to resolve host") }, server, app, now) }
        val drops = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 10) '{'.code else throw IOException("reset")
        }
        fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> HopResponse(200, emptyMap(), drops) }, server, app, now) }
    }

    // ---------------- download ----------------

    @Test fun downloadIsVerified() {
        val srv = standard()
        val o = (UpdateFeed.check(srv, server, app, now) as CheckResult.Available).offer
        val out = ByteArrayOutputStream()
        UpdateNet.get(srv, o.apkUrl, base, UpdateFeed.ACCEPT_FILE, o.size, now) { UpdateFeed.copyVerified(it, out, o.size, o.sha256) }
        assertTrue(apkBytes.contentEquals(out.toByteArray()))
    }

    @Test fun downloadFromAnotherServerIsRefused() {
        val o = UpdateOffer(20, "0.2.1", "https://evil.example/dedoom/download/a.apk", "a.apk", 5000, apkSha, signer)
        fails(UpdateFail.UNTRUSTED) { UpdateNet.get(standard(), o.apkUrl, base, UpdateFeed.ACCEPT_FILE, o.size, now) { } }
    }

    @Test fun tamperedOrTruncatedDownloadsAreRejected() {
        val tampered = apkBytes.copyOf().also { it[1234] = (it[1234] + 1).toByte() }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(tampered), ByteArrayOutputStream(), 5000, apkSha) }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes.copyOf(4000)), ByteArrayOutputStream(), 5000, apkSha) }
        fails(UpdateFail.INVALID) { UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes + 1), ByteArrayOutputStream(), 5000, apkSha) }
        UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes), ByteArrayOutputStream(), 5000, apkSha)
    }

    @Test fun downloadedApkMustBeThisAppNewerAndSameSigner() {
        val o = UpdateOffer(20, "0.2.1", "${base}a.apk", "a.apk", 5000, apkSha, signer)
        fun v(p: String? = pkg, vc: Long = 20, cur: Set<String> = setOf(signer), hist: List<String> = listOf(signer)) =
            UpdateFeed.verifyApk(o, app, p, vc, cur, hist)
        assertEquals(null, v())
        assertTrue(v(p = "com.dedoom.app")!!.contains("different app"))
        assertTrue(v(p = null) != null)
        assertTrue(v(vc = 21)!!.contains("isn't the one listed"))
        assertTrue(UpdateFeed.verifyApk(o.copy(versionCode = 19), app, pkg, 19, setOf(signer), listOf(signer))!!.contains("isn't newer"))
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

    @Test fun automaticChecksRunAFewTimesADay() {
        val h = 3600_000L
        assertTrue(UpdateSchedule.autoDue(now, 0L)) // never checked
        val next = UpdateSchedule.nextAuto(now, null)
        assertEquals(now + 6 * h, next)
        assertFalse(UpdateSchedule.autoDue(now + 5 * h, next))
        assertTrue(UpdateSchedule.autoDue(now + 6 * h, next))
        assertEquals(now + h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.OFFLINE, "x")))
        assertEquals(now + h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.NO_SERVER, "x")))
        assertEquals(now + 6 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.INVALID, "x")))
        assertEquals(now + 6 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.HTTP, "x")))
        // The server's wait is honoured, but kept within a minute and a day.
        assertEquals(now + 2 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now + 2 * h)))
        assertEquals(now + 60_000, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now - h)))
        assertEquals(now + 24 * h, UpdateSchedule.nextAuto(now, UpdateError(UpdateFail.RATE_LIMITED, "x", now + 900 * h)))
        // Clock moved back by days: don't wait forever.
        assertTrue(UpdateSchedule.autoDue(now - 30 * 24 * h, next))
    }

    @Test fun manualChecksHaveAShortGapAndRespectTheServer() {
        assertEquals(0L, UpdateSchedule.manualWait(now, 0L, 0L))
        assertEquals(20_000L, UpdateSchedule.manualWait(now, now - 10_000, 0L))
        assertEquals(0L, UpdateSchedule.manualWait(now, now - 30_000, 0L))
        assertEquals(600_000L, UpdateSchedule.manualWait(now, 0L, now + 600_000))
        assertEquals(0L, UpdateSchedule.manualWait(now, now + 99_999_999, 0L)) // clock moved back
        assertEquals(0L, UpdateSchedule.manualWait(now, 0L, now + 90L * 24 * 3600_000)) // stale block
    }

    // ---------------- live (opt-in: DEDOOM_LIVE_SERVER=https://<host>/dedoom) ----------------

    /** Reads the real update list over HTTPS. Read-only; one request. */
    @Test fun liveServerListParses() {
        val live = System.getenv("DEDOOM_LIVE_SERVER").orEmpty()
        assumeTrue(live.isNotEmpty())
        val b = UpdateFeed.downloadBase(live)!!
        val entries = UpdateFeed.parseManifest(
            UpdateNet.getText(HttpsHop, b + UpdateFeed.MANIFEST, b, UpdateFeed.ACCEPT_JSON, UpdateFeed.MAX_MANIFEST_BYTES, System.currentTimeMillis())
        )
        println("live list: " + entries.joinToString { "${it.pkg} ${it.versionCode} ${it.versionName} ${it.file}" })
        assertTrue(entries.isNotEmpty())
    }

    @Test fun aFullPhoneIsNotAConnectionProblem() {
        val full = object : java.io.OutputStream() { override fun write(b: Int) = throw IOException("No space left on device") }
        fails(UpdateFail.STORAGE) { UpdateFeed.copyVerified(ByteArrayInputStream(apkBytes), full, apkBytes.size.toLong(), "x") }
        val mb = 1L shl 20
        assertEquals(null, UpdateText.space(20 * mb, 60 * mb))
        assertEquals("Not enough storage. Free about 40 MB and try again.", UpdateText.space(20 * mb, 20 * mb)!!.message)
        assertEquals("Not enough storage. Free about 1 MB and try again.", UpdateText.space(20 * mb, 60 * mb - 1)!!.message)
    }

    @Test fun aServerFaultIsNotCalledThisPhonesInternet() {
        fun said(e: UpdateError, online: Boolean) = UpdateText.forUser(e, installing = false, online = online, serverEditable = false)
        val fault = fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> HopResponse(502, emptyMap(), null) }, server, app, now) }
        val none = fails(UpdateFail.OFFLINE) { UpdateFeed.check(Hop { _, _ -> throw IOException("x") }, server, app, now) }
        val down = "Can't reach the update server. Try again later."
        assertEquals(down, said(fault, online = true))
        assertEquals(down, said(fault, online = false))
        assertEquals(down, said(none, online = true))
        assertEquals("Couldn't connect. Check your internet and try again.", said(none, online = false))
        assertEquals(UpdateSchedule.nextAuto(now, none), UpdateSchedule.nextAuto(now, fault)) // both are tried again soon
    }
}
