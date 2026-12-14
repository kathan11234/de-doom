package com.dedoom.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** What Settings › App updates shows. */
sealed interface UpdateUi {
    data object Idle : UpdateUi
    data object Checking : UpdateUi
    data class UpToDate(val at: Long) : UpdateUi
    data class Available(val offer: UpdateOffer) : UpdateUi
    data class Downloading(val offer: UpdateOffer, val done: Long) : UpdateUi
    /** Handed to Android's installer; its own screen asks the user to confirm. */
    data class Installing(val offer: UpdateOffer) : UpdateUi
    data class Failed(val message: String, val offer: UpdateOffer?) : UpdateUi
}

/**
 * Checks the de-doom server's update list (rules in UpdateCore.kt) every time the app is opened or
 * comes back to the front, in the background from the lock guard (at most every 6 hours, with a
 * notification once per version), and when asked in Settings. When the newest check finds a higher
 * build, [required] is set and the whole app is covered by the update screen (UpdateGate.kt) until it
 * is installed; when the check fails the app is used normally. Installs only through Android's normal
 * installer, which always asks the user to confirm: nothing is installed silently. If the in-app
 * download or the installer fails, [browserFallback] asks the update screen to open the APK link in
 * the browser instead (see app-standard.md, section 4).
 */
object Updater {
    private const val TAG = "DeDoomUpdate"
    private const val PREFS = "updates"
    private const val K_NEXT_AUTO = "next_auto"
    private const val K_BLOCKED = "blocked_until"
    private const val K_LAST_MANUAL = "last_manual"
    private const val K_LAST_OK = "last_ok"
    private const val K_OFFER = "offer"
    private const val K_NOTIFIED = "notified_vc"
    const val ACTION_STATUS = "com.dedoom.app.UPDATE_STATUS"
    const val EXTRA_OPEN = "open_updates"

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val json = Json { ignoreUnknownKeys = true }

    val ui = mutableStateOf<UpdateUi>(UpdateUi.Idle)
    /**
     * The update the newest successful check found: while set, the update screen covers the app.
     * Null when up to date, and when the check failed (no internet, server down): then the app works.
     */
    val required = mutableStateOf<UpdateOffer?>(null)
    /** The APK link to open in the browser once, after the in-app download or the installer failed. */
    val browserFallback = mutableStateOf<String?>(null)
    private var loaded = false
    /** The install session this process committed last; reports about older sessions are ignored. */
    @Volatile private var session = -1

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun hop(c: Context): Hop = UpdateDebug.hop(c) ?: HttpsHop
    private fun post(s: UpdateUi) = main.post { ui.value = s }

    /** Restores the last known state once, and drops a stored offer that is already installed. */
    fun load(c: Context) {
        val app = runCatching { installed(c) }.getOrNull() ?: return
        val p = prefs(c)
        val offer = p.getString(K_OFFER, null)?.let { runCatching { json.decodeFromString(UpdateOffer.serializer(), it) }.getOrNull() }
        if (offer == null || offer.versionCode <= app.versionCode) {
            if (offer != null) p.edit().remove(K_OFFER).apply()
            File(c.cacheDir, "updates").deleteRecursively()
        }
        if (loaded) return
        loaded = true
        ui.value = when {
            offer != null && offer.versionCode > app.versionCode -> UpdateUi.Available(offer)
            p.getLong(K_LAST_OK, 0L) > 0 -> UpdateUi.UpToDate(p.getLong(K_LAST_OK, 0L))
            else -> UpdateUi.Idle
        }
    }

    /** Called by the lock guard and when the app comes to the front; does nothing unless a check is due. */
    fun autoCheck(c: Context) {
        load(c)
        if (Clock.fixture(c) && UpdateDebug.hop(c) == null) return // test fixture mode stays offline
        val now = System.currentTimeMillis()
        val p = prefs(c)
        if (!UpdateSchedule.autoDue(now, p.getLong(K_NEXT_AUTO, 0L))) return
        if (now < p.getLong(K_BLOCKED, 0L) && p.getLong(K_BLOCKED, 0L) - now <= 24 * 3600_000L) return
        if (!busy.compareAndSet(false, true)) return
        // Reserve the slot first, so quick resumes can't start a second check.
        p.edit().putLong(K_NEXT_AUTO, now + UpdateSchedule.AUTO_EVERY_MS).apply()
        exec.execute { runCheck(c.applicationContext, manual = false, thenInstall = false) }
    }

    /** Every time the app is opened or comes back to the front: no 6-hour wait, no notification. */
    fun checkOnOpen(c: Context) {
        load(c)
        if (Clock.fixture(c) && UpdateDebug.hop(c) == null) return // test fixture mode stays offline
        val now = System.currentTimeMillis()
        val p = prefs(c)
        // The server asked the app to wait: keep what the last check said.
        if (now < p.getLong(K_BLOCKED, 0L) && p.getLong(K_BLOCKED, 0L) - now <= 24 * 3600_000L) return
        if (!busy.compareAndSet(false, true)) return // a check or an install is already running
        p.edit().putLong(K_NEXT_AUTO, now + UpdateSchedule.AUTO_EVERY_MS).apply()
        exec.execute { runCheck(c.applicationContext, manual = false, thenInstall = false, notify = false) }
    }

    /** Settings › Check for updates. Returns a message instead when the user has to wait. */
    fun checkNow(c: Context, thenInstall: Boolean = false): String? {
        load(c)
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val wait = UpdateSchedule.manualWait(now, p.getLong(K_LAST_MANUAL, 0L), p.getLong(K_BLOCKED, 0L))
        if (wait > 0) {
            return if (wait > UpdateSchedule.MANUAL_GAP_MS) "Too many checks. Try again in ${(wait + 59_999) / 60_000} min."
            else "Just checked. Try again in ${(wait + 999) / 1000} s."
        }
        if (!busy.compareAndSet(false, true)) return "Already working on it."
        p.edit().putLong(K_LAST_MANUAL, now).apply()
        ui.value = UpdateUi.Checking
        exec.execute { runCheck(c.applicationContext, manual = true, thenInstall = thenInstall) }
        return null
    }

    private fun runCheck(c: Context, manual: Boolean, thenInstall: Boolean, notify: Boolean = !manual) {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        var installNext: UpdateOffer? = null
        try {
            val result = UpdateFeed.check(hop(c), Link.server(c), installed(c), now)
            p.edit().putLong(K_NEXT_AUTO, UpdateSchedule.nextAuto(now, null)).putLong(K_LAST_OK, now).apply()
            when (result) {
                CheckResult.UpToDate -> {
                    Log.i(TAG, "check: up to date")
                    p.edit().remove(K_OFFER).apply()
                    post(UpdateUi.UpToDate(now))
                    main.post { required.value = null }
                }
                is CheckResult.Available -> {
                    val o = result.offer
                    Log.i(TAG, "check: update available ${o.versionName} (${o.versionCode})")
                    p.edit().putString(K_OFFER, json.encodeToString(UpdateOffer.serializer(), o)).apply()
                    // An install already under way keeps its own state; the update screen stays up either way.
                    main.post {
                        val cur = ui.value
                        if (cur !is UpdateUi.Downloading && cur !is UpdateUi.Installing) ui.value = UpdateUi.Available(o)
                        required.value = o
                    }
                    if (notify && p.getLong(K_NOTIFIED, 0L) != o.versionCode) {
                        p.edit().putLong(K_NOTIFIED, o.versionCode).apply()
                        Notif.update(c, o.versionName)
                    }
                    if (thenInstall) installNext = o
                }
            }
        } catch (e: UpdateError) {
            Log.w(TAG, "check failed: ${e.kind} ${e.message}")
            val edit = p.edit().putLong(K_NEXT_AUTO, UpdateSchedule.nextAuto(now, e))
            if (e.kind == UpdateFail.RATE_LIMITED) edit.putLong(K_BLOCKED, UpdateSchedule.blockedUntil(now, e))
            edit.apply()
            main.post { required.value = null } // no answer from the server: the app stays usable
            // Automatic checks fail quietly; a manual check says why.
            if (manual) post(UpdateUi.Failed(forUser(e, installing = false), storedOffer(c)))
        } catch (e: Exception) {
            Log.w(TAG, "check failed", e)
            p.edit().putLong(K_NEXT_AUTO, now + UpdateSchedule.RETRY_OFFLINE_MS).apply()
            main.post { required.value = null }
            if (manual) post(UpdateUi.Failed("Update check failed. Try again later.", storedOffer(c)))
        } finally {
            busy.set(false)
        }
        installNext?.let { main.post { install(c, it) } }
    }

    private fun storedOffer(c: Context): UpdateOffer? =
        prefs(c).getString(K_OFFER, null)?.let { runCatching { json.decodeFromString(UpdateOffer.serializer(), it) }.getOrNull() }

    /** Downloads, verifies and hands the update to Android's installer (which asks the user to confirm). */
    fun install(c: Context, offer: UpdateOffer) {
        if (!busy.compareAndSet(false, true)) return
        val app = c.applicationContext
        ui.value = UpdateUi.Downloading(offer, 0L)
        browserFallback.value = null
        exec.execute {
            // A failed download or installer falls back to the browser. A download this app refused
            // (wrong key, package or version, or a changed server address) does not: Android would
            // refuse it too, or install something that isn't this app.
            var refused = false
            try {
                val apk = download(app, offer)
                refused = true
                verifyDownloaded(app, offer, apk)
                refused = false
                commit(app, apk, offer)
                Log.i(TAG, "install: handed ${offer.versionCode} to the system installer")
                post(UpdateUi.Installing(offer))
            } catch (e: UpdateError) {
                Log.w(TAG, "install stopped: ${e.kind} ${e.message}")
                File(app.cacheDir, "updates").deleteRecursively()
                post(UpdateUi.Failed(forUser(e, installing = true), offer))
                if (!refused && e.kind != UpdateFail.UNTRUSTED) openInBrowser(offer)
            } catch (e: Exception) {
                Log.w(TAG, "install stopped", e)
                File(app.cacheDir, "updates").deleteRecursively()
                post(UpdateUi.Failed("The update couldn't be installed. Try again later.", offer))
                if (!refused) openInBrowser(offer)
            } finally {
                busy.set(false)
            }
        }
    }

    /**
     * What the person sees when a check or install stops. The detailed reason (addresses, HTTP codes,
     * hashes, signers, version codes) goes to the log only; the screen gets a plain next step.
     */
    private fun forUser(e: UpdateError, installing: Boolean): String = when (e.kind) {
        UpdateFail.OFFLINE -> "Couldn't connect. Check your internet and try again."
        UpdateFail.RATE_LIMITED -> "Too many checks. Try again later."
        UpdateFail.INVALID, UpdateFail.UNTRUSTED ->
            if (installing) "This update couldn't be verified. Try again later." else "Couldn't check for updates. Try again later."
        UpdateFail.NO_SERVER -> if (Link.serverEditable) e.message ?: "Couldn't check for updates." else "Couldn't check for updates. Try again later."
        UpdateFail.HTTP ->
            if (installing) "Couldn't download the update. Try again later." else "Couldn't check for updates. Try again later."
    }

    private fun openInBrowser(offer: UpdateOffer) = main.post { browserFallback.value = offer.apkUrl }

    private fun download(c: Context, offer: UpdateOffer): File {
        val dir = File(c.cacheDir, "updates")
        dir.deleteRecursively()
        dir.mkdirs()
        // Only from the server the phone uses now: if the address changed since the check, look again.
        val base = UpdateFeed.downloadBase(Link.server(c))
        if (base == null || !offer.apkUrl.startsWith(base)) {
            throw UpdateError(UpdateFail.UNTRUSTED, "The server address changed. Check for updates again.")
        }
        val part = File(dir, "update.apk.part")
        var shown = 0L
        UpdateNet.get(hop(c), offer.apkUrl, base, UpdateFeed.ACCEPT_FILE, offer.size, System.currentTimeMillis()) { input ->
            part.outputStream().use { out ->
                UpdateFeed.copyVerified(input, out, offer.size, offer.sha256) { done ->
                    if (done - shown >= 256 * 1024 || done == offer.size) {
                        shown = done
                        post(UpdateUi.Downloading(offer, done))
                    }
                }
            }
        }
        val apk = File(dir, "update-${offer.versionCode}.apk")
        if (!part.renameTo(apk)) throw UpdateError(UpdateFail.INVALID, "Couldn't save the download")
        return apk
    }

    /** Reads the downloaded file the way Android will: package, version and signer must all fit. */
    private fun verifyDownloaded(c: Context, offer: UpdateOffer, apk: File) {
        @Suppress("DEPRECATION")
        val info: PackageInfo = c.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw UpdateError(UpdateFail.INVALID, "The download isn't a valid app package")
        val si = info.signingInfo
        val current = si?.apkContentsSigners?.map { certSha(it) }?.toSet().orEmpty()
        val history = if (si != null && !si.hasMultipleSigners()) si.signingCertificateHistory?.map { certSha(it) }.orEmpty() else emptyList()
        val why = UpdateFeed.verifyApk(offer, installed(c), info.packageName, info.longVersionCode, current, history)
        if (why != null) throw UpdateError(UpdateFail.INVALID, "Not installed: $why.")
    }

    private fun commit(c: Context, apk: File, offer: UpdateOffer) {
        val installer = c.packageManager.packageInstaller
        // An earlier attempt whose install screen was closed may still be open: drop it first
        // (forgetting it first, so its "aborted" report can't touch this attempt).
        session = -1
        installer.mySessions.filter { it.appPackageName == c.packageName }
            .forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Always show Android's confirmation, even where an update could otherwise go through silently.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        session = id
        try {
            installer.openSession(id).use { s ->
                apk.inputStream().use { input ->
                    s.openWrite("base.apk", 0, apk.length()).use { out ->
                        // Checked again while copying, so the file can't change between check and install.
                        UpdateFeed.copyVerified(input, out, offer.size, offer.sha256)
                        s.fsync(out)
                    }
                }
                val i = Intent(c, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                // Mutable: the installer adds the status. The intent is explicit to our own receiver.
                val pi = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    internal fun isCurrent(sessionId: Int) = sessionId == session

    internal fun onInstallStatus(c: Context, sessionId: Int, status: Int, message: String?) {
        Log.i(TAG, "installer status $status for session $sessionId ${message.orEmpty()}")
        if (!isCurrent(sessionId)) return
        val offer = storedOffer(c)
        val text = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Install cancelled."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Android refused the update: it conflicts with the installed app."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Android refused the update: it isn't compatible with this phone."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage to install the update."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the install."
            else -> "The update wasn't installed."
        }
        // The verified download stays until the next attempt replaces it or the update is installed.
        if (text != null) post(UpdateUi.Failed(text, offer))
        // The user closed Android's screen: they can tap Update again. Any other failure: the browser.
        if (text != null && status != PackageInstaller.STATUS_FAILURE_ABORTED && offer != null) openInBrowser(offer)
    }

    fun installed(c: Context): InstalledApp {
        @Suppress("DEPRECATION")
        val pi = c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = pi.signingInfo?.apkContentsSigners?.map { certSha(it) }?.toSet().orEmpty()
        return InstalledApp(c.packageName, pi.longVersionCode, signers)
    }

    fun installedName(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName
    }.getOrNull() ?: "?"

    private fun certSha(s: Signature) = UpdateFeed.hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
}

/** Status from Android's installer for a session this app committed. Not exported. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Updater.ACTION_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && !Updater.isCurrent(sessionId)) return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Android's own confirmation screen. Shown, never skipped.
            val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                try {
                    c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Updater.onInstallStatus(c, sessionId, PackageInstaller.STATUS_FAILURE, "couldn't open the installer")
                }
            }
            return
        }
        Updater.onInstallStatus(c, sessionId, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
