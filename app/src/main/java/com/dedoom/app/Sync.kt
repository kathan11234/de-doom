package com.dedoom.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.builtins.serializer
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps both phones in step. Each phone sends its whole state (encrypted) when something
 * changes, and at least every 30 minutes (every 5 while it shares app time). A background loop waits for the partner's state.
 */
object Sync {
    private const val HEARTBEAT_MS = 30 * 60_000L
    private const val KEEP_MS = 45 * Penalties.DAY_MS

    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null
    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

    /** Bumped when the partner's state arrives, so open screens redraw. */
    val version = mutableIntStateOf(0)

    @Volatile var lastError = ""
        private set

    /** The partner's newest state as received, before [PairScope.incoming]. */
    private fun partnerRaw(c: Context): Wire? = Db.getObj(c, Db.K_PARTNER, Wire.serializer())

    /** The partner's newest state, only what belongs to this link. */
    fun partner(c: Context): Wire? = partnerRaw(c)?.let { PairScope.incoming(it, Link.scopeIn(c), Link::dayOf) }

    fun partnerName(c: Context): String =
        Db.partnerNick(c).ifEmpty { partner(c)?.from?.name?.takeIf { it.isNotBlank() && it != "Me" } ?: "Your partner" }

    fun lastSent(c: Context) = Db.long(c, "last_pub")
    fun lastHeard(c: Context) = Db.long(c, "last_heard")

    // ---------------- sending ----------------

    /** Something changed on this phone: send soon (several changes become one send). */
    fun changed(c: Context) {
        val app = c.applicationContext
        bumpUi()
        // An answer given here takes its notification with it.
        Notif.sweep(app)
        if (!Link.paired(app)) return
        synchronized(this) {
            pending?.cancel(false)
            pending = exec.schedule({ publishNow(app) }, 1500, TimeUnit.MILLISECONDS)
        }
    }

    /** One send at a time (never the [Sync] monitor, which the main thread takes in [changed]). */
    private val pubLock = Any()

    fun publishNow(c: Context): Boolean = synchronized(pubLock) { publish0(c) }

    private fun publish0(c: Context): Boolean {
        val code = Link.code(c)
        if (code.isEmpty()) return false
        // Everything saved before this moment is in the state built below.
        val snapshot = Clock.ms()
        // Too large for the relay: send fewer Activity and Logs entries (then none) before giving up.
        var body = ""
        // The days since the last count go into the history first, also when nothing can be sent now.
        runCatching { AppHistory.record(c) }
        // Last try: also without the app list partner controls send for the pickers (-1).
        for (logBytes in intArrayOf(LogShareCore.MAX_BYTES, LogShareCore.MAX_BYTES / 3, 0, -1)) {
            val json = runCatching {
                val w = build(c, logBytes = logBytes.coerceAtLeast(0), histBytes = histBytes(logBytes))
                JsonCfg.encodeToString(Wire.serializer(), if (logBytes < 0) w.copy(ctl = w.ctl?.let { it.copy(view = it.view.copy(apps = emptyList())) }) else w)
            }.getOrElse {
                lastError = "Couldn't send. Try again."
                return false
            }
            body = Link.seal(code, json)
            if (body.length <= MAX_BODY) break
        }
        if (body.length > MAX_BODY) {
            // The relay would refuse it: say so in Logs once (until a send works again) rather than retry
            // blindly. It isn't a connection problem, so it is no "Sync offline" span.
            lastError = "Couldn't send: your update is too large."
            if (!Db.bool(c, K_TOO_LARGE)) {
                Db.setBool(c, K_TOO_LARGE, true)
                Store.logTech(c, "SYNC_ERROR", "Your update was too large to send (${body.length / 1024} KB)")
            }
            return false
        }
        val ts = Link.put(c, code, body)
        return if (ts != null && Link.code(c) == code) {
            Db.setLong(c, "last_pub", Clock.ms())
            Db.setLong(c, K_DELIVERED, maxOf(Db.long(c, K_DELIVERED), snapshot))
            if (Db.bool(c, K_TOO_LARGE)) Db.setBool(c, K_TOO_LARGE, false)
            lastError = ""
            trouble(c, ok = true)
            bumpUi()
            true
        } else {
            if (ts == null) {
                lastError = "Couldn't connect. Check your internet."
                trouble(c, ok = false)
            }
            false
        }
    }

    /** Room for app-time history: less when the state was too large, then none (what didn't fit goes later). */
    private fun histBytes(logBytes: Int) = when {
        logBytes == LogShareCore.MAX_BYTES -> AppHistoryCore.MAX_PAGE_BYTES
        logBytes > 0 -> AppHistoryCore.MAX_PAGE_BYTES / 2
        else -> 0
    }

    /** The relay's limit for one state (encrypted, base64). */
    private const val MAX_BODY = 64 * 1024

    private const val K_FAIL_SINCE = "sync_fail_since"
    private const val K_TOO_LARGE = "sync_too_large"

    /**
     * Activity › Logs: an outage that lasts ([SyncTrouble]) becomes one "Sync offline" span when sync
     * works again; single retries and brief drops leave nothing. Technical only: never part of what the partner receives.
     */
    private val troubleLock = Any()

    private fun trouble(c: Context, ok: Boolean) = synchronized(troubleLock) {
        val s = SyncTrouble.State(Db.long(c, K_FAIL_SINCE))
        if (!ok) {
            val next = SyncTrouble.failed(s, Clock.ms())
            if (next != s) Db.setLong(c, K_FAIL_SINCE, next.failSince)
            return@synchronized
        }
        if (s.failSince == 0L) return@synchronized
        val (next, span) = SyncTrouble.worked(s, Clock.ms())
        Db.setLong(c, K_FAIL_SINCE, next.failSince)
        if (span != null) Store.logTech(c, SpanRec.SYNC_OFFLINE, span.encode(), at = span.end)
    }

    /**
     * Since when this phone can't reach the partner server (linked, failing for more than
     * [SyncTrouble.LOST_AFTER_MS]), or 0. Shown as "Offline" by the Partner pill and on the link card.
     */
    fun offlineSince(c: Context): Long {
        if (!Link.paired(c)) return 0L
        val since = Db.long(c, K_FAIL_SINCE)
        return if (since > 0 && Clock.ms() - since > SyncTrouble.LOST_AFTER_MS) since else 0L
    }

    /** Unlinked: nothing tries to sync, so an outage still open must not run on into the next link. */
    private fun clearTrouble(c: Context) = synchronized(troubleLock) {
        Db.setLong(c, K_FAIL_SINCE, 0L)
    }

    // ---------------- partner update gap ([PartnerGap]) ----------------

    private const val K_GAP = "partner_gap"
    private val gapLock = Any()

    /** The last good check of the current chain ([SystemClock.elapsedRealtime]); null: chain broken. */
    @Volatile private var lastCheckOk: Long? = null

    private fun gapState(c: Context): PartnerGap.State {
        val link = AppShare.linkId(c) ?: return PartnerGap.State()
        return PartnerGap.decode(link, Db.str(c, K_GAP))
    }

    private fun saveGap(c: Context, s: PartnerGap.State) {
        val link = AppShare.linkId(c) ?: return
        Db.setStr(c, K_GAP, PartnerGap.encode(link, s))
    }

    /** A check of the partner's mailbox worked: this phone was online and watching since the last one. */
    private fun gapChecked(c: Context) = synchronized(gapLock) {
        val now = android.os.SystemClock.elapsedRealtime()
        val step = lastCheckOk?.let { now - it }
        lastCheckOk = now
        var s = gapState(c)
        // A link with updates from before build 51: start from the last good one.
        if (s.since <= 0) s = PartnerGap.State(since = lastSync(c))
        val next = PartnerGap.checked(s, step)
        if (next != gapState(c)) saveGap(c, next)
    }

    /** A check failed: the time until the next good one doesn't count against the partner. */
    private fun gapBroken() {
        lastCheckOk = null
    }

    /** A fresh partner update arrived: ends the gap (and records it when it was long), starts a new one. */
    private fun gapFresh(c: Context, now: Long, good: Long, first: Boolean) = synchronized(gapLock) {
        val (next, span) = PartnerGap.fresh(gapState(c), now, good, first)
        saveGap(c, next)
        lastCheckOk = android.os.SystemClock.elapsedRealtime()
        span?.let { Store.logTech(c, SpanRec.PARTNER_GAP, it.encode(), at = it.end) }
    }

    private const val K_DELIVERED = "delivered_upto"
    private const val K_REVOKE = "revoke_code"

    /**
     * The snapshot time of the newest state the server accepted for delivery (0: none yet). A request
     * saved before it has been sent; a newer one is still "Sending" ([RequestCore.state]).
     */
    fun deliveredUpTo(c: Context) = Db.long(c, K_DELIVERED)

    /**
     * When the partner's newest state was made (their send time, never later than when it arrived here),
     * or 0 before anything arrived. An offline partner keeps an old time: never shown as fresh.
     */
    fun lastSync(c: Context): Long {
        val w = partner(c) ?: return 0L
        val heard = lastHeard(c)
        // When it was sent: the relay's time when known (the partner's own clock may be wrong).
        val sent = Db.long(c, K_RELAY_TS).takeIf { it > 0 } ?: w.ts
        return if (heard > 0) minOf(sent, heard) else sent
    }

    /**
     * Unlink. App-time sharing, app locks both ways, and edits not yet answered belonged to this link, so
     * they end here; if any was on, one last state without them goes to the old link (retried until the
     * server takes it), so the partner's view of my app time and app locks is cleared (days they were sent stay hidden with this link), and an edit of mine
     * still waiting is never applied, when they next sync. [unanswered]: cancelling a code the partner
     * never answered (see [Link.unpair]).
     */
    fun unlink(c: Context, unanswered: Boolean = false) {
        val app = c.applicationContext
        val old = Link.code(app)
        AppShare.forget(app)
        AppLockShare.forget(app)
        PartnerLocks.forget(app)
        // Partner controls belonged to this link: permissions, waiting changes and my queued changes end here.
        runCatching { Controls.forget(app) }
        Link.unpair(app, unanswered = unanswered && partnerRaw(app) == null)
        clearTrouble(app)
        Db.setLong(app, K_RELAY_TS, 0)
        Db.setLong(app, K_DELIVERED, 0)
        Notif.sweep(app)
        // Activity and Logs are shared with every link (0.4.1): the old partner always gets a state without them.
        if (old.isNotEmpty()) {
            Db.setStr(app, K_REVOKE, old)
            exec.execute { revokeNow(app) }
        }
        bumpUi()
    }

    /** Sends the pending "no app time" state to the old link. True when done (or nothing pending). */
    private fun revokeNow(c: Context): Boolean = synchronized(pubLock) {
        val code = Db.str(c, K_REVOKE)
        if (code.isEmpty()) return true
        val json = runCatching { JsonCfg.encodeToString(Wire.serializer(), build(c, code, logBytes = 0, histBytes = 0).copy(appTime = null, hist = null, histAck = null, locks = null, lockEdits = emptyList(), lockAcks = emptyList(), logs = emptyList(), nightNow = null, ctl = null, ctlEdits = emptyList(), ctlAcks = emptyList())) }.getOrNull() ?: return false
        val ok = Link.put(c, code, Link.seal(code, json)) != null
        if (ok && Db.str(c, K_REVOKE) == code) {
            Db.setStr(c, K_REVOKE, "")
            Store.logTech(c, "SYNC_REVOKED", "The old link was sent a state without your app time")
        }
        return ok
    }

    /** My state for the link with [code]: only what belongs to it ([Link.scope]), never an earlier partner's. */
    fun build(c: Context, code: String = Link.code(c), logBytes: Int = LogShareCore.MAX_BYTES, histBytes: Int = AppHistoryCore.MAX_PAGE_BYTES): Wire =
        PairScope.outgoing(buildAll(c, logBytes, histBytes), Link.scope(c, code), Link::dayOf)

    /** Activity and Logs for the partner (LogShareCore.kt), up to [maxBytes]. */
    private fun shareLogs(c: Context, maxBytes: Int): List<SharedLog> {
        if (maxBytes <= 0) return emptyList()
        // Changes of my own goals ("GOAL") stay on this phone: they were never shared.
        // Sleep times go to the partner only while Sleep is shared with them (build 67).
        val sleepShared = RoutineId.SLEEP.key in Schedule.shared(c)
        val all = (Store.events(c) + Store.techEvents(c)).filter { (sleepShared || it.type != "SLEEP") && it.type != "GOAL" }.map { SharedLog(it.at, it.type, it.detail) }
        return LogShareCore.pick(all, Clock.ms(), maxBytes) { JsonCfg.encodeToString(SharedLog.serializer(), it).toByteArray(Charsets.UTF_8).size }
    }

    private fun buildAll(c: Context, logBytes: Int, histBytes: Int): Wire {
        val now = Clock.ms()
        val since = now - KEEP_MS
        val today = Rules.activityDay()
        val wake = Clock.today()
        return Wire(
            v = PairScope.SCOPED_V,
            from = Db.profile(c),
            ts = now,
            guardOn = guardEnabled(c),
            streak = Rules.streak(c),
            live = Live(
                night = Night.isNight(c),
                passesUsed = Store.passesUsed(c, Night.morningOf(Night.now())),
                studying = Study.active(c),
                workoutDone = Workout.done(c, today),
                studyDone = Study.done(c, today),
                wake = wakeText(Night.wakeStatus(c, wake)),
                college = College.shareText(c, wake),
                workoutText = Workout.summary(c, today),
                studyMin = Study.minutes(c, today),
                penaltiesOn = Penalties.active(c).size,
            ),
            days = dayResults(c, 14),
            options = Penalties.options(c),
            breaks = Rules.breaks(c).filter { it.at >= since },
            requests = Rules.requests(c).filter { it.at >= since },
            penalties = Penalties.all(c).filter { it.pickedAt >= since },
            decisions = Db.getList(c, Db.K_DECISIONS, Decision.serializer()).filter { it.at >= since },
            picks = Db.getList(c, Db.K_PICKS, Pick.serializer()).filter { it.at >= since },
            endEarly = Db.getList(c, Db.K_END_EARLY, EndEarly.serializer()).filter { it.at >= since },
            grants = Db.getList(c, Db.K_GRANTS, Grant.serializer()).filter { it.at >= since },
            flags = Db.getList(c, Db.K_FLAGS, Flag.serializer()).filter { it.at >= since },
            fitness = Db.getList(c, Db.K_FITNESS, FitnessEntry.serializer()).takeLast(12),
            overrides = Db.getList(c, Db.K_OVERRIDES, Long.serializer()).filter { it >= since },
            plan = Workout.plan(c),
            unlockUntil = Rules.unlockUntil(c),
            examTonight = Rules.examFor(c, Night.morningOf(Night.now()))?.cutoffMin ?: -1,
            // Only routines turned on under Schedule › Share with partner (none until chosen).
            sharing = Schedule.shared(c).toList(),
            routines = runCatching { SharedRoutines.build(c) }.getOrDefault(emptyList()),
            // Only while Partner › Share my app time is on, only from when it was confirmed.
            appTime = runCatching { AppShare.payload(c) }.getOrNull(),
            // Linked phones share Activity and Logs (0.4.1): the last week, this link only (PairScope).
            logs = runCatching { shareLogs(c, logBytes) }.getOrDefault(emptyList()),
            // Only while "Share usage and allow app locks" is on. If the list can't be built, the grant
            // still goes (without apps): its absence would tell the partner app locks were turned off.
            locks = runCatching { PartnerLocks.grant(c) }.getOrElse { PartnerLocks.grantId(c)?.let { LockGrant(it) } },
            lockEdits = runCatching { PartnerLocks.toSend(c) }.getOrDefault(emptyList()),
            lockAcks = runCatching { PartnerLocks.acksToSend(c) }.getOrDefault(emptyList()),
            // Tonight's Night Lock here (NightShareCore.kt), so the partner can see it.
            nightNow = runCatching { NightShare.now(c) }.getOrNull(),
            // Partner controls (ControlsCore.kt): what I allow, my settings for those areas only, my changes, my answers.
            ctl = runCatching { Controls.offer(c) }.getOrNull(),
            ctlEdits = runCatching { Controls.toSend(c) }.getOrDefault(emptyList()),
            ctlAcks = runCatching { Controls.acksToSend(c) }.getOrDefault(emptyList()),
            practiceUntil = Rules.practiceUntil(c).takeIf { it < Long.MAX_VALUE } ?: 0,
            histV = AppHistoryCore.V,
            // If the page can't be built, it still says sharing is on: its absence would hide every day.
            hist = runCatching { AppHistory.page(c, histBytes) }.getOrElse { if (AppShare.active(c) != null) HistPage(src = "") else null },
            histAck = runCatching { AppHistory.ack(c) }.getOrNull(),
        )
    }

    private fun wakeText(w: Night.Wake) = when (w) {
        Night.Wake.ON_TIME -> "on time"
        Night.Wake.LATE -> "late"
        Night.Wake.MISSED -> "missed"
        Night.Wake.WAITING -> "now"
        else -> ""
    }

    internal fun dayResults(c: Context, n: Int): List<DayResult> {
        val today = Rules.activityDay()
        val install = Store.installDay(c)
        return (0 until n).map { today.minusDays(it.toLong()) }.filter { !it.isBefore(install) }.map { d ->
            DayResult(
                day = d.toString(),
                wake = wakeText(Night.wakeStatus(c, d)),
                college = College.shareText(c, d),
                workout = if (Workout.done(c, d)) "done · " + Workout.summary(c, d) else if (!Rules.isWorkoutDay(c, d)) RulesCore.REST else Workout.summary(c, d),
                study = if (Rules.isStudyDay(c, d)) "${Study.minutes(c, d)} min" + if (Study.done(c, d)) " ✓" else "" else "",
                sick = Rules.sickFor(c, d)?.status.let { it == RStatus.AUTO || it == RStatus.APPROVED },
                exam = Rules.examFor(c, d) != null,
            )
        }
    }

    // ---------------- receiving ----------------

    /** Starts the waiting loop once per process. */
    fun start(c: Context) {
        val app = c.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread({ loop(app) }, "dedoom-sync").apply { isDaemon = true }.start()
    }

    private fun loop(c: Context) {
        try {
            loopForever(c)
        } finally {
            // Only reached if the thread is stopped: let the next start() begin a new one.
            running.set(false)
        }
    }

    private fun loopForever(c: Context) {
        var backoff = 5_000L
        while (true) try {
            // An unlink whose "no app time" state hasn't reached the server yet: keep trying.
            if (Db.str(c, K_REVOKE).isNotEmpty()) runCatching { revokeNow(c) }
            val code = Link.code(c)
            if (code.isEmpty()) {
                Thread.sleep(15_000)
                continue
            }
            // Sharing app time (0.4.1): fresh totals every 5 minutes, so the partner's view stays current.
            val every = if (runCatching { AppShare.active(c) != null }.getOrDefault(false)) AppTimeView.FRESH_MS else HEARTBEAT_MS
            if (Clock.ms() - lastSent(c) >= every) publishNow(c)
            val since = Db.long(c, "since")
            val items = Link.poll(c, code, since, 50)
            if (items == null) {
                lastError = "Couldn't connect. Check your internet."
                trouble(c, ok = false)
                gapBroken()
                Thread.sleep(backoff)
                backoff = (backoff * 2).coerceAtMost(120_000L)
                continue
            }
            backoff = 5_000L
            trouble(c, ok = true)
            if (Link.code(c) != code) continue // unpaired or re-paired meanwhile
            runCatching { gapChecked(c) }
            var newest = since
            for (it in items.sortedBy { i -> i.ts }) {
                newest = maxOf(newest, it.ts)
                val plain = Link.open(code, it.body)
                if (plain == null) {
                    lastError = "Couldn't read your partner's update. Check you both use the same code."
                    // Once per run of unreadable updates, not per item.
                    if (!Db.bool(c, K_READ_BAD)) {
                        Db.setBool(c, K_READ_BAD, true)
                        Store.logTech(c, "SYNC_ERROR", "Couldn't read an update from your partner. Check you both use the same code.")
                    }
                    continue
                }
                if (Db.bool(c, K_READ_BAD)) Db.setBool(c, K_READ_BAD, false)
                val w = runCatching { JsonCfg.decodeFromString(Wire.serializer(), plain) }.getOrNull() ?: continue
                // One update that can't be applied is skipped (the next one carries the whole state again).
                runCatching { receive(c, code, w, it.ts) }.onFailure { e -> skipped(c, e) }
            }
            if (newest != since) Db.setLong(c, "since", newest)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Throwable) {
            // Anything else (storage, a bug): note it, wait, and keep the loop alive.
            skipped(c, e)
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(120_000L)
        }
    }

    /** Logs a failed sync step (a skipped update or a failed round), once per process run and kind of error. */
    private val skipLogged = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun skipped(c: Context, e: Throwable) {
        if (skipLogged.add(e.javaClass.name)) {
            runCatching { Store.logTech(c, "SYNC_ERROR", "Partner sync hit an error (${e.javaClass.simpleName}) and carried on.") }
        }
    }

    private const val K_READ_BAD = "sync_read_bad"
    /** The relay's time for the stored partner state (see [receive]). */
    private const val K_RELAY_TS = "partner_relay_ts"

    /**
     * [relayTs]: when the relay took this state (its own clock, rising with every send). Freshness goes by
     * it, not by the partner's phone clock: a partner whose clock was set back still counts as heard.
     */
    private fun receive(c: Context, code: String, w0: Wire, relayTs: Long) {
        val prev = partnerRaw(c)
        val w = w0.copy(hist = AppHistoryCore.slim(w0.hist))
        if (prev != null && w.ts < prev.ts && w.from.id != prev.from.id) return // an old install of theirs
        val first = prev == null
        if (first) Rules.partnerJoined(c)
        if (first) Store.logTech(c, "SYNC_FIRST", "Received ${w.from.name.takeIf { it.isNotBlank() && it != "Me" } ?: "your partner"}'s first update on this link")
        // Only a newer state counts as hearing from the partner: the same one delivered again never
        // makes their state look fresher, ends a gap or records one.
        val fresh = PartnerGap.isFresh(if (first) null else Db.long(c, K_RELAY_TS), relayTs)
        // Their history's rows go into its own store, for the link they came on; the saved state keeps the rest.
        val more = runCatching { AppHistory.receive(c, Link.channel(code), prev, w0) }.getOrDefault(false)
        Db.setObj(c, Db.K_PARTNER, Wire.serializer(), w)
        if (more) changed(c)
        if (fresh) {
            val now = Clock.ms()
            Db.setLong(c, K_RELAY_TS, relayTs)
            Db.setLong(c, "last_heard", now)
            runCatching { gapFresh(c, now, minOf(relayTs, now), first) }
        }
        lastError = ""
        main.post {
            runCatching {
                val mine = PairScope.incoming(w, Link.scopeIn(c), Link::dayOf)
                Rules.applyPartner(c, mine)
                // Partner app locks: their edits to mine, and their answers to my edits to theirs.
                runCatching { PartnerLocks.onPartner(c, mine) }
                // Partner controls: their changes to this phone, and their answers to mine.
                runCatching { Controls.onPartner(c, mine) }
                notifyNew(c, mine)
                Notif.sweep(c) // answered or withdrawn on their side
                if (first) publishNow0(c)
                bumpUi()
            }
        }
    }

    private fun publishNow0(c: Context) = exec.execute { publishNow(c) }

    private fun bumpUi() = main.post { version.intValue++ }

    // ---------------- what needs me ----------------

    /** The partner's breaks I still have to pick penalties for. */
    fun breaksToPick(c: Context, w: Wire? = partner(c)): List<Break> {
        w ?: return emptyList()
        val myPicks = Db.getList(c, Db.K_PICKS, Pick.serializer())
        val myDecisions = Db.getList(c, Db.K_DECISIONS, Decision.serializer())
        return w.breaks.filter { b ->
            when (b.status) {
                // [Break.repick]: what I picked then has left their list, so only a later pick answers.
                BStatus.OPEN -> myPicks.none { it.breakId == b.id && it.at > b.repick }
                BStatus.DENIED -> {
                    val deniedAt = myDecisions.filter { it.targetId == b.id }.maxOfOrNull { it.at } ?: 0L
                    myPicks.none { it.breakId == b.id && it.at > maxOf(deniedAt, b.repick) }
                }
                else -> false
            }
        }
    }

    fun appealsToJudge(c: Context, w: Wire? = partner(c)): List<Break> {
        w ?: return emptyList()
        val mine = Db.getList(c, Db.K_DECISIONS, Decision.serializer())
        return w.breaks.filter { b -> b.status == BStatus.APPEALED && mine.none { it.targetId == b.id && it.at >= b.appealAt } }
    }

    fun requestsToJudge(c: Context, w: Wire? = partner(c)): List<Request> {
        w ?: return emptyList()
        val mine = Db.getList(c, Db.K_DECISIONS, Decision.serializer())
        val today = Rules.activityDay()
        return w.requests.filter { r -> r.status == RStatus.PENDING && !RequestCore.expired(r, today) && mine.none { it.targetId == r.id } }
    }

    private fun notifyNew(c: Context, w: Wire) {
        val seen = Db.str(c, "notified").split(',').toMutableSet()
        val name = Roles.PARTNER
        val fresh = mutableListOf<News>()
        fun key(b: Break) = "b:${b.id}:${b.status}" + if (b.repick > 0) ":${b.repick}" else ""
        breaksToPick(c, w).filter { key(it) !in seen }.forEach {
            seen += key(it)
            val n = EmergencyPenalty.limit(it.id, it.needed)
            val line = when {
                !EmergencyPenalty.isDenial(it.id) -> "$name: ${RulesCore.headline(it).lowercase()}." + if (w.options.isEmpty()) " Their penalty list is empty." else if (it.repick > 0) " What you picked is no longer on their list. Pick again." else " Pick up to $n ${if (n == 1) "penalty" else "penalties"}."
                w.options.isEmpty() -> "$name: not an emergency. Their penalty list is empty, so there is no penalty."
                else -> "$name: not an emergency. You may pick one penalty."
            }
            fresh += News(if (w.options.isEmpty()) "Rule broken" else if (n == 1) "Pick a penalty" else "Pick up to $n penalties", line, "b:${it.id}")
        }
        appealsToJudge(c, w).filter { "a:${it.id}:${it.appealAt}" !in seen }.forEach {
            seen += "a:${it.id}:${it.appealAt}"
            fresh += News("Appeal to answer", "$name appealed: “${it.appeal}”", "a:${it.id}")
        }
        requestsToJudge(c, w).filter { "r:${it.id}" !in seen }.forEach {
            seen += "r:${it.id}"
            val line = if (it.isMoreTime) "$name asks for ${it.minutes} more min: ${it.label}. Locked until you answer."
            else "$name asks: ${it.kind.title.lowercase()} (“${it.reason}”)"
            fresh += News(if (it.isMoreTime) "More time asked" else "${it.kind.title} asked", line, "r:${it.id}")
        }
        // Instant emergency unlocks and sick days: no answer needed now, but tell me.
        w.requests.filter { (it.status == RStatus.AUTO || it.instant) && "i:${it.id}" !in seen }.forEach {
            seen += "i:${it.id}"
            fresh += News(it.kind.title, if (it.kind == RKind.SICK) "$name took a sick day: “${it.reason}”" else "$name used an emergency unlock (${it.minutes} min): “${it.reason}”")
        }
        w.overrides.filter { "o:$it" !in seen }.forEach {
            seen += "o:$it"
            fresh += News("Emergency call", "An emergency call from ${Roles.PARTNER_MID} got through at ${Night.fmtTime(it)}.")
        }
        if (fresh.isEmpty()) return
        Db.setStr(c, "notified", seen.filter { it.isNotBlank() }.takeLast(500).joinToString(","))
        // One each, so none hides another; the last one shown is on top, here and in Android's list.
        for (n in fresh.asReversed()) {
            Notif.partner(c, n.title, n.line, inbox = listOf(n.line to ""), needs = if (n.request != null) setOf(n.line) else emptySet(), request = n.request)
        }
    }

    /** One thing to tell. [request]: it waits for an answer, by its key in [Needs.open]. */
    private class News(val title: String, val line: String, val request: String? = null)

    // ---------------- my actions about the partner ----------------

    fun decide(c: Context, targetId: String, approve: Boolean, cutoffMin: Int = -1) {
        Db.update(c, Db.K_DECISIONS, Decision.serializer()) { it + Decision(targetId, approve, Clock.ms(), cutoffMin) }
        changed(c)
    }

    fun pick(c: Context, breakId: String, optionIds: List<String>) {
        Db.update(c, Db.K_PICKS, Pick.serializer()) { it + Pick(breakId, optionIds, Clock.ms()) }
        changed(c)
    }

    fun endEarly(c: Context, penaltyId: String) {
        Db.update(c, Db.K_END_EARLY, EndEarly.serializer()) { l ->
            if (l.any { it.penaltyId == penaltyId }) l else l + EndEarly(penaltyId, Clock.ms())
        }
        changed(c)
    }

    /** Gives my partner extra time now (opens their night and study locks; penalties stay). */
    fun grant(c: Context, minutes: Int): Grant {
        val g = Grant(Db.newId(), minutes, Clock.ms())
        Db.update(c, Db.K_GRANTS, Grant.serializer()) { it + g }
        Store.log(c, "EXTRA_GIVEN", "$minutes min for ${Roles.PARTNER_MID}, until ${Night.fmtTime(g.at + minutes * 60_000L)}")
        changed(c)
        return g
    }

    fun grantsGiven(c: Context) = Db.getList(c, Db.K_GRANTS, Grant.serializer())

    fun report(c: Context, day: LocalDate, rule: Rule, note: String) {
        Db.update(c, Db.K_FLAGS, Flag.serializer()) { it + Flag(Db.newId(), day.toString(), note.trim(), Clock.ms(), rule) }
        changed(c)
    }
}
