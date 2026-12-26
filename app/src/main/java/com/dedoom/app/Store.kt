package com.dedoom.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

enum class LockMode { OFF, SOFT, HARD }

data class Event(val at: Long, val type: String, val detail: String)

/**
 * Everything the app remembers, in one place. Times of day are stored as
 * minutes after midnight (6:20 am = 380, 12:30 am = 30, 11:00 pm = 1380).
 */
object Store {
    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("dedoom", Context.MODE_PRIVATE)

    // Soft = opens during a quick pass. Hard = never opens at night.
    val DEFAULT_SOFT = setOf("com.instagram.android", "com.snapchat.android")
    val DEFAULT_HARD = setOf(
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.miniclip.eightballpool",
    )
    const val DEFAULT_SOFT_SITES = "instagram.com, snapchat.com"
    const val DEFAULT_HARD_SITES = "youtube.com, youtu.be, netflix.com, primevideo.com, hotstar.com"

    // ---------- schedule ----------
    fun wakeMin(c: Context) = sp(c).getInt("wake_min", 6 * 60 + 20)
    fun setWakeMin(c: Context, v: Int) = sp(c).edit { putInt("wake_min", v) }

    fun leaveMin(c: Context) = sp(c).getInt("leave_min", 7 * 60)
    fun setLeaveMin(c: Context, v: Int) = sp(c).edit { putInt("leave_min", v) }

    /** On days without an alarm (Sunday) the night lock ends by itself at this time. */
    fun noAlarmUnlockMin(c: Context) = sp(c).getInt("noalarm_unlock_min", 9 * 60)
    fun setNoAlarmUnlockMin(c: Context, v: Int) = sp(c).edit { putInt("noalarm_unlock_min", v) }

    /**
     * Build 62, "Lock ends at": Night Lock unlocks by this time every morning, alarm or not (minutes after midnight,
     * [NightEnd.EARLIEST] to [NightEnd.LATEST]), or -1 when never set: then noon on alarm days and
     * [noAlarmUnlockMin] on other days, as before. The wake check can end the night earlier either way.
     */
    fun nightEndMin(c: Context): Int = sp(c).getInt("night_end_min", -1).takeIf { NightEnd.allowed(it) } ?: NightEnd.NOT_SET
    fun setNightEndMin(c: Context, v: Int) = sp(c).edit { if (NightEnd.allowed(v)) putInt("night_end_min", v) else remove("night_end_min") }

    /** Build 63: the reason, when the partner set the end time (null: set here, or not set). Never backed up. */
    fun nightEndByPartner(c: Context): String? = sp(c).getString("night_end_partner", null)
    fun setNightEndByPartner(c: Context, reason: String?) = sp(c).edit { if (reason != null) putString("night_end_partner", reason) else remove("night_end_partner") }

    /** The one night kept as it was through a schedule edit ([Night.holdTonight], [NightEnd.Hold]). Never backed up. */
    fun nightHold(c: Context): String? = sp(c).getString("night_hold", null)
    fun setNightHold(c: Context, v: String) = sp(c).edit { putString("night_hold", v) }
    fun clearNightHold(c: Context) = sp(c).edit { remove("night_hold") }

    /** ISO day numbers: 1 = Monday ... 7 = Sunday. */
    fun alarmDays(c: Context): Set<Int> =
        (sp(c).getString("alarm_days", "1,2,3,4,5,6") ?: "")
            .split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    fun setAlarmDays(c: Context, v: Set<Int>) =
        sp(c).edit { putString("alarm_days", v.sorted().joinToString(",")) }

    /** The last days' wake alarm as it was, kept through an edit of the wake alarm ([WakeDays]). Never backed up. */
    fun wakeKept(c: Context): String? = sp(c).getString("wake_kept", null)
    fun setWakeKept(c: Context, v: String) = sp(c).edit { putString("wake_kept", v) }

    /** The older weekly plan, used until [nightDays] is saved: a cutoff per week; the last entry repeats forever. */
    fun cutoffRamp(c: Context): List<Int> =
        (sp(c).getString("cutoff_ramp", "30,0,1410,1380") ?: "")
            .split(",").mapNotNull { it.trim().toIntOrNull() }
            .ifEmpty { listOf(23 * 60) }
    fun setCutoffRamp(c: Context, v: List<Int>) =
        sp(c).edit { putString("cutoff_ramp", v.joinToString(",")) }

    /** The weekly plan's Mon–Fri and Sat–Sun starts ([NightDays]); null: never saved, [cutoffRamp] goes on. */
    fun nightDays(c: Context): List<Int>? = NightDays.decode(sp(c).getString("night_days", null))
    fun setNightDays(c: Context, v: List<Int>?) =
        sp(c).edit { if (v == null) remove("night_days") else putString("night_days", NightDays.encode(v)) }

    /**
     * Bedtime: when the person plans to fall asleep (minutes after midnight), or -1 when never set. Only for
     * showing the phone-free time after tonight's cutoff: no lock, alarm or morning check reads it, and it is
     * never guessed from the cutoff.
     */
    fun bedtimeMin(c: Context): Int = sp(c).getInt("bedtime_min", -1).takeIf { it in 0 until 24 * 60 } ?: -1
    fun setBedtimeMin(c: Context, v: Int) = sp(c).edit { if (v in 0 until 24 * 60) putInt("bedtime_min", v) else remove("bedtime_min") }

    fun rampStart(c: Context): LocalDate = firstDay(c, "ramp_start")

    /**
     * The day the workout plan counts its weeks from: the Night Lock plan's start, or the one kept when that plan
     * was restarted (possible up to build 74); a restart of the lock must not lower the workout minimum.
     */
    fun workoutStart(c: Context): LocalDate =
        if (sp(c).contains("workout_start")) firstDay(c, "workout_start") else rampStart(c)

    /** Day the app was first opened: no rule is judged before this. */
    fun installDay(c: Context): LocalDate = firstDay(c, "install_day")

    private fun firstDay(c: Context, key: String): LocalDate {
        val s = sp(c)
        if (!s.contains(key)) s.edit { putLong(key, Clock.today().toEpochDay()) }
        return LocalDate.ofEpochDay(s.getLong(key, Clock.today().toEpochDay()))
    }

    // ---------- locked apps and sites ----------
    fun softApps(c: Context): Set<String> = sp(c).getStringSet("soft_apps", DEFAULT_SOFT)!!.toSet()
    fun hardApps(c: Context): Set<String> = sp(c).getStringSet("hard_apps", DEFAULT_HARD)!!.toSet()

    /**
     * [own]: the owner changed it on this phone (Protect). A change that differs counts as theirs, so a partner's
     * edit made before it is refused for this app (PartnerLocks); the partner's own edits pass false.
     */
    fun setAppMode(c: Context, pkg: String, mode: LockMode, own: Boolean = true) {
        if (own && Locks.chosenMode(c, pkg) != mode) PartnerLocks.ownChange(c, pkg)
        val soft = softApps(c).toMutableSet().apply { remove(pkg) }
        val hard = hardApps(c).toMutableSet().apply { remove(pkg) }
        when (mode) {
            LockMode.SOFT -> soft.add(pkg)
            LockMode.HARD -> hard.add(pkg)
            LockMode.OFF -> {}
        }
        sp(c).edit { putStringSet("soft_apps", soft); putStringSet("hard_apps", hard) }
    }

    fun lockGames(c: Context) = sp(c).getBoolean("lock_games", true)
    fun setLockGames(c: Context, v: Boolean) = sp(c).edit { putBoolean("lock_games", v) }

    fun softSitesText(c: Context) = sp(c).getString("soft_sites", DEFAULT_SOFT_SITES)!!
    fun hardSitesText(c: Context) = sp(c).getString("hard_sites", DEFAULT_HARD_SITES)!!
    fun setSoftSites(c: Context, v: String) = sp(c).edit { putString("soft_sites", v) }
    fun setHardSites(c: Context, v: String) = sp(c).edit { putString("hard_sites", v) }
    fun softSites(c: Context) = splitSites(softSitesText(c))
    fun hardSites(c: Context) = splitSites(hardSitesText(c))
    fun setSoftSites(c: Context, l: List<String>) = setSoftSites(c, l.joinToString(", "))
    fun setHardSites(c: Context, l: List<String>) = setHardSites(c, l.joinToString(", "))
    private fun splitSites(s: String) =
        s.split(",", " ", "\n").map { it.trim().lowercase() }.filter { it.contains('.') }

    // ---------- morning ----------
    fun wakeDoneAt(c: Context, d: LocalDate): Long? =
        sp(c).getLong("wake_done_${d.toEpochDay()}", 0L).takeIf { it > 0 }
    fun wakeOnTime(c: Context, d: LocalDate) = sp(c).getBoolean("wake_ontime_${d.toEpochDay()}", false)
    /** [early]: "Woke up early" on a morning without an alarm, not the 60 steps ([Night.wakeEarly]). */
    fun setWakeDone(c: Context, d: LocalDate, at: Long, onTime: Boolean, early: Boolean = false) = sp(c).edit {
        putLong("wake_done_${d.toEpochDay()}", at)
        putBoolean("wake_ontime_${d.toEpochDay()}", onTime)
        if (early) putBoolean("wake_early_${d.toEpochDay()}", true)
    }
    fun wokeEarly(c: Context, d: LocalDate) = sp(c).getBoolean("wake_early_${d.toEpochDay()}", false)

    fun alarmStopAt(c: Context, d: LocalDate): Long? =
        sp(c).getLong("alarm_stop_${d.toEpochDay()}", 0L).takeIf { it > 0 }
    fun setAlarmStop(c: Context, d: LocalDate, at: Long) =
        sp(c).edit { putLong("alarm_stop_${d.toEpochDay()}", at) }

    /** When the morning alarm really rang, if Android delivered it late. */
    fun alarmRangAt(c: Context, d: LocalDate): Long? =
        sp(c).getLong("alarm_rang_${d.toEpochDay()}", 0L).takeIf { it > 0 }
    fun setAlarmRang(c: Context, d: LocalDate, at: Long) =
        sp(c).edit { putLong("alarm_rang_${d.toEpochDay()}", at) }

    // ---------- quick passes ----------
    fun passUntil(c: Context) = sp(c).getLong("pass_until", 0L)
    /** A Quick Peek during the test lock: it opens, but isn't one of tonight's. */
    fun setPassUntil(c: Context, v: Long) = sp(c).edit { putLong("pass_until", v) }
    fun lastPassStart(c: Context) = sp(c).getLong("pass_last_start", 0L)
    fun passesUsed(c: Context, morning: LocalDate) = sp(c).getInt("passes_${morning.toEpochDay()}", 0)
    fun recordPass(c: Context, morning: LocalDate, now: Long, lengthMs: Long) = sp(c).edit {
        putLong("pass_last_start", now)
        putLong("pass_until", now + lengthMs)
        putInt("passes_${morning.toEpochDay()}", passesUsed(c, morning) + 1)
    }

    fun blocks(c: Context, morning: LocalDate) = sp(c).getInt("blocks_${morning.toEpochDay()}", 0)
    fun addBlock(c: Context, morning: LocalDate) =
        sp(c).edit { putInt("blocks_${morning.toEpochDay()}", blocks(c, morning) + 1) }

    // ---------- misc state ----------
    fun testNightUntil(c: Context) = sp(c).getLong("test_night_until", 0L)
    fun setTestNightUntil(c: Context, v: Long) = sp(c).edit { putLong("test_night_until", v) }

    /** Set by builds up to 63 when their black & white mode turned greyscale on; read once by GreyCleanup. */
    fun grayByUs(c: Context) = sp(c).getBoolean("gray_by_us", false)
    fun setGrayByUs(c: Context, v: Boolean) = sp(c).edit { putBoolean("gray_by_us", v) }

    fun flag(c: Context, key: String) = sp(c).getBoolean("flag_$key", false)
    fun setFlag(c: Context, key: String) = sp(c).edit { putBoolean("flag_$key", true) }
    fun clearFlag(c: Context, key: String) = sp(c).edit { remove("flag_$key") }

    // ---------- log ----------
    /** Synchronized: read-modify-write of one string, called from the main thread and the sync thread. */
    @Synchronized
    fun log(c: Context, type: String, detail: String = "") {
        val arr = try { JSONArray(sp(c).getString("events", "[]")) } catch (e: Exception) { JSONArray() }
        arr.put(JSONObject().put("at", Clock.ms()).put("type", type).put("detail", detail))
        val trimmed = JSONArray()
        val from = (arr.length() - KEEP).coerceAtLeast(0)
        for (i in from until arr.length()) trimmed.put(arr.get(i))
        sp(c).edit { putString("events", trimmed.toString()) }
    }

    fun events(c: Context): List<Event> = read(c, "events")

    /** Both lists as stored (Activity › Logs reads them again only when this changed). */
    fun eventsRaw(c: Context): Pair<String?, String?> = sp(c).getString("events", null) to sp(c).getString(K_TECH, null)

    private fun read(c: Context, key: String): List<Event> {
        val arr = try { JSONArray(sp(c).getString(key, "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            Event(o.optLong("at"), o.optString("type"), o.optString("detail"))
        }
    }

    /**
     * Activity › Logs only (0.4.0): updates, backups, sync and errors ([EventKinds]). Its own list, so
     * these never push activity history out of [log]'s [KEEP]; never backed up. The partner gets
     * them with Logs, except the types in LogShareCore.kt.
     */
    @Synchronized
    fun logTech(c: Context, type: String, detail: String = "", at: Long = Clock.ms()) {
        val arr = try { JSONArray(sp(c).getString(K_TECH, "[]")) } catch (e: Exception) { JSONArray() }
        arr.put(JSONObject().put("at", at).put("type", type).put("detail", detail))
        val trimmed = JSONArray()
        val from = (arr.length() - TECH_KEEP).coerceAtLeast(0)
        for (i in from until arr.length()) trimmed.put(arr.get(i))
        sp(c).edit { putString(K_TECH, trimmed.toString()) }
    }

    fun techEvents(c: Context): List<Event> = read(c, K_TECH)

    private const val K_TECH = "tech_events"
    /** The newest entries kept in each list. */
    const val KEEP = 300
    const val TECH_KEEP = 200
}
