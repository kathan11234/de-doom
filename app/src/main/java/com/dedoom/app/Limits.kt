package com.dedoom.app

import android.content.Context

/**
 * Daily app limits (the "app limited per day" penalty) as the user meets them: time left, the
 * reset time, a 5-minute peek every 20 minutes without approval, and minutes the partner approved.
 * The timing rules themselves are in [Plan].
 */
object Limits {
    /** The daily count belongs to the activity day, which turns over at 5:00 am (see Rules.activityDay). */
    const val RESET_MIN = 5 * 60

    fun resetText(): String = Night.fmtMin(RESET_MIN)

    /**
     * The day daily limits count for (0.4.1): the activity day, which turns over at 5:00 am, or earlier,
     * the moment the morning's wake check is done (it opens at 4:00 am, or an earlier alarm): waking up
     * starts a fresh day of limits. "Woke up early" doesn't: it ends only the Night Lock, limits stay on.
     */
    fun day(c: Context, t: java.time.LocalDateTime = Night.now()): java.time.LocalDate {
        val d = t.toLocalDate()
        if (t.hour * 60 + t.minute < RESET_MIN && Store.wakeDoneAt(c, d) != null && !Store.wokeEarly(c, d)) return d
        return Rules.activityDay(t)
    }

    data class Row(
        val pkg: String,
        val label: String,
        val limitMin: Int,
        val extraMin: Int,
        val usedSec: Int,
        val leftSec: Int,
        val penaltyUntil: Long,
    )

    /** Every app with a daily limit today (a penalty's or one's own), soonest to run out first. */
    fun rows(c: Context): List<Row> {
        val pens = Penalties.active(c).filter { it.option.type == PType.APP_LIMIT && it.option.pkg.isNotEmpty() }.groupBy { it.option.pkg }
        val own = DayPlan.limits(c).associateBy { it.pkg }
        return (pens.keys + own.keys).map { pkg ->
            val ps = pens[pkg].orEmpty()
            val limit = (ps.map { it.option.minutes } + listOfNotNull(own[pkg]?.min)).min()
            val extra = extraMin(c, pkg)
            val used = Usage.seconds(c, pkg)
            Row(pkg, own[pkg]?.label?.ifBlank { null } ?: appLabel(c, pkg), limit, extra, used, Plan.limitLeftSec(limit, extra, used), ps.maxOfOrNull { it.until } ?: 0L)
        }.sortedBy { it.leftSec }
    }

    /** The limit in force for [pkg] today (minutes), or null. */
    fun limitFor(c: Context, pkg: String): Int? = rows(c).firstOrNull { it.pkg == pkg }?.limitMin

    fun appLabel(c: Context, pkg: String): String = runCatching {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })

    // ---------------- minutes approved by the partner ----------------

    private fun extraKey(c: Context, pkg: String) = "limit_extra_${day(c)}_$pkg"

    fun extraMin(c: Context, pkg: String) = Db.int(c, extraKey(c, pkg))

    fun addExtra(c: Context, pkg: String, minutes: Int) {
        Db.setInt(c, extraKey(c, pkg), extraMin(c, pkg) + minutes.coerceIn(0, 240))
    }

    /** True when [pkg]'s limit for today is used up (approved extra minutes included). */
    fun usedUp(c: Context, pkg: String, limitMin: Int): Boolean =
        Plan.limitLeftSec(limitMin, extraMin(c, pkg), Usage.seconds(c, pkg)) <= 0

    // ---------------- peeks ----------------

    fun peek(c: Context): Plan.PeekState = Plan.peek(Db.long(c, "peek_start"), Clock.ms())

    fun peekPkg(c: Context) = Db.str(c, "peek_pkg")

    fun peekOpenFor(c: Context, pkg: String) = peekPkg(c) == pkg && peek(c).running

    /** Opens [pkg] for 5 minutes, if a peek is available. No approval needed. */
    fun startPeek(c: Context, pkg: String): Boolean {
        if (!peek(c).available) return false
        val now = Clock.ms()
        Db.setStr(c, "peek_pkg", pkg)
        Db.setLong(c, "peek_start", now)
        Store.log(c, "PEEK", "${appLabel(c, pkg)}: ${Plan.PEEK_MS / 60_000}-min peek at ${Night.fmtTime(now)}")
        LiveNow.refresh(c)
        Sync.changed(c)
        return true
    }

    /** "5-min limit peek available", "Limit peek open for Instagram · 3:12 left" or "Next limit peek in 11:40". */
    fun peekLine(c: Context): String {
        val s = peek(c)
        val now = Clock.ms()
        return when {
            s.running -> "Limit peek open for ${appLabel(c, peekPkg(c))} · ${Night.fmtWait(s.untilMs - now)} left"
            s.available -> "${Plan.PEEK_MS / 60_000}-min limit peek available"
            else -> "Next limit peek in ${Night.fmtWait(s.nextMs - now)}"
        }
    }

    // ---------------- asking for more time ----------------

    /** Today's open request for more time for [target] (a package, or Request.MORE_NIGHT) to this link's partner, if any. */
    fun pendingMore(c: Context, target: String): Request? {
        val today = Rules.activityDay().toString()
        val sc = Link.scope(c)
        return Rules.requests(c).lastOrNull { it.isMoreTime && it.more == target && it.day == today && it.status == RStatus.PENDING && sc.has(it.at) }
    }
}
