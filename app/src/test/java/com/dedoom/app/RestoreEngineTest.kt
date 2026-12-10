package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The restore journal on the JVM: crashes half way, held routines, and what a backup includes. */
class RestoreEngineTest {
    /** A preferences file in memory. [failNext] makes the next commit fail like a killed app. */
    private class MapKv(init: Map<String, PV> = emptyMap()) : KvFile {
        val m = init.toMutableMap()
        var failNext = false
        override fun all(): Map<String, PV> = m.toMap()
        override fun commit(put: Map<String, PV>, remove: Collection<String>): Boolean {
            if (failNext) { failNext = false; throw IllegalStateException("app killed") }
            remove.forEach { m.remove(it) }
            m.putAll(put)
            return true
        }
    }

    private val S = BackupSchema.STORE
    private val D = BackupSchema.DB
    private fun s(v: String) = PV.S(v)

    private val backup = BackupSchema.snapshot(
        mapOf(
            S to mapOf("wake_min" to PV.I(390), "soft_apps" to PV.SS(setOf("com.example.chat")), "events" to s("""[{"at":1,"type":"A","detail":"old"}]""")),
            D to mapOf("my_name" to s("Synthetic Sam"), "study_goal" to PV.I(90), "study_min_2026-12-01" to PV.I(40)),
        ),
        createdAt = 777,
    )

    private class Phone {
        val store = MapKv(mapOf("install_day" to PV.L(20500), "ramp_start" to PV.L(20500), "events" to PV.S("""[{"at":5,"type":"B","detail":"new"}]""")))
        val db = MapKv(mapOf("device_id" to PV.S("this-phone")))
        val acct = MapKv(mapOf("rev" to PV.L(0)))
        val engine = RestoreEngine(mapOf(BackupSchema.STORE to store, BackupSchema.DB to db), acct, { 20500L }, { 1000L })
        fun app() = mapOf(BackupSchema.STORE to store.m.toMap(), BackupSchema.DB to db.m.toMap())
    }

    private fun clean(): Phone = Phone().apply { engine.begin(backup, 4, "sam"); engine.finish() }

    @Test fun aCleanRestoreFillsInAndHoldsRoutines() {
        val p = clean()
        assertEquals(s("Synthetic Sam"), p.db.m["my_name"])
        assertEquals(PV.I(40), p.db.m["study_min_2026-12-01"])
        assertEquals(s("this-phone"), p.db.m["device_id"])
        assertTrue((p.store.m["events"] as PV.S).v.let { it.contains("old") && it.contains("new") })
        assertFalse("wake_min" in p.store.m || "soft_apps" in p.store.m || "study_goal" in p.db.m) // not on yet
        assertEquals(setOf("wake_min", "soft_apps"), p.engine.held()!![S]!!.keys)
        assertEquals(PV.L(4), p.acct.m[RestoreEngine.REV])
        assertFalse(p.engine.pending())
    }

    @Test fun killedBetweenTheTwoFilesFinishesOnNextStart() {
        val p = Phone()
        p.engine.begin(backup, 4, "sam")
        p.db.failNext = true // Store file saved, then the app dies
        try { p.engine.finish(); fail() } catch (e: IllegalStateException) { }
        assertTrue(p.engine.pending())
        assertNull(p.engine.held())
        // Meanwhile something on this phone changes; the second run must not undo it.
        p.db.m["my_name"] = s("Typed after the crash")
        assertTrue(p.engine.finish() != null)
        assertFalse(p.engine.pending())
        assertEquals(s("Typed after the crash"), p.db.m["my_name"])
        val ok = clean()
        assertEquals(ok.store.m, p.store.m) // the log was merged once, not twice
        assertEquals(ok.engine.held(), p.engine.held())
    }

    @Test fun killedBeforeTheLastStepFinishesWithoutDoubling() {
        val p = Phone()
        p.engine.begin(backup, 4, "sam")
        p.acct.failNext = true // both app files saved, the account file isn't
        try { p.engine.finish(); fail() } catch (e: IllegalStateException) { }
        assertTrue(p.engine.pending())
        p.engine.finish()
        val ok = clean()
        assertEquals(ok.app(), p.app())
        assertEquals(ok.engine.held(), p.engine.held())
        assertEquals(PV.L(4), p.acct.m[RestoreEngine.REV])
        assertNull(p.engine.finish()) // nothing left to do
    }

    @Test fun turningOnWritesOnlyWhatThisPhoneHasntSet() {
        val p = clean()
        p.store.m["wake_min"] = PV.I(420) // set by hand after the restore
        assertEquals(2, p.engine.turnOn()) // soft_apps + study_goal
        assertEquals(PV.I(420), p.store.m["wake_min"])
        assertEquals(PV.SS(setOf("com.example.chat")), p.store.m["soft_apps"])
        assertEquals(PV.I(90), p.db.m["study_goal"])
        assertNull(p.engine.held())
        assertEquals(0, p.engine.turnOn())
    }

    @Test fun backupsKeepHeldRoutinesButThisPhoneWins() {
        val p = clean()
        p.store.m["soft_apps"] = PV.SS(setOf("com.example.video"))
        val files = p.engine.backupFiles()
        assertEquals(PV.I(390), files[S]!!["wake_min"]) // still held: kept in the backup
        assertEquals(PV.SS(setOf("com.example.video")), files[S]!!["soft_apps"])
        assertEquals(PV.I(90), files[D]!!["study_goal"])
        p.engine.discardHeld()
        assertFalse("wake_min" in p.engine.backupFiles()[S]!!)
    }

    @Test fun heldRoutinesFromAnotherAccountAreDropped() {
        val p = clean() // held for "sam"
        val other = BackupSchema.snapshot(mapOf(S to mapOf("leave_min" to PV.I(450))), 1)
        p.engine.begin(other, 1, "alex")
        p.engine.finish()
        assertEquals(setOf("leave_min"), p.engine.held()!![S]!!.keys)
        assertEquals(s("alex"), p.acct.m[RestoreEngine.HELD_USER])
    }

    @Test fun aDamagedJournalIsDroppedNotApplied() {
        val p = Phone()
        p.acct.m[RestoreEngine.JOURNAL] = s("not a backup")
        p.acct.m[RestoreEngine.JOURNAL_USER] = s("sam")
        val before = p.app()
        assertNull(p.engine.finish())
        assertFalse(p.engine.pending())
        assertEquals(before, p.app())
        try { p.engine.begin("not a backup", 1, "sam"); fail() } catch (e: IllegalArgumentException) { }
    }
}
