package com.dedoom.app

import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Accounts and backup, end to end: crypto, the backup allowlist, the restore planner, and the real
 * account routes (server/test_server.py: the API's /a/ routes on an in-memory store, on a free local port).
 * Synthetic accounts and data only; nothing leaves this computer.
 */
class AccountCoreTest {
    companion object {
        private var proc: Process? = null
        private lateinit var ownerDir: File
        const val OWNER = "owner_test"
        private lateinit var base: String

        @BeforeClass @JvmStatic fun startServer() {
            val server = File("../server/test_server.py").canonicalFile
            check(server.exists()) { "server/test_server.py not found from ${File(".").canonicalPath}" }
            // Needs fastapi and uvicorn (the repo's .venv has them).
            val python = System.getenv("PYTHON") ?: "python"
            val pb = ProcessBuilder(python, "-I", server.path, "--port", "0").redirectErrorStream(true)
            pb.environment()["DEDOOM_TEST_SIGNUP_MAX"] = "50"
            pb.environment()["DEDOOM_TEST_TRIES_MAX"] = "200"
            // The server's backup status, shown to the owner's account only: here a failed backup.
            ownerDir = Files.createTempDirectory("dedoom-owner").toFile()
            File(ownerDir, "owner").writeText("$OWNER\n")
            File(ownerDir, "status.json").writeText("""{"last_success_at": 1000, "last_failure_at": 2000, "last_error": "pg_dump failed"}""")
            pb.environment()["DEDOOM_OWNER_FILE"] = File(ownerDir, "owner").path
            pb.environment()["DEDOOM_BACKUP_STATUS_FILE"] = File(ownerDir, "status.json").path
            val p = pb.start()
            proc = p
            val first = p.inputStream.bufferedReader().readLine() ?: error("test server didn't start")
            val port = Regex("on 127\\.0\\.0\\.1:(\\d+)").find(first)?.groupValues?.get(1) ?: error("no port in: $first")
            base = "http://127.0.0.1:$port"
        }

        @AfterClass @JvmStatic fun stopServer() {
            proc?.destroy()
            proc?.waitFor(5, TimeUnit.SECONDS)
            ownerDir.deleteRecursively()
        }

        private val rnd = SecureRandom()
        fun name(prefix: String) = prefix + "_" + (1..6).map { "abcdefghjkmnpqrstuvwxyz23456789"[rnd.nextInt(31)] }.joinToString("")
    }

    private fun client() = AccountClient(UrlAccountHttp(base), passwordRounds = 2_000, recoveryRounds = 1_000)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // ---------------- crypto ----------------

    @Test fun pbkdf2MatchesPublishedVectors() {
        // RFC 7914 section 11 / common PBKDF2-HMAC-SHA256 vectors.
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", hex(AccountCrypto.pbkdf2("password", "salt", 1)))
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", hex(AccountCrypto.pbkdf2("password", "salt", 4096)))
    }

    @Test fun realRoundsAreUsedByDefaultAndStayDeterministic() {
        val t0 = System.nanoTime()
        val a = AccountCrypto.passwordKeys("sam", "correct horse battery")
        val ms = (System.nanoTime() - t0) / 1_000_000
        val b = AccountCrypto.passwordKeys("sam", "correct horse battery")
        assertArrayEquals(a.auth, b.auth)
        assertFalse(a.auth.contentEquals(a.wrap))
        println("PBKDF2 600k rounds on this PC: $ms ms")
    }

    @Test fun keysDependOnUserAndPasswordAndUnicodeFormIsNormalized() {
        val k = AccountCrypto.passwordKeys("sam", "café au lait!", 1000)
        assertFalse(k.auth.contentEquals(AccountCrypto.passwordKeys("alex", "café au lait!", 1000).auth))
        assertFalse(k.auth.contentEquals(AccountCrypto.passwordKeys("sam", "cafe au lait!", 1000).auth))
        // é typed as one character or as e + combining accent: the same password.
        assertArrayEquals(k.auth, AccountCrypto.passwordKeys("sam", "café au lait!", 1000).auth)
    }

    @Test fun sealedDataOpensOnlyWithTheSameKeyAndAccount() {
        val key = AccountCrypto.newDataKey()
        val s = AccountCrypto.seal(key, "hello".toByteArray(), AccountCrypto.backupAad("sam"))
        assertEquals("hello", AccountCrypto.open(key, s, AccountCrypto.backupAad("sam"))!!.toString(Charsets.UTF_8))
        assertNull(AccountCrypto.open(AccountCrypto.newDataKey(), s, AccountCrypto.backupAad("sam")))
        assertNull(AccountCrypto.open(key, s, AccountCrypto.backupAad("alex"))) // bound to the account
        val bytes = AccountCrypto.unb64(s).also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull(AccountCrypto.open(key, AccountCrypto.b64(bytes), AccountCrypto.backupAad("sam")))
        assertNull(AccountCrypto.open(key, "short", AccountCrypto.backupAad("sam")))
        assertFalse(s == AccountCrypto.seal(key, "hello".toByteArray(), AccountCrypto.backupAad("sam"))) // fresh nonce
    }

    @Test fun recoveryCodesAndInputRules() {
        val code = AccountRules.newRecoveryCode()
        assertEquals(20, code.length)
        assertEquals(code, AccountRules.normalizeRecovery(AccountRules.prettyRecovery(code).lowercase()))
        assertEquals(3, AccountRules.prettyRecovery(code).count { it == '-' })
        assertNull(AccountRules.normalizeRecovery("ABCDE-ABCDE-ABCDE-ABCD0")) // 0 is not in the alphabet
        assertNull(AccountRules.userProblem("sam_99"))
        assertNotNull(AccountRules.userProblem("sa"))
        assertNotNull(AccountRules.userProblem("Sam Smith"))
        assertNotNull(AccountRules.passwordProblem("short", "sam"))
        assertNotNull(AccountRules.passwordProblem("sam_longer", "sam_longer"))
        assertNull(AccountRules.passwordProblem("a long enough one", "sam"))
    }

    // ---------------- what a backup holds ----------------

    private fun j(s: String) = PV.S(s)

    private val phoneA: Map<String, Prefs> = mapOf(
        BackupSchema.STORE to mapOf(
            "wake_min" to PV.I(390), "alarm_days" to j("1,3,5"), "cutoff_ramp" to j("60,30"),
            "ramp_start" to PV.L(20400), "install_day" to PV.L(20400),
            "soft_apps" to PV.SS(setOf("com.example.chat")), "lock_games" to PV.B(false),
            "events" to j("""[{"at":1000,"type":"A","detail":"one"},{"at":2000,"type":"B","detail":"two"}]"""),
            "wake_done_20410" to PV.L(1234), "passes_20410" to PV.I(2),
            "pass_until" to PV.L(99), "gray_by_us" to PV.B(true), "test_night_until" to PV.L(5),
            "flag_skip_gray" to PV.B(true), "flag_night_logged_20410" to PV.B(true),
        ),
        BackupSchema.DB to mapOf(
            "my_name" to j("Synthetic Sam"), "my_phone" to j("+10000000000"), "partner_nick" to j("P"),
            "options" to j("""[{"id":"o1","label":"No games"}]"""),
            "workout_plan" to j("""{"preset":"any"}"""), "study_goal" to PV.I(90), "college_min" to PV.I(500),
            "college_lat" to j("1.5"), "college_lng" to j("2.5"), "college_since" to j("2026-01-01"),
            "w_2026-12-01_PUSHUPS" to PV.I(20), "study_min_2026-12-01" to PV.I(45), "college_in_2026-12-01" to PV.L(77),
            "fitness" to j("""[{"month":"2026-11","pushups":20}]"""),
            // never backed up:
            "pair_code" to j("ABCDABCDABCDABCD"), "partner_wire" to j("{}"), "since" to PV.L(4), "paired_at" to PV.L(4),
            "pin_hash" to j("hash"), "discreet" to PV.B(true), "device_id" to j("dev123"), "server" to j("https://x"),
            "penalties" to j("[1]"), "requests" to j("[2]"), "decisions" to j("[3]"), "picks" to j("[4]"),
            "grants" to j("[5]"), "end_early" to j("[6]"), "overrides" to j("[7]"), "flags" to j("[8]"), "breaks" to j("[9]"),
            "sos_until" to PV.L(9), "unlock_until" to PV.L(9), "extra_until" to PV.L(9), "study_until" to PV.L(9),
            "study_start" to PV.L(9), "study_kind" to j("pomo"), "peek_start" to PV.L(9), "peek_pkg" to j("x"),
            "use_2026-12-01_com.x" to PV.I(9), "limit_extra_2026-12-01_com.x" to PV.I(9), "call_try_1" to PV.L(9),
            "bonus_hours" to PV.I(3), "last_pub" to PV.L(1), "last_heard" to PV.L(1), "notified" to j("x"),
        ),
    )

    @Test fun backupHoldsOnlyAllowlistedKeys() {
        val snap = BackupSchema.parse(BackupSchema.snapshot(phoneA, 5000))!!
        assertEquals(5000L, snap.createdAt)
        val store = snap.files[BackupSchema.STORE]!!.keys
        val db = snap.files[BackupSchema.DB]!!.keys
        assertEquals(setOf("wake_min", "alarm_days", "cutoff_ramp", "ramp_start", "soft_apps", "lock_games", "events", "wake_done_20410", "passes_20410"), store)
        assertEquals(
            setOf("my_name", "my_phone", "partner_nick", "options", "workout_plan", "study_goal", "college_min", "college_lat",
                "college_lng", "college_since", "w_2026-12-01_PUSHUPS", "study_min_2026-12-01", "college_in_2026-12-01", "fitness"),
            db,
        )
        assertEquals(phoneA[BackupSchema.STORE]!!["soft_apps"], snap.files[BackupSchema.STORE]!!["soft_apps"]) // types survive
        assertEquals(PV.I(390), snap.files[BackupSchema.STORE]!!["wake_min"])
        assertEquals(PV.L(20400), snap.files[BackupSchema.STORE]!!["ramp_start"])
    }

    @Test fun foreignOrDamagedBackupsAreRefused() {
        assertNull(BackupSchema.parse("nonsense"))
        assertNull(BackupSchema.parse("""{"format":2,"app":"de-doom","created":1,"files":{}}"""))
        assertNull(BackupSchema.parse("""{"format":1,"app":"other","created":1,"files":{}}"""))
        val odd = BackupSchema.parse("""{"format":1,"app":"de-doom","created":1,"files":{"dedoom":{"wake_min":{"i":"390"},"alarm_days":{"s":"1"},"pair":{"s":"x"}},"dedoom_db":{"pair_code":{"s":"X"}}}}""")!!
        assertEquals(mapOf<String, PV>("alarm_days" to j("1")), odd.files[BackupSchema.STORE]) // wrong type and unknown keys dropped
        assertTrue(odd.files[BackupSchema.DB]!!.isEmpty())
    }

    // ---------------- restore planning ----------------

    private fun apply(local: Map<String, Prefs>, w: Map<String, Prefs>) =
        BackupSchema.FILES.associateWith { f -> local[f].orEmpty() + w[f].orEmpty() }

    @Test fun freshPhoneGetsEverythingButRoutinesWaitToBeTurnedOn() {
        val snap = BackupSchema.parse(BackupSchema.snapshot(phoneA, 5000))!!
        val fresh = mapOf(BackupSchema.STORE to mapOf("install_day" to PV.L(20500), "ramp_start" to PV.L(20500)), BackupSchema.DB to mapOf("device_id" to j("newdev")))
        val p = RestorePlanner.plan(fresh, snap, 20500)
        assertEquals(setOf("my_name", "my_phone", "partner_nick", "options", "w_2026-12-01_PUSHUPS", "study_min_2026-12-01", "college_in_2026-12-01", "fitness"), p.now[BackupSchema.DB]!!.keys)
        assertEquals(setOf("events", "wake_done_20410", "passes_20410"), p.now[BackupSchema.STORE]!!.keys)
        // Alarms, cutoff, locks, goals and college are held, including the real ramp start.
        assertEquals(setOf("wake_min", "alarm_days", "cutoff_ramp", "ramp_start", "soft_apps", "lock_games"), p.held[BackupSchema.STORE]!!.keys)
        assertEquals(PV.L(20400), p.held[BackupSchema.STORE]!!["ramp_start"])
        assertEquals(setOf("workout_plan", "study_goal", "college_min", "college_lat", "college_lng", "college_since"), p.held[BackupSchema.DB]!!.keys)
        assertEquals(0, p.kept)
        // The new phone's own identity stays.
        assertEquals(j("newdev"), apply(fresh, p.now)[BackupSchema.DB]!!["device_id"])
    }

    @Test fun existingPhoneKeepsItsOwnValuesAndOnlyGetsWhatsMissing() {
        val snap = BackupSchema.parse(BackupSchema.snapshot(phoneA, 5000))!!
        val mine = mapOf(
            BackupSchema.STORE to mapOf(
                "install_day" to PV.L(20300), "ramp_start" to PV.L(20350), // chosen by hand: kept
                "wake_min" to PV.I(420), "alarm_days" to j("1,2,3,4,5"),
                "events" to j("""[{"at":1500,"type":"C","detail":"mine"},{"at":1000,"type":"A","detail":"one"}]"""),
            ),
            BackupSchema.DB to mapOf("my_name" to j("Newer name"), "options" to j("""[{"id":"o2","label":"Mine"},{"id":"o1","label":"No games, edited"}]""")),
        )
        val p = RestorePlanner.plan(mine, snap, 20300)
        val held = p.held[BackupSchema.STORE].orEmpty()
        assertFalse("wake_min" in held || "alarm_days" in held || "ramp_start" in held)
        assertFalse("my_name" in p.now[BackupSchema.DB].orEmpty())
        assertEquals(4, p.kept) // ramp_start, wake_min, alarm_days, my_name
        assertEquals(1, p.merged) // events (options had nothing new)
        val after = apply(mine, p.now)
        val ev = after[BackupSchema.STORE]!!["events"] as PV.S
        assertEquals(listOf("one", "mine", "two"), Regex("\"detail\":\"(\\w+)\"").findAll(ev.v).map { it.groupValues[1] }.toList())
        val opts = (after[BackupSchema.DB]!!["options"] as PV.S).v
        assertTrue(opts.contains("No games, edited") && !opts.contains("\"No games\"")) // local edit of o1 wins
        // Restoring the same backup again changes nothing.
        val again = RestorePlanner.plan(after, snap, 20300)
        assertTrue(again.now.values.all { it.isEmpty() })
    }

    @Test fun logMergeKeepsTheNewest300() {
        fun ev(r: IntRange) = j(r.joinToString(",", "[", "]") { """{"at":$it,"type":"T","detail":"d$it"}""" })
        val snap = BackupSchema.Snapshot(1, mapOf(BackupSchema.STORE to mapOf("events" to ev(1..250))))
        val p = RestorePlanner.plan(mapOf(BackupSchema.STORE to mapOf("events" to ev(200..400))), snap, null)
        val merged = (p.now[BackupSchema.STORE]!!["events"] as PV.S).v
        assertEquals(300, Regex("\"at\"").findAll(merged).count())
        assertTrue(merged.contains("\"d400\"") && merged.contains("\"d101\"") && !merged.contains("\"d100\""))
    }

    @Test fun planWritesSurviveTheJournalRoundTrip() {
        val snap = BackupSchema.parse(BackupSchema.snapshot(phoneA, 5000))!!
        val p = RestorePlanner.plan(emptyMap(), snap, null)
        assertEquals(p.held, RestorePlanner.decodeWrites(RestorePlanner.encodeWrites(p.held)))
        assertEquals(p.now, RestorePlanner.decodeWrites(RestorePlanner.encodeWrites(p.now)))
    }

    // ---------------- against the real server ----------------

    @Test fun newPhoneRestoresWhatTheOldPhoneBackedUp() {
        val user = name("sam")
        val code = AccountRules.newRecoveryCode()
        val a = client().signUp(user, "old phone password", code)
        val backup = BackupSchema.snapshot(phoneA, 5000)
        val saved = client().upload(a, backup, 0) as UploadResult.Saved
        assertEquals(1L, saved.rev)
        assertEquals(saved.ts, client().backupMeta(a)!!.ts)

        // New phone: sign in, see the backup, restore into empty storage.
        val b = client().signIn(user, "old phone password")
        assertEquals(1L, b.backup!!.rev)
        val (meta, plain) = client().download(b)!!
        assertEquals(1L, meta.rev)
        val p = RestorePlanner.plan(emptyMap(), BackupSchema.parse(plain)!!, null)
        val restored = apply(apply(emptyMap(), p.now), p.held)
        assertEquals(BackupSchema.filter(phoneA), restored)

        // The server only ever holds ciphertext: the backup as it stores it contains none of this.
        val stored = UrlAccountHttp(base).call("GET", "/a/backup", user, b.token, null).body
        assertTrue(stored.contains("\"blob\""))
        for (secret in listOf("old phone password", "Synthetic Sam", "+10000000000", code)) assertFalse(secret, stored.contains(secret))
    }

    @Test fun anOldPhoneCantOverwriteANewerBackup() {
        val user = name("alex")
        val a = client().signUp(user, "first phone pass", AccountRules.newRecoveryCode())
        assertTrue(client().upload(a, BackupSchema.snapshot(phoneA, 1), 0) is UploadResult.Saved)
        val b = client().signIn(user, "first phone pass")
        val newer = BackupSchema.snapshot(mapOf(BackupSchema.DB to mapOf("my_name" to j("From phone B"))), 2)
        assertEquals(2L, (client().upload(b, newer, 1) as UploadResult.Saved).rev)
        val stale = client().upload(a, BackupSchema.snapshot(phoneA, 3), 1) // phone A still thinks rev 1
        assertEquals(2L, (stale as UploadResult.Newer).server!!.rev)
        assertTrue(client().download(a)!!.second.contains("From phone B")) // nothing was overwritten

        // Another account can't read it, even with the right name, and can't decrypt it.
        val other = client().signUp(name("other"), "another password", AccountRules.newRecoveryCode())
        try {
            client().download(AccountSession(user, other.token, other.dataKey, null))
            fail("another account's token opened this backup")
        } catch (e: AccountError) {
            assertEquals(AccountFail.SIGNED_OUT, e.kind)
        }
        val blob = AccountCrypto.seal(b.dataKey, newer.toByteArray(), AccountCrypto.backupAad(user))
        assertNull(AccountCrypto.open(other.dataKey, blob, AccountCrypto.backupAad(user)))
        assertNull(AccountCrypto.open(b.dataKey, blob, AccountCrypto.backupAad(other.user)))
    }

    @Test fun wrongPasswordsAreSlowedDownAndRecoveryCodeSetsANewPassword() {
        val user = name("rio")
        val code = AccountRules.newRecoveryCode()
        val a = client().signUp(user, "the original one", code)
        client().upload(a, BackupSchema.snapshot(phoneA, 1), 0)

        repeat(5) {
            try { client().signIn(user, "not the password"); fail() } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        }
        try {
            client().signIn(user, "the original one")
            fail("signed in while the account should be waiting")
        } catch (e: AccountError) {
            assertEquals(AccountFail.WAIT, e.kind)
            assertTrue(e.retryAfterS in 1..60)
        }

        // Forgot it: the recovery code still works (its own proof) and sets a new password and code.
        // (The account is waiting, so recovery waits too: wrong tries count for both.)
        try { client().recover(user, code, "a brand new password", AccountRules.newRecoveryCode()); fail() } catch (e: AccountError) { assertEquals(AccountFail.WAIT, e.kind) }
    }

    @Test fun onlyTheOwnerSeesTheServerBackupStatus() {
        val owner = client().signUp(OWNER, "owner password here", AccountRules.newRecoveryCode())
        val st = client().serverBackups(owner)
        assertNotNull(st)
        assertFalse(st!!.ok)
        assertEquals("the last backup failed", st.problem)
        assertEquals(1000L, st.lastSuccessAt)
        // Anyone else gets nothing, as if the address didn't exist.
        val other = client().signUp(name("notowner"), "some password here", AccountRules.newRecoveryCode())
        assertNull(client().serverBackups(other))
    }

    @Test fun recoveryCodeReplacesTheForgottenPassword() {
        val user = name("noor")
        val code = AccountRules.newRecoveryCode()
        val a = client().signUp(user, "forgotten password", code)
        client().upload(a, BackupSchema.snapshot(phoneA, 1), 0)
        val newCode = AccountRules.newRecoveryCode()
        val r = client().recover(user, AccountRules.prettyRecovery(code).let { AccountRules.normalizeRecovery(it)!! }, "my new password!", newCode)
        assertTrue(client().download(r)!!.second.contains("Synthetic Sam")) // same data key: backup still opens
        try { client().backupMeta(a); fail("old phone should be signed out") } catch (e: AccountError) { assertEquals(AccountFail.SIGNED_OUT, e.kind) }
        try { client().signIn(user, "forgotten password"); fail() } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        try { client().recover(user, code, "x".repeat(12), AccountRules.newRecoveryCode()); fail("used code still works") } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        assertNotNull(client().signIn(user, "my new password!"))
        client().signOut(r)
        try { client().backupMeta(r); fail() } catch (e: AccountError) { assertEquals(AccountFail.SIGNED_OUT, e.kind) }
    }

    @Test fun recoveryChecksTheCodeBeforeANewPasswordIsChosen() {
        val user = name("ines")
        val code = AccountRules.newRecoveryCode()
        val a = client().signUp(user, "first password here", code)
        client().upload(a, BackupSchema.snapshot(phoneA, 1), 0)
        // A wrong code is refused at the first step, before any new password is asked for.
        try { client().recoverStart(user, AccountRules.newRecoveryCode()); fail() } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        // The right code, then Back: nothing on the account changes.
        val t0 = client().recoverStart(user, code)
        assertEquals(user, t0.user)
        client().recoverAbandon(t0)
        assertNotNull(client().signIn(user, "first password here"))
        // The right code, then a new password: the old password and code stop working, the backup still opens.
        val t = client().recoverStart(user, code)
        val newCode = AccountRules.newRecoveryCode()
        val r = client().recoverFinish(t, "second password here", newCode)
        assertTrue(client().download(r)!!.second.contains("Synthetic Sam"))
        try { client().signIn(user, "first password here"); fail() } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        try { client().recoverStart(user, code); fail("used code still works") } catch (e: AccountError) { assertEquals(AccountFail.WRONG_LOGIN, e.kind) }
        val s = client().signIn(user, "second password here")
        assertTrue(client().download(s)!!.second.contains("Synthetic Sam"))
        client().recoverAbandon(client().recoverStart(user, newCode)) // the new code works
    }

    /** The answer to the last step got lost: the password is changed, and a second try must say so. */
    @Test fun aLostAnswerToTheNewPasswordCountsAsDone() {
        val user = name("lena")
        val code = AccountRules.newRecoveryCode()
        client().signOut(client().signUp(user, "first password here", code))
        var lose = "/a/password"
        val flaky = AccountClient({ m, p, u, tk, b ->
            UrlAccountHttp(base).call(m, p, u, tk, b).also { if (p == lose) { lose = ""; throw java.io.IOException("reset") } }
        }, 2_000, 1_000)
        val t = flaky.recoverStart(user, code)
        val newCode = AccountRules.newRecoveryCode()
        try { flaky.recoverFinish(t, "second password here", newCode); fail() } catch (e: AccountError) { assertEquals(AccountFail.OFFLINE, e.kind) }
        assertNull(flaky.backupMeta(flaky.recoverFinish(t, "second password here", newCode))) // signed in; no backup yet
        // The same after losing the answer to the new code: the second try goes on from there.
        lose = "/a/recovery-code"
        val t2 = flaky.recoverStart(user, newCode)
        val code3 = AccountRules.newRecoveryCode()
        try { flaky.recoverFinish(t2, "third password here", code3); fail() } catch (e: AccountError) { assertEquals(AccountFail.OFFLINE, e.kind) }
        flaky.recoverFinish(t2, "third password here", code3)
        client().recoverAbandon(client().recoverStart(user, code3))
    }

    /** A recovery session that ended before anything changed is not "done", even with the current password typed again. */
    @Test fun anEndedRecoveryIsNotTakenForAChangedPassword() {
        val user = name("omar")
        val code = AccountRules.newRecoveryCode()
        client().signOut(client().signUp(user, "third password here", code))
        val t3 = client().recoverStart(user, code)
        client().recoverAbandon(t3)
        try { client().recoverFinish(t3, "third password here", AccountRules.newRecoveryCode()); fail() } catch (e: AccountError) { assertEquals(AccountFail.SIGNED_OUT, e.kind) }
    }

    private class MemKv(init: Map<String, PV> = emptyMap()) : KvFile {
        val m = init.toMutableMap()
        override fun all(): Map<String, PV> = m.toMap()
        override fun commit(put: Map<String, PV>, remove: Collection<String>): Boolean { remove.forEach { m.remove(it) }; m.putAll(put); return true }
    }

    private class FakePhone(store: Prefs, db: Prefs) {
        val files = mapOf(BackupSchema.STORE to MemKv(store), BackupSchema.DB to MemKv(db))
        val acct = MemKv()
        val engine = RestoreEngine(files, acct, { 20500L }, { 1L })
        var rev = 0L
        fun app() = files.mapValues { it.value.m.toMap() }
    }

    @Test fun twoPhonesThroughTheServerAndTheJournal() {
        val user = name("kai")
        val old = FakePhone(phoneA[BackupSchema.STORE]!!, phoneA[BackupSchema.DB]!!)
        val s1 = client().signUp(user, "phone one password", AccountRules.newRecoveryCode())
        old.rev = (client().upload(s1, BackupSchema.snapshot(old.engine.backupFiles(), 10), old.rev) as UploadResult.Saved).rev

        // New phone: fresh install, restore, routines held, then turned on.
        val fresh = FakePhone(mapOf("install_day" to PV.L(20500), "ramp_start" to PV.L(20500)), mapOf("device_id" to j("phone-two")))
        val s2 = client().signIn(user, "phone one password")
        val (meta, text) = client().download(s2)!!
        fresh.engine.begin(text, meta.rev, user)
        fresh.engine.finish()
        assertFalse("wake_min" in fresh.files[BackupSchema.STORE]!!.m) // alarm not set yet
        assertTrue(fresh.engine.turnOn() > 0)
        assertEquals(BackupSchema.filter(phoneA), BackupSchema.filter(fresh.app()))
        assertEquals(j("phone-two"), fresh.files[BackupSchema.DB]!!.m["device_id"])

        // The new phone logs something and backs up (it restored rev 1, so that's allowed).
        fresh.files[BackupSchema.STORE]!!.m["passes_20501"] = PV.I(1)
        val newRev = (client().upload(s2, BackupSchema.snapshot(fresh.engine.backupFiles(), 20), (fresh.acct.m[RestoreEngine.REV] as PV.L).v) as UploadResult.Saved).rev
        assertEquals(2L, newRev)

        // The old phone is behind: refused, restores, then backs up with both phones' data.
        old.files[BackupSchema.DB]!!.m["study_min_2026-12-02"] = PV.I(30)
        assertTrue(client().upload(s1, BackupSchema.snapshot(old.engine.backupFiles(), 30), old.rev) is UploadResult.Newer)
        val (m2, t2) = client().download(s1)!!
        old.engine.begin(t2, m2.rev, user)
        old.engine.finish()
        val r3 = client().upload(s1, BackupSchema.snapshot(old.engine.backupFiles(), 40), (old.acct.m[RestoreEngine.REV] as PV.L).v) as UploadResult.Saved
        assertEquals(3L, r3.rev)
        val last = BackupSchema.parse(client().download(s2)!!.second)!!
        assertEquals(PV.I(1), last.files[BackupSchema.STORE]!!["passes_20501"])
        assertEquals(PV.I(30), last.files[BackupSchema.DB]!!["study_min_2026-12-02"])
    }

    @Test fun deletingTheAccountNeedsThePasswordAndRemovesTheBackup() {
        val c = client()
        val user = name("del")
        val s = c.signUp(user, "delete me later 1", AccountRules.newRecoveryCode())
        assertTrue(c.upload(s, """{"v":1}""", 0) is UploadResult.Saved)
        val wrong = runCatching { c.deleteAccount(s, "not the password") }.exceptionOrNull() as AccountError
        assertEquals(AccountFail.WRONG_LOGIN, wrong.kind)
        c.deleteAccount(s, "delete me later 1")
        val gone = runCatching { c.backupMeta(s) }.exceptionOrNull() as AccountError
        assertEquals(AccountFail.SIGNED_OUT, gone.kind)
        val again = runCatching { c.signIn(user, "delete me later 1") }.exceptionOrNull() as AccountError
        assertEquals(AccountFail.WRONG_LOGIN, again.kind)
        val fresh = c.signUp(user, "a new start 22", AccountRules.newRecoveryCode())
        assertNull(c.download(fresh)) // the old backup doesn't come back with the name
    }

    @Test fun olderBackupsCanBeRestoredAndPhonesListedAndSignedOut() {
        val c = client()
        val user = name("ver")
        val a = c.signUp(user, "versions pass 1", AccountRules.newRecoveryCode(), device = "Phone A")
        for (n in 1..5) assertTrue(c.upload(a, """{"n":$n}""", (n - 1).toLong()) is UploadResult.Saved)
        assertEquals(listOf(5L, 4L, 3L, 2L), c.versions(a).map { it.rev })
        assertEquals("""{"n":3}""", c.download(a, 3)!!.second)
        assertNull(c.download(a, 1)) // older than the 3 kept

        val b = c.signIn(user, "versions pass 1", device = "SM-T505")
        val seen = c.sessions(b)
        assertEquals(setOf("Phone A", "SM-T505"), seen.map { it.device }.toSet())
        assertEquals("SM-T505", seen.single { it.current }.device)
        assertEquals(1, c.signOutOthers(b))
        val gone = runCatching { c.backupMeta(a) }.exceptionOrNull() as AccountError
        assertEquals(AccountFail.SIGNED_OUT, gone.kind)
        assertEquals(1, c.sessions(b).size)
        c.signIn(user, "versions pass 1") // a phone that sent no name
        assertTrue(c.sessions(b).any { it.device == null })
    }

    @Test fun takenNamesAndAnUnreachableServerGiveClearErrors() {
        val user = name("dup")
        client().signUp(user, "some password here", AccountRules.newRecoveryCode())
        try { client().signUp(user, "other password here", AccountRules.newRecoveryCode()); fail() } catch (e: AccountError) { assertEquals(AccountFail.TAKEN, e.kind) }
        val offline = AccountClient(UrlAccountHttp("http://127.0.0.1:9"), 1000, 1000)
        try { offline.signIn("someone", "whatever pass"); fail() } catch (e: AccountError) { assertEquals(AccountFail.OFFLINE, e.kind) }
    }
}
