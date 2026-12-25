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
    private const val K_AUTO = "auto_on"
    /** The Update session Android is working on (0.4.2): kept, so its answer counts after de-doom was closed meanwhile. */
    private const val K_SESSION = "install_session"
    /** 0.4.1: auto-update was switched on once for every phone; turning it off afterwards still sticks. */
    private const val K_AUTO_VC = "auto_vc"           // the verified update waiting to be installed
    private const val K_AUTO_FAILS = "auto_fails"
    private const val K_AUTO_NEXT = "auto_next"       // no install attempt before this time
    private const val K_AUTO_STOP_VC = "auto_stop_vc" // this version won't be tried again automatically
    private const val K_AUTO_STOP_WHY = "auto_stop_why"
    private const val K_AUTO_PROMPTED_VC = "auto_prompted_vc"
    private const val K_AUTO_SESSION = "auto_session"
    private const val K_DONE_VC = "done_vc"
    private const val K_DONE_NAME = "done_name"
    private const val K_DONE_AT = "done_at"
    private const val K_SEEN_VC = "seen_vc"
    private const val K_SEEN_AT = "seen_at"
    const val ACTION_STATUS = "com.dedoom.app.UPDATE_STATUS"
    const val ACTION_AUTO_TICK = "com.dedoom.app.UPDATE_AUTO_TICK"
    const val EXTRA_AUTO = "auto"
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
    private val loaded = AtomicBoolean(false)
    /** The install session this process committed last; reports about older sessions are ignored. */
    @Volatile private var session = -1

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun hop(c: Context): Hop = UpdateDebug.hop(c) ?: HttpsHop
    private fun post(s: UpdateUi) = main.post { ui.value = s }

    /**
     * Restores the last known state, and drops a stored offer that is already installed: once per app start (a
     * new version always is one), and off the main thread, because it reads and hashes the app's own signature.
     * Ahead of any check, which runs on the same thread.
     */
    fun load(c: Context) {
        if (!loaded.compareAndSet(false, true)) return
        val app = c.applicationContext
        exec.execute { restore(app) }
    }

    private fun restore(c: Context) {
        runCatching { afterUpdate(c) }
        runCatching { noteVersion(c) }
        val app = runCatching { installed(c) }.getOrNull() ?: return
        val p = prefs(c)
        val offer = p.getString(K_OFFER, null)?.let { runCatching { json.decodeFromString(UpdateOffer.serializer(), it) }.getOrNull() }
        if (offer == null || offer.versionCode <= app.versionCode) {
            if (offer != null) p.edit().remove(K_OFFER).apply()
            File(c.cacheDir, "updates").deleteRecursively()
        }
        val last = when {
            offer != null && offer.versionCode > app.versionCode -> UpdateUi.Available(offer)
            p.getLong(K_LAST_OK, 0L) > 0 -> UpdateUi.UpToDate(p.getLong(K_LAST_OK, 0L))
            else -> return
        }
        main.post { if (ui.value == UpdateUi.Idle) ui.value = last }
    }

    /** Called by the lock guard and when the app comes to the front; does nothing unless a check is due. */
    fun autoCheck(c: Context) {
        load(c)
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
        var autoNext: UpdateOffer? = null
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
                    if (p.getLong(K_SEEN_VC, 0L) != o.versionCode) p.edit().putLong(K_SEEN_VC, o.versionCode).putLong(K_SEEN_AT, now).apply()
                    val auto = autoOn(c)
                    // Auto-update on: no update screen for a routine release, it installs itself
                    // ([autoPrepare]); only an update stuck for a week gets the screen (UpdateWindow.gate).
                    // Android asked for a confirmation for this one ([onAutoConfirm]): the update screen
                    // asks for it when the app is opened, instead of a notification.
                    val askedAndroid = auto && p.getLong(K_AUTO_VC, 0L) == o.versionCode && p.getLong(K_AUTO_PROMPTED_VC, 0L) == o.versionCode
                    val gate = UpdateWindow.gate(auto, p.getLong(K_SEEN_AT, now), now) || askedAndroid
                    // An install already under way keeps its own state.
                    main.post {
                        val cur = ui.value
                        if (cur !is UpdateUi.Downloading && cur !is UpdateUi.Installing) ui.value = UpdateUi.Available(o)
                        required.value = if (gate) o else null
                    }
                    if (auto) autoNext = o
                    if (!auto && notify && p.getLong(K_NOTIFIED, 0L) != o.versionCode) {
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
            if (manual) post(UpdateUi.Failed(UpdateText.forUser(e, installing = false, online(c), Link.serverEditable), storedOffer(c)))
        } catch (e: Exception) {
            Log.w(TAG, "check failed", e)
            p.edit().putLong(K_NEXT_AUTO, now + UpdateSchedule.RETRY_OFFLINE_MS).apply()
            main.post { required.value = null }
            if (manual) post(UpdateUi.Failed("Update check failed. Try again later.", storedOffer(c)))
        } finally {
            busy.set(false)
        }
        installNext?.let { main.post { install(c, it) } }
        autoNext?.let { o -> exec.execute { autoPrepare(c, o) } }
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
                val apk = ready(app, offer) ?: download(app, offer)
                refused = true
                verifyDownloaded(app, offer, apk)
                refused = false
                Store.logTech(app, "APP_UPDATE_DOWNLOADED", "Version ${offer.versionName} downloaded and checked")
                commit(app, apk, offer)
                Log.i(TAG, "install: handed ${offer.versionCode} to the system installer")
                post(UpdateUi.Installing(offer))
            } catch (e: UpdateError) {
                Log.w(TAG, "install stopped: ${e.kind} ${e.message}")
                File(app.cacheDir, "updates").deleteRecursively()
                Store.logTech(app, "APP_UPDATE_FAILED", "Version ${offer.versionName}: ${UpdateText.forUser(e, installing = true, online(c), Link.serverEditable)}")
                post(UpdateUi.Failed(UpdateText.forUser(e, installing = true, online(c), Link.serverEditable), offer))
                if (!refused && e.kind != UpdateFail.UNTRUSTED && e.kind != UpdateFail.STORAGE) openInBrowser(offer)
            } catch (e: Exception) {
                Log.w(TAG, "install stopped", e)
                File(app.cacheDir, "updates").deleteRecursively()
                Store.logTech(app, "APP_UPDATE_FAILED", "Version ${offer.versionName}: the update couldn't be installed")
                post(UpdateUi.Failed("The update couldn't be installed. Try again later.", offer))
                if (!refused) openInBrowser(offer)
            } finally {
                busy.set(false)
            }
        }
    }

    private fun openInBrowser(offer: UpdateOffer) = main.post { browserFallback.value = offer.apkUrl }

    /** The update as already downloaded, by auto-update or an install that was closed; null if there is none or it is damaged. */
    private fun ready(c: Context, offer: UpdateOffer): File? =
        listOf(readyFile(c, offer.versionCode), File(File(c.cacheDir, "updates"), "update-${offer.versionCode}.apk")).firstOrNull { f ->
            f.isFile && f.length() == offer.size && runCatching {
                f.inputStream().use { UpdateFeed.copyVerified(it, NoOutput, offer.size, offer.sha256) }
            }.isSuccess
        }

    private object NoOutput : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    private fun download(c: Context, offer: UpdateOffer): File {
        val dir = File(c.cacheDir, "updates")
        dir.deleteRecursively()
        dir.mkdirs()
        // Only from the server the phone uses now: if the address changed since the check, look again.
        val base = UpdateFeed.downloadBase(Link.server(c))
        if (base == null || !offer.apkUrl.startsWith(base)) {
            throw UpdateError(UpdateFail.UNTRUSTED, "The server address changed. Check for updates again.")
        }
        UpdateText.space(offer.size, dir.usableSpace)?.let { throw it }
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

    private fun commit(c: Context, apk: File, offer: UpdateOffer, auto: Boolean = false) {
        val installer = c.packageManager.packageInstaller
        // An earlier attempt whose install screen was closed may still be open: drop it first
        // (forgetting it first, so its "aborted" report can't touch this attempt).
        session = -1
        prefs(c).edit().remove(K_SESSION).apply()
        installer.mySessions.filter { it.appPackageName == c.packageName }
            .forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Update now / the update screen: always Android's confirmation. Auto-update: none where
            // Android allows an app to update itself (Android 12+, same key, UPDATE_PACKAGES_WITHOUT_USER_ACTION);
            // where it doesn't, Android answers PENDING_USER_ACTION and the person confirms (onAutoConfirm).
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(
                if (auto && !UpdateDebug.forcePrompt(c)) PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                else PackageInstaller.SessionParams.USER_ACTION_REQUIRED,
            )
        }
        val id = installer.createSession(params)
        session = id
        if (auto) prefs(c).edit().putInt(K_AUTO_SESSION, id).apply() else prefs(c).edit().putInt(K_SESSION, id).apply()
        try {
            installer.openSession(id).use { s ->
                apk.inputStream().use { input ->
                    s.openWrite("base.apk", 0, apk.length()).use { out ->
                        // Checked again while copying, so the file can't change between check and install.
                        UpdateFeed.copyVerified(input, out, offer.size, offer.sha256)
                        s.fsync(out)
                    }
                }
                val i = Intent(c, UpdateReceiver::class.java).setAction(ACTION_STATUS).putExtra(EXTRA_AUTO, auto)
                // Mutable: the installer adds the status. The intent is explicit to our own receiver.
                val pi = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /**
     * The Update session Android is answering about. Also after Android (Samsung especially) closed
     * de-doom while its install screen was open: the id is kept, so the answer isn't dropped silently.
     */
    internal fun isCurrent(sessionId: Int, c: Context? = null) =
        sessionId != -1 && (sessionId == session || (c != null && prefs(c).getInt(K_SESSION, -1) == sessionId))

    internal fun isAutoSession(c: Context, sessionId: Int) = sessionId != -1 && prefs(c).getInt(K_AUTO_SESSION, -1) == sessionId

    internal fun onInstallStatus(c: Context, sessionId: Int, status: Int, message: String?) {
        Log.i(TAG, "installer status $status for session $sessionId ${message.orEmpty()}")
        if (!isCurrent(sessionId, c)) return
        val offer = storedOffer(c)
        val text = when (status) {
            PackageInstaller.STATUS_SUCCESS -> null
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Install cancelled."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Android refused the update: it conflicts with the installed app."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Android refused the update: it isn't compatible with this phone."
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateText.NO_SPACE
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the install."
            else -> "The update wasn't installed."
        }
        // The verified download stays until the next attempt replaces it or the update is installed.
        if (text != null) post(UpdateUi.Failed(text, offer))
        // Logs (sent to the partner since 0.4.1) say why, with Android's own reason.
        if (text != null) {
            val why = message?.takeIf { it.isNotBlank() }?.let { " Android: ${it.take(160)}" }.orEmpty()
            Store.logTech(c, "APP_UPDATE_FAILED", "Version ${offer?.versionName.orEmpty()}: $text (status $status).$why")
        }
        if (status != PackageInstaller.STATUS_SUCCESS) prefs(c).edit().remove(K_SESSION).apply()
        // The user closed Android's screen: they can tap Update again. Any other failure: the browser
        // (not for a full phone: it would load the same file again).
        if (text != null && status != PackageInstaller.STATUS_FAILURE_ABORTED && status != PackageInstaller.STATUS_FAILURE_STORAGE && offer != null) openInBrowser(offer)
    }

    // ============================== auto-update (0.3.11) ==============================

    /** What Settings › Updates › Auto-update shows; bumped whenever the auto state changes. */
    val autoVersion = mutableStateOf(0)
    private fun autoChanged() = main.post { autoVersion.value++ }

    /**
     * On by default: updates download, are verified and install by themselves, with no notification and
     * no update screen. Turned off in Settings, it stays off (build 64: no longer switched back on once).
     */
    fun autoOn(c: Context): Boolean = prefs(c).getBoolean(K_AUTO, true)

    /** Android lets this app install packages (the one-time "Allow from this source"). */
    fun canInstall(c: Context) = c.packageManager.canRequestPackageInstalls()

    /** Android's own "Install unknown apps" screen for de-doom: the normal system setup. */
    fun openInstallSettings(c: Context) {
        runCatching {
            c.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${c.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun setAuto(c: Context, on: Boolean) {
        val p = prefs(c)
        p.edit().putBoolean(K_AUTO, on).apply()
        if (on) {
            // A version stopped earlier (cancelled, refused) may be tried once more now that it was turned on again.
            p.edit().remove(K_AUTO_STOP_VC).remove(K_AUTO_STOP_WHY).remove(K_AUTO_FAILS).remove(K_AUTO_NEXT).remove(K_AUTO_PROMPTED_VC).apply()
            required.value = null
            // Look now: a waiting update starts downloading without waiting for the next check.
            storedOffer(c)?.takeIf { o -> runCatching { o.versionCode > installed(c).versionCode }.getOrDefault(false) }
                ?.let { o -> exec.execute { autoPrepare(c.applicationContext, o) } }
                ?: checkOnOpen(c)
        } else {
            Notif.cancel(c, Notif.ID_UPDATE)
        }
        autoChanged()
    }

    data class AutoState(
        val readyVc: Long,
        val stoppedVc: Long,
        val stopWhy: String,
        val prompted: Boolean,
        val doneName: String,
        val doneAt: Long,
        val nextTry: Long,
        val blocker: String?,
    )

    fun autoState(c: Context): AutoState {
        val p = prefs(c)
        val ready = p.getLong(K_AUTO_VC, 0L)
        return AutoState(
            readyVc = ready,
            stoppedVc = p.getLong(K_AUTO_STOP_VC, 0L),
            stopWhy = p.getString(K_AUTO_STOP_WHY, "").orEmpty(),
            prompted = ready > 0 && p.getLong(K_AUTO_PROMPTED_VC, 0L) == ready,
            doneName = p.getString(K_DONE_NAME, "").orEmpty(),
            doneAt = p.getLong(K_DONE_AT, 0L),
            nextTry = p.getLong(K_AUTO_NEXT, 0L),
            blocker = if (ready > 0) UpdateWindow.blocker(windowNow(c)) else null,
        )
    }

    private fun readyFile(c: Context, vc: Long) = File(File(c.filesDir, "auto_update"), "update-$vc.apk")

    private fun stopAuto(c: Context, vc: Long, why: String) {
        Log.w(TAG, "auto: stopped for $vc: $why")
        Store.logTech(c, "APP_UPDATE_FAILED", "Automatic update stopped: $why")
        prefs(c).edit().putLong(K_AUTO_STOP_VC, vc).putString(K_AUTO_STOP_WHY, why).remove(K_AUTO_VC).remove(K_AUTO_FAILS).apply()
        File(c.filesDir, "auto_update").deleteRecursively()
        autoChanged()
    }

    /** [show]: the reason as a sentence for the person, when there is a better one than "Couldn't update by itself". */
    private fun failAuto(c: Context, vc: Long, why: String, show: String? = null) {
        val p = prefs(c)
        val fails = p.getInt(K_AUTO_FAILS, 0) + 1
        Log.w(TAG, "auto: attempt $fails for $vc failed: $why")
        Store.logTech(c, "APP_UPDATE_FAILED", "Automatic update try $fails didn't finish; it tries again later")
        if (fails >= UpdateWindow.MAX_FAILS) return stopAuto(c, vc, show ?: UpdateText.GAVE_UP)
        val next = System.currentTimeMillis() + UpdateWindow.retryMs(fails)
        p.edit().putInt(K_AUTO_FAILS, fails).putLong(K_AUTO_NEXT, next).apply()
        scheduleTick(c, next)
        autoChanged()
    }

    /**
     * Downloads [offer] and checks it exactly as Update does (size, SHA-256, package, version, signer),
     * then keeps the verified APK in the app's own files until it can be installed. Nothing is installed
     * here, and nothing opens a browser.
     */
    private fun autoPrepare(c: Context, offer: UpdateOffer) {
        if (!autoOn(c)) return
        val p = prefs(c)
        if (p.getLong(K_AUTO_STOP_VC, 0L) == offer.versionCode) return
        if (now() < p.getLong(K_AUTO_NEXT, 0L) && p.getLong(K_AUTO_VC, 0L) != offer.versionCode) return
        val ready = readyFile(c, offer.versionCode)
        if (p.getLong(K_AUTO_VC, 0L) == offer.versionCode && ready.isFile && ready.length() == offer.size) {
            scheduleTick(c, now() + 60_000L)
            return
        }
        if (!busy.compareAndSet(false, true)) return
        try {
            val apk = download(c, offer)
            verifyDownloaded(c, offer, apk)
            ready.parentFile?.let { it.deleteRecursively(); it.mkdirs() }
            if (!apk.renameTo(ready)) apk.copyTo(ready, overwrite = true)
            File(c.cacheDir, "updates").deleteRecursively()
            p.edit().putLong(K_AUTO_VC, offer.versionCode).remove(K_AUTO_FAILS).remove(K_AUTO_NEXT).apply()
            Log.i(TAG, "auto: ${offer.versionCode} downloaded and verified; waiting for a quiet moment")
            Store.logTech(c, "APP_UPDATE_DOWNLOADED", "Version ${offer.versionName} downloaded and checked; installs when de-doom isn't in use")
            post(UpdateUi.Available(offer))
            autoChanged()
            scheduleTick(c, now() + 60_000L)
        } catch (e: UpdateError) {
            Log.w(TAG, "auto: download of ${offer.versionCode} stopped: ${e.kind} ${e.message}")
            File(c.cacheDir, "updates").deleteRecursively()
            // A file this app refused (checksum, size, package, version, key) is never tried again.
            if (e.kind == UpdateFail.INVALID || e.kind == UpdateFail.UNTRUSTED) {
                stopAuto(c, offer.versionCode, "The update couldn't be verified, so it wasn't installed.")
                post(UpdateUi.Failed(UpdateText.forUser(e, installing = true, online(c), Link.serverEditable), offer))
            } else {
                failAuto(c, offer.versionCode, e.message ?: e.kind.name, e.message.takeIf { e.kind == UpdateFail.STORAGE })
                post(UpdateUi.Available(offer)) // the progress line must not stay up; it retries later
            }
        } catch (e: Exception) {
            Log.w(TAG, "auto: download of ${offer.versionCode} failed", e)
            File(c.cacheDir, "updates").deleteRecursively()
            failAuto(c, offer.versionCode, e.message ?: "download failed")
            post(UpdateUi.Available(offer))
        } finally {
            busy.set(false)
        }
    }

    private fun now() = System.currentTimeMillis()

    private fun windowNow(c: Context): UpdateWindow.Now {
        val am = c.getSystemService(android.media.AudioManager::class.java)
        val inCall = am != null && (am.mode == android.media.AudioManager.MODE_IN_CALL || am.mode == android.media.AudioManager.MODE_IN_COMMUNICATION)
        val wake = if (Alarms.on(c)) runCatching { Scheduler.nextWake(c, Night.now())?.let { Night.millis(it) - Clock.ms() } }.getOrNull() else null
        return UpdateWindow.Now(
            appVisible = Foreground.visible,
            studying = runCatching { Study.active(c) || Study.onBreak(c) }.getOrDefault(false),
            workout = WorkoutService.type != null,
            inCall = inCall,
            alarmInMs = wake,
        )
    }

    /**
     * Installs the verified update if one is waiting and the moment is right ([UpdateWindow]). Called by
     * the lock guard's tick, when de-doom leaves the screen, and by its own alarm. [done] runs when the
     * attempt (if any) has been handed to Android.
     */
    fun autoTick(c: Context, done: () -> Unit = {}) {
        val app = c.applicationContext
        val p = prefs(app)
        val vc = p.getLong(K_AUTO_VC, 0L)
        val offer = storedOffer(app)
        // A download that failed (dropped connection, no space) is tried again by this alarm when its wait
        // is over, with the screen off too; before, it waited for the next app open or 6-hour check.
        if (autoOn(app) && vc == 0L && offer != null && offer.versionCode > installed(app).versionCode &&
            p.getLong(K_AUTO_STOP_VC, 0L) != offer.versionCode && now() >= p.getLong(K_AUTO_NEXT, 0L)
        ) {
            // No connection: look again later without using up one of the tries ([UpdateWindow.MAX_FAILS]).
            if (online(app)) exec.execute { autoPrepare(app, offer) } else scheduleTick(app, now() + 15 * 60_000L)
            return done()
        }
        if (!autoOn(app) || vc == 0L || offer == null || offer.versionCode != vc) return done()
        if (p.getLong(K_AUTO_PROMPTED_VC, 0L) == vc) return done() // waiting for the person; never ask twice
        if (now() < p.getLong(K_AUTO_NEXT, 0L)) return done()
        val why = UpdateWindow.blocker(windowNow(app))
        if (why != null) {
            Log.i(TAG, "auto: waiting ($why)")
            scheduleTick(app, now() + 15 * 60_000L)
            return done()
        }
        val apk = readyFile(app, vc)
        if (!apk.isFile) {
            p.edit().remove(K_AUTO_VC).apply()
            return done()
        }
        if (!busy.compareAndSet(false, true)) return done()
        exec.execute {
            try {
                // Checked again right before Android gets it.
                verifyDownloaded(app, offer, apk)
                p.edit().putLong(K_AUTO_NEXT, now() + 10 * 60_000L).apply() // no second attempt while this one runs
                Store.logTech(app, "APP_UPDATE_START", "Installing version ${offer.versionName} automatically")
                commit(app, apk, offer, auto = true)
                Log.i(TAG, "auto: handed ${offer.versionCode} to Android")
            } catch (e: UpdateError) {
                if (e.kind == UpdateFail.STORAGE) failAuto(app, vc, e.message.orEmpty(), e.message)
                else stopAuto(app, vc, "The update couldn't be verified, so it wasn't installed.")
            } catch (e: Exception) {
                Log.w(TAG, "auto: commit failed", e)
                failAuto(app, vc, e.message ?: "install failed")
            } finally {
                busy.set(false)
                done()
            }
        }
    }

    /** This phone has working internet. True when Android can't say. */
    internal fun online(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(true)

    /** One alarm (inexact, allowed in Doze) to look again later, also with the screen off. */
    private fun scheduleTick(c: Context, at: Long) {
        val am = c.getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            c, 31, Intent(c, UpdateReceiver::class.java).setAction(ACTION_AUTO_TICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** de-doom left the screen: a waiting update may go in a minute from now. */
    fun onAppHidden(c: Context) {
        if (autoOn(c) && prefs(c).getLong(K_AUTO_VC, 0L) > 0) scheduleTick(c.applicationContext, now() + 60_000L)
    }

    /**
     * Android needs the person to confirm this one (older Android, the install permission not given, or
     * its own limits). The verified APK stays ready. No notification (0.4.1): the next time de-doom is
     * on screen the update screen covers it, and its Update button opens Android's confirmation. Nothing
     * is tapped for the person.
     */
    internal fun onAutoConfirm(c: Context, confirm: Intent) {
        val p = prefs(c)
        val vc = p.getLong(K_AUTO_VC, 0L)
        if (p.getLong(K_AUTO_PROMPTED_VC, 0L) == vc) return
        p.edit().putLong(K_AUTO_PROMPTED_VC, vc).apply()
        pendingConfirm = confirm
        Store.logTech(c, "APP_UPDATE_FAILED", "Android wants a confirmation to install the update; the update screen asks next time de-doom is opened")
        storedOffer(c)?.let { o -> main.post { required.value = o } }
        autoChanged()
    }

    /** Android's confirmation for the waiting auto session, if this process still has it. */
    @Volatile private var pendingConfirm: Intent? = null

    /** Settings › Install update: Android's confirmation again, or the normal install flow. */
    fun installWaiting(c: Context) {
        val confirm = pendingConfirm
        if (confirm != null && runCatching { c.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        storedOffer(c)?.let { install(c, it) }
    }

    internal fun onAutoStatus(c: Context, status: Int, message: String?) {
        val vc = prefs(c).getLong(K_AUTO_VC, 0L)
        Log.i(TAG, "auto: installer status $status ${message.orEmpty()}")
        if (status != PackageInstaller.STATUS_SUCCESS) {
            Store.logTech(c, "APP_UPDATE_FAILED", "Automatic install: Android answered status $status" + (message?.takeIf { it.isNotBlank() }?.let { ": ${it.take(160)}" } ?: ""))
        }
        when (status) {
            // Confirmed in the new version's process (afterUpdate); this one is about to be replaced.
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_FAILURE_ABORTED -> stopAuto(c, vc, "Install cancelled. Tap Download and install to try again.")
            PackageInstaller.STATUS_FAILURE -> failAuto(c, vc, message ?: "installer failed")
            PackageInstaller.STATUS_FAILURE_STORAGE -> failAuto(c, vc, message ?: "storage full", UpdateText.NO_SPACE)
            else -> stopAuto(c, vc, "Android refused the update, so it wasn't installed.")
        }
        pendingConfirm = null
        Notif.cancel(c, Notif.ID_UPDATE)
    }

    /**
     * Runs in the new version: an automatic update counts as installed only once the installed version
     * is read back from Android and is at least the one that was being installed.
     */
    fun afterUpdate(c: Context) {
        val p = prefs(c)
        // A version that auto-update gave up on (cancelled, refused) and that is now installed some
        // other way (Download and install): its old "stopped" line no longer applies.
        val stopVc = p.getLong(K_AUTO_STOP_VC, 0L)
        if (stopVc > 0 && installed(c).versionCode >= stopVc) {
            p.edit().remove(K_AUTO_STOP_VC).remove(K_AUTO_STOP_WHY).apply()
            autoChanged()
        }
        // Same for "Updated to <older version> automatically" once a newer one was installed another way.
        val doneVc = p.getLong(K_DONE_VC, 0L)
        if (doneVc > 0 && installed(c).versionCode > doneVc) {
            p.edit().remove(K_DONE_VC).remove(K_DONE_NAME).remove(K_DONE_AT).apply()
            autoChanged()
        }
        val vc = p.getLong(K_AUTO_VC, 0L)
        if (vc == 0L) return
        val app = installed(c)
        if (app.versionCode < vc) return
        val name = installedName(c)
        p.edit().remove(K_AUTO_VC).remove(K_AUTO_FAILS).remove(K_AUTO_NEXT).remove(K_AUTO_PROMPTED_VC).remove(K_AUTO_SESSION)
            .remove(K_OFFER).putLong(K_DONE_VC, app.versionCode).putString(K_DONE_NAME, name).putLong(K_DONE_AT, now()).apply()
        File(c.filesDir, "auto_update").deleteRecursively()
        File(c.cacheDir, "updates").deleteRecursively()
        Notif.cancel(c, Notif.ID_UPDATE)
        // Activity › Logs gets "Installed a new version" from noteVersion, which runs next.
        Log.i(TAG, "auto: confirmed installed ${app.versionCode} ($name)")
        main.post { required.value = null; ui.value = UpdateUi.UpToDate(now()) }
        autoChanged()
    }

    private const val K_RAN_VC = "ran_vc"
    private const val K_RAN_NAME = "ran_name"

    /**
     * Activity › Logs: "Installed a new version" once per version, however it arrived (Update, automatic,
     * or installed from a file), at the time Android installed it. Kept in Store's preferences, which
     * clearing the update state (QA reset) doesn't touch. A fresh install isn't an update: nothing logged.
     */
    fun noteVersion(c: Context) {
        @Suppress("DEPRECATION")
        val pi = c.packageManager.getPackageInfo(c.packageName, 0)
        val vc = pi.longVersionCode
        val name = pi.versionName.orEmpty()
        val sp = c.applicationContext.getSharedPreferences("dedoom", Context.MODE_PRIVATE)
        val seen = sp.getLong(K_RAN_VC, 0L)
        if (seen == vc) return
        val was = sp.getString(K_RAN_NAME, "").orEmpty()
        sp.edit().putLong(K_RAN_VC, vc).putString(K_RAN_NAME, name).apply()
        if (seen > vc) return
        if (seen == 0L && pi.firstInstallTime == pi.lastUpdateTime) return
        val auto = prefs(c).getLong(K_DONE_VC, 0L) == vc
        // Two builds of one version (QA builds) are told apart by their build numbers.
        val from = when {
            was.isEmpty() -> ""
            was == name -> " (build $vc, was build $seen)"
            else -> " (was $was)"
        }
        val detail = "Version $name$from" + if (auto) ", installed automatically" else ""
        Store.logTech(c, "APP_INSTALLED", detail, at = pi.lastUpdateTime.takeIf { it > 0 } ?: Clock.ms())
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
        if (intent.action == Updater.ACTION_AUTO_TICK) {
            val pending = goAsync()
            Updater.autoTick(c) { pending.finish() }
            return
        }
        if (intent.action != Updater.ACTION_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (intent.getBooleanExtra(Updater.EXTRA_AUTO, false) && Updater.isAutoSession(c, sessionId)) {
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                // Never opened from the background: one notification, and the person taps it.
                if (confirm != null) Updater.onAutoConfirm(c, confirm) else Updater.onAutoStatus(c, PackageInstaller.STATUS_FAILURE, "no confirmation")
            } else {
                Updater.onAutoStatus(c, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            }
            return
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && !Updater.isCurrent(sessionId, c)) return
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

/** How many of de-doom's screens are started (on screen). Auto-update never installs while one is. */
object Foreground {
    private val count = java.util.concurrent.atomic.AtomicInteger(0)
    val visible: Boolean get() = count.get() > 0
    fun started() { count.incrementAndGet() }
    fun stopped() { if (count.decrementAndGet() < 0) count.set(0) }
}
