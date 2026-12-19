package com.dedoom.app

import android.content.Context
import android.content.pm.ApplicationInfo

/** Decides whether an app or a website is locked right now. */
object Locks {
    /** Never locked, whatever the settings say: calls, WhatsApp, maps, payments, camera, settings. */
    private val NEVER = setOf(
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
        // OnePlus / Oppo (ColorOS)
        "com.android.contacts",
        "com.android.dialer",
        "com.android.incallui",
        "com.android.mms",
        "com.oplus.camera",
        "com.oneplus.camera",
        "com.android.launcher",
        "net.oneplus.launcher",
        "com.oppo.launcher",
        // Emergency and safety apps, and other dialers
        "com.android.emergency",
        "com.google.android.apps.safetyhub",
        "com.samsung.android.emergency",
        "com.motorola.dialer",
        "com.oneplus.dialer",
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

    private val gameCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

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

    /** De-doom itself, under whatever ID this install has (com.dedoom.app or a suffixed one). */
    fun never(c: Context, pkg: String): Boolean = pkg in NEVER || pkg == c.packageName

    /** The mode that is actually enforced, games included. */
    fun modeOf(c: Context, pkg: String): LockMode {
        if (never(c, pkg)) return LockMode.OFF
        val chosen = chosenMode(c, pkg)
        if (chosen != LockMode.OFF) return chosen
        if (Store.lockGames(c) && isGame(c, pkg)) return LockMode.HARD
        return LockMode.OFF
    }

    private fun nightVerdict(c: Context, mode: LockMode): Verdict? = when {
        mode == LockMode.OFF -> null
        Study.active(c) -> Verdict(LockMode.HARD, Why.STUDY)
        !Night.isNight(c) -> null
        mode == LockMode.SOFT && Night.passActive(c) -> null
        else -> Verdict(mode, Why.NIGHT)
    }

    /**
     * Why [pkg] must be blocked right now, or null. Order: penalty, then study, then night.
     * An emergency unlock lifts everything; a bonus hour lifts study and night locks, never penalties.
     */
    fun appBlocked(c: Context, pkg: String): Verdict? {
        if (never(c, pkg) || Rules.sosActive(c)) return null
        Penalties.appVerdict(c, pkg)?.let { return it }
        if (Rules.unlockActive(c)) return null
        // A lock window (partner controls, build 61): locked as at night, without quick passes. Bonus hours,
        // extra time and an emergency unlock lift it, as they lift night locks.
        DayPlan.windowFor(c, pkg)?.let { w ->
            return Verdict(LockMode.HARD, Why.WINDOW, "until ${Night.fmtTime(Night.millis(WindowCore.endsAt(Night.now(), w)))}")
        }
        return nightVerdict(c, modeOf(c, pkg))
    }

    /** Returns (site, verdict) if [url] must be blocked right now, else null. */
    fun urlBlocked(c: Context, url: String): Pair<String, Verdict>? {
        val u = url.lowercase()
        val host = u.substringAfter("://").substringBefore('/').substringBefore('?')
        if (Rules.sosActive(c)) return null
        Penalties.siteVerdict(c, host)?.let { return host to it }
        if (Rules.unlockActive(c)) return null
        Store.hardSites(c).firstOrNull { matches(u, it) }?.let { site ->
            return nightVerdict(c, LockMode.HARD)?.let { site to it }
        }
        Store.softSites(c).firstOrNull { matches(u, it) }?.let { site ->
            return nightVerdict(c, LockMode.SOFT)?.let { site to it }
        }
        return null
    }

    private fun matches(url: String, site: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
        return host == site || host.endsWith(".$site")
    }
}
