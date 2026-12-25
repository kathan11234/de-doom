package com.dedoom.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * The Android side of accounts and backup (AccountCore.kt and BackupCore.kt do the rest).
 *
 * On this phone: the session token and the account's data key are sealed with a key that lives in
 * the Android Keystore and can't be copied off the phone; the password is never stored. Everything
 * is in its own preferences file ("dedoom_account"), and Android's own cloud backup is off for the app.
 *
 * Restore is a journal: the backup is written down first, then applied, then the journal is
 * removed in the same step that records the restore. If the app dies half way, the next start
 * finishes it. Applying it twice gives the same result. Routines and rules from the backup are only
 * held here until the person taps "Turn on"; nothing starts alarms or locks by itself.
 */
object Account {
    private const val PREFS = "dedoom_account"
    private const val K_USER = "user"
    private const val K_LAST_USER = "last_user"
    private const val K_TOKEN = "token_sealed"
    private const val K_DK = "dk_sealed"
    private const val K_REV = RestoreEngine.REV
    private const val K_LAST_AT = RestoreEngine.LAST_AT
    private const val K_RESTORED_AT = RestoreEngine.RESTORED_AT
    private const val K_TRY_AT = "last_try_at"
    private const val K_PROBLEM = RestoreEngine.PROBLEM
    private const val K_NEWER = RestoreEngine.NEWER
    private const val K_WAITING = RestoreEngine.WAITING
    private const val K_AUTO = "auto"
    private const val K_FAILS = "fails"
    private const val K_WAIT_UNTIL = "wait_until"
    /**
     * 0.3.9: the account that opened the app on this phone (the one-time sign-in). It stays through
     * updates, a server that can't be reached and a session the server ended; only Sign out and Delete
     * account clear it. Never backed up (it is in this file, which isn't).
     */
    private const val K_GATE = "gate_user"
    /** [K_GATE] when the user chose "Continue without account": the app opens to Home, signed out. */
    private const val NO_ACCOUNT = "\u0000none"
    private const val K_INTRO = "intro_seen"

    private const val DAY_MS = 24 * 3600 * 1000L
    private const val AUTO_RETRY_MS = 3600 * 1000L
    private const val K_SRV_AT = "server_backups_at"
    private const val K_SRV_PROBLEM = "server_backups_problem"
    private const val SRV_EVERY_MS = 6 * 3600 * 1000L

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Bumped after every change, so the screens redraw. */
    val version = mutableIntStateOf(0)
    /** The account this app run already offered a restore for (once per sign-in, not on every visit). */
    @Volatile var offeredRestoreFor: String? = null

    /** What's running now ("Signing in…"), or null. */
    val busy = mutableStateOf<String?>(null)

    private fun sp(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun file(c: Context, name: String): SharedPreferences = c.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun changed() = main.post { version.intValue++ }

    // ---------------- state ----------------

    fun user(c: Context): String? = sp(c).getString(K_USER, null)

    /** Whether the app opens straight to Home (signed in once on this phone). Offline, it still does. */
    fun gatePassed(c: Context): Boolean = sp(c).getString(K_GATE, null) != null || user(c) != null

    /**
     * Phones that were already signed in before 0.3.9 count as signed in once, so an update never asks
     * for the password again (and a later server sign-out doesn't either). Safe to call on every start.
     */
    fun migrateGate(c: Context) {
        val p = sp(c)
        val u = p.getString(K_USER, null)
        if (u != null && p.getString(K_GATE, null) == null) p.edit().putString(K_GATE, u).commit()
    }
    /** The short intro before the sign-in was read once (or this phone is past the sign-in already). */
    fun introSeen(c: Context): Boolean = sp(c).getBoolean(K_INTRO, false) || gatePassed(c)
    fun setIntroSeen(c: Context) { sp(c).edit().putBoolean(K_INTRO, true).apply(); changed() }

    /**
     * "Continue without account": the app opens to Home with no account. Everything on this phone works;
     * backup and restore ask for a sign-in in Settings › Account & backup. Sign out brings the sign-in back.
     */
    fun continueWithout(c: Context) { sp(c).edit().putString(K_GATE, NO_ACCOUNT).commit(); changed() }

    fun lastUser(c: Context): String = sp(c).getString(K_LAST_USER, "") ?: ""
    fun signedIn(c: Context) = user(c) != null
    fun lastBackupAt(c: Context) = sp(c).getLong(K_LAST_AT, 0)
    fun lastRestoreAt(c: Context) = sp(c).getLong(K_RESTORED_AT, 0)
    fun problem(c: Context): String = plainProblem(sp(c).getString(K_PROBLEM, "") ?: "")

    /** A problem saved by 0.3.9 or earlier could name the server address or an HTTP code: show it plainly. */
    private fun plainProblem(s: String): String = when {
        s.startsWith("Can't reach the server") -> "Couldn't connect. Check your internet and try again."
        s.startsWith("Signed out on the server") -> "You were signed out. Sign in again."
        s.startsWith("The server is busy") -> "Busy right now. Try again in a minute."
        s.startsWith("The server refused") || s.startsWith("Server problem") || s.startsWith("The server's answer") ->
            "Something went wrong. Try again later."
        else -> s
    }
    fun newerOnServer(c: Context) = sp(c).getLong(K_NEWER, 0) > 0
    fun auto(c: Context) = sp(c).getBoolean(K_AUTO, false)

    /** How backups are doing, for the account line in Settings and "Needs you". */
    fun health(c: Context) = BackupHealth.State(
        user(c), auto(c), lastBackupAt(c), problem(c), newerOnServer(c), sp(c).getLong(K_WAITING, 0), System.currentTimeMillis(),
    )

    fun setAuto(c: Context, on: Boolean) {
        sp(c).edit().putBoolean(K_AUTO, on).commit()
        changed()
    }

    /** Seconds the sign-in button has to wait (this phone's own count; the server keeps its own). */
    fun waitSeconds(c: Context): Long = ((sp(c).getLong(K_WAIT_UNTIL, 0) - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)

    fun server(c: Context): String = Link.server(c)

    /** Null when the server address can be used; otherwise what to do. */
    fun serverProblem(c: Context): String? {
        val s = server(c)
        return when {
            s.isBlank() -> if (Link.serverEditable) "Type the server address first: Partner › Link partner › Server." else "Couldn't connect. Try again later."
            !s.startsWith("https://") -> if (Link.serverEditable) "The server address must start with https://" else "Couldn't connect. Try again later."
            else -> null
        }
    }

    private fun client(c: Context): AccountClient {
        serverProblem(c)?.let { throw AccountError(AccountFail.OFFLINE, it) }
        return AccountClient(UrlAccountHttp(server(c)))
    }

    private fun session(c: Context): AccountSession {
        val p = sp(c)
        val user = p.getString(K_USER, null)
        val token = p.getString(K_TOKEN, null)?.let { LocalBox.open(it) }
        val dk = p.getString(K_DK, null)?.let { LocalBox.open(it) }
        if (user == null || token == null || dk == null) {
            forget(c, "Signed out on this phone. Sign in again.")
            throw AccountError(AccountFail.SIGNED_OUT, "Signed out. Sign in again.")
        }
        return AccountSession(user, token.toString(Charsets.UTF_8), dk, null)
    }

    @Volatile private var partnerKey: Pair<String, PartnerId.Mine>? = null

    /** What proves this account to the partner (PartnerId.kt), or null while signed out. */
    fun partnerKey(c: Context): PartnerId.Mine? {
        val p = sp(c)
        if (p.getString(K_USER, null) == null) return null
        val sealed = p.getString(K_DK, null) ?: return null
        partnerKey?.let { (s, k) -> if (s == sealed) return k }
        val dk = LocalBox.open(sealed) ?: return null
        return PartnerId.Mine(dk).also { partnerKey = sealed to it }
    }

    /**
     * [user] is this phone's account from now on. A different one than before starts its backup history
     * fresh, and routines held from the other account are dropped so they can't end up in this one.
     * Returns whether it was a different one.
     */
    private fun switchTo(p: SharedPreferences, e: SharedPreferences.Editor, user: String): Boolean {
        val other = p.getString(K_LAST_USER, "") != user
        if (other) {
            listOf(K_REV, K_LAST_AT, K_RESTORED_AT, K_NEWER, K_WAITING, RestoreEngine.SENT, K_TRY_AT, K_SRV_AT, K_SRV_PROBLEM).forEach { e.remove(it) }
            e.putBoolean(K_AUTO, false)
            if (p.getString(RestoreEngine.HELD_USER, null) != user) RestoreEngine.HELD_KEYS.forEach { e.remove(it) }
        }
        e.putString(K_LAST_USER, user)
        return other
    }

    private fun keep(c: Context, s: AccountSession) {
        val p = sp(c)
        val e = p.edit()
        val other = switchTo(p, e, s.user)
        // A backup this phone has never restored or added to: it waits until the person decides.
        if (s.backup != null && (other || p.getLong(K_LAST_AT, 0) == 0L && p.getLong(K_RESTORED_AT, 0) == 0L)) e.putLong(K_WAITING, s.backup.ts)
        e.putString(K_USER, s.user).putString(K_GATE, s.user)
            .putString(K_TOKEN, LocalBox.seal(s.token.toByteArray()))
            .putString(K_DK, LocalBox.seal(s.dataKey))
            .remove(K_PROBLEM).remove(K_FAILS).remove(K_WAIT_UNTIL)
            .commit()
        changed()
        // The partner knows this phone by its account ([partnerKey]).
        runCatching { Sync.changed(c) }
    }

    /**
     * Signs this phone out. Keeps the name (to fill in next time) and anything restored. With a [problem]
     * it wasn't the person's choice: the daily backup stays switched on, so it goes on after the next
     * sign-in and is shown as stopped until then.
     */
    private fun forget(c: Context, problem: String? = null) {
        sp(c).edit().remove(K_USER).remove(K_TOKEN).remove(K_DK).remove(K_NEWER)
            .apply { if (problem != null) putString(K_PROBLEM, problem) else remove(K_PROBLEM).putBoolean(K_AUTO, false) }
            .commit()
        changed()
        runCatching { Sync.changed(c) }
    }

    private fun <T> guarded(c: Context, f: () -> T): T = try {
        f()
    } catch (e: AccountError) {
        if (e.kind == AccountFail.SIGNED_OUT) forget(c, e.message)
        throw e
    }

    // ---------------- running in the background ----------------

    /** Runs [work] off the main thread, then [done] on it. One at a time. */
    fun <T> run(label: String, work: () -> T, done: (Result<T>) -> Unit) {
        if (busy.value != null) return
        busy.value = label
        exec.execute {
            val r = runCatching(work)
            main.post {
                busy.value = null
                version.intValue++
                done(r)
            }
        }
    }

    fun message(e: Throwable): String = (e as? AccountError)?.message ?: "Something went wrong. Try again."

    // ---------------- sign in, create, recover, sign out ----------------

    private fun throttled(c: Context, f: () -> AccountSession): AccountSession = limited(c) { f().also { keep(c, it) } }

    /** Runs a sign-in style call, counting wrong answers on this phone too. */
    private fun <T> limited(c: Context, f: () -> T): T {
        val w = waitSeconds(c)
        if (w > 0) throw AccountError(AccountFail.WAIT, "Too many tries. Wait ${AccountClient.waitText(w)} and try again.", w)
        return try {
            f().also { sp(c).edit().remove(K_FAILS).remove(K_WAIT_UNTIL).commit() }
        } catch (e: AccountError) {
            val p = sp(c)
            when (e.kind) {
                AccountFail.WRONG_LOGIN -> {
                    val n = p.getInt(K_FAILS, 0) + 1
                    // After 3 wrong tries this phone waits too: 30 s, doubling, at most 10 minutes.
                    val waitS = if (n < 3) 0L else minOf(30L shl minOf(n - 3, 5), 600L)
                    p.edit().putInt(K_FAILS, n).putLong(K_WAIT_UNTIL, System.currentTimeMillis() + waitS * 1000).commit()
                }
                AccountFail.WAIT -> p.edit().putLong(K_WAIT_UNTIL, System.currentTimeMillis() + e.retryAfterS * 1000).commit()
                else -> {}
            }
            throw e
        }
    }

    /** The phone's model, as shown in "Signed in on" (only letters, digits and a few marks). */
    private fun device(): String? =
        Build.MODEL.orEmpty().filter { it.isLetterOrDigit() && it.code < 128 || it in " ._()+-" }.trim().take(40).ifEmpty { null }

    fun signIn(c: Context, user: String, password: String): AccountSession =
        throttled(c) { client(c).signIn(user, password, device()) }

    fun signUp(c: Context, user: String, password: String, recoveryCode: String): AccountSession =
        client(c).signUp(user, password, recoveryCode, device()).also { keep(c, it) } // wrong passwords for another account don't hold it up

    /** Forgot password, step 1: the server checks the code. Nothing changes and nothing is saved. */
    fun recoverStart(c: Context, user: String, code: String): RecoveryTicket =
        limited(c) { client(c).recoverStart(user, code, device()) }

    /**
     * Step 2: sets [newPassword] and [newCode] (the used code stops working; other phones are signed
     * out, as before). Then back to sign-in: this phone signs in with the new password, so nothing is
     * kept from the recovery itself. Nothing on this phone is erased.
     */
    fun recoverFinish(c: Context, t: RecoveryTicket, newPassword: String, newCode: String) {
        val client = client(c)
        val s = client.recoverFinish(t, newPassword, newCode, device())
        client.signOut(s)
        val p = sp(c)
        p.edit().also { switchTo(p, it, t.user) }.remove(K_FAILS).remove(K_WAIT_UNTIL).commit()
        changed()
    }

    /** [recoverFinish] from Settings: this phone stays signed in with the new password. */
    fun recoverHere(c: Context, t: RecoveryTicket, newPassword: String, newCode: String): AccountSession =
        client(c).recoverFinish(t, newPassword, newCode, device()).also { keep(c, it) }

    fun recoverAbandon(c: Context, t: RecoveryTicket) {
        runCatching { client(c).recoverAbandon(t) }
    }

    /** Phones signed in to this account (this one marked current). */
    fun sessions(c: Context): List<SessionInfo> = guarded(c) { client(c).sessions(session(c)) }

    fun signOutOthers(c: Context): Int = guarded(c) { client(c).signOutOthers(session(c)) }

    /** The latest backup and the older ones the server keeps, newest first. */
    fun versions(c: Context): List<BackupMeta> = guarded(c) { client(c).versions(session(c)) }

    /** Signs this phone out; the app asks for the sign-in again. Settings, routines, logs and tasks stay. */
    fun signOut(c: Context) {
        val s = runCatching { session(c) }.getOrNull()
        sp(c).edit().remove(K_GATE).commit()
        forget(c)
        if (s != null) runCatching { client(c).signOut(s) }
    }

    /**
     * Deletes the account and its backup on the server (needs the password), then forgets it on
     * this phone. Settings and logs on this phone stay.
     */
    fun deleteAccount(c: Context, password: String) {
        client(c).deleteAccount(session(c), password)
        sp(c).edit().remove(K_LAST_USER).remove(K_REV).remove(K_LAST_AT).remove(K_RESTORED_AT).remove(K_TRY_AT).remove(K_GATE)
            .remove(K_WAITING).remove(RestoreEngine.SENT).commit()
        offeredRestoreFor = null
        forget(c)
    }

    /** What the server holds now (also checks this phone is still signed in). */
    fun serverBackup(c: Context): BackupMeta? = guarded(c) { client(c).backupMeta(session(c)) }

    // ---------------- this phone's data ----------------

    /** SharedPreferences seen as typed values (BackupCore's [KvFile]). */
    private class SpFile(private val p: SharedPreferences) : KvFile {
        override fun all(): Map<String, PV> = p.all.mapNotNull { (k, v) -> PV.of(v)?.let { k to it } }.toMap()
        override fun commit(put: Map<String, PV>, remove: Collection<String>): Boolean {
            val e = p.edit()
            remove.forEach { e.remove(it) }
            for ((k, v) in put) when (v) {
                is PV.S -> e.putString(k, v.v)
                is PV.I -> e.putInt(k, v.v)
                is PV.L -> e.putLong(k, v.v)
                is PV.B -> e.putBoolean(k, v.v)
                is PV.F -> e.putFloat(k, v.v)
                is PV.SS -> e.putStringSet(k, v.v)
            }
            return e.commit()
        }
    }

    private fun engine(c: Context) = RestoreEngine(
        BackupSchema.FILES.associateWith { SpFile(file(c, it)) },
        SpFile(sp(c)),
        { Store.installDay(c).toEpochDay() },
        System::currentTimeMillis,
    )

    // ---------------- back up ----------------

    sealed interface BackupOutcome {
        data object Saved : BackupOutcome
        /** Another phone saved since; restore that first. */
        data object Newer : BackupOutcome
    }

    fun backupNow(c: Context): BackupOutcome = guarded(c) {
        finishRestore(c)
        val s = session(c)
        val p = sp(c)
        p.edit().putLong(K_TRY_AT, System.currentTimeMillis()).commit()
        val known = newerOnServer(c)
        val saver = BackupSaver(client(c), SpFile(p), engine(c), { Store.installDay(c).toEpochDay() }, System::currentTimeMillis)
        try {
            when (val r = saver.save(s)) {
                is UploadResult.Saved -> {
                    Store.logTech(c, "BACKUP_SAVED", "Saved to your account")
                    BackupOutcome.Saved
                }
                is UploadResult.Newer -> {
                    p.edit().putLong(K_NEWER, r.server?.rev ?: 1)
                        .putString(K_PROBLEM, "Another phone saved a newer backup. Restore it first. Nothing was overwritten.")
                        .commit()
                    if (!known) Store.logTech(c, "BACKUP_FAILED", "Another phone saved a newer backup. Nothing was overwritten.")
                    BackupOutcome.Newer
                }
            }
        } catch (e: AccountError) {
            if (e.kind != AccountFail.SIGNED_OUT) p.edit().putString(K_PROBLEM, e.message).commit()
            Store.logTech(c, "BACKUP_FAILED", e.message ?: "Couldn't save the backup")
            throw e
        } finally {
            changed()
        }
    }

    /** What is wrong with the server's own backups, for the owner's account only (else null). */
    fun serverBackupProblem(c: Context): String? = sp(c).getString(K_SRV_PROBLEM, null)?.takeIf { it.isNotEmpty() }

    /**
     * Asks, at most every 6 hours, whether the server's own backups are fine (only the owner's account gets
     * an answer). A new problem goes in Logs once, and Settings shows it until it is fixed.
     */
    private fun checkServerBackups(app: Context) {
        val p = sp(app)
        val now = System.currentTimeMillis()
        if (!BackupSchedule.due(now, p.getLong(K_SRV_AT, 0), SRV_EVERY_MS)) return
        p.edit().putLong(K_SRV_AT, now).apply()
        exec.execute {
            val old = serverBackupProblem(app)
            // No answer about the backups ("not the owner") clears a known problem only when the server
            // otherwise knows this phone: a hiccup must not hide it.
            val st = runCatching {
                val s = session(app)
                client(app).serverBackups(s).also { if (it == null && old != null) client(app).backupMeta(s) }
            }.getOrElse { return@execute }
            val problem = st?.problem
            if (problem == old) return@execute
            p.edit().putString(K_SRV_PROBLEM, problem ?: "").apply()
            if (problem != null) Store.logTech(app, "BACKUP_SERVER", "Server backups need a look: $problem")
            else if (st != null) Store.logTech(app, "BACKUP_SERVER", "Server backups are working again")
            changed()
        }
    }

    /**
     * Daily backup when it's switched on, in the background. Never overwrites a newer backup; while one is on
     * the server it still looks once a day, because it may turn out to be this phone's own ([BackupSaver]).
     */
    fun maybeAutoBackup(c: Context) {
        val app = c.applicationContext
        val p = sp(app)
        val now = System.currentTimeMillis()
        if (signedIn(app)) checkServerBackups(app)
        if (!auto(app) || !signedIn(app) || busy.value != null) return
        if (!BackupSchedule.due(now, lastBackupAt(app), DAY_MS)) return
        if (!BackupSchedule.due(now, p.getLong(K_TRY_AT, 0), if (newerOnServer(app)) DAY_MS else AUTO_RETRY_MS)) return
        exec.execute { runCatching { backupNow(app) } }
    }

    // ---------------- restore ----------------

    /** [latestRev] is the server's newest revision (the next backup builds on it), even when
     *  [meta] is an older version being restored. */
    class Preview(val meta: BackupMeta, val text: String, val plan: RestorePlanner.Plan, val createdAt: Long, val latestRev: Long = meta.rev)

    /** Downloads the backup and works out what a restore would do. Null: no backup yet. */
    fun preview(c: Context, rev: Long? = null): Preview? = guarded(c) {
        finishRestore(c)
        val s = session(c)
        val (meta, text) = client(c).download(s, rev) ?: return@guarded null
        val latest = if (rev == null) meta.rev else client(c).backupMeta(s)?.rev ?: meta.rev
        val snap = BackupSchema.parse(text) ?: throw AccountError(AccountFail.BAD_DATA, "This backup is from a newer de-doom. Update the app first.")
        val e = engine(c)
        Preview(meta, text, RestorePlanner.plan(e.local(), snap, Store.installDay(c).toEpochDay()), snap.createdAt, latest)
    }

    /**
     * After looking at the latest backup: [pv] adds nothing to this phone, or there is none at all (null).
     * Backups go on from there instead of waiting for a restore that has nothing to do.
     */
    fun nothingToRestore(c: Context, pv: Preview?) {
        if (pv != null || newerOnServer(c)) engine(c).adopt(pv?.latestRev ?: 0L)
        changed()
    }

    /** Applies [pv]. Fills in only what this phone doesn't have; routines wait for [turnOn]. */
    fun restore(c: Context, pv: Preview) {
        val user = user(c) ?: throw AccountError(AccountFail.SIGNED_OUT, "Signed out. Sign in again.")
        engine(c).begin(pv.text, pv.latestRev, user)
        finishRestore(c)
    }

    /** Finishes a restore the app didn't get to finish. Safe to call at any time; does nothing usually. */
    fun finishRestore(c: Context) {
        val plan = engine(c).finish() ?: return
        runCatching {
            Store.log(c, "RESTORE", "Restored from backup: ${plan.restoredNow} added, ${plan.heldCount} waiting to turn on, ${plan.kept} kept as on this phone")
            if (Link.paired(c)) Sync.changed(c)
        }
        changed()
    }

    // ---------------- held routines ----------------

    fun held(c: Context): Map<String, Prefs>? = engine(c).held()

    fun hasHeld(c: Context) = held(c) != null

    /** Plain lines for the "Turn on" screen, e.g. "Wake-up alarm: 6:30 am". */
    fun describeHeld(c: Context): List<String> = held(c)?.let { HeldLines.of(it, Night::fmtMin) }.orEmpty()

    /**
     * Turns the held routines on: cutoff and locks apply, and alarm times and days are saved (they ring only
     * if the Alarms switch on this phone is on; a restore never turns it on). What this phone already set stays.
     */
    fun turnOn(c: Context): Int {
        // Like every other change to the night: one that has already begun stays as it is.
        runCatching { Night.holdTonight(c) }
        var n = 0
        // A restored wake alarm counts from the next morning too, never for one already over.
        Night.editWake(c) { n = engine(c).turnOn() }
        if (n > 0) {
            // Restored limits and lock windows apply now, not when the guard next restarts.
            runCatching { DayPlan.reload(c) }
            runCatching { Enforcer.apply(c) }
            Store.log(c, "RESTORE_ON", "Turned on $n restored routine ${if (n == 1) "setting" else "settings"}")
            runCatching { Scheduler.scheduleAll(c) }
            if (Link.paired(c)) runCatching { Sync.changed(c) }
        }
        changed()
        return n
    }

    fun discardHeld(c: Context) {
        engine(c).discardHeld()
        Store.log(c, "RESTORE_SKIP", "Didn't turn on restored routines")
        changed()
    }

    fun fmtWhen(ms: Long): String = if (ms <= 0) "Never" else Night.fmtDayTime(Night.fromMillis(ms))
}

/** Seals small secrets with an AES key kept in the Android Keystore (it can't leave the phone). */
private object LocalBox {
    private const val ALIAS = "dedoom_account_v1"
    private val AAD = "de-doom/v1/local-session".toByteArray()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }

    fun seal(plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(AAD)
        return AccountCrypto.b64(c.iv + c.doFinal(plain))
    }

    fun open(sealed: String): ByteArray? = runCatching {
        val all = AccountCrypto.unb64(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        c.updateAAD(AAD)
        c.doFinal(all, 12, all.size - 12)
    }.getOrNull()
}
