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
 * turns on in Android's settings). Nothing is stored by de-doom: each screen asks Android again. Only
 * [AppShare] ever sends anything, and only per-app totals for the apps chosen there (or every app, with
 * All apps), from when that was chosen.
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
        val events = runCatching { usm.queryEvents(from - 3 * 3600_000L, minOf(to, now)) }.getOrNull() ?: return null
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

/** The person's app-time sharing choice ([AppShareConsent]) and what it sends. */
object AppShare {
    private const val K = "app_share"
    val version = mutableIntStateOf(0)

    private fun stored(c: Context) = Db.getObj(c, K, AppShareConsent.serializer())

    /** The link sharing is tied to, or null when not linked. */
    fun linkId(c: Context): String? = Link.code(c).takeIf { it.isNotEmpty() }?.let { Link.channel(it) }

    /** Sharing in force now: given for this link, with at least one app or All apps. */
    fun active(c: Context): AppShareConsent? = AppShareCore.active(stored(c), linkId(c))

    fun start(c: Context, to: String, apps: List<Pair<String, String>>) {
        val link = linkId(c) ?: return
        val base = active(c) ?: AppShareConsent(link, to, emptyList())
        save(c, AppShareCore.withApps(base, apps, Clock.ms()))
        Store.log(c, "APP_SHARE_ON", "Sharing app time for ${apps.size} app${if (apps.size == 1) "" else "s"} with ${Roles.PARTNER_MID}")
    }

    /** All apps from now: apps already shared keep their start ([AppShareCore.toAll]). */
    fun shareAll(c: Context, to: String) {
        val link = linkId(c) ?: return
        save(c, AppShareCore.toAll(active(c), link, to, Clock.ms()))
        Store.log(c, "APP_SHARE_ALL", "Sharing time for all apps with ${Roles.PARTNER_MID}")
    }

    /** From All apps back to [keep] only; every other app leaves the next state ([AppShareCore.toSelected]). */
    fun shareOnly(c: Context, keep: List<Pair<String, String>>) {
        val cur = active(c) ?: return
        save(c, AppShareCore.toSelected(cur, keep, Clock.ms()))
        Store.log(c, "APP_SHARE_EDIT", "Sharing ${keep.size} selected app${if (keep.size == 1) "" else "s"} only")
    }

    fun remove(c: Context, pkgs: Set<String>) {
        val cur = active(c) ?: return
        save(c, AppShareCore.withoutApps(cur, pkgs))
        Store.log(c, "APP_SHARE_EDIT", "Stopped sharing ${pkgs.size} app${if (pkgs.size == 1) "" else "s"}")
    }

    // ---------------- Share usage and allow app locks (LockShareCore.kt) ----------------

    /**
     * Share usage and allow app locks for exactly [keep]: confirmed by the person on the consent screen. Apps
     * not in [keep] stop being shared. A grant already in force stays (its pending edits stay valid).
     */
    fun allowLocksSelected(c: Context, to: String, keep: List<Pair<String, String>>) {
        val link = linkId(c) ?: return
        val was = active(c)
        save(c, AppShareCore.withLocksSelected(was, link, to, keep, Clock.ms(), Db.newId(12)))
        if (was?.allowsLocks != true) {
            Store.log(c, "APP_LOCKS_ON", "${Roles.PARTNER} can see time in and set Night Lock rules for ${keep.size} app${if (keep.size == 1) "" else "s"}")
        } else {
            Store.log(c, "APP_SHARE_EDIT", "Sharing ${keep.size} selected app${if (keep.size == 1) "" else "s"}, with app locks")
        }
    }

    /** All apps, and allow app locks for every app: confirmed by the person on the consent screen. */
    fun allowLocksAll(c: Context, to: String) {
        val link = linkId(c) ?: return
        val was = active(c)
        save(c, AppShareCore.withLocksAll(was, link, to, Clock.ms(), Db.newId(12)))
        if (was?.allowsLocks != true) Store.log(c, "APP_LOCKS_ON", "${Roles.PARTNER} can see time in and set Night Lock rules for all apps")
        else Store.log(c, "APP_SHARE_ALL", "Sharing time for all apps with ${Roles.PARTNER_MID}, with app locks")
    }

    /** App locks off; app time sharing stays as it is. Edits made under the old grant are refused from now on. */
    fun stopLocks(c: Context) {
        val cur = active(c)?.takeIf { it.allowsLocks } ?: return
        save(c, AppShareCore.withoutLocks(cur))
        Store.log(c, "APP_LOCKS_OFF", "${Roles.PARTNER} can no longer change your app locks")
    }

    fun stop(c: Context) {
        if (stored(c) == null) return
        if (active(c)?.allowsLocks == true) Store.log(c, "APP_LOCKS_OFF", "${Roles.PARTNER} can no longer change your app locks")
        Db.setObj(c, K, AppShareConsent.serializer(), null)
        version.intValue++
        Store.log(c, "APP_SHARE_OFF", "Stopped sharing app time")
        Sync.changed(c)
    }

    /** Called on unlink: consent belonged to that link. */
    fun forget(c: Context) {
        if (stored(c) == null) return
        Db.setObj(c, K, AppShareConsent.serializer(), null)
        version.intValue++
    }

    private fun save(c: Context, s: AppShareConsent) {
        Db.setObj(c, K, AppShareConsent.serializer(), s.takeIf { it.apps.isNotEmpty() || it.all })
        version.intValue++
        Sync.changed(c)
    }

    /**
     * The payload for [Wire.appTime], or null when nothing is shared (or Usage access is off). Since 0.4.1
     * whole days, midnight to midnight, as Digital Wellbeing shows them ([AppShareCore.wholeDays]): the
     * shared apps' full days, not only the time after sharing was turned on.
     */
    fun payload(c: Context): AppTimeShare? {
        val consent = active(c) ?: return null
        if (!AppUsage.hasAccess(c)) return AppTimeShare(consent.apps, emptyList(), Clock.ms(), consent.allSince)
        val whole = AppShareCore.wholeDays(consent)
        val only = whole.apps.map { it.pkg }.toSet()
        return AppShareCore.build(
            whole, Clock.today(), System.currentTimeMillis(), AppUsage::usageDayStart,
            label = { Limits.appLabel(c, it) },
        ) { pkgs, from, to ->
            when {
                // Only ever asked about shared apps; the filter keeps it that way.
                pkgs != null -> AppUsage.totals(c, from, to, pkgs intersect only).orEmpty()
                // Every app: only with All apps.
                whole.all -> AppUsage.totals(c, from, to).orEmpty()
                else -> emptyMap()
            }
        }.copy(whole = true)
    }
}
