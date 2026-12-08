package com.dedoom.app

import android.content.Context
import android.content.pm.ApplicationInfo

/** Decides whether an app or a website is locked right now. */
object Locks {
    /** Never locked, whatever the settings say: calls, WhatsApp, maps, payments, camera, settings. */
    val NEVER = setOf(
        "com.dedoom.app",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.google.android.dialer",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.maps",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.sec.android.app.camera",
        "com.sec.android.app.launcher",
        "com.google.android.apps.nexuslauncher",
    )

    /** Browsers we read the address bar of, and the id of that bar. */
    val BROWSER_URL_BARS = mapOf(
        "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
        "com.sec.android.app.sbrowser" to listOf(
            "com.sec.android.app.sbrowser:id/location_bar_edit_text",
            "com.sec.android.app.sbrowser:id/url_bar",
        ),
        "org.mozilla.firefox" to listOf("org.mozilla.firefox:id/mozac_browser_toolbar_url_view"),
        "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
        "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
        "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
    )

    private val gameCache = HashMap<String, Boolean>()

    @Suppress("DEPRECATION")
    fun isGame(c: Context, pkg: String): Boolean = gameCache.getOrPut(pkg) {
        try {
            val ai = c.packageManager.getApplicationInfo(pkg, 0)
            ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        } catch (e: Exception) {
            false
        }
    }

    /** What the user picked for this app in the Apps tab (games not included). */
    fun chosenMode(c: Context, pkg: String): LockMode = when (pkg) {
        in Store.hardApps(c) -> LockMode.HARD
        in Store.softApps(c) -> LockMode.SOFT
        else -> LockMode.OFF
    }

    /** The mode that is actually enforced, games included. */
    fun modeOf(c: Context, pkg: String): LockMode {
        if (pkg in NEVER) return LockMode.OFF
        val chosen = chosenMode(c, pkg)
        if (chosen != LockMode.OFF) return chosen
        if (Store.lockGames(c) && isGame(c, pkg)) return LockMode.HARD
        return LockMode.OFF
    }

    private fun lockedNow(c: Context, mode: LockMode): Boolean = when {
        mode == LockMode.OFF -> false
        !Night.isNight(c) -> false
        mode == LockMode.SOFT && Night.passActive(c) -> false
        else -> true
    }

    /** Returns the lock mode if [pkg] must be blocked right now, else null. */
    fun appBlocked(c: Context, pkg: String): LockMode? {
        val mode = modeOf(c, pkg)
        return if (lockedNow(c, mode)) mode else null
    }

    /** Returns (site, mode) if [url] must be blocked right now, else null. */
    fun urlBlocked(c: Context, url: String): Pair<String, LockMode>? {
        val u = url.lowercase()
        Store.hardSites(c).firstOrNull { matches(u, it) }?.let {
            return if (lockedNow(c, LockMode.HARD)) it to LockMode.HARD else null
        }
        Store.softSites(c).firstOrNull { matches(u, it) }?.let {
            return if (lockedNow(c, LockMode.SOFT)) it to LockMode.SOFT else null
        }
        return null
    }

    private fun matches(url: String, site: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
        return host == site || host.endsWith(".$site")
    }
}
