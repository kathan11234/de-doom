package com.dedoom.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import java.security.SecureRandom
import java.time.LocalDate

/** Stage 2 storage: profile, partner link, rules, penalties, requests. JSON in SharedPreferences. */
object Db {
    private fun sp(c: Context): SharedPreferences {
        Clock.load(c)
        return c.applicationContext.getSharedPreferences("dedoom_db", Context.MODE_PRIVATE)
    }

    private val lock = Any()

    fun <T> getList(c: Context, key: String, ser: KSerializer<T>): List<T> = synchronized(lock) {
        val s = sp(c).getString(key, null) ?: return emptyList()
        runCatching { JsonCfg.decodeFromString(ListSerializer(ser), s) }.getOrDefault(emptyList())
    }

    fun <T> setList(c: Context, key: String, ser: KSerializer<T>, v: List<T>) = synchronized(lock) {
        sp(c).edit(commit = true) { putString(key, JsonCfg.encodeToString(ListSerializer(ser), v)) }
    }

    fun <T> update(c: Context, key: String, ser: KSerializer<T>, f: (List<T>) -> List<T>): List<T> =
        synchronized(lock) {
            val next = f(getList(c, key, ser))
            setList(c, key, ser, next)
            next
        }

    fun <T> getObj(c: Context, key: String, ser: KSerializer<T>): T? = synchronized(lock) {
        val s = sp(c).getString(key, null) ?: return null
        runCatching { JsonCfg.decodeFromString(ser, s) }.getOrNull()
    }

    fun <T> setObj(c: Context, key: String, ser: KSerializer<T>, v: T?) = synchronized(lock) {
        sp(c).edit(commit = true) {
            if (v == null) remove(key) else putString(key, JsonCfg.encodeToString(ser, v))
        }
    }

    fun str(c: Context, key: String, def: String = "") = sp(c).getString(key, def) ?: def
    fun setStr(c: Context, key: String, v: String) = sp(c).edit(commit = true) { putString(key, v) }
    fun long(c: Context, key: String, def: Long = 0) = sp(c).getLong(key, def)
    fun setLong(c: Context, key: String, v: Long) = sp(c).edit(commit = true) { putLong(key, v) }
    fun int(c: Context, key: String, def: Int = 0) = sp(c).getInt(key, def)
    fun setInt(c: Context, key: String, v: Int) = sp(c).edit(commit = true) { putInt(key, v) }
    fun bool(c: Context, key: String, def: Boolean = false) = sp(c).getBoolean(key, def)
    fun setBool(c: Context, key: String, v: Boolean) = sp(c).edit(commit = true) { putBoolean(key, v) }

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
