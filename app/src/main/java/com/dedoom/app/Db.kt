package com.dedoom.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.KSerializer
import java.security.SecureRandom
import java.time.LocalDate

/** Stage 2 storage: profile, partner link, rules, penalties, requests. JSON in SharedPreferences. */
object Db {
    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("dedoom_db", Context.MODE_PRIVATE)

    private val lock = Any()

    /** A stored value this version can't read is copied here before anything overwrites it. */
    private const val ASIDE = ".unreadable"
    /** Keys whose kept, unreadable entries were already noted in Logs (once per run). */
    private val noted = HashSet<String>()

    /** The entries of [key] this version can read. Entries it can't read stay stored ([StoredList]). */
    fun <T> getList(c: Context, key: String, ser: KSerializer<T>): List<T> = synchronized(lock) {
        read(sp(c), key, ser).items
    }

    /**
     * Decoded lists, kept while the stored text is the same (build 64). The guard reads penalties, requests
     * and exams on every app switch, and judging the week reads requests once per day; decoding the JSON
     * each time was the slow part. The stored text is compared first by identity (SharedPreferences hands
     * back the same String until the value changes), so a hit costs almost nothing. Guarded by [lock].
     */
    private class Decoded(val raw: String?, val serial: String, val read: StoredList.Read<*>)
    private val decoded = HashMap<String, Decoded>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> read(prefs: android.content.SharedPreferences, key: String, ser: KSerializer<T>): StoredList.Read<T> {
        val raw = prefs.getString(key, null)
        val name = ser.descriptor.serialName
        decoded[key]?.let { d -> if (d.serial == name && (d.raw === raw || d.raw == raw)) return d.read as StoredList.Read<T> }
        return StoredList.read(raw, ser).also { decoded[key] = Decoded(raw, name, it) }
    }

    /** Replaces the entries of [key] this version can read with [v]; the rest stay ([StoredList]). */
    fun <T> setList(c: Context, key: String, ser: KSerializer<T>, v: List<T>) {
        val note = synchronized(lock) {
            val prefs = sp(c)
            writeList(prefs, key, ser, read(prefs, key, ser), v)
        }
        note?.let { Store.logTech(c, "ERROR", it) }
    }

    fun <T> update(c: Context, key: String, ser: KSerializer<T>, f: (List<T>) -> List<T>): List<T> {
        var note: String? = null
        val next = synchronized(lock) {
            val prefs = sp(c)
            val old = read(prefs, key, ser)
            f(old.items).also { note = writeList(prefs, key, ser, old, it) }
        }
        note?.let { Store.logTech(c, "ERROR", it) }
        return next
    }

    /** Under [lock]. Returns a line for Logs when something couldn't be read. */
    private fun <T> writeList(prefs: SharedPreferences, key: String, ser: KSerializer<T>, old: StoredList.Read<T>, v: List<T>): String? {
        val aside = old.broken && keepAside(prefs, key)
        prefs.edit(commit = true) { putString(key, StoredList.write(v, ser, old.unread)) }
        return when {
            aside -> UNREADABLE
            old.unread.isNotEmpty() && noted.add(key) -> "Kept saved entries this version can't read."
            else -> null
        }
    }

    /**
     * Copies [key]'s stored text to [key].unreadable, unless an earlier copy is already there (that one
     * stays). Under [lock]. True when a copy was made.
     */
    private fun keepAside(prefs: SharedPreferences, key: String): Boolean {
        if (prefs.contains(key + ASIDE)) return false
        val s = prefs.getString(key, null) ?: return false
        prefs.edit(commit = true) { putString(key + ASIDE, s) }
        return true
    }

    private const val UNREADABLE = "Some saved data couldn't be read. It was kept, not deleted."

    /**
     * Decoded single values, kept as [decoded] keeps lists (0.6.1): the partner's whole state is read several times
     * every few seconds. What is returned is shared: never change it in place. [value] null: unreadable.
     */
    private class DecodedObj(val raw: String, val serial: String, val value: Any?)
    private val decodedObj = HashMap<String, DecodedObj>()
    private const val KEEP_OBJ = 64

    @Suppress("UNCHECKED_CAST")
    private fun <T> readObj(key: String, ser: KSerializer<T>, raw: String): T? {
        val name = ser.descriptor.serialName
        decodedObj[key]?.let { d -> if (d.serial == name && (d.raw === raw || d.raw == raw)) return d.value as T? }
        val v = runCatching { JsonCfg.decodeFromString(ser, raw) }.getOrNull()
        // One key per day for some of them: start over rather than keep every day ever read.
        if (decodedObj.size >= KEEP_OBJ) decodedObj.clear()
        decodedObj[key] = DecodedObj(raw, name, v)
        return v
    }

    /** The value of [key], or null: none (an empty text counts as none), or not readable by this version. */
    fun <T> getObj(c: Context, key: String, ser: KSerializer<T>): T? = synchronized(lock) {
        val s = sp(c).getString(key, null)
        if (s.isNullOrEmpty()) null else readObj(key, ser, s)
    }

    /** A stored value this version can't read is kept aside before it is replaced or removed. */
    fun <T> setObj(c: Context, key: String, ser: KSerializer<T>, v: T?) {
        val aside = synchronized(lock) {
            val prefs = sp(c)
            val s = prefs.getString(key, null)
            val unreadable = !s.isNullOrEmpty() && readObj(key, ser, s) == null
            val aside = unreadable && keepAside(prefs, key)
            prefs.edit(commit = true) {
                if (v == null) remove(key) else putString(key, JsonCfg.encodeToString(ser, v))
            }
            aside
        }
        if (aside) Store.logTech(c, "ERROR", UNREADABLE)
    }

    fun str(c: Context, key: String, def: String = "") = sp(c).getString(key, def) ?: def
    fun setStr(c: Context, key: String, v: String) = sp(c).edit(commit = true) { putString(key, v) }
    fun long(c: Context, key: String, def: Long = 0) = sp(c).getLong(key, def)
    fun setLong(c: Context, key: String, v: Long) = sp(c).edit(commit = true) { putLong(key, v) }
    fun int(c: Context, key: String, def: Int = 0) = sp(c).getInt(key, def)
    fun setInt(c: Context, key: String, v: Int) = sp(c).edit(commit = true) { putInt(key, v) }
    /** For the guard's own counters, written every few seconds: seen at once, saved a moment later, nobody waits for the storage. */
    fun setLongSoon(c: Context, key: String, v: Long) = sp(c).edit { putLong(key, v) }
    fun setIntSoon(c: Context, key: String, v: Int) = sp(c).edit { putInt(key, v) }
    fun bool(c: Context, key: String, def: Boolean = false) = sp(c).getBoolean(key, def)
    fun setBool(c: Context, key: String, v: Boolean) = sp(c).edit(commit = true) { putBoolean(key, v) }
    /** [setBool] written in the background: for marks set from the main thread. */
    fun markBool(c: Context, key: String, v: Boolean) = sp(c).edit { putBoolean(key, v) }

    // ---------------- ids ----------------
    private val rnd = SecureRandom()
    private const val ALPHA = "abcdefghijkmnpqrstuvwxyz23456789"

    fun newId(len: Int = 10) = (1..len).map { ALPHA[rnd.nextInt(ALPHA.length)] }.joinToString("")

    /** This device, created once. */
    fun deviceId(c: Context): String {
        var id = str(c, "device_id")
        if (id.isEmpty()) {
            id = (1..12).map { "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"[rnd.nextInt(56)] }.joinToString("")
            setStr(c, "device_id", id)
        }
        return id
    }

    // ---------------- profile ----------------
    fun myName(c: Context) = str(c, "my_name", "Me")
    fun myPhone(c: Context) = str(c, "my_phone")
    fun profile(c: Context) = Profile(deviceId(c), myName(c), myPhone(c))

    /** What I call my partner on this phone (overrides the name they set). */
    fun partnerNick(c: Context) = str(c, "partner_nick")

    // ---------------- keys ----------------
    const val K_BREAKS = "breaks"
    const val K_REQUESTS = "requests"
    const val K_PENALTIES = "penalties" // my penalties (picked by partner)
    const val K_OPTIONS = "options" // my penalty list
    const val K_DECISIONS = "decisions" // my decisions about partner's appeals / requests
    const val K_PICKS = "picks" // penalties I picked for partner
    const val K_GRANTS = "grants" // extra time I gave my partner
    const val K_END_EARLY = "end_early"
    const val K_FLAGS = "flags"
    const val K_DAYS = "days"
    const val K_FITNESS = "fitness"
    const val K_OVERRIDES = "overrides"
    const val K_PARTNER = "partner_wire"

    fun today(): String = Clock.today().toString()
}
