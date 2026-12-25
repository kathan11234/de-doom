package com.dedoom.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * What an account backup holds and how a restore merges it. Plain Kotlin (no Android): the app's
 * two SharedPreferences files are passed in as maps (Account.kt reads and writes the real ones).
 *
 * Only keys on the allowlist below are ever backed up or restored. Never: the partner link and
 * anything that came from the partner (penalties, requests, decisions), the PIN and discreet mode,
 * the device id, live sessions and timers (study, unlocks, emergency, quick peek and passes),
 * today's app use, flags, the install day and the server address.
 *
 * A restore never overwrites what this phone already has. It fills in what's missing and merges
 * logs. Routines and rules (alarms, cutoff plan, locked apps and sites, goals, college) are only
 * held, and are turned on when the person says so: a restore never starts alarms or locks by itself.
 */

/** A SharedPreferences value. */
sealed interface PV {
    data class S(val v: String) : PV
    data class I(val v: Int) : PV
    data class L(val v: Long) : PV
    data class B(val v: Boolean) : PV
    data class F(val v: Float) : PV
    data class SS(val v: Set<String>) : PV

    companion object {
        fun of(x: Any?): PV? = when (x) {
            is String -> S(x)
            is Int -> I(x)
            is Long -> L(x)
            is Boolean -> B(x)
            is Float -> F(x)
            is Set<*> -> SS(x.filterIsInstance<String>().toSet())
            else -> null
        }
    }
}

typealias Prefs = Map<String, PV>

object BackupSchema {
    const val FORMAT = 1
    const val STORE = "dedoom" // Store.kt
    const val DB = "dedoom_db" // Db.kt
    val FILES = listOf(STORE, DB)

    enum class Kind {
        /** Who I am and my penalty list: restored right away. */
        PROFILE,
        /** Logs and past days: restored right away; they only ever record what happened. */
        HISTORY,
        /** Alarms, cutoff, locks, goals, college: held until the person turns them on. */
        ROUTINE,
    }

    private const val DAY = "\\d{4}-\\d{2}-\\d{2}"
    private val storeRules = listOf(
        Regex("wake_min|leave_min|noalarm_unlock_min|night_end_min|alarm_days|cutoff_ramp|ramp_start|workout_start|bedtime_min") to Kind.ROUTINE,
        Regex("soft_apps|hard_apps|lock_games|soft_sites|hard_sites") to Kind.ROUTINE,
        Regex("events") to Kind.HISTORY,
        Regex("(wake_done|wake_ontime|wake_early|alarm_stop|passes|blocks)_\\d{1,6}") to Kind.HISTORY,
    )
    private val dbRules = listOf(
        Regex("my_name|my_phone|partner_nick|options") to Kind.PROFILE,
        Regex("workout_plan|study_goal|college_min|college_lat|college_lng|college_since") to Kind.ROUTINE,
        // 0.3.9: the weekly schedule is a routine (held until turned on). Excuse reasons and what is
        // shared with the partner are never backed up.
        Regex("sched_(workout|sleep|school|study)") to Kind.ROUTINE,
        Regex("w_${DAY}_[A-Z_]{1,20}|study_min_$DAY|study_pomo_$DAY|college_in_$DAY|college_off_$DAY|fitness") to Kind.HISTORY,
        Regex("done_at_(workout|study)_$DAY|woke_$DAY") to Kind.HISTORY,
        // Build 51: a day's workout and study session times. The partner-gap and sync-outage records
        // ("partner_gap", "sync_*", the Logs list) stay on the phone that saw them: never backed up.
        Regex("span_(workout|study)_$DAY") to Kind.HISTORY,
        // Build 67: steps and jog minutes counted all day, and each night's sleep. The unlock times and the
        // step sensor's last reading ("use_spans", "use_open", "step_state") stay on the phone: never backed up.
        Regex("auto_(steps|jog|done)_$DAY|sleep_$DAY") to Kind.HISTORY,
        // Build 61: own alarms, own app limits and lock windows, and a workout plan or study goal that starts
        // later. Partner-control permissions, waiting changes and their history ("ctl_*") are never backed
        // up: a restored phone starts at the default. One-day changes and pauses aren't either.
        Regex("user_alarms|own_limits|lock_windows|workout_plan_from|study_goal_from") to Kind.ROUTINE,
    )

    /** Null: never backed up or restored. */
    fun kind(file: String, key: String): Kind? {
        val rules = when (file) {
            STORE -> storeRules
            DB -> dbRules
            else -> return null
        }
        return rules.firstOrNull { it.first.matches(key) }?.second
    }

    fun filter(files: Map<String, Prefs>): Map<String, Prefs> =
        FILES.associateWith { f -> files[f].orEmpty().filterKeys { kind(f, it) != null } }

    // ---------------- JSON ----------------

    private fun enc(v: PV): JsonElement = when (v) {
        is PV.S -> buildJsonObject { put("s", v.v) }
        is PV.I -> buildJsonObject { put("i", v.v) }
        is PV.L -> buildJsonObject { put("l", v.v) }
        is PV.B -> buildJsonObject { put("b", v.v) }
        is PV.F -> buildJsonObject { put("f", v.v) }
        is PV.SS -> buildJsonObject { put("ss", buildJsonArray { v.v.sorted().forEach { add(JsonPrimitive(it)) } }) }
    }

    private fun dec(e: JsonElement): PV? {
        val o = e as? JsonObject ?: return null
        if (o.size != 1) return null
        val (t, x) = o.entries.first()
        val p = x as? JsonPrimitive
        return when (t) {
            "s" -> p?.takeIf { it.isString }?.content?.let { PV.S(it) }
            "i" -> p?.takeIf { !it.isString }?.intOrNull?.let { PV.I(it) }
            "l" -> p?.takeIf { !it.isString }?.longOrNull?.let { PV.L(it) }
            "b" -> p?.takeIf { !it.isString }?.booleanOrNull?.let { PV.B(it) }
            "f" -> p?.takeIf { !it.isString }?.doubleOrNull?.let { PV.F(it.toFloat()) }
            "ss" -> (x as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content }?.toSet()?.let { PV.SS(it) }
            else -> null
        }
    }

    fun encodeFiles(files: Map<String, Prefs>): JsonObject = buildJsonObject {
        files.forEach { (f, prefs) -> put(f, buildJsonObject { prefs.toSortedMap().forEach { (k, v) -> put(k, enc(v)) } }) }
    }

    fun decodeFiles(o: JsonObject): Map<String, Prefs> = o.mapValues { (_, e) ->
        (e as? JsonObject)?.mapNotNull { (k, v) -> dec(v)?.let { k to it } }?.toMap().orEmpty()
    }

    /** The backup's plaintext (encrypted by AccountClient before it leaves the phone). */
    fun snapshot(files: Map<String, Prefs>, createdAt: Long): String = buildJsonObject {
        put("format", FORMAT)
        put("app", "de-doom")
        put("created", createdAt)
        put("files", encodeFiles(filter(files)))
    }.toString()

    class Snapshot(val createdAt: Long, val files: Map<String, Prefs>)

    /** Null if it isn't a backup this version understands. Unknown keys are dropped. */
    fun parse(text: String): Snapshot? = runCatching {
        val o = Json.parseToJsonElement(text).jsonObject
        if ((o["format"] as? JsonPrimitive)?.intOrNull != FORMAT || (o["app"] as? JsonPrimitive)?.content != "de-doom") return null
        val created = (o["created"] as? JsonPrimitive)?.longOrNull ?: return null
        Snapshot(created, filter(decodeFiles(o["files"]!!.jsonObject)))
    }.getOrNull()
}

object RestorePlanner {
    const val MAX_EVENTS = 300 // Store.log keeps the newest 300

    /**
     * What a restore will write. [now] is applied straight away; [held] waits for "Turn on".
     * Writes are whole values, so applying a plan twice gives the same result.
     */
    class Plan(
        val now: Map<String, Prefs>,
        val held: Map<String, Prefs>,
        /** Keys this phone already had with a different value: kept as they are. */
        val kept: Int,
        /** Lists that got entries from the backup added (log, fitness, penalty list). */
        val merged: Int,
    ) {
        val restoredNow get() = now.values.sumOf { it.size }
        val heldCount get() = held.values.sumOf { it.size }
        val empty get() = restoredNow == 0 && heldCount == 0
    }

    /**
     * [local]: this phone's two files. [localInstallDay]: Store's install_day (epoch day), used to
     * tell an automatic ramp_start (set the first time this phone showed the plan) from a chosen one.
     */
    fun plan(local: Map<String, Prefs>, backup: BackupSchema.Snapshot, localInstallDay: Long?): Plan {
        val now = mutableMapOf<String, MutableMap<String, PV>>()
        val held = mutableMapOf<String, MutableMap<String, PV>>()
        var kept = 0
        var merged = 0
        for (file in BackupSchema.FILES) {
            val mine = local[file].orEmpty()
            for ((key, theirs) in backup.files[file].orEmpty()) {
                val kind = BackupSchema.kind(file, key) ?: continue
                val target = if (kind == BackupSchema.Kind.ROUTINE) held else now
                val have = mine[key]
                val write: PV? = when {
                    have == null -> theirs
                    have == theirs -> null
                    file == BackupSchema.STORE && key == "ramp_start" ->
                        // An automatic start (the day this phone was set up) gives way to the real one.
                        if (have is PV.L && have.v == localInstallDay) theirs else { kept++; null }
                    else -> mergeList(file, key, have, theirs)?.also { merged++ } ?: run {
                        if (!isList(file, key)) kept++
                        null
                    }
                }
                if (write != null) target.getOrPut(file) { mutableMapOf() }[key] = write
            }
        }
        return Plan(now, held, kept, merged)
    }

    private fun isList(file: String, key: String) =
        (file == BackupSchema.STORE && key == "events") || (file == BackupSchema.DB && (key == "fitness" || key == "options"))

    /** Union of both lists, this phone's entries first; null when the backup adds nothing. */
    private fun mergeList(file: String, key: String, have: PV, theirs: PV): PV? {
        if (!isList(file, key) || have !is PV.S || theirs !is PV.S) return null
        val a = runCatching { Json.parseToJsonElement(have.v).jsonArray }.getOrNull() ?: return null
        val b = runCatching { Json.parseToJsonElement(theirs.v).jsonArray }.getOrNull() ?: return null
        val id: (JsonElement) -> String = when (key) {
            "events" -> { e -> e.toString() } // same time, type and detail = same event
            "fitness" -> { e -> (e as? JsonObject)?.get("month")?.toString() ?: e.toString() }
            else -> { e -> (e as? JsonObject)?.get("id")?.toString() ?: e.toString() }
        }
        val seen = a.map(id).toMutableSet()
        val add = b.filter { seen.add(id(it)) }
        if (add.isEmpty()) return null
        var all = a + add
        if (key == "events") {
            all = all.sortedBy { (it as? JsonObject)?.get("at")?.let { t -> (t as? JsonPrimitive)?.longOrNull } ?: 0L }
                .takeLast(MAX_EVENTS)
        }
        return PV.S(JsonArray(all).toString())
    }

    /** A plan as JSON, for the restore journal (and for holding routines until they're turned on). */
    fun encodeWrites(w: Map<String, Prefs>): String = BackupSchema.encodeFiles(w).toString()

    fun decodeWrites(s: String): Map<String, Prefs>? =
        runCatching { BackupSchema.filter(BackupSchema.decodeFiles(Json.parseToJsonElement(s).jsonObject)) }.getOrNull()
}

/** A preferences file as typed values. On the phone: SharedPreferences; in tests: a map. */
interface KvFile {
    fun all(): Map<String, PV>
    /** All of it or none of it (SharedPreferences.commit). */
    fun commit(put: Map<String, PV> = emptyMap(), remove: Collection<String> = emptyList()): Boolean
}

/**
 * Restoring, step by step, so a crash can't leave half a restore behind:
 *  1 [begin] writes the backup into a journal in the account file;
 *  2 [finish] plans it against the phone as it is now and writes the app files;
 *  3 one commit of the account file records the restore, saves the held routines and ends the journal.
 * If the app dies before 3, [finish] runs again on the next start and plans again: values written
 * in step 2 are then already there, so nothing is applied twice and nothing newer is overwritten.
 */
class RestoreEngine(
    /** The app's own files by name (BackupSchema.FILES). */
    private val files: Map<String, KvFile>,
    /** The account's own file. */
    private val account: KvFile,
    private val installDay: () -> Long?,
    private val now: () -> Long,
) {
    companion object {
        const val JOURNAL = "journal"
        const val JOURNAL_REV = "journal_rev"
        const val JOURNAL_USER = "journal_user"
        const val HELD = "held"
        const val HELD_USER = "held_user"
        const val HELD_FROM = "held_from"
        const val REV = "rev"
        const val RESTORED_AT = "last_restore_at"
        const val NEWER = "newer_rev"
        const val PROBLEM = "problem"
        val HELD_KEYS = listOf(HELD, HELD_USER, HELD_FROM)
        private val lock = Any()
    }

    private fun str(k: String) = (account.all()[k] as? PV.S)?.v
    private fun long(k: String) = (account.all()[k] as? PV.L)?.v ?: 0L

    fun local(): Map<String, Prefs> = BackupSchema.FILES.associateWith { files[it]?.all().orEmpty() }

    private fun writeApp(w: Map<String, Prefs>) {
        for ((f, v) in w) if (v.isNotEmpty()) check(files.getValue(f).commit(v)) { "couldn't save $f" }
    }

    fun pending() = str(JOURNAL) != null

    fun begin(backupText: String, rev: Long, user: String) {
        requireNotNull(BackupSchema.parse(backupText)) { "not a backup" }
        check(account.commit(mapOf(JOURNAL to PV.S(backupText), JOURNAL_REV to PV.L(rev), JOURNAL_USER to PV.S(user))))
    }

    /** Finishes a started restore; null when there was none. */
    fun finish(): RestorePlanner.Plan? = synchronized(lock) {
        val text = str(JOURNAL) ?: return null
        val snap = BackupSchema.parse(text)
        val user = str(JOURNAL_USER)
        if (snap == null || user == null) {
            account.commit(remove = listOf(JOURNAL, JOURNAL_REV, JOURNAL_USER))
            return null
        }
        val plan = RestorePlanner.plan(local(), snap, installDay())
        writeApp(plan.now)
        val before = if (str(HELD_USER) == user) held().orEmpty() else emptyMap()
        val nextHeld = BackupSchema.FILES.associateWith { f -> before[f].orEmpty() + plan.held[f].orEmpty() }.filterValues { it.isNotEmpty() }
        val put = mutableMapOf<String, PV>(REV to PV.L(maxOf(long(REV), long(JOURNAL_REV))), RESTORED_AT to PV.L(now()))
        val remove = mutableListOf(NEWER, PROBLEM, JOURNAL, JOURNAL_REV, JOURNAL_USER)
        if (nextHeld.isEmpty()) remove += HELD_KEYS
        else put += mapOf(HELD to PV.S(RestorePlanner.encodeWrites(nextHeld)), HELD_USER to PV.S(user), HELD_FROM to PV.L(snap.createdAt))
        check(account.commit(put, remove))
        plan
    }

    fun held(): Map<String, Prefs>? =
        str(HELD)?.let { RestorePlanner.decodeWrites(it) }?.takeIf { m -> m.values.any { it.isNotEmpty() } }

    /** What a backup from this phone holds: its own values, plus held routines it doesn't have, so they aren't lost. */
    fun backupFiles(): Map<String, Prefs> {
        val local = local()
        val held = held().orEmpty()
        return BackupSchema.FILES.associateWith { f -> held[f].orEmpty() + local[f].orEmpty() }
    }

    /** Turns the held routines on. Values this phone set meanwhile stay. Returns how many were written. */
    fun turnOn(): Int = synchronized(lock) {
        val h = held() ?: return 0
        val plan = RestorePlanner.plan(local(), BackupSchema.Snapshot(0, h), installDay())
        writeApp(plan.held)
        writeApp(plan.now)
        check(account.commit(remove = HELD_KEYS))
        plan.heldCount + plan.restoredNow
    }

    fun discardHeld() = check(account.commit(remove = HELD_KEYS))
}
