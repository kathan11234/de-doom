package com.dedoom.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Partner Night Lock control on this phone (rules in NightShareCore.kt). As the owner: the partner's
 * changes to this phone's Night Lock, applied without asking and listed in Activity, and tonight's state
 * sent to the partner. As the manager: the changes sent to the partner, Pending until their phone answers.
 * Nothing here is backed up.
 */
object NightShare {
    /** Bumped when a change is sent or answered, so open screens redraw. */
    val version = mutableIntStateOf(0)

    private const val K_OVER = "night_over"
    private val main = Handler(Looper.getMainLooper())

    private fun bump() = main.post { version.intValue++ }

    // ---------------- owner: this phone's nights ----------------

    /** Read on every lock check, so kept in memory; written by [applyOne] and [setOwn]. */
    @Volatile private var cache: List<NightOver>? = null

    private fun overs(c: Context): List<NightOver> =
        cache ?: Db.getList(c, K_OVER, NightOver.serializer()).also { cache = it }

    /** What a partner set for night [morning], or null. */
    fun over(c: Context, morning: LocalDate): NightOver? {
        val key = morning.toString()
        return runCatching { overs(c).lastOrNull { it.morning == key } }.getOrNull()
    }

    /** The night the Night Lock card is about: the current one, or the coming one once the last has ended. */
    fun tonight(c: Context, t: LocalDateTime = Night.now()): LocalDate {
        val m = Night.morningOf(t)
        if (t.hour >= 12) return m
        val ended = !t.isBefore(Night.autoEnd(c, m)) || (Store.wakeDoneAt(c, m) != null && !Night.isNight(c, t))
        return if (ended) m.plusDays(1) else m
    }

    /** What goes in [Wire.nightNow]. */
    fun now(c: Context): NightNow {
        val t = Night.now()
        val m = tonight(c, t)
        val o = over(c, m)?.takeIf { NightShareCore.changes(it) }
        return NightNow(
            morning = m.toString(),
            start = Night.millis(Night.nightStart(c, m)),
            on = Night.isNight(c, t),
            off = o?.off ?: 0,
            ends = Night.millis(Night.autoEnd(c, m)),
            changed = o != null,
            by = o?.by?.ifEmpty { NightShareCore.By.PARTNER } ?: "",
            reason = o?.reason.orEmpty(),
        )
    }

    private fun noon(d: LocalDate): Long = Night.millis(d.atTime(12, 0))

    /**
     * One change from partner controls ([Controls]), already allowed there: judged by the same rules as any
     * partner Night Lock edit (the night it is for, newest wins), applied, and listed in Activity by [Controls].
     * Returns the answer ([NightAck.why] empty when applied).
     */
    fun applyOne(c: Context, e: NightEdit): NightAck {
        val t = Night.now()
        val owner = NightShareCore.Owner(tonight(c, t), Night.morningOf(t), overs(c), ::noon)
        val r = NightShareCore.judge(listOf(e), emptySet(), owner, Clock.ms()).firstOrNull()
            ?: return NightAck(e.id, Clock.ms(), e.act, e.start, NightShareCore.Why.INVALID)
        r.over?.let { o ->
            val next = NightShareCore.keepOvers(overs(c), listOf(o))
            Db.setList(c, K_OVER, NightOver.serializer(), next)
            cache = next
            runCatching { Enforcer.apply(c) }
            runCatching { Scheduler.scheduleAll(c) }
            bump()
        }
        return r.ack
    }

    /**
     * Tonight's Night Lock as this phone enforces it: the night [tonight] shows, its cutoff ([Night.nightStart],
     * what the lock and the cutoff backup alarm use), whether it is on now ([Night.isNight], without the
     * Test tools lock) and who changed it.
     */
    fun tonightView(c: Context, t: LocalDateTime = Night.now()): Pair<LocalDate, NightShareCore.Tonight> {
        val m = tonight(c, t)
        val o = over(c, m)
        val planned = Night.millis(Night.plannedStart(c, m))
        val locked = NightShareCore.isNight(Night.millis(t), planned, Night.millis(Night.autoEnd(c, m)), Store.wakeDoneAt(c, m), o)
        return m to NightShareCore.tonight(planned, o, locked, Night.millis(t))
    }

    /**
     * The owner's own change to tonight ([NightShareCore.own]): [start] the one-night cutoff (epoch ms), 0 back
     * to the weekly plan. Never while the lock is on. Applied at once, listed in Activity and sent to the partner.
     * Returns why it was refused, or null when done.
     */
    fun setOwn(c: Context, start: Long): NightShareCore.OwnNo? {
        val t = Night.now()
        val m = tonight(c, t)
        val o = over(c, m)
        val planned = Night.millis(Night.plannedStart(c, m))
        val locked = Clock.ms() < Store.testNightUntil(c) ||
            NightShareCore.isNight(Night.millis(t), planned, Night.millis(Night.autoEnd(c, m)), Store.wakeDoneAt(c, m), o)
        val (next, no) = NightShareCore.own(
            m, start, locked, Clock.ms(), ::noon, if (start > 0) CutoffWindow.minOf(Night.fromMillis(start)) else -1,
            end = Night.millis(Night.autoEnd(c, m)),
        )
        if (next == null) return no
        val list = NightShareCore.keepOvers(overs(c), listOf(next))
        Db.setList(c, K_OVER, NightOver.serializer(), list)
        cache = list
        Store.log(
            c, "NIGHT_TONIGHT",
            if (start > 0) "You set tonight's Night Lock to start at ${Night.fmtTime(start)} (tonight only)"
            else "You set tonight's Night Lock back to your weekly plan (${Night.fmtTime(planned)})",
        )
        runCatching { Enforcer.apply(c) }
        runCatching { Scheduler.scheduleAll(c) }
        bump()
        Sync.changed(c)
        return null
    }

    /**
     * Stores an approved exam night for [morning] ([save]) so that the lock uses its time at once: a lock that is on
     * opens until then ([NightEnd.examCounts]). Too late for that, the night keeps its times. Returns whether the
     * night now starts at the approved time.
     */
    fun approveExam(c: Context, morning: LocalDate, save: () -> Unit): Boolean {
        Night.dropEarlyHold(c)
        val now = Clock.ms()
        val current = morning == Night.morningOf(Night.now())
        val begun = NightEnd.mustHold(now, Night.millis(Night.nightStart(c, morning)))
        val locked = current && Night.lockOn(c)
        val kept = Night.held(c, morning)
        // The approval also moves the night's own end (no alarm that morning): kept first, so that can't open it.
        if (current && begun) Night.holdTonight(c)
        NightSchedule.keepDue(c, save)
        val until = Night.examMin(c, morning)?.let { Night.millis(RulesCore.startAt(morning, it)) }
        val counts = NightEnd.examCounts(begun, locked, now, until ?: 0)
        when {
            // A kept night keeps its end; only its start moves.
            counts && kept != null -> if (until != null) Store.setNightHold(c, kept.copy(start = minOf(until, kept.end), since = now).encode())
            counts -> if (begun) Store.clearNightHold(c)
            // Its end still moves as on any exam night, but never to a time already past.
            locked && kept == null -> Night.held(c, morning)?.let { h ->
                val end = Night.millis(Night.settingsEnd(c, morning))
                if (end > now) Store.setNightHold(c, h.copy(end = end).encode())
            }
        }
        val old = over(c, morning)
        val new = if (counts) NightShareCore.examApproved(old, now) else old
        if (new != null && new != old) {
            val list = NightShareCore.keepOvers(overs(c), listOf(new))
            Db.setList(c, K_OVER, NightOver.serializer(), list)
            cache = list
        }
        runCatching { Enforcer.apply(c) }
        runCatching { Scheduler.scheduleAll(c) }
        runCatching { LiveNow.refresh(c) }
        bump()
        return counts && Night.examStart(c, morning)
    }

    /** The epoch ms of [minutes] after midnight within night [morning] (an evening time is the day before). */
    fun startAt(morning: LocalDate, minutes: Int): Long {
        val day = if (minutes >= 12 * 60) morning.minusDays(1) else morning
        return Night.millis(day.atStartOfDay().plusMinutes(minutes.toLong()))
    }
}
