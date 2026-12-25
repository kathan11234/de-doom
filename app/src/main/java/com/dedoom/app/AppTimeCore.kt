package com.dedoom.app

import kotlinx.serialization.Serializable

/*
 * App time (0.3.11). Plain Kotlin (no Android), unit-tested in AppTimeCoreTest.
 *
 * View my app usage: per-app time on this phone, from Android's usage events. Private: never stored by
 * de-doom, never synced.
 *
 * Share my app time: off by default, one switch for every app (0.6.0), confirmed by naming who receives it.
 * From then on, and only then, daily totals travel inside the encrypted partner state and are kept as
 * history (AppHistoryCore.kt); [Wire.appTime] is what older phones read. Never sent: websites, messages, when
 * an app was opened, or anything from before consent. Consent is tied to one link: unlinking or a new code
 * ends it. A choice of single apps made before 0.6.0 keeps working for those apps until it is changed.
 *
 * All apps (0.4.0): instead of a list, every app on this phone, apps installed later included, each from
 * the moment All apps was confirmed ([AppShareConsent.allSince]); an app already shared keeps its own,
 * earlier start. Only apps with time are sent, and never more than [AppShareCore.MAX_BYTES] of it: what
 * doesn't fit is counted in [AppTimeShare.more] and said on the partner's screen, never dropped silently.
 */

/** One foreground change from Android's usage events, reduced to what the sums need. */
data class UsageEv(val at: Long, val pkg: String, val kind: Kind) {
    enum class Kind { RESUMED, PAUSED, SCREEN_OFF }
}

object UsageCore {
    /** How far before a day the events are read, to see which app was already in front (a long film opened at 8:50 pm). */
    const val LOOK_BACK_MS = 12 * 3600_000L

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
data class AppShareConsent(
    val link: String,
    val to: String,
    val apps: List<SharedApp>,
    /** All apps since then (epoch ms); 0: only [apps]. Absent in consents saved before 0.4.0. */
    val allSince: Long = 0,
    /**
     * Until 0.6.0 one consent covered both: the grant id for app locks. Read once, to move it to its own
     * [AppLockConsent] ([AppLockCore.split]); app time never allows lock changes.
     */
    val locks: String = "",
) {
    val all: Boolean get() = allSince > 0
}

/**
 * The person's consent for the partner to set Night Lock rules of apps (0.6.0: its own, apart from app time, so
 * neither ever turns the other on). [id]: the grant, new at every opt-in. [apps]: package to label, or
 * every app that can be opened ([all]). [at]: when it was given (0: before 0.6.1).
 */
@Serializable
data class AppLockConsent(val link: String, val to: String, val id: String, val all: Boolean = false, val apps: Map<String, String> = emptyMap(), val at: Long = 0)

object AppLockCore {
    fun active(consent: AppLockConsent?, link: String?): AppLockConsent? =
        consent?.takeIf { link != null && it.link == link && it.id.isNotEmpty() && (it.all || it.apps.isNotEmpty()) }

    /**
     * A consent from before 0.6.0 that covered both: app time as it was, without the grant, and the app-lock
     * consent for exactly the same apps under the same grant (the partner's waiting changes stay valid).
     */
    fun split(old: AppShareConsent): Pair<AppShareConsent, AppLockConsent?> =
        if (old.locks.isEmpty()) old to null
        else old.copy(locks = "") to AppLockConsent(old.link, old.to, old.locks, old.all, if (old.all) emptyMap() else old.apps.associate { it.pkg to it.label })

    /** [was] changed to [apps] (null: every app); the grant [id] is used only when none is in force for [link]. */
    fun allow(was: AppLockConsent?, link: String, to: String, apps: Map<String, String>?, id: String, now: Long = 0): AppLockConsent {
        val old = active(was, link)
        return AppLockConsent(link, to, old?.id ?: id, all = apps == null, apps = apps.orEmpty(), at = old?.at ?: now)
    }
}

/** What the partner receives: daily totals for the shared apps, per activity day. Seconds. */
@Serializable
data class AppTimeDay(val day: String, val secs: Map<String, Int> = emptyMap())

@Serializable
data class AppTimeShare(
    val apps: List<SharedApp> = emptyList(),
    val days: List<AppTimeDay> = emptyList(),
    /** When these totals were worked out (epoch ms). */
    val asOf: Long = 0,
    /** All apps shared since then (0.4.0); 0: only [apps]. With it, an app missing from a sent day had no time. */
    val allSince: Long = 0,
    /** Apps with time left out so the state stays small enough to send (the least used). */
    val more: Int = 0,
    /**
     * 0.4.1: [days] run midnight to midnight (as Digital Wellbeing counts them), not from 5 am. The first day
     * counts from when sharing was confirmed. Absent from older phones.
     */
    val whole: Boolean = false,
)

object AppShareCore {
    /** Days of totals sent: today and the six before (Android keeps about a week of usage events). */
    const val DAYS = 7
    /** At most this many apps can be shared (keeps the encrypted state small). */
    const val MAX_APPS = 12

    /** The consent that applies to [link] right now, or null (none, another link, or no apps left). */
    fun active(consent: AppShareConsent?, link: String?): AppShareConsent? =
        consent?.takeIf { link != null && it.link == link && (it.apps.isNotEmpty() || it.all) }

    /**
     * Most bytes of app time in one state (JSON). The relay takes at most 64 KiB per (encrypted, base64)
     * state, and the rest of the state needs room too.
     */
    const val MAX_BYTES = 28_000

    /**
     * The payload for the partner. [totals] gives seconds per app for one window [from, to); it is asked
     * about the shared apps (a set), or with null about every app (All apps only), and never about time
     * before an app's start. Days before an app was shared don't list it. Days are activity days:
     * [dayStart] gives a day's start (epoch ms), the day after's start is its end. [label] names apps
     * that All apps adds.
     */
    fun build(
        consent: AppShareConsent,
        today: java.time.LocalDate,
        now: Long,
        dayStart: (java.time.LocalDate) -> Long,
        label: (String) -> String = { it },
        maxBytes: Int = MAX_BYTES,
        /** How many days, today included. A partner with the history gets only today this way. */
        count: Int = DAYS,
        totals: (pkgs: Set<String>?, from: Long, to: Long) -> Map<String, Long>,
    ): AppTimeShare {
        val all = consent.all
        // With All apps, a listed app counts from its own start or from All apps, whichever came first.
        val listed = consent.apps.distinctBy { it.pkg }.let { l ->
            if (all) l.map { it.copy(since = minOf(it.since, consent.allSince)) } else l.take(MAX_APPS)
        }
        val listedPkgs = listed.map { it.pkg }.toSet()
        val days = mutableListOf<AppTimeDay>()
        val others = HashMap<String, Long>() // All apps: seconds over the whole window, per unlisted app
        for (i in (count - 1) downTo 0) {
            val d = today.minusDays(i.toLong())
            val start = dayStart(d)
            val end = dayStart(d.plusDays(1))
            // Apps whose sharing had started before this day ended, each from its own start.
            val byStart = listed.filter { it.since < end }.groupBy { maxOf(start, it.since) }
            val allToday = all && consent.allSince < end
            if (byStart.isEmpty() && !allToday) continue
            val secs = LinkedHashMap<String, Int>()
            for ((from, group) in byStart) {
                val pkgs = group.map { it.pkg }.toSet()
                val got = totals(pkgs, from, minOf(end, now))
                for (p in pkgs) secs[p] = (got[p] ?: 0L).coerceIn(0, 86_400).toInt()
            }
            if (allToday) {
                val got = totals(null, maxOf(start, consent.allSince), minOf(end, now))
                for ((p, s) in got) {
                    if (p in listedPkgs || s <= 0) continue
                    secs[p] = s.coerceIn(0, 86_400).toInt()
                    others[p] = (others[p] ?: 0L) + s
                }
            }
            days += AppTimeDay(d.toString(), secs)
        }
        if (!all) return AppTimeShare(listed, days, now)
        // Most used first, so whatever has to stay out for size is the least used.
        val ranked = others.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key }
        val names = ranked.associateWith { label(it) }
        fun share(keep: Int): AppTimeShare {
            val kept = ranked.take(keep).toSet()
            return AppTimeShare(
                apps = listed + ranked.take(keep).map { SharedApp(it, names.getValue(it), consent.allSince) },
                days = days.map { day -> day.copy(secs = day.secs.filterKeys { it in listedPkgs || it in kept }) },
                asOf = now,
                allSince = consent.allSince,
                more = ranked.size - keep,
            )
        }
        var keep = ranked.size
        var out = share(keep)
        while (keep > 0 && bytes(out) > maxBytes) {
            keep = minOf(keep - 1, keep * 9 / 10)
            out = share(keep)
        }
        return out
    }

    /** The size of [share] as it travels (UTF-8 JSON). */
    fun bytes(share: AppTimeShare): Int =
        JsonCfg.encodeToString(AppTimeShare.serializer(), share).toByteArray(Charsets.UTF_8).size

    /**
     * All apps from [now]. Apps already shared keep their own, earlier start; every other app, those
     * installed later included, counts from [now]. Already All apps: unchanged.
     */
    fun toAll(consent: AppShareConsent?, link: String, to: String, now: Long): AppShareConsent =
        if (consent != null && consent.link == link && consent.all) consent
        else (consent?.takeIf { it.link == link } ?: AppShareConsent(link, to, emptyList())).copy(to = to, allSince = now)
}

/** How the partner's shared app time reads on the viewer's side. */
object AppTimeView {
    /** Older than this, the partner's state is shown as not current. */
    const val STALE_MS = 65 * 60_000L

    data class Line(val pkg: String, val label: String, val secs: Int?, val partial: Boolean)

    /** What the partner's app time says about one day. */
    enum class DayState {
        /** Sharing started after this day ended. */
        BEFORE,
        /** All apps: the partner's phone sent nothing for this day (more than a week ago, or not reached). */
        NO_DATA,
        /** All apps: sent, but no app had time. */
        NONE_USED,
        LINES,
    }

    fun dayState(share: AppTimeShare?, day: java.time.LocalDate, dayStart: (java.time.LocalDate) -> Long): DayState {
        share ?: return DayState.BEFORE
        val end = dayStart(day.plusDays(1))
        val started = share.apps.any { it.since < end } || (share.allSince in 1 until end)
        if (!started) return DayState.BEFORE
        if (share.allSince > 0 && share.days.none { it.day == day.toString() }) return DayState.NO_DATA
        return if (lines(share, day, dayStart).isEmpty()) DayState.NONE_USED else DayState.LINES
    }

    /**
     * The shared apps on [day]: an app shared after that day ended isn't listed; the day an app's
     * sharing started is [Line.partial] (only the time after it counts). [secs] null: the partner's phone
     * sent nothing for that day (outside what it sends, or not reached yet). All apps: only apps with
     * time that day, as the partner's phone sends no others.
     */
    fun lines(share: AppTimeShare?, day: java.time.LocalDate, dayStart: (java.time.LocalDate) -> Long): List<Line> {
        share ?: return emptyList()
        val end = dayStart(day.plusDays(1))
        val start = dayStart(day)
        val sent = share.days.firstOrNull { it.day == day.toString() }
        if (share.allSince > 0) {
            sent ?: return emptyList()
            return share.apps.filter { it.since < end }.mapNotNull { a ->
                sent.secs[a.pkg]?.takeIf { it > 0 }?.let { Line(a.pkg, a.label, it, partial = a.since > start) }
            }.sortedByDescending { it.secs }
        }
        return share.apps.filter { it.since < end }.map { a ->
            Line(a.pkg, a.label, sent?.secs?.get(a.pkg), partial = a.since > start)
        }.sortedByDescending { it.secs ?: -1 }
    }

    fun stale(lastUpdate: Long, now: Long) = lastUpdate <= 0 || now - lastUpdate > STALE_MS

    /** Since 0.4.1 the partner's phone sends usage every [FRESH_MS]; older than [USAGE_STALE_MS] reads as not current. */
    const val FRESH_MS = 5 * 60_000L
    const val USAGE_STALE_MS = 20 * 60_000L

    /** How much an app was used on a sent [day]; null when its time wasn't sent (never a zero). */
    fun sentSecs(day: AppTimeDay?, pkg: String): Int? = day?.secs?.get(pkg)

    fun usageStale(asOf: Long, now: Long) = asOf <= 0 || now - asOf > USAGE_STALE_MS
}

/** "1h 12m", "45 min", "under 1 min" for 1 to 59 seconds, "0 min" for none. */
fun fmtSecs(sec: Long): String {
    val m = sec / 60
    return if (m >= 60) "${m / 60}h ${m % 60}m" else if (m == 0L && sec > 0) "under 1 min" else "$m min"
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
    /** Not answered before what it asked for was over ([RequestCore.expired]). */
    EXPIRED("Expired"),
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

    fun state(r: Request, deliveredUpTo: Long, today: java.time.LocalDate): ReqState =
        if (r.late || expired(r, today)) ReqState.EXPIRED else state(r.status, r.at, deliveredUpTo)

    /**
     * An unanswered request whose time is over on activity day [today]: more time counts for the day it was
     * asked (until 5:00 am), an exam night for the night before its morning. Sick days stay answerable: a
     * past day's penalties wait for the answer. Both phones work it out alone; nothing is sent about it.
     */
    fun expired(r: Request, today: java.time.LocalDate): Boolean {
        if (r.status != RStatus.PENDING || r.instant) return false
        val d = runCatching { java.time.LocalDate.parse(r.day) }.getOrNull() ?: return false
        return when (r.kind) {
            RKind.UNLOCK -> d < today
            RKind.EXAM -> d <= today
            RKind.SICK -> false
        }
    }

    /**
     * Whether a yes that arrives on [today] may no longer be applied. Minutes start on arrival, so more time
     * goes by [today]; an exam night goes by the day it was approved on ([decided]): approved in time, it
     * still excuses the morning when the answer arrives late.
     */
    fun tooLate(r: Request, decided: java.time.LocalDate, today: java.time.LocalDate): Boolean =
        expired(r, if (r.kind == RKind.EXAM) minOf(decided, today) else today)
}
