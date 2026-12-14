package com.dedoom.app

import kotlinx.serialization.Serializable

/*
 * App time (0.3.11). Plain Kotlin (no Android), unit-tested in AppTimeCoreTest.
 *
 * View my app usage: per-app time on this phone, from Android's usage events. Private: never stored by
 * de-doom, never synced.
 *
 * Share my app time: off by default. The person picks apps and confirms who receives the totals. From
 * then on, and only then, daily totals for exactly those apps travel inside the encrypted partner state
 * ([Wire.appTime]). Never sent: other apps' names or time, a device-wide total, websites, messages,
 * when an app was opened, or anything from before consent. Consent is tied to one link: unlinking or a
 * new code ends it. Removing an app (or stopping) drops it, and its past totals, from the next state the
 * partner receives, which replaces the one before.
 */

/** One foreground change from Android's usage events, reduced to what the sums need. */
data class UsageEv(val at: Long, val pkg: String, val kind: Kind) {
    enum class Kind { RESUMED, PAUSED, SCREEN_OFF }
}

object UsageCore {
    /**
     * Seconds each app was in front within [from, to), from [events] in time order. Events from before
     * [from] are used only to know which app was in front at [from]. An app stays counted until it is
     * paused, another app resumes, or the screen goes off; the last open interval ends at min(to, now).
     * Apps in [skip] (home screen, system UI, de-doom) are never counted.
     */
    fun foreground(events: List<UsageEv>, from: Long, to: Long, now: Long, skip: Set<String> = emptySet()): Map<String, Long> {
        val end = minOf(to, now)
        val out = HashMap<String, Long>()
        if (end <= from) return out
        var cur: String? = null
        var since = 0L
        fun close(t: Long) {
            val p = cur ?: return
            val a = maxOf(since, from)
            val b = minOf(t, end)
            if (b > a && p !in skip) out[p] = (out[p] ?: 0L) + (b - a)
            cur = null
        }
        for (e in events.sortedBy { it.at }) {
            if (e.at >= end) break
            when (e.kind) {
                UsageEv.Kind.RESUMED -> {
                    if (cur != e.pkg) {
                        close(e.at)
                        cur = e.pkg
                        since = e.at
                    }
                }
                UsageEv.Kind.PAUSED -> if (cur == e.pkg) close(e.at)
                UsageEv.Kind.SCREEN_OFF -> close(e.at)
            }
        }
        close(end)
        return out.mapValues { it.value / 1000 }.filterValues { it > 0 }
    }
}

// ---------------- sharing ----------------

/** One app the person chose to share, and when its sharing started (epoch ms; nothing before counts). */
@Serializable
data class SharedApp(val pkg: String, val label: String, val since: Long)

/**
 * The person's consent on this phone. [link]: the link it was given for (Link.channel of the code, never
 * the code itself); any other link, or none, means no consent. [to]: the partner name shown when it
 * was given.
 */
@Serializable
data class AppShareConsent(val link: String, val to: String, val apps: List<SharedApp>)

/** What the partner receives: daily totals for the shared apps, per activity day. Seconds. */
@Serializable
data class AppTimeDay(val day: String, val secs: Map<String, Int> = emptyMap())

@Serializable
data class AppTimeShare(
    val apps: List<SharedApp> = emptyList(),
    val days: List<AppTimeDay> = emptyList(),
    /** When these totals were worked out (epoch ms). */
    val asOf: Long = 0,
)

object AppShareCore {
    /** Days of totals sent: today and the six before (Android keeps about a week of usage events). */
    const val DAYS = 7
    /** At most this many apps can be shared (keeps the encrypted state small). */
    const val MAX_APPS = 12

    /** The consent that applies to [link] right now, or null (none, another link, or no apps left). */
    fun active(consent: AppShareConsent?, link: String?): AppShareConsent? =
        consent?.takeIf { link != null && it.link == link && it.apps.isNotEmpty() }

    /**
     * The payload for the partner. [totals] gives seconds per app for one window [from, to); it is only
     * ever asked about shared apps, and never about time before an app's [SharedApp.since]. Days before
     * an app was shared don't list it. Days are activity days: [dayStart] gives a day's start (epoch ms),
     * the day after's start is its end.
     */
    fun build(
        consent: AppShareConsent,
        today: java.time.LocalDate,
        now: Long,
        dayStart: (java.time.LocalDate) -> Long,
        totals: (pkgs: Set<String>, from: Long, to: Long) -> Map<String, Long>,
    ): AppTimeShare {
        val apps = consent.apps.distinctBy { it.pkg }.take(MAX_APPS)
        val days = mutableListOf<AppTimeDay>()
        for (i in (DAYS - 1) downTo 0) {
            val d = today.minusDays(i.toLong())
            val start = dayStart(d)
            val end = dayStart(d.plusDays(1))
            // Apps whose sharing had started before this day ended, each from its own start.
            val byStart = apps.filter { it.since < end }.groupBy { maxOf(start, it.since) }
            if (byStart.isEmpty()) continue
            val secs = LinkedHashMap<String, Int>()
            for ((from, group) in byStart) {
                val pkgs = group.map { it.pkg }.toSet()
                val got = totals(pkgs, from, minOf(end, now))
                for (p in pkgs) secs[p] = (got[p] ?: 0L).coerceIn(0, 86_400).toInt()
            }
            days += AppTimeDay(d.toString(), secs)
        }
        return AppTimeShare(apps, days, now)
    }

    /** Adds [add] (shared from [now]) and keeps the apps already shared with their own start. */
    fun withApps(consent: AppShareConsent, add: List<Pair<String, String>>, now: Long): AppShareConsent {
        val have = consent.apps.map { it.pkg }.toSet()
        val fresh = add.filter { it.first !in have }.map { SharedApp(it.first, it.second, now) }
        return consent.copy(apps = (consent.apps + fresh).take(MAX_APPS))
    }

    /** Drops [remove]: from the next state the partner receives, these apps and their past totals are gone. */
    fun withoutApps(consent: AppShareConsent, remove: Set<String>): AppShareConsent =
        consent.copy(apps = consent.apps.filter { it.pkg !in remove })
}

/** How the partner's shared app time reads on the viewer's side. */
object AppTimeView {
    /** Older than this, the partner's state is shown as not current. */
    const val STALE_MS = 65 * 60_000L

    data class Line(val pkg: String, val label: String, val secs: Int?, val partial: Boolean)

    /**
     * The shared apps on [day]: an app shared after that day ended isn't listed; the day an app's
     * sharing started is [Line.partial] (only the time after it counts). [secs] null: the partner's phone
     * sent nothing for that day (outside what it sends, or not reached yet).
     */
    fun lines(share: AppTimeShare?, day: java.time.LocalDate, dayStart: (java.time.LocalDate) -> Long): List<Line> {
        share ?: return emptyList()
        val end = dayStart(day.plusDays(1))
        val start = dayStart(day)
        val sent = share.days.firstOrNull { it.day == day.toString() }
        return share.apps.filter { it.since < end }.map { a ->
            Line(a.pkg, a.label, sent?.secs?.get(a.pkg), partial = a.since > start)
        }.sortedByDescending { it.secs ?: -1 }
    }

    fun stale(lastUpdate: Long, now: Long) = lastUpdate <= 0 || now - lastUpdate > STALE_MS
}

/** "1h 12m", "45 min", "0 min". */
fun fmtSecs(sec: Long): String {
    val m = sec / 60
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "$m min"
}

// ---------------- request status (Partner › Your requests) ----------------

enum class ReqState(val title: String) {
    /** Saved on this phone, not yet accepted by the server for delivery. */
    SENDING("Sending"),
    PENDING("Pending"),
    APPROVED("Approved"),
    DECLINED("Declined"),
    /** A free sick day: no approval needed. */
    TAKEN("Taken"),
}

object RequestCore {
    /**
     * [deliveredUpTo]: the snapshot time of the last state the server accepted. A request saved before
     * it was in that state, so it has been accepted for delivery; a newer one is still sending.
     */
    fun state(status: RStatus, at: Long, deliveredUpTo: Long): ReqState = when (status) {
        RStatus.AUTO -> ReqState.TAKEN
        RStatus.APPROVED -> ReqState.APPROVED
        RStatus.DENIED -> ReqState.DECLINED
        RStatus.PENDING -> if (at < deliveredUpTo) ReqState.PENDING else ReqState.SENDING
    }
}
