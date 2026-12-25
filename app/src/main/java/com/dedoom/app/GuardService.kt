package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast

/**
 * Watches which app is in front and, for browsers, the address bar. Nothing
 * else on screen is read, stored or sent. While a lock screen is up it also notices that a call or alarm
 * notification came (its kind, never its text), to get out of the way. Also keeps the partner link running.
 */
class GuardService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastPkg: String? = null
    private var lastBlockAt = 0L
    private var lastUrlCheck = 0L
    private var lastEnforce = 0L
    private var lastRules = 0L
    private var lastUpdateLook = 0L
    private var lastAutoTick = 0L
    private var lastSleep = 0L
    /** Unlock and screen-off times for Sleep (build 67): times only, never what was on screen. */
    private var sleepRx: android.content.BroadcastReceiver? = null
    /** Until then this browser's address isn't judged: a fresh tab is opening over the locked one. */
    private var newTabUntil = 0L
    /** Floating videos of locked apps seen at the last look: each is blocked once, not every 15 s. */
    private var pips = emptySet<String>()
    private val overlay by lazy {
        BlockOverlay(
            this,
            onNewTab = { pkg ->
                newTabUntil = SystemClock.elapsedRealtime() + NEW_TAB_MS
                handler.postDelayed({ checkBrowser(pkg) }, NEW_TAB_MS + 100)
            },
            onClosed = { windowsSoon() },
        )
    }

    /** One waiting look at all windows: a start picture, the app and a dialog give one, after the last. */
    private val windowsLook = Runnable { checkWindows() }
    private fun windowsSoon() {
        handler.removeCallbacks(windowsLook)
        handler.postDelayed(windowsLook, 700)
    }

    private companion object {
        const val NEW_TAB_MS = 2_000L
    }

    private val screenRx = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) Usage.screenOff(c)
            else {
                Usage.account(c)
                windowsSoon()
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            Enforcer.apply(this@GuardService)
            val on = getSystemService(android.os.PowerManager::class.java).isInteractive
            // The app that is really on screen: opening the keyboard or a dialog sends no word when it goes again.
            val front = if (on) GuardCore.front(appWindows().map { it.second }) else null
            if (front != null) Usage.onForeground(this@GuardService, front) else Usage.account(this@GuardService)
            rulesMaybe()
            updatesMaybe()
            // Catches a pass running out (or a daily limit used up) while the app is still open.
            if (on) {
                // With the phone locked, only what is really showing over its lock screen is looked at.
                val locked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
                val pkg = rootInActiveWindow?.packageName?.toString() ?: lastPkg.takeIf { !locked }
                if (pkg != null) check(pkg)
                checkWindows()
            }
            handler.postDelayed(this, 15_000)
        }
    }

    private fun rulesMaybe() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRules < 60_000) return
        lastRules = now
        runCatching { GuardGap.beat(this) }
        runCatching { Rules.evaluate(this) }
        LiveNow.refresh(this)
        runCatching { Weekly.maybe(this) }
        // Physical activity may have been allowed since the guard started.
        runCatching { AutoSteps.start(this) }
        // Sleep is also worked out on each unlock; this catches a night recorded only by Android's usage record.
        if (lastSleep == 0L || now - lastSleep >= 10 * 60_000L) {
            lastSleep = now
            runCatching { Sleep.settle(this, tick = true) }
        }
    }

    /**
     * Background update check, so a new version is noticed without opening the app. Looked at every
     * 10 minutes while the phone is in use; Updater itself asks the server at most every 6 hours.
     */
    private fun updatesMaybe() {
        val now = SystemClock.elapsedRealtime()
        // A verified auto-update waiting for a quiet moment: looked at once a minute (cheap, no network).
        if (now - lastAutoTick >= 60_000L) {
            lastAutoTick = now
            runCatching { Updater.autoTick(this) }
        }
        if (lastUpdateLook != 0L && now - lastUpdateLook < 10 * 60_000L) return
        lastUpdateLook = now
        runCatching { Updater.autoCheck(this) }
    }

    override fun onServiceConnected() {
        runCatching { GuardGap.started(this) }
        InstalledApps.watch(this)
        runCatching {
            Sleep.guardStarted(this)
            val rx = Sleep.recorder()
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(rx, Sleep.filter(), RECEIVER_NOT_EXPORTED)
            else registerReceiver(rx, Sleep.filter())
            sleepRx = rx
        }
        runCatching {
            val f = android.content.IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_ON) }
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(screenRx, f, RECEIVER_NOT_EXPORTED) else registerReceiver(screenRx, f)
        }
        // Steps and jog minutes all day (build 67), when Physical activity is allowed.
        runCatching { AutoSteps.start(this) }
        Scheduler.scheduleAll(this)
        Sync.start(this)
        handler.post(tick)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val pkg = e?.packageName?.toString() ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != "com.android.systemui" && !Usage.isKeyboard(this, pkg)) {
                    lastPkg = pkg
                    Usage.onForeground(this, pkg)
                    runCatching { LiveNow.front(this, pkg) }
                }
                // While the phone sleeps the 15 s tick doesn't run, so catch up as soon as it's used.
                val now = SystemClock.elapsedRealtime()
                if (now - lastEnforce > 5000) {
                    lastEnforce = now
                    Enforcer.apply(this)
                    rulesMaybe()
                }
                check(pkg)
                if (Locks.appBlocked(this, pkg) == null) overlay.onWindow(pkg, e.className?.toString())
                // A dialog (e.g. a permission prompt) can sit in front of a locked app.
                windowsSoon()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg in Locks.BROWSER_URL_BARS) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUrlCheck > 800) {
                        lastUrlCheck = now
                        checkBrowser(pkg)
                    }
                }
            }
            // Asked for only while the lock screen is up (BlockOverlay): a call or an alarm wants the screen.
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                val kind = (e.parcelableData as? Notification)?.category
                if (kind == Notification.CATEGORY_CALL || kind == Notification.CATEGORY_ALARM) overlay.hide()
            }
        }
    }

    private fun check(pkg: String) {
        Locks.appBlocked(this, pkg)?.let { v ->
            block(pkg, appLabel(pkg), v)
            return
        }
        if (pkg in Locks.BROWSER_URL_BARS) checkBrowser(pkg)
    }

    /** Every visible app window, topmost first, with its package. */
    private fun appWindows(): List<Pair<AccessibilityWindowInfo, GuardCore.Win>> =
        runCatching { windows }.getOrNull().orEmpty().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { w ->
            runCatching { w.root?.packageName?.toString() }.getOrNull()
                ?.let { w to GuardCore.Win(it, w.isActive || w.isFocused, w.isInPictureInPictureMode) }
        }

    /** Checks every visible app window, not only the one in front. */
    private fun checkWindows() {
        val locked = appWindows().filter { it.second.pkg != packageName }
            .mapNotNull { (w, win) -> Locks.appBlocked(this, win.pkg)?.let { Triple(w, win, it) } }
        // The home screen doesn't close a floating video, so its window is closed itself.
        val (floating, full) = locked.partition { it.second.pip }
        floating.forEach { (w, _, _) -> runCatching { w.root?.performAction(AccessibilityNodeInfo.ACTION_DISMISS) } }
        val now = floating.map { it.second.pkg }.toSet()
        val fresh = GuardCore.newPips(now, pips)
        pips = now
        val hit = full.firstOrNull() ?: floating.firstOrNull { it.second.pkg in fresh } ?: return
        block(hit.second.pkg, appLabel(hit.second.pkg), hit.third)
    }

    private fun checkBrowser(pkg: String) {
        if (SystemClock.elapsedRealtime() < newTabUntil) return
        val root = rootInActiveWindow ?: return
        val ids = Locks.BROWSER_URL_BARS[pkg] ?: return
        for (id in ids) {
            val bar = root.findAccessibilityNodeInfosByViewId(id).firstOrNull() ?: continue
            val url = bar.text?.toString()
            if (url.isNullOrBlank()) continue
            // Still typing (the browser may complete the address by itself): judged once the page opens.
            if (bar.isFocused) return
            Locks.urlBlocked(this, url)?.let { (site, v) -> block(pkg, site, v, url) }
            return
        }
    }

    private fun block(pkg: String, label: String, v: Verdict, url: String? = null) {
        // Time since boot, not the wall clock: setting the clock back must not pause every block.
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlockAt < 1500) return
        lastBlockAt = now
        overlay.wentHome()
        performGlobalAction(GLOBAL_ACTION_HOME)
        // Its lock screen is up already: the same try, so nothing is counted or built again.
        if (overlay.isFor(pkg)) return
        if (v.why == Why.NIGHT && !Night.testing(this)) Store.addBlock(this, Night.morningOf(Night.now()))
        var shown = v
        if (v.why == Why.STUDY) {
            val before = Study.added(this)
            Study.addPenaltyMinutes(this)
            if (Study.added(this) > before) shown = v.copy(note = LockCopy.STUDY_ADDED)
        }
        // During a call or an alarm the app still closes, but the screen stays free.
        if (!overlay.show(pkg, label, shown, url)) Toast.makeText(this, "$label is locked", Toast.LENGTH_SHORT).show()
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenRx) }
        sleepRx?.let { runCatching { unregisterReceiver(it) } }
        sleepRx = null
        runCatching { AutoSteps.stop(this) }
        overlay.hide()
        // The tick and any delayed look (closing the lock screen plans one) stop here.
        handler.removeCallbacksAndMessages(null)
        runCatching { GuardGap.stopped(this) }
        // Not logged: Android restarts accessibility services for harmless reasons. Whether the
        // guard is actually switched off is checked from the settings (see guardEnabled).
        super.onDestroy()
    }
}
