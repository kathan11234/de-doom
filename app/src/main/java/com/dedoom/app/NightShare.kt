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
    private const val K_ACKS = "night_acks"
    private const val K_SENT = "night_sent"
    private val main = Handler(Looper.getMainLooper())

    private fun bump() = main.post { version.intValue++ }

    // ---------------- owner: this phone's nights ----------------

    /** Read on every lock check, so kept in memory; only [applyEdits] writes it. */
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

    private fun acks(c: Context) = Db.getList(c, K_ACKS, NightAckRec.serializer())

    /** What goes in [Wire.nightAcks]: answers for this link, recent ones and any the partner still sends. */
    fun acksToSend(c: Context): List<NightAck> {
        val open = Sync.partner(c)?.nightEdits?.map { it.id }?.toSet().orEmpty()
        return NightShareCore.acksToSend(acks(c), AppShare.linkId(c), open, Clock.ms())
    }

    /**
     * The partner's changes to this phone's Night Lock, from their newest state [w]. Main thread. Since build 61
     * being linked is enough, as before: these edits (from phones before build 61, which can't ask first) apply
     * while Night Lock is Change directly (the default); set to Ask me first or Off, each is refused.
     */
    private fun applyEdits(c: Context, w: Wire): Boolean {
        val link = AppShare.linkId(c) ?: return false
        if (w.nightEdits.isEmpty()) return false
        val records = acks(c)
        val done = records.filter { it.link == link }.map { it.ack.id }.toSet()
        val t = Night.now()
        val owner = NightShareCore.Owner(tonight(c, t), Night.morningOf(t), overs(c), ::noon)
        val allowed = Controls.myLevel(c, Area.NIGHT) == Level.DIRECT
        val results = if (allowed) NightShareCore.judge(w.nightEdits, done, owner, Clock.ms())
        else w.nightEdits.filter { it.id !in done }.distinctBy { it.id }.take(NightShareCore.MAX_SEND).map {
            NightShareCore.Result(it, NightAck(it.id, Clock.ms(), it.act, it.start, NightShareCore.Why.NO_ACCESS), null)
        }
        if (results.isEmpty()) return false
        val who = Roles.PARTNER
        val fmt: (Long) -> String = { Night.fmtTime(it) }
        val news = results.mapNotNull { it.over }
        if (news.isNotEmpty()) {
            val next = NightShareCore.keepOvers(overs(c), news)
            Db.setList(c, K_OVER, NightOver.serializer(), next)
            cache = next
        }
        for (r in results) {
            Store.log(c, if (r.ack.why.isEmpty()) "PARTNER_NIGHT" else "PARTNER_NIGHT_NO", NightShareCore.activityLine(who, r.ack, fmt, r.edit.reason))
        }
        Db.setList(c, K_ACKS, NightAckRec.serializer(), NightShareCore.keepAcks(records, results.map { NightAckRec(link, it.ack) }, Clock.ms()))
        results.lastOrNull { it.ack.why.isEmpty() }?.let { r ->
            Notif.partner(c, "🌙 Night Lock changed", NightShareCore.activityLine(who, r.ack, fmt, r.edit.reason) + ".")
        }
        if (news.isNotEmpty()) {
            // Takes effect now: black & white and locks follow at once, and the cutoff backup alarm moves.
            runCatching { Enforcer.apply(c) }
            runCatching { Scheduler.scheduleAll(c) }
        }
        return true
    }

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

    // ---------------- manager: changes to the partner's Night Lock ----------------

    fun sent(c: Context): List<SentNightEdit> = Db.getList(c, K_SENT, SentNightEdit.serializer())

    /** This link's changes, newest first. */
    fun sentHere(c: Context): List<SentNightEdit> {
        val link = AppShare.linkId(c) ?: return emptyList()
        return sent(c).filter { it.link == link }.sortedByDescending { it.edit.at }
    }

    /** What goes in [Wire.nightEdits]. */
    fun toSend(c: Context): List<NightEdit> = NightShareCore.toSend(sent(c), AppShare.linkId(c), Clock.ms())

    /**
     * Sends a change to the partner's night [morning] ([NightNow.morning] as their phone sent it): kept here and
     * sent with every state until their phone answers.
     */
    fun send(c: Context, act: String, morning: String, start: Long = 0, reason: String = ""): SentNightEdit? {
        val link = AppShare.linkId(c) ?: return null
        val e = NightEdit(Db.newId(12), Clock.ms(), act, morning, start, NightShareCore.cleanReason(reason))
        val s = SentNightEdit(e, link)
        Db.update(c, K_SENT, SentNightEdit.serializer()) { (it + s).takeLast(40) }
        bump()
        Sync.changed(c)
        return s
    }

    /** The partner's newest state [w] arrived (this link's part only): apply their changes, take their answers. */
    fun onPartner(c: Context, w: Wire) {
        var dirty = applyEdits(c, w)
        val before = sent(c)
        if (before.any { it.open }) {
            val after = NightShareCore.resolve(before, AppShare.linkId(c), w.nightAcks, Clock.ms())
            if (after != before) {
                Db.setList(c, K_SENT, SentNightEdit.serializer(), after)
                dirty = true
            }
        }
        if (dirty) {
            bump()
            Sync.changed(c)
        }
    }

    /** The epoch ms of [minutes] after midnight within night [morning] (an evening time is the day before). */
    fun startAt(morning: LocalDate, minutes: Int): Long {
        val day = if (minutes >= 12 * 60) morning.minusDays(1) else morning
        return Night.millis(day.atStartOfDay().plusMinutes(minutes.toLong()))
    }
}
