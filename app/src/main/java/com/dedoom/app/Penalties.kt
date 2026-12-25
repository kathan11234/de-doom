package com.dedoom.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import java.time.LocalDate

/** Why something is locked right now. Penalties win over study, study over night. */
enum class Why { PENALTY, LIMIT, STUDY, NIGHT, WINDOW }

/** [target]: for a daily limit, the limited app (also when the lock is on its website in a browser). */
data class Verdict(val mode: LockMode, val why: Why, val note: String = "", val target: String = "")

/** My penalties: what my partner picked from my own list, after I broke a rule. */
object Penalties {
    const val DAY_MS = 24 * 3600_000L
    /** A picked penalty starts by itself if it isn't accepted within an hour. */
    const val AUTO_ACCEPT_MS = 3600_000L

    /** Websites that belong to an app, so locking the app also locks the site. */
    private val PKG_SITES = mapOf(
        "com.google.android.youtube" to listOf("youtube.com", "youtu.be"),
        "com.instagram.android" to listOf("instagram.com"),
        "com.snapchat.android" to listOf("snapchat.com"),
        "com.netflix.mediaclient" to listOf("netflix.com"),
        "com.facebook.katana" to listOf("facebook.com"),
        "com.twitter.android" to listOf("x.com", "twitter.com"),
    )

    /** The app a website [host] belongs to, or null. */
    fun appOf(host: String): String? =
        PKG_SITES.entries.firstOrNull { (_, sites) -> sites.any { host == it || host.endsWith(".$it") } }?.key

    /** One-tap suggestions for the penalty list. Each person edits their own list. */
    fun suggestions(): List<PenaltyOption> = listOf(
        PenaltyOption("", PType.NO_CALLS_TO_PARTNER, "No normal calls with my partner"),
        PenaltyOption("", PType.APP_LIMIT, "Instagram: 15 min a day", pkg = "com.instagram.android", minutes = 15),
        PenaltyOption("", PType.APP_LIMIT, "Snapchat: 15 min a day", pkg = "com.snapchat.android", minutes = 15),
        PenaltyOption("", PType.APP_LOCK, "YouTube locked", pkg = "com.google.android.youtube"),
        PenaltyOption("", PType.GAMES_LOCK, "All games locked"),
        PenaltyOption("", PType.EARLIER_CUTOFF, "Bedtime 1 hour earlier", minutes = 60),
        PenaltyOption("", PType.EXTRA_WORKOUT, "Double workout"),
    )

    fun options(c: Context) = Db.getList(c, Db.K_OPTIONS, PenaltyOption.serializer())
    fun setOptions(c: Context, v: List<PenaltyOption>) {
        Db.setList(c, Db.K_OPTIONS, PenaltyOption.serializer(), v)
        Sync.changed(c)
    }

    fun all(c: Context) = Db.getList(c, Db.K_PENALTIES, ActivePenalty.serializer())
    fun active(c: Context, t: Long = Clock.ms()) = all(c).filter { it.activeAt(t) }
    /** Picked and not started. One for a day whose sick-day request waits for an answer is paused, so it isn't here. */
    fun waiting(c: Context): List<ActivePenalty> {
        val l = all(c).filter { !it.accepted && it.endedEarlyAt == 0L }
        if (l.isEmpty()) return l
        val held = Rules.breaks(c).filter { it.status == BStatus.ON_HOLD || Rules.requests(c).lastOrNull { r -> r.kind == RKind.SICK && r.day == it.day }?.status == RStatus.PENDING }.map { it.id }.toSet()
        return l.filter { it.breakId !in held }
    }

    /** [active], and one whose own day or night is still ahead although its 24 hours are over. */
    fun shown(c: Context): List<ActivePenalty> {
        val now = Clock.ms()
        return all(c).filter { p ->
            p.activeAt(now) || p.accepted && p.endedEarlyAt == 0L && when (p.option.type) {
                PType.EXTRA_WORKOUT -> doubledDay(c, p)?.let { it >= Rules.activityDay() } == true
                PType.EARLIER_CUTOFF -> p.night >= Night.morningOf(Night.now()).toString()
                else -> false
            }
        }
    }

    /** "On until Tue 22 Dec, 9:00 pm", or for one that works on a single day or night, which one. */
    fun onText(c: Context, p: ActivePenalty): String = when (p.option.type) {
        PType.EXTRA_WORKOUT -> doubledDay(c, p)?.let { "Doubles the workout of ${CtlCore.dayShort(it)}" }
        PType.EARLIER_CUTOFF -> CtlCore.parseDay(p.night)?.let { "For the night of ${CtlCore.dayShort(it.minusDays(1))}" }
        else -> Calls.notWorking(c, p.option.type)?.let { "Not working yet: $it" }
    } ?: "On until ${until(p)}"

    fun accept(c: Context, id: String, at: Long = Clock.ms()) {
        var done: ActivePenalty? = null
        val now = Clock.ms()
        val night = all(c).firstOrNull { it.id == id && it.option.type == PType.EARLIER_CUTOFF }?.let { bedtimeNight(c, it.option) }
        Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { list ->
            list.map {
                if (it.id == id && !it.accepted && it.endedEarlyAt == 0L) {
                    it.copy(accepted = true, from = at, until = at + DAY_MS, onAt = now, night = night?.toString().orEmpty()).also { p -> done = p }
                } else it
            }
        }
        done?.let {
            Store.log(c, "PENALTY_ON", "${it.option.label} until ${Night.fmtDayTime(Night.fromMillis(it.until))}")
            Enforcer.apply(c)
            if (night != null) runCatching { Scheduler.scheduleAll(c) }
            Sync.changed(c)
        }
    }

    /** The night an "Earlier bedtime" accepted now moves: the next one that hasn't begun, never an approved exam night. */
    private fun bedtimeNight(c: Context, o: PenaltyOption): LocalDate? {
        val now = Night.now()
        val m = Night.morningOf(now)
        val begun = Night.held(c, m) != null || !now.isBefore(Night.nightStart(c, m))
        return NightCore.bedtimeNight(Night.millis(now), if (begun) m.plusDays(1) else m, NightCore.bedtimeMin(o)) { n ->
            if (Night.examMin(c, n) != null) null else Night.millis(RulesCore.startAt(n, Night.cutoffMin(c, n)))
        }
    }

    /** Penalties not accepted within an hour start by themselves. */
    fun autoAccept(c: Context) {
        val now = Clock.ms()
        waiting(c).filter { now >= it.autoAt() }.forEach { accept(c, it.id, it.autoAt()) }
    }

    private fun until(p: ActivePenalty) = Night.fmtDayTime(Night.fromMillis(p.until))

    private fun limitNote(c: Context, o: PenaltyOption, p: ActivePenalty): String {
        val extra = Limits.extraMin(c, o.pkg)
        return "${o.minutes} min" + (if (extra > 0) " + $extra approved" else "") + " used today · limit until ${until(p)}"
    }

    /** [limits] off: penalties that lock it whatever its daily limit says. */
    fun appVerdict(c: Context, pkg: String, limits: Boolean = true): Verdict? {
        for (p in active(c)) {
            val o = p.option
            when (o.type) {
                PType.APP_LOCK -> if (o.pkg == pkg) return Verdict(LockMode.HARD, Why.PENALTY, "${o.label} · until ${until(p)}")
                PType.GAMES_LOCK -> if (Locks.isGame(c, pkg)) return Verdict(LockMode.HARD, Why.PENALTY, "${o.label} · until ${until(p)}")
                // A running peek opens the app for 5 minutes; approved extra minutes add to the limit.
                PType.APP_LIMIT -> if (limits && o.pkg == pkg && !Limits.peekOpenFor(c, pkg) && Limits.usedUp(c, pkg, o.minutes)) {
                    return Verdict(LockMode.HARD, Why.LIMIT, limitNote(c, o, p), target = o.pkg)
                }
                else -> {}
            }
        }
        return if (limits) ownLimitVerdict(c, pkg, pkg) else null
    }

    /** A daily limit of one's own (not a penalty; set here or by the partner): enforced as a penalty limit is. */
    private fun ownLimitVerdict(c: Context, pkg: String, limited: String): Verdict? {
        val l = DayPlan.limitOf(c, limited) ?: return null
        if (Limits.peekOpenFor(c, limited) || !Limits.usedUp(c, limited, l.min)) return null
        val extra = Limits.extraMin(c, limited)
        return Verdict(LockMode.HARD, Why.LIMIT, "${l.min} min" + (if (extra > 0) " + $extra extra" else "") + " used today", target = limited)
    }

    fun siteVerdict(c: Context, host: String, limits: Boolean = true): Verdict? {
        for (p in active(c)) {
            val o = p.option
            val sites = PKG_SITES[o.pkg] ?: continue
            if (sites.none { host == it || host.endsWith(".$it") }) continue
            when (o.type) {
                PType.APP_LOCK -> return Verdict(LockMode.HARD, Why.PENALTY, "${o.label} · until ${until(p)}")
                PType.APP_LIMIT -> if (limits && !Limits.peekOpenFor(c, o.pkg) && Limits.usedUp(c, o.pkg, o.minutes)) {
                    return Verdict(LockMode.HARD, Why.LIMIT, limitNote(c, o, p), target = o.pkg)
                }
                else -> {}
            }
        }
        if (limits) for (l in DayPlan.limits(c)) {
            val sites = PKG_SITES[l.pkg] ?: continue
            if (sites.any { host == it || host.endsWith(".$it") }) ownLimitVerdict(c, l.pkg, l.pkg)?.let { return it }
        }
        return null
    }

    /** Apps whose time on screen must be counted today: penalty limits and limits of one's own. */
    fun limitedPkgs(c: Context): Set<String> =
        active(c).filter { it.option.type == PType.APP_LIMIT }.map { it.option.pkg }.toSet() + DayPlan.limits(c).map { it.pkg }

    /** Minutes the bedtime moves earlier for night [morning], which would start at [base]. */
    fun earlierMin(c: Context, morning: LocalDate, base: Long): Int = NightCore.earlierMin(all(c), base, morning)

    /** The day [p] doubles: the next workout day after the one it went on in, never one that had begun. */
    fun doubledDay(c: Context, p: ActivePenalty): LocalDate? =
        RulesCore.doubledDay(Rules.activityDay(Night.fromMillis(if (p.onAt > 0) p.onAt else p.from))) { Rules.isWorkoutDay(c, it) }

    /** 2 on the one day a "Double workout" penalty is for, else 1 (also once the partner ended it early). */
    fun workoutFactor(c: Context, day: LocalDate): Int {
        val hit = all(c).any {
            it.option.type == PType.EXTRA_WORKOUT && it.accepted && it.endedEarlyAt == 0L && doubledDay(c, it) == day
        }
        return if (hit) 2 else 1
    }

    /** The penalty that blocks normal calls with this number right now, if any. */
    fun callBlock(c: Context, number: String?): ActivePenalty? {
        if (Rules.sosActive(c)) return null // an emergency unlock lets every call through
        val n = digits(number)
        if (n.length < 6) return null
        val partner = digits(Sync.partner(c)?.from?.phone)
        return active(c).firstOrNull {
            when (it.option.type) {
                PType.BLOCK_CONTACT -> sameNumber(n, digits(it.option.number))
                PType.NO_CALLS_TO_PARTNER -> partner.isNotEmpty() && sameNumber(n, partner)
                else -> false
            }
        }
    }

    fun digits(s: String?) = s.orEmpty().filter { it.isDigit() }

    /** Compares the last 10 digits, so +91 98… and 098… match. */
    fun sameNumber(a: String, b: String) = a.length >= 6 && b.length >= 6 && a.takeLast(10) == b.takeLast(10)
}

/**
 * Counts time on screen. Apps with a daily limit are counted one by one (the limits use that). Since
 * 0.3.0 the day's total across all apps is counted too, for "App time today" on Activity: one number,
 * kept on this phone only (its own file, outside the backup and never synced). The home screen, the
 * system UI, the keyboard and de-doom itself don't count, nor does any time with the display off or the
 * phone locked ([ScreenTimeCore]). Called on the main thread by the lock guard only.
 */
object Usage {
    private var cur: String? = null
    /** Counted up to here, in time since the phone started (setting the clock can't move it). 0: not counting. */
    private var lastAt = 0L
    private var notCounted: Set<String>? = null
    private var keyboard: String? = null
    private var notCountedAt = 0L

    private fun key(day: LocalDate, pkg: String) = "use_${day}_$pkg"

    /** [pkg]'s seconds toward its daily limit ([Limits.day]: from 5 am, or from the wake check if earlier). */
    fun seconds(c: Context, pkg: String, day: LocalDate = Limits.day(c)) = Db.int(c, key(day, pkg))

    private fun totals(c: Context) = c.applicationContext.getSharedPreferences("dedoom_usage", Context.MODE_PRIVATE)

    /** Seconds on screen in all apps on [day] (the activity day, from 5 am). */
    fun totalSeconds(c: Context, day: LocalDate = Rules.activityDay()) = totals(c).getInt("total_$day", 0)

    /** [day]'s total, or null when none was counted. */
    fun keptSeconds(c: Context, day: LocalDate): Int? = totals(c).takeIf { it.contains("total_$day") }?.getInt("total_$day", 0)

    /** The keyboard opens over an app; it never is the app in front. */
    fun isKeyboard(c: Context, pkg: String): Boolean {
        notCounted(c)
        return pkg == keyboard
    }

    fun onForeground(c: Context, pkg: String) {
        account(c)
        if (!isKeyboard(c, pkg)) cur = pkg
    }

    /** Adds the time since the last call to the app in front, if the phone was in use. */
    fun account(c: Context) {
        val on = c.getSystemService(PowerManager::class.java).isInteractive &&
            !c.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        add(c, on)
    }

    /** The display just went off: the time up to now still counts, nothing after it does. */
    fun screenOff(c: Context) {
        add(c, true)
        lastAt = 0L
    }

    private fun add(c: Context, counting: Boolean) {
        val s = ScreenTimeCore.step(lastAt, SystemClock.elapsedRealtime(), counting)
        lastAt = s.last
        val pkg = cur ?: return
        if (s.addSec == 0) return
        val day = Rules.activityDay()
        if (pkg !in notCounted(c)) {
            val t = totals(c)
            t.edit().putInt("total_$day", t.getInt("total_$day", 0) + s.addSec).apply()
        }
        if (pkg !in Penalties.limitedPkgs(c)) return
        val k = key(Limits.day(c), pkg)
        Db.setIntSoon(c, k, Db.int(c, k) + s.addSec)
    }

    /** The home screen, the keyboard, the system UI and de-doom (looked up again every 10 minutes). */
    fun notCounted(c: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        notCounted?.let { if (now - notCountedAt < 10 * 60_000L) return it }
        val set = HashSet<String>()
        set += c.packageName
        set += "com.android.systemui"
        runCatching {
            val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            c.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName?.let { set += it }
        }
        runCatching {
            android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.takeIf { it.isNotBlank() }?.let { set += it; keyboard = it }
        }
        notCounted = set
        notCountedAt = now
        return set
    }
}
