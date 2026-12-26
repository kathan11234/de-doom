package com.dedoom.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.mutableIntStateOf
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Sleep from phone use (build 67; rules in [SleepCore]). The lock guard notes each unlock and screen-off on
 * this phone ([recorder]); with Usage access, Android's own lock-screen record fills in any time the guard
 * wasn't running. Only the times are kept, for 8 days, never which app was used. A record only, never a rule.
 * A partner sees it only while Sleep is shared with them (Settings › Schedule).
 */
object Sleep {
    private const val K_USES = "use_spans"
    private const val K_OPEN = "use_open"
    private fun key(morning: LocalDate) = "sleep_$morning"
    val version = mutableIntStateOf(0)

    // ---------------- recording ----------------

    /** Registered by the lock guard while it runs. */
    fun recorder(): BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            runCatching {
                when (i.action) {
                    Intent.ACTION_USER_PRESENT -> {
                        // First, and on its own: the partner's "Last unlock" is a real unlock, never the guard's start.
                        runCatching { UnlockShare.seen(c) }
                        unlocked(c)
                    }
                    Intent.ACTION_SCREEN_OFF -> screenOff(c)
                }
            }
        }
    }

    fun filter() = IntentFilter().apply {
        addAction(Intent.ACTION_USER_PRESENT)
        addAction(Intent.ACTION_SCREEN_OFF)
    }

    private fun stored(c: Context) = Db.getList(c, K_USES, UseSpan.serializer())

    private fun unlocked(c: Context) {
        val now = Clock.ms()
        val (l, open) = SleepCore.unlocked(stored(c), Db.long(c, K_OPEN), now)
        Db.setList(c, K_USES, UseSpan.serializer(), l)
        Db.setLong(c, K_OPEN, open)
        // The first unlock of the morning ends the night.
        settle(c)
    }

    private fun screenOff(c: Context) {
        val open = Db.long(c, K_OPEN)
        if (open <= 0) return
        Db.setList(c, K_USES, UseSpan.serializer(), SleepCore.screenOff(stored(c), open, Clock.ms()))
        Db.setLong(c, K_OPEN, 0)
    }

    /**
     * The guard (re)started: a use left open is closed where it began, since its screen-off was missed. With the phone
     * in use, a use begins now: after a restart in the night the guard starts only once the phone is unlocked, so it
     * never hears that first unlock itself.
     */
    fun guardStarted(c: Context) {
        val inUse = c.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        if (inUse) return unlocked(c)
        val open = Db.long(c, K_OPEN)
        if (open <= 0) return
        Db.setList(c, K_USES, UseSpan.serializer(), SleepCore.trim(stored(c) + UseSpan(open, open), Clock.ms()))
        Db.setLong(c, K_OPEN, 0)
    }

    /** Unlocks from Android's own record in [from, to], or empty without Usage access. */
    private fun systemUses(c: Context, from: Long, to: Long): List<UseSpan> {
        if (!AppUsage.hasAccess(c)) return emptyList()
        val usm = c.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val events = runCatching { usm.queryEvents(from, to) }.getOrNull() ?: return emptyList()
        val out = ArrayList<UseSpan>()
        var open = 0L
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.KEYGUARD_HIDDEN -> if (open == 0L) open = e.timeStamp
                UsageEvents.Event.KEYGUARD_SHOWN, UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN ->
                    if (open > 0) {
                        out += UseSpan(open, e.timeStamp)
                        open = 0L
                    }
            }
        }
        if (open > 0) out += UseSpan(open, to)
        return out
    }

    // ---------------- the night ----------------

    /** The night ending on [morning]: from the Night Lock's start to the morning (4:00 am, or an earlier wake alarm). */
    private fun window(c: Context, morning: LocalDate): Pair<Long, Long> {
        val start = Night.millis(Night.nightStart(c, morning))
        val wakeMin = Store.wakeMin(c)
        val from = Night.millis(morning.atStartOfDay().plusMinutes(minOf(4 * 60, wakeMin).toLong()))
        return start to from
    }

    /** The saved record for the night ending on [morning], or null. */
    fun get(c: Context, morning: LocalDate): SleepRec? = Db.getObj(c, key(morning), SleepRec.serializer())

    /**
     * Works out this morning's night once its first morning unlock has happened, saves it and logs it. Called on
     * each unlock and from the guard's minute tick ([tick]: not after noon, a night not worked out by then waits for
     * an unlock); does nothing once saved. Android's record can be long, so it is read off the main thread.
     */
    fun settle(c: Context, tick: Boolean = false) {
        val now = Night.now()
        val morning = now.toLocalDate()
        if (now.hour >= (if (tick) 12 else 18) || get(c, morning) != null) return
        val (start, from) = window(c, morning)
        val nowMs = Night.millis(now)
        if (nowMs < from) return
        if (!AppUsage.hasAccess(c)) return save(c, morning, start, from, nowMs, emptyList())
        if (!reading.compareAndSet(false, true)) return
        val app = c.applicationContext
        thread(name = "sleep") {
            val system = runCatching { systemUses(app, start - 3600_000L, nowMs) }.getOrDefault(emptyList())
            reading.set(false)
            Handler(Looper.getMainLooper()).post { runCatching { save(app, morning, start, from, nowMs, system) } }
        }
    }

    /** Android's record is being read. */
    private val reading = AtomicBoolean(false)

    private fun save(c: Context, morning: LocalDate, start: Long, from: Long, nowMs: Long, system: List<UseSpan>) {
        if (get(c, morning) != null) return
        val uses = stored(c) + system + listOfNotNull(Db.long(c, K_OPEN).takeIf { it > 0 }?.let { UseSpan(it, nowMs) })
        val r = SleepCore.night(uses, morning.toString(), start, from, nowMs, awakeAt = Store.wakeDoneAt(c, morning)) ?: return
        Db.setObj(c, key(morning), SleepRec.serializer(), r)
        Store.log(c, "SLEEP", text(r))
        version.intValue++
        if (RoutineId.SLEEP.key in Schedule.shared(c)) Sync.changed(c)
    }

    /** "11:30 pm – 7:00 am · 7 h 28 m · up once at 3:00 am (2 m)". */
    fun text(r: SleepRec): String =
        listOfNotNull("${Night.fmtTime(r.asleep)} – ${Night.fmtTime(r.woke)}", SleepCore.dur(r.sleptMs), SleepCore.upsText(r) { Night.fmtTime(it) })
            .joinToString(" · ")

    /** Average time asleep over the nights ending on [from] … [to] that have a record, and how many. */
    fun average(c: Context, from: LocalDate, to: LocalDate): Pair<Long, Int>? {
        val recs = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.mapNotNull { get(c, it) }.toList()
        if (recs.isEmpty()) return null
        return recs.sumOf { it.sleptMs } / recs.size to recs.size
    }
}
