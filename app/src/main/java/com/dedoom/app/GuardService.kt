package com.dedoom.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

/**
 * Watches which app is in front and, for browsers, the address bar. Nothing
 * else on screen is read, stored or sent.
 */
class GuardService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastPkg: String? = null
    private var lastBlockAt = 0L
    private var lastUrlCheck = 0L
    private var lastEnforce = 0L
    private val overlay by lazy { BlockOverlay(this) }

    private val tick = object : Runnable {
        override fun run() {
            Enforcer.apply(this@GuardService)
            // Catches a pass running out while the app is still open.
            val pkg = rootInActiveWindow?.packageName?.toString() ?: lastPkg
            if (pkg != null) check(pkg)
            handler.postDelayed(this, 15_000)
        }
    }

    override fun onServiceConnected() {
        Scheduler.scheduleAll(this)
        handler.post(tick)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val pkg = e?.packageName?.toString() ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != "com.android.systemui") lastPkg = pkg
                // While the phone sleeps the 15 s tick doesn't run, so catch up as soon as it's used.
                val now = System.currentTimeMillis()
                if (now - lastEnforce > 5000) {
                    lastEnforce = now
                    Enforcer.apply(this)
                }
                check(pkg)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (pkg in Locks.BROWSER_URL_BARS) {
                    val now = System.currentTimeMillis()
                    if (now - lastUrlCheck > 800) {
                        lastUrlCheck = now
                        checkBrowser(pkg)
                    }
                }
            }
        }
    }

    private fun check(pkg: String) {
        Locks.appBlocked(this, pkg)?.let { mode ->
            block(pkg, appLabel(pkg), mode)
            return
        }
        if (pkg in Locks.BROWSER_URL_BARS) checkBrowser(pkg)
    }

    private fun checkBrowser(pkg: String) {
        val root = rootInActiveWindow ?: return
        val ids = Locks.BROWSER_URL_BARS[pkg] ?: return
        for (id in ids) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val url = nodes.firstOrNull()?.text?.toString()
            if (!url.isNullOrBlank()) {
                Locks.urlBlocked(this, url)?.let { (site, mode) -> block(pkg, site, mode) }
                return
            }
        }
    }

    private fun block(pkg: String, label: String, mode: LockMode) {
        val now = System.currentTimeMillis()
        if (now - lastBlockAt < 1500) return
        lastBlockAt = now
        performGlobalAction(GLOBAL_ACTION_HOME)
        Store.addBlock(this, Night.morningOf(Night.now()))
        overlay.show(pkg, label, mode)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        overlay.hide()
        // Not logged: Android restarts accessibility services for harmless reasons. Whether the
        // guard is actually switched off is checked from the settings (see guardEnabled).
        super.onDestroy()
    }
}
