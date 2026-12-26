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
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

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
        Regex("wake_min|leave_min|noalarm_unlock_min|night_end_min|alarm_days|night_days|cutoff_ramp|ramp_start|workout_start|bedtime_min") to Kind.ROUTINE,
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
            if (all == a) return null // the backup's extra entries are all older than the ones kept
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
        const val LAST_AT = "last_backup_at"
        /** When the backup waiting on the account was saved, until this phone restores it or backs up itself. */
        const val WAITING = "waiting_ts"
        /** Fingerprints of backups that were sent without an answer yet ([BackupSaver]). */
        const val SENT = "sent_hashes"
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
        // The server's newest revision as it is now, also when that is lower than ours (the server itself was
        // put back from an older copy): with the higher one every later backup would be refused.
        val put = mutableMapOf<String, PV>(REV to PV.L(long(JOURNAL_REV)), RESTORED_AT to PV.L(now()))
        val remove = mutableListOf(NEWER, PROBLEM, WAITING, JOURNAL, JOURNAL_REV, JOURNAL_USER)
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

    /** The next backup builds on the server's revision [rev]: this phone has all that is in it. */
    fun adopt(rev: Long) = check(account.commit(mapOf(REV to PV.L(rev)), listOf(NEWER, PROBLEM, WAITING)))
}

/**
 * Saving a backup without ever writing over another phone's newer one, and without mistaking this
 * phone's own backup for one. The server refuses a backup that doesn't build on its latest revision.
 * That also happens when
 *  - the answer to this phone's last backup got lost: the server has it, this phone doesn't know, or
 *  - the server was put back from its own older copy, so its revisions are lower than this phone's.
 * Both used to stop every later backup until a restore. [save] looks at what the server has: if it is
 * this phone's own, or holds nothing this phone doesn't have, the backup goes on from there.
 */
class BackupSaver(
    private val client: AccountClient,
    private val account: KvFile,
    private val engine: RestoreEngine,
    private val installDay: () -> Long?,
    private val now: () -> Long,
) {
    private companion object { const val MAX_SENT = 20 }

    private fun long(k: String) = (account.all()[k] as? PV.L)?.v ?: 0L
    private fun sent() = (account.all()[RestoreEngine.SENT] as? PV.S)?.v?.split(",")?.filter { it.isNotEmpty() }.orEmpty()
    private fun keepSent(l: List<String>) =
        account.commit(mapOf(RestoreEngine.SENT to PV.S(l.takeLast(MAX_SENT).joinToString(","))))

    private fun print(text: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    fun save(s: AccountSession): UploadResult {
        val first = send(s)
        if (first !is UploadResult.Newer) return first
        engine.adopt(ownRev(s) ?: return first)
        return send(s)
    }

    private fun send(s: AccountSession): UploadResult {
        // Routines still waiting to be turned on belong in the backup too, or they'd be lost.
        val text = BackupSchema.snapshot(engine.backupFiles(), now())
        val mark = print(text)
        keepSent(sent() + mark) // written down first: the answer may never come
        val r = client.upload(s, text, long(RestoreEngine.REV))
        when (r) {
            is UploadResult.Saved -> account.commit(
                mapOf(RestoreEngine.REV to PV.L(r.rev), RestoreEngine.LAST_AT to PV.L(r.ts)),
                listOf(RestoreEngine.NEWER, RestoreEngine.PROBLEM, RestoreEngine.WAITING, RestoreEngine.SENT),
            )
            is UploadResult.Newer -> keepSent(sent() - mark) // refused, so it can't be on the server
        }
        return r
    }

    /** The server's revision when its backup holds nothing this phone lacks; null: another phone's newer one. */
    private fun ownRev(s: AccountSession): Long? {
        val (meta, text) = try {
            client.download(s) ?: return 0L // the server has none any more
        } catch (e: AccountError) {
            if (e.kind == AccountFail.BAD_DATA) return null
            throw e
        }
        if (print(text) in sent()) return meta.rev
        // An older revision saved before this phone's last backup: the server went back in time.
        if (meta.rev < long(RestoreEngine.REV) && meta.ts <= long(RestoreEngine.LAST_AT)) return meta.rev
        val snap = BackupSchema.parse(text) ?: return null
        val plan = RestorePlanner.plan(engine.backupFiles(), snap, installDay())
        return if (plan.empty && plan.kept == 0) meta.rev else null
    }
}

/** When a once-a-day (or hourly) job may run again. */
object BackupSchedule {
    private const val SLACK_MS = 3600 * 1000L

    /** [last] far in the future means the clock was set back since: due, or it would wait until that date. */
    fun due(now: Long, last: Long, every: Long): Boolean = now - last >= every || last - now > SLACK_MS
}

/**
 * The account line in Settings and what "Needs you" says about backups. A backup that has stopped must
 * not look fine: green is only for one that works.
 */
object BackupHealth {
    enum class Tone { GOOD, PLAIN, ATTENTION }
    data class Line(val text: String, val tone: Tone)

    data class State(
        /** The signed-in account; null when signed out. */
        val user: String?,
        val auto: Boolean,
        val lastAt: Long,
        val problem: String,
        val newer: Boolean,
        /** When the backup waiting to be restored was saved; 0: none. */
        val waitingAt: Long,
        val now: Long,
    )

    /** A daily backup this old has stopped (one runs only when the app is opened, so not after one day). */
    const val LATE_MS = 3 * 24 * 3600 * 1000L

    private fun late(s: State) = s.lastAt <= 0 || s.now - s.lastAt > LATE_MS

    fun line(s: State, fmt: (Long) -> String): Line = when {
        s.user == null && s.problem.isNotEmpty() -> Line("Signed out · backups have stopped", Tone.ATTENTION)
        s.user == null -> Line("No account · sign in to back up", Tone.PLAIN)
        s.newer -> Line("Not backing up · restore the newer backup first", Tone.ATTENTION)
        s.waitingAt > 0 -> Line("Backup from ${fmt(s.waitingAt)} is ready to restore", Tone.ATTENTION)
        s.lastAt <= 0 -> Line("Signed in as ${s.user} · not backed up yet", Tone.ATTENTION)
        s.problem.isNotEmpty() -> Line("Last backup failed · backed up ${fmt(s.lastAt)}", Tone.ATTENTION)
        s.auto && late(s) -> Line("Signed in as ${s.user} · backed up ${fmt(s.lastAt)}", Tone.ATTENTION)
        else -> Line("Signed in as ${s.user} · backed up ${fmt(s.lastAt)}", Tone.GOOD)
    }

    /** Title and text of the "Needs you" row, or null when nothing waits for the person. */
    fun need(s: State, fmt: (Long) -> String): Pair<String, String>? = when {
        s.auto && s.user == null && s.problem.isNotEmpty() -> "Daily backup has stopped" to "You were signed out. Sign in again."
        s.auto && s.newer -> "Daily backup has stopped" to "Another phone saved a newer backup. Restore it first."
        !s.newer && s.user != null && s.waitingAt > 0 -> "Your backup is ready to restore" to "Saved ${fmt(s.waitingAt)}."
        s.auto && s.user != null && s.problem.isNotEmpty() && late(s) -> "Daily backup has stopped" to s.problem
        else -> null
    }
}

/** Plain lines for the "Turn on" screen, e.g. "Wake-up alarm: 6:30 am": one or more for every held routine. */
object HeldLines {
    fun of(held: Map<String, Prefs>, fmtMin: (Int) -> String): List<String> {
        val s = held[BackupSchema.STORE].orEmpty()
        val d = held[BackupSchema.DB].orEmpty()
        val out = mutableListOf<String>()
        (s["wake_min"] as? PV.I)?.let { out += "Wake-up alarm: ${fmtMin(it.v)}" }
        (s["leave_min"] as? PV.I)?.let { out += "Leave for college: ${fmtMin(it.v)}" }
        (s["noalarm_unlock_min"] as? PV.I)?.let { out += "Unlock on days without an alarm: ${fmtMin(it.v)}" }
        (s["night_end_min"] as? PV.I)?.let { out += "Night Lock ends by: ${fmtMin(it.v)}" }
        (s["alarm_days"] as? PV.S)?.let { a ->
            val days = a.v.split(",").mapNotNull { it.trim().toIntOrNull()?.takeIf { n -> n in 1..7 } }
                .sorted().joinToString(", ") { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
            out += "Alarm days: ${days.ifEmpty { "none" }}"
        }
        count(d["user_alarms"], "own alarm")?.let { out += it }
        val nights = NightDays.decode((s["night_days"] as? PV.S)?.v)
        if (nights != null) out += "Night Lock starts: ${CtlCore.nightDaysText(nights)}"
        else if ("cutoff_ramp" in s || "ramp_start" in s) out += "Bedtime cutoff plan"
        (s["bedtime_min"] as? PV.I)?.let { out += "Bedtime: ${fmtMin(it.v)}" }
        val apps = listOf("soft_apps", "hard_apps").flatMap { (s[it] as? PV.SS)?.v.orEmpty() }.toSet().size
        if ("soft_apps" in s || "hard_apps" in s) out += "Locked apps: $apps"
        if ("soft_sites" in s || "hard_sites" in s) out += "Locked websites"
        (s["lock_games"] as? PV.B)?.let { out += if (it.v) "Lock games: on" else "Lock games: off" }
        count(d["own_limits"], "daily app limit")?.let { out += it }
        count(d["lock_windows"], "app lock time")?.let { out += it }
        if ("workout_plan" in d || "workout_plan_from" in d) out += "Workout plan"
        (d["study_goal"] as? PV.I)?.let { out += "Study goal: ${it.v} minutes" }
        if ("study_goal_from" in d) out += "Study goal for later days"
        if (d.keys.any { it.startsWith("college_") }) out += "College place and time"
        if (d.keys.any { it.startsWith("sched_") }) out += "Weekly schedule"
        return out
    }

    /** "3 daily app limits"; a list that can't be counted is still named. Null when it isn't held. */
    private fun count(v: PV?, name: String): String? {
        if (v == null) return null
        val n = runCatching { Json.parseToJsonElement((v as PV.S).v).jsonArray.size }.getOrNull()
            ?: return name.replaceFirstChar { it.uppercase() } + "s"
        return "$n $name${if (n == 1) "" else "s"}"
    }
}
