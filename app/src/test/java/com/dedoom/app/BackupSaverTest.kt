package com.dedoom.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Backups that used to stop by themselves (lost answer, server put back from a copy), and what the app says about it. */
class BackupSaverTest {
    /** The server's backup routes in memory: a save must build on the latest revision. */
    private class FakeServer : AccountHttp {
        data class Saved(val rev: Long, val ts: Long, val blob: String)
        var latest: Saved? = null
        var clock = 1_000L
        var loseNextAnswer = false
        override fun call(method: String, path: String, user: String?, token: String?, body: String?): HttpReply {
            val l = latest
            if (method == "GET") return when {
                l == null && path == "/a/backup" -> HttpReply(404, "{}")
                path == "/a/backup/meta" -> HttpReply(200, if (l == null) "{}" else """{"backup":{"rev":${l.rev},"ts":${l.ts},"size":1}}""")
                else -> HttpReply(200, """{"rev":${l!!.rev},"ts":${l.ts},"blob":"${l.blob}"}""")
            }
            val o = Json.parseToJsonElement(body!!).jsonObject
            if (o["if_rev"]!!.jsonPrimitive.long != (l?.rev ?: 0L)) return HttpReply(409, "{}")
            val s = Saved((l?.rev ?: 0L) + 1, ++clock, o["blob"]!!.jsonPrimitive.content)
            latest = s
            if (loseNextAnswer) { loseNextAnswer = false; throw IOException("reset") }
            return HttpReply(200, """{"rev":${s.rev},"ts":${s.ts}}""")
        }
    }

    private class Kv(init: Map<String, PV> = emptyMap()) : KvFile {
        val m = init.toMutableMap()
        override fun all(): Map<String, PV> = m.toMap()
        override fun commit(put: Map<String, PV>, remove: Collection<String>): Boolean { remove.forEach { m.remove(it) }; m.putAll(put); return true }
    }

    private val server = FakeServer()
    private val key = AccountCrypto.newDataKey()
    private val session = AccountSession("sam", "t", key, null)
    private var now = 10L

    private inner class Phone {
        val store = Kv(mapOf("install_day" to PV.L(20500)))
        val db = Kv()
        val acct = Kv()
        val engine = RestoreEngine(mapOf(BackupSchema.STORE to store, BackupSchema.DB to db), acct, { 20500L }, { now })
        val saver = BackupSaver(AccountClient(server), acct, engine, { 20500L }, { now++ })
        fun save() = saver.save(session)
        val rev get() = (acct.m[RestoreEngine.REV] as? PV.L)?.v
    }

    private fun onServer() = BackupSchema.parse(AccountClient(server).download(session)!!.second)!!.files.getValue(BackupSchema.DB)

    @Test fun aLostAnswerDoesNotStopLaterBackups() {
        val p = Phone()
        p.db.m["study_goal"] = PV.I(90)
        assertTrue(p.save() is UploadResult.Saved)
        p.db.m["study_goal"] = PV.I(120)
        server.loseNextAnswer = true
        try { p.save(); fail() } catch (e: AccountError) { assertEquals(AccountFail.OFFLINE, e.kind) }
        assertEquals(1L, p.rev) // the server is at 2, this phone doesn't know
        p.db.m["study_goal"] = PV.I(150) // and something changes meanwhile
        assertTrue(p.save() is UploadResult.Saved)
        assertEquals(3L, p.rev)
        assertEquals(PV.I(150), onServer()["study_goal"])
        assertFalse(RestoreEngine.SENT in p.acct.m)
    }

    @Test fun theVeryFirstBackupMayLoseItsAnswerToo() {
        val p = Phone()
        p.db.m["study_goal"] = PV.I(90)
        server.loseNextAnswer = true
        runCatching { p.save() }
        p.db.m["study_goal"] = PV.I(60)
        assertTrue(p.save() is UploadResult.Saved)
        assertEquals(PV.I(60), onServer()["study_goal"])
    }

    @Test fun aServerPutBackFromAnOlderCopyIsBackedUpToAgain() {
        val p = Phone()
        p.db.m["study_goal"] = PV.I(60)
        p.save()
        val old = server.latest
        for (n in listOf(90, 120)) { p.db.m["study_goal"] = PV.I(n); p.save() }
        server.latest = old
        assertTrue(p.save() is UploadResult.Saved)
        assertEquals(PV.I(120), onServer()["study_goal"])
        // Everything lost there: the same.
        server.latest = null
        assertTrue(p.save() is UploadResult.Saved)
        assertEquals(1L, p.rev)
    }

    @Test fun anotherPhonesNewerBackupIsNeverOverwritten() {
        val a = Phone()
        val b = Phone()
        a.db.m["study_goal"] = PV.I(60)
        a.save()
        b.acct.m[RestoreEngine.REV] = PV.L(1)
        b.db.m["study_goal"] = PV.I(90)
        b.db.m["study_min_2026-12-02"] = PV.I(30)
        assertTrue(b.save() is UploadResult.Saved)
        assertTrue(a.save() is UploadResult.Newer)
        assertTrue(a.save() is UploadResult.Newer)
        assertEquals(PV.I(30), onServer()["study_min_2026-12-02"])
        // Also when this phone's own answer was lost before the other phone saved.
        val c = Phone()
        c.acct.m[RestoreEngine.REV] = PV.L(2)
        server.loseNextAnswer = true
        runCatching { c.save() }
        b.acct.m[RestoreEngine.REV] = PV.L(3)
        b.db.m["study_min_2026-12-03"] = PV.I(45)
        assertTrue(b.save() is UploadResult.Saved)
        assertTrue(c.save() is UploadResult.Newer)
        // And when the server went back in time and another phone has saved there since.
        server.latest = FakeServer.Saved(1, 1, server.latest!!.blob)
        b.acct.m[RestoreEngine.REV] = PV.L(1)
        b.db.m["study_min_2026-12-04"] = PV.I(50)
        assertTrue(b.save() is UploadResult.Saved)
        a.acct.m[RestoreEngine.REV] = PV.L(9)
        assertTrue(a.save() is UploadResult.Newer)
    }

    @Test fun aRestoreFromAServerThatWentBackBuildsOnItsRevision() {
        val p = Phone()
        p.acct.m[RestoreEngine.REV] = PV.L(9)
        p.engine.begin(BackupSchema.snapshot(emptyMap(), 5), 4, "sam")
        p.engine.finish()
        assertEquals(4L, p.rev)
    }

    // ---------------- what is said about it ----------------

    private val day = 24 * 3600 * 1000L
    private fun state(user: String? = "sam", auto: Boolean = true, lastAt: Long = 100 * day, problem: String = "", newer: Boolean = false, waiting: Long = 0) =
        BackupHealth.State(user, auto, lastAt, problem, newer, waiting, 100 * day + 5)

    @Test fun onlyAWorkingBackupLooksFine() {
        fun tone(s: BackupHealth.State) = BackupHealth.line(s) { "then" }.tone
        assertEquals(BackupHealth.Tone.GOOD, tone(state()))
        assertEquals(BackupHealth.Tone.PLAIN, tone(state(user = null, auto = false)))
        for (s in listOf(
            state(user = null, problem = "You were signed out."), state(newer = true), state(problem = "No internet"),
            state(lastAt = 0), state(lastAt = 90 * day), state(lastAt = 0, waiting = 5),
        )) assertEquals(BackupHealth.Tone.ATTENTION, tone(s))
        assertEquals(BackupHealth.Tone.GOOD, tone(state(auto = false, lastAt = 90 * day))) // backed up by hand
    }

    @Test fun aStoppedDailyBackupNeedsYou() {
        fun need(s: BackupHealth.State) = BackupHealth.need(s) { "12 Dec" }
        assertNull(need(state()))
        assertNull(need(state(problem = "No internet"))) // one bad evening is not a stop
        assertNotNull(need(state(problem = "No internet", lastAt = 90 * day)))
        assertEquals("Daily backup has stopped", need(state(user = null, problem = "You were signed out."))!!.first)
        assertEquals("Daily backup has stopped", need(state(newer = true, waiting = 5))!!.first)
        assertNull(need(state(user = null, auto = false, problem = "You were signed out.")))
        assertEquals("Your backup is ready to restore" to "Saved 12 Dec.", need(state(auto = false, lastAt = 0, waiting = 5)))
    }

    @Test fun aClockSetBackDoesNotHoldTheDailyJobs() {
        assertTrue(BackupSchedule.due(now = 10 * day, last = 9 * day, every = day))
        assertFalse(BackupSchedule.due(now = 10 * day, last = 10 * day - 1, every = day))
        assertFalse(BackupSchedule.due(now = 10 * day, last = 10 * day + 60_000, every = day)) // the server's clock, a little ahead
        assertTrue(BackupSchedule.due(now = 10 * day, last = 40 * day, every = day))
    }

    @Test fun everyHeldRoutineIsNamedBeforeTurnOn() {
        val list = PV.S("""[{"id":"1"},{"id":"2"}]""")
        val store = mapOf(
            "wake_min" to PV.I(390), "leave_min" to PV.I(420), "noalarm_unlock_min" to PV.I(500), "night_end_min" to PV.I(400),
            "alarm_days" to PV.S("1,3"), "cutoff_ramp" to PV.S("60"), "ramp_start" to PV.L(1), "bedtime_min" to PV.I(1380),
            "soft_apps" to PV.SS(setOf("a.b")), "hard_apps" to PV.SS(setOf("a.b", "c.d")), "lock_games" to PV.B(true),
            "soft_sites" to PV.SS(setOf("x.com")), "hard_sites" to PV.SS(setOf("y.com")),
        )
        val db = mapOf(
            "workout_plan" to PV.S("{}"), "study_goal" to PV.I(90), "college_min" to PV.I(500), "college_lat" to PV.S("1"),
            "college_lng" to PV.S("2"), "college_since" to PV.S("2026-01-01"), "sched_workout" to PV.S("{}"), "sched_sleep" to PV.S("{}"),
            "sched_school" to PV.S("{}"), "sched_study" to PV.S("{}"), "user_alarms" to list, "own_limits" to list,
            "lock_windows" to list, "workout_plan_from" to list, "study_goal_from" to list,
        )
        for ((file, keys) in mapOf(BackupSchema.STORE to store, BackupSchema.DB to db)) for ((k, v) in keys) {
            assertEquals(k, BackupSchema.Kind.ROUTINE, BackupSchema.kind(file, k))
            assertTrue("$k has no line", HeldLines.of(mapOf(file to mapOf(k to v))) { "$it" }.isNotEmpty())
        }
        val lines = HeldLines.of(mapOf(BackupSchema.STORE to store, BackupSchema.DB to db)) { "$it" }
        assertTrue(lines.containsAll(listOf("Locked apps: 2", "2 own alarms", "2 daily app limits", "2 app lock times")))
    }
}
