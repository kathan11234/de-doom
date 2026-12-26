package com.dedoom.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.mutableIntStateOf
import java.time.LocalDate

/**
 * Per-app time on this phone, read from Android's usage events (needs Usage access, which the person
 * turns on in Android's settings). My app usage stores nothing: it asks Android again. Only while [AppShare]
 * is on are daily totals kept ([AppHistory]) and sent, from when that was confirmed.
 */
object AppUsage {
    /** Android keeps usage events for about a week; older days can't be read. */
    const val KEEP_DAYS = 7L

    fun hasAccess(c: Context): Boolean = runCatching {
        val ops = c.getSystemService(AppOpsManager::class.java)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Android's Usage access screen (for this app where the phone supports it). */
    fun openSettings(c: Context) {
        val withPkg = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val plain = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { c.startActivity(withPkg) }.isFailure) runCatching { c.startActivity(plain) }
    }

    /** Activity day [d] runs from 5:00 am to 5:00 am the next day (app time shared before 0.4.1). */
    fun dayStart(d: LocalDate): Long = Night.millis(d.atStartOfDay().plusMinutes(Limits.RESET_MIN.toLong()))

    /**
     * Usage days (0.4.1) run midnight to midnight, as Android's Digital Wellbeing counts them, so the
     * numbers here and on the partner's phone match what the person sees there.
     */
    fun usageDayStart(d: LocalDate): Long = Night.millis(d.atStartOfDay())

    /** The home screen, the system UI and the keyboard (de-doom counts, as in Digital Wellbeing, since 0.4.1). */
    fun skip(c: Context): Set<String> {
        val set = HashSet<String>()
        set += "com.android.systemui"
        runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            c.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName?.let { set += it }
        }
        runCatching {
            Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.takeIf { it.isNotBlank() }?.let { set += it }
        }
        return set
    }

    /**
     * Seconds per app in [from, to), or null without Usage access. [only]: count just these apps (the
     * shared ones); every other app is left out before anything leaves this function.
     */
    fun totals(c: Context, from: Long, to: Long, only: Set<String>? = null): Map<String, Long>? {
        if (!hasAccess(c)) return null
        val usm = c.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        // A little earlier than [from], to see which app was already in front.
        val events = runCatching { usm.queryEvents(from - UsageCore.LOOK_BACK_MS, minOf(to, now)) }.getOrNull() ?: return null
        val list = ArrayList<UsageEv>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val kind = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEv.Kind.RESUMED
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageEv.Kind.PAUSED
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN,
                UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEv.Kind.SCREEN_OFF
                else -> null
            } ?: continue
            list += UsageEv(e.timeStamp, e.packageName.orEmpty(), kind)
        }
        val got = UsageCore.foreground(list, from, to, now, skip(c))
        return if (only == null) got else got.filterKeys { it in only }
    }

    /** This phone's per-app seconds on day [d] (midnight to midnight), most used first; null without Usage access. */
    fun day(c: Context, d: LocalDate): List<Pair<String, Long>>? =
        totals(c, usageDayStart(d), usageDayStart(d.plusDays(1)))?.toList()?.sortedByDescending { it.second }
}

/** The person's app-time sharing choice ([AppShareConsent]), and what older partner phones get of it. */
object AppShare {
    private const val K = "app_share"
    val version = mutableIntStateOf(0)

    private fun stored(c: Context): AppShareConsent? {
        val s = Db.getObj(c, K, AppShareConsent.serializer()) ?: return null
        if (s.locks.isEmpty()) return s
        // Until 0.6.0 one consent covered app time and app locks: once, each gets its own.
        synchronized(this) {
            val now = Db.getObj(c, K, AppShareConsent.serializer()) ?: return null
            val (time, locks) = AppLockCore.split(now)
            if (locks != null) {
                AppLockShare.takeOver(c, locks)
                Db.setObj(c, K, AppShareConsent.serializer(), time)
            }
            return time
        }
    }

    /** The link sharing is tied to, or null when not linked. */
    fun linkId(c: Context): String? = Link.code(c).takeIf { it.isNotEmpty() }?.let { Link.channel(it) }

    /** The consent given for [link] ([AppHistory.align]). */
    fun consentFor(c: Context, link: String): AppShareConsent? = AppShareCore.active(stored(c), link)

    /** Sharing in force now: given for this link (all apps, or the single apps chosen before 0.6.0). */
    fun active(c: Context): AppShareConsent? = AppShareCore.active(stored(c), linkId(c))

    /** Every app from now, later installs included. Confirmed by the person on the page. Never touches app locks. */
    fun shareAll(c: Context, to: String) {
        val link = linkId(c) ?: return
        val next = AppShareCore.toAll(active(c), link, to, Clock.ms())
        Db.setObj(c, K, AppShareConsent.serializer(), next)
        AppHistory.align(c, link)
        version.intValue++
        Store.log(c, "APP_SHARE_ALL", "Sharing time for all apps with ${Roles.PARTNER_MID}")
        Sync.changed(c)
    }

    /** Off: nothing more is counted, and the partner's phone hides every day until it is on again. */
    fun stop(c: Context) {
        if (stored(c) == null) return
        end(c)
        Store.log(c, "APP_SHARE_OFF", "Stopped sharing app time")
        Sync.changed(c)
    }

    /** Called on unlink, before the code is gone: consent belonged to that link. */
    fun forget(c: Context) {
        if (stored(c) != null) end(c)
    }

    private fun end(c: Context) {
        Db.setObj(c, K, AppShareConsent.serializer(), null)
        linkId(c)?.let { AppHistory.align(c, it) }
        version.intValue++
        // The last minutes before the end belong to the history kept here.
        val app = c.applicationContext
        kotlin.concurrent.thread(name = "app-history") { runCatching { AppHistory.record(app) } }
    }

    /**
     * The payload for [Wire.appTime], which phones before 0.6.0 read; null when nothing is shared. Days run
     * midnight to midnight and count only from when each app's sharing was confirmed. A partner that has
     * the history gets just today here (Manage app locks shows it).
     */
    fun payload(c: Context): AppTimeShare? {
        val consent = AppHistoryCore.clamp(active(c), AppHistory.since(c)) ?: return null
        if (!AppUsage.hasAccess(c)) return AppTimeShare(consent.apps, emptyList(), Clock.ms(), consent.allSince)
        val only = consent.apps.map { it.pkg }.toSet()
        val history = (Sync.partner(c)?.histV ?: 0) >= AppHistoryCore.V
        return AppShareCore.build(
            consent, Clock.today(), Clock.ms(), AppUsage::usageDayStart,
            label = { Limits.appLabel(c, it) },
            count = if (history) 1 else AppShareCore.DAYS,
        ) { pkgs, from, to ->
            when {
                // Only ever asked about shared apps; the filter keeps it that way.
                pkgs != null -> AppUsage.totals(c, from, to, pkgs intersect only).orEmpty()
                // Every app: only with All apps.
                consent.all -> AppUsage.totals(c, from, to).orEmpty()
                else -> emptyMap()
            }
        }.copy(whole = true)
    }
}

/**
 * The person's consent for the partner to change app locks ([AppLockConsent]). Separate from app time since 0.6.0.
 * Since 0.6.1 Off covers every way to change app rules: partner controls ask it too ([CtlCore.appRulesWhy]).
 */
object AppLockShare {
    private const val K = "app_lock_share"

    fun active(c: Context): AppLockConsent? {
        AppShare.active(c) // moves a joint consent from an older version first
        return AppLockCore.active(Db.getObj(c, K, AppLockConsent.serializer()), AppShare.linkId(c))
    }

    internal fun takeOver(c: Context, s: AppLockConsent) = Db.setObj(c, K, AppLockConsent.serializer(), s)

    /** Allows app locks for [apps], or every app (null). Confirmed by the person on the page. Never shares app time. */
    fun allow(c: Context, to: String, apps: List<Pair<String, String>>?) {
        val link = AppShare.linkId(c) ?: return
        val was = active(c)
        save(c, AppLockCore.allow(was, link, to, apps?.toMap(), Db.newId(12), Clock.ms()))
        val which = if (apps == null) "all apps" else "${apps.size} app${if (apps.size == 1) "" else "s"}"
        Store.log(c, if (was == null) "APP_LOCKS_ON" else "APP_LOCKS_EDIT", "${Roles.PARTNER} can set Night Lock rules for $which")
    }

    /** Off: changes made under the old grant are refused from now on. */
    fun stop(c: Context) {
        if (active(c) == null) return
        save(c, null)
        // The partner's waiting changes to app rules in partner controls end with it.
        Controls.appRulesOff(c)
        Store.log(c, "APP_LOCKS_OFF", "${Roles.PARTNER} can no longer change your app locks")
    }

    /** Called on unlink: consent belonged to that link. */
    fun forget(c: Context) {
        AppShare.active(c)
        if (Db.str(c, K).isEmpty()) return
        Db.setObj(c, K, AppLockConsent.serializer(), null)
        AppShare.version.intValue++
    }

    private fun save(c: Context, s: AppLockConsent?) {
        Db.setObj(c, K, AppLockConsent.serializer(), s)
        AppShare.version.intValue++
        Sync.changed(c)
    }
}

/**
 * Partner link › Share my phone unlocks: off until this phone's user turns it on and confirms, and tied to the
 * link in use, like [AppShare]. While on, the lock guard notes the time of the newest unlock, and only that is
 * sent: no list of them, never which app, nothing from before it was turned on.
 */
object UnlockShare {
    private const val K = "unlock_share"
    private const val K_LAST = "unlock_last"

    private fun consent(c: Context): UnlockConsent? = Db.getObj(c, K, UnlockConsent.serializer())

    /** What the partner gets now, or null while it is off. */
    fun payload(c: Context): LastUnlock? = UnlockShareCore.payload(consent(c), AppShare.linkId(c), Db.long(c, K_LAST))

    fun start(c: Context) {
        val link = AppShare.linkId(c) ?: return
        if (payload(c) != null) return
        Db.setLong(c, K_LAST, 0)
        Db.setObj(c, K, UnlockConsent.serializer(), UnlockConsent(link, Clock.ms()))
        AppShare.version.intValue++
        Store.log(c, "UNLOCK_SHARE_ON", "Sharing the last phone unlock with ${Roles.PARTNER_MID}")
        Sync.changed(c)
    }

    fun stop(c: Context) {
        if (payload(c) == null) return
        forget(c)
        Store.log(c, "UNLOCK_SHARE_OFF", "Stopped sharing the last phone unlock")
        Sync.changed(c)
    }

    /** Also on unlink: the choice belonged to that link. */
    fun forget(c: Context) {
        if (Db.str(c, K).isEmpty() && Db.long(c, K_LAST) == 0L) return
        Db.setObj(c, K, UnlockConsent.serializer(), null)
        Db.setLong(c, K_LAST, 0)
        AppShare.version.intValue++
    }

    /** The phone was unlocked. Nothing is kept while sharing is off. */
    fun seen(c: Context) {
        if (payload(c) != null) Db.setLong(c, K_LAST, Clock.ms())
    }

    /** The sync loop asks: an unlock the partner doesn't have yet, a few minutes apart at most. */
    fun due(c: Context): Boolean = UnlockShareCore.due(payload(c), Sync.lastSent(c), Clock.ms())
}
