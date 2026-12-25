package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Watches which app is in front and, for browsers, the address bar. Nothing
 * else on screen is read, stored or sent. Also keeps the partner link running.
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
    private val overlay by lazy { BlockOverlay(this) }

    private val tick = object : Runnable {
        override fun run() {
            Enforcer.apply(this@GuardService)
            Usage.account(this@GuardService)
            rulesMaybe()
            updatesMaybe()
            // Catches a pass running out (or a daily limit used up) while the app is still open.
            val pkg = rootInActiveWindow?.packageName?.toString() ?: lastPkg
            if (pkg != null) check(pkg)
            checkWindows()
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
                if (pkg != "com.android.systemui") {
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
                // A dialog (e.g. a permission prompt) can sit in front of a locked app.
                handler.postDelayed({ checkWindows() }, 700)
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
        }
    }

    private fun check(pkg: String) {
        Locks.appBlocked(this, pkg)?.let { v ->
            block(pkg, appLabel(pkg), v)
            return
        }
        if (pkg in Locks.BROWSER_URL_BARS) checkBrowser(pkg)
    }

    /** Checks every visible app window, not only the one in front. */
    private fun checkWindows() {
        val list = runCatching { windows }.getOrNull() ?: return
        for (w in list) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull() ?: continue
            if (pkg == packageName) continue
            Locks.appBlocked(this, pkg)?.let {
                block(pkg, appLabel(pkg), it)
                return
            }
        }
    }

    private fun checkBrowser(pkg: String) {
        val root = rootInActiveWindow ?: return
        val ids = Locks.BROWSER_URL_BARS[pkg] ?: return
        for (id in ids) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val url = nodes.firstOrNull()?.text?.toString()
            if (!url.isNullOrBlank()) {
                Locks.urlBlocked(this, url)?.let { (site, v) -> block(pkg, site, v) }
                return
            }
        }
    }

    private fun block(pkg: String, label: String, v: Verdict) {
        // Time since boot, not the wall clock: setting the clock back must not pause every block.
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlockAt < 1500) return
        lastBlockAt = now
        performGlobalAction(GLOBAL_ACTION_HOME)
        if (v.why == Why.NIGHT) Store.addBlock(this, Night.morningOf(Night.now()))
        if (v.why == Why.STUDY) Study.addPenaltyMinutes(this)
        overlay.show(pkg, label, v)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        // The tick and any delayed window check (posted 700 ms after a window change) both stop here.
        handler.removeCallbacksAndMessages(null)
        sleepRx?.let { runCatching { unregisterReceiver(it) } }
        sleepRx = null
        runCatching { AutoSteps.stop(this) }
        overlay.hide()
        runCatching { GuardGap.stopped(this) }
        // Not logged: Android restarts accessibility services for harmless reasons. Whether the
        // guard is actually switched off is checked from the settings (see guardEnabled).
        super.onDestroy()
    }
}
