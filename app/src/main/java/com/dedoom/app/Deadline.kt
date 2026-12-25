package com.dedoom.app

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Running timers that ignore the phone's clock (build 64): emergency unlocks, bonus and extra time, study
 * sessions and quick passes. Each end time is kept as usual (for showing "until 10:40 pm") and also as
 * time since the phone started ([SystemClock.elapsedRealtime]), which setting the clock can't move. While
 * the phone hasn't restarted, the second one decides; after a restart, the clock time does.
 */
object Deadline {
    /** Saves [wallUntil] under [key] in [Db] and remembers it as time since start. */
    fun set(c: Context, key: String, wallUntil: Long) {
        Db.setLong(c, key, wallUntil)
        note(c, key, wallUntil)
    }

    /** Remembers [wallUntil] (already saved elsewhere under [key]) as time since start. */
    fun note(c: Context, key: String, wallUntil: Long) {
        val el = SystemClock.elapsedRealtime()
        Db.setLong(c, key + EL, if (wallUntil > 0) el + (wallUntil - Clock.ms()) else 0L)
        Db.setLong(c, key + SET, el)
        Db.setInt(c, key + BOOT, bootCount(c))
    }

    /** Whether the timer under [key], ending at [wallUntil] by the clock, is still running. */
    fun active(c: Context, key: String, wallUntil: Long): Boolean =
        DeadlineCore.active(
            wallUntil = wallUntil, wallNow = Clock.ms(),
            elUntil = Db.long(c, key + EL), elSet = Db.long(c, key + SET), elNow = SystemClock.elapsedRealtime(),
            bootThen = Db.int(c, key + BOOT), bootNow = bootCount(c),
        )

    /** How long the timer under [key] still has (negative: how long ago it ended). */
    fun left(c: Context, key: String, wallUntil: Long): Long = DeadlineCore.left(
        wallUntil = wallUntil, wallNow = Clock.ms(),
        elUntil = Db.long(c, key + EL), elSet = Db.long(c, key + SET), elNow = SystemClock.elapsedRealtime(),
        bootThen = Db.int(c, key + BOOT), bootNow = bootCount(c),
    )

    fun bootCount(c: Context): Int =
        runCatching { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)

    private const val EL = "_el"
    private const val SET = "_el_set"
    private const val BOOT = "_el_boot"
}

/** The pure part of [Deadline]. */
object DeadlineCore {
    /**
     * [elUntil]/[elSet]: the end and the moment it was set, in time since start (0: never noted). [bootThen]/
     * [bootNow]: Android's boot count (-1 where the phone doesn't give it).
     */
    fun active(wallUntil: Long, wallNow: Long, elUntil: Long, elSet: Long, elNow: Long, bootThen: Int, bootNow: Int): Boolean {
        if (wallUntil <= 0) return false
        return left(wallUntil, wallNow, elUntil, elSet, elNow, bootThen, bootNow) > 0
    }

    /** What is left of it, by time since start while the phone hasn't restarted, else by the clock. */
    fun left(wallUntil: Long, wallNow: Long, elUntil: Long, elSet: Long, elNow: Long, bootThen: Int, bootNow: Int): Long {
        if (elUntil <= 0) return wallUntil - wallNow
        val sameBoot = if (bootThen >= 0 && bootNow >= 0) bootThen == bootNow else elNow >= elSet
        return if (sameBoot) elUntil - elNow else wallUntil - wallNow
    }
}
