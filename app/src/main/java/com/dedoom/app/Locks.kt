package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Telephony
import android.telecom.TelecomManager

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
        // Contacts and camera under other names (0.6.1); the phone's own ones are added by [phoneApps]
        "com.google.android.contacts",
        "com.samsung.android.app.contacts",
        "com.motorola.camera",
        "com.motorola.camera2",
        "com.motorola.camera3",
        "com.google.android.GoogleCamera",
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
        // Build 64: more browsers. Chromium-based ones keep Chrome's "url_bar"; Firefox-based ones use
        // Mozilla's toolbar. An id a browser doesn't have just finds nothing.
        "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
        "com.chrome.dev" to listOf("com.chrome.dev:id/url_bar"),
        "com.chrome.canary" to listOf("com.chrome.canary:id/url_bar"),
        "com.brave.browser_beta" to listOf("com.brave.browser_beta:id/url_bar"),
        "com.kiwibrowser.browser" to listOf("com.kiwibrowser.browser:id/url_bar"),
        "com.vivaldi.browser" to listOf("com.vivaldi.browser:id/url_bar"),
        "com.ecosia.android" to listOf("com.ecosia.android:id/url_bar"),
        "org.mozilla.firefox_beta" to listOf("org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.fenix" to listOf("org.mozilla.fenix:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.focus" to listOf(
            "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
            "org.mozilla.focus:id/display_url",
        ),
        "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
        "com.opera.mini.native" to listOf("com.opera.mini.native:id/url_field"),
        "com.opera.browser.beta" to listOf("com.opera.browser.beta:id/url_field"),
        "com.opera.gx" to listOf("com.opera.gx:id/url_field"),
        "com.yandex.browser" to listOf("com.yandex.browser:id/bro_omnibar_address_title_text"),
    )

    private val gameCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** [pkg] was installed, updated or removed ([InstalledApps]). */
    fun appChanged(pkg: String) {
        gameCache.remove(pkg)
        phoneApps = null
    }

    @Volatile private var phoneApps: Pair<Long, Set<String>>? = null

    /**
     * This phone's own calling, messages, contacts and camera apps and its home screen, asked from Android: the fixed
     * list can't know every phone's names. Cameras and contacts count only when they came with the phone, so an app
     * that can also take a picture (Snapchat) stays lockable. Kept 10 minutes; [never] runs on every app switch.
     */
    private fun phoneApps(c: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        phoneApps?.let { (at, set) -> if (now - at < 10 * 60_000L) return set }
        val pm = c.packageManager
        val own = HashSet<String>()
        runCatching { c.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { own += it } }
        runCatching { Telephony.Sms.getDefaultSmsPackage(c)?.let { own += it } }
        runCatching {
            pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.takeIf { it != "android" }?.let { own += it }
        }
        for (i in listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE),
        )) runCatching {
            pm.queryIntentActivities(i, 0).map { it.activityInfo }
                .filter { (it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
                .forEach { own += it.packageName }
        }
        val set = own - Store.DEFAULT_SOFT - Store.DEFAULT_HARD
        phoneApps = now to set
        return set
    }

    /** Whether [pkg] can be opened on this phone. A rule stays stored for an app that isn't installed now. */
    fun canOpen(c: Context, pkg: String): Boolean =
        runCatching { c.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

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

    /** Never locked: the fixed list, this phone's own essential apps, and de-doom itself, under whatever ID this install has (com.dedoom.app or a suffixed one). */
    fun never(c: Context, pkg: String): Boolean = pkg in NEVER || pkg == c.packageName || pkg in phoneApps(c)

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
     * [limits] off: what would lock it even without its daily limit (a peek lifts only the limit).
     */
    fun appBlocked(c: Context, pkg: String, limits: Boolean = true): Verdict? {
        if (never(c, pkg) || Rules.sosActive(c)) return null
        Penalties.appVerdict(c, pkg, limits)?.let { return it }
        if (Rules.unlockActive(c)) return null
        // A lock window (partner controls, build 61): locked as at night, without quick passes. Bonus hours,
        // extra time and an emergency unlock lift it, as they lift night locks.
        windowVerdict(c, pkg)?.let { return it }
        return nightVerdict(c, modeOf(c, pkg))
    }

    /** Until the last of the lock windows running now ends, one that follows directly included. */
    private fun windowVerdict(c: Context, pkg: String): Verdict? {
        val now = Night.now()
        val end = WindowCore.lockedUntil(DayPlan.windows(c), pkg, now) ?: return null
        val text = if (end.isBefore(now.plusHours(20))) Night.fmtTime(Night.millis(end)) else Night.fmtDayTime(end)
        return Verdict(LockMode.HARD, Why.WINDOW, "until $text")
    }

    /** Returns (site, verdict) if [url] must be blocked right now, else null. */
    fun urlBlocked(c: Context, url: String, limits: Boolean = true): Pair<String, Verdict>? {
        val u = url.lowercase()
        val host = SiteMatch.hostOf(u)
        if (Rules.sosActive(c)) return null
        Penalties.siteVerdict(c, host, limits)?.let { return host to it }
        if (Rules.unlockActive(c)) return null
        // A lock window closes the app's website too.
        Penalties.appOf(host)?.takeIf { !never(c, it) }?.let { windowVerdict(c, it) }?.let { return host to it }
        Store.hardSites(c).firstOrNull { SiteMatch.matches(u, it) }?.let { site ->
            return nightVerdict(c, LockMode.HARD)?.let { site to it }
        }
        Store.softSites(c).firstOrNull { SiteMatch.matches(u, it) }?.let { site ->
            return nightVerdict(c, LockMode.SOFT)?.let { site to it }
        }
        return null
    }
}
