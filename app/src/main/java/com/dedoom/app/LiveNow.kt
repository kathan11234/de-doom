package com.dedoom.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.mutableIntStateOf

/*
 * Live alerts (Dec 2026): ongoing notifications with a running clock or a count, which Android 16 shows as
 * Live Updates (a status bar chip and the lock screen; Samsung's Now Bar and OnePlus Live Alerts show the
 * same ones). On older Android they are plain ongoing notifications. Whether a phone promotes one is up
 * to the phone; nothing is logged about it.
 *
 * Timed ones, most urgent first (at most 2 at a time, 1 while a workout or the wake check is counting):
 *  - Emergency unlock: everything open until its end.
 *  - Studying: a running session, counting down, with how far along it is (a pomodoro day in 2 parts).
 *  - Quick pass / peek: the minutes left before the lock comes back.
 *  - App limit low: the app in front has 10 minutes or less of today's limit left.
 *  - Bonus hour / extra time from the partner: night and study locks open until its end.
 *  - Break: 5 minutes inside a study session (it then waits to be resumed), or after a pomodoro when
 *    another is still needed today.
 *  - Lock window soon: from 15 minutes before a lock window starts.
 *  - Night Lock in N min: from 30 minutes before tonight's lock (the wind-down reminder).
 *  - Leave for college: from 15 minutes before the leave time, then "College at 8:00" until it starts
 *    or the check-in is done.
 * Counting ones, posted by their own screens: the workout (reps, steps or minutes against today's goal)
 * and the wake check (steps of 60, with its on-time deadline).
 *
 * Refreshed on the guard's minute beat, when the app in front changes, and whenever one starts; each
 * timed one ends by itself at its time. In discreet mode they keep the planner's name and neutral words.
 */
object LiveNow {
    const val WIND_DOWN_MS = 30 * 60_000L
    /** Lock window and leave-for-college alerts start this long before. */
    const val SOON_MS = 15 * 60_000L
    /** An app limit shows once this little is left. */
    const val LIMIT_LOW_SEC = 10 * 60
    /** The break after a pomodoro. */
    const val BREAK_MS = 5 * 60_000L

    private const val ID_NIGHT_SOON = 30
    private const val ID_PASS = 31
    private const val ID_SOS = 32
    private const val ID_UNLOCK = 33
    private const val ID_LIMIT = 34
    private const val ID_WINDOW = 35
    private const val ID_COLLEGE = 36
    private const val ID_BREAK = 37
    const val ID_WAKE = 38

    /** The app in front, from the lock guard (for the app limit alert). */
    @Volatile private var front: String? = null
    @Volatile private var limitShown = false
    /** The timed alerts put up at the last [refresh]; null right after a start, when an old one may still be there. */
    @Volatile private var up: Set<Int>? = null

    /** The wake check screen is counting steps (it posts its own alert). */
    @Volatile var wakeCheckOn = false

    private class Live(
        val id: Int,
        val title: String,
        val text: String,
        val discreet: String,
        val endsAt: Long,
        val progress: Float? = null,
        /** Equal parts of the bar (a pomodoro day: 2). */
        val parts: Int = 1,
        /** A few words for the drop beside the dock ([all]). */
        val short: String = title,
        /** When it began, where known, so its ring starts full. */
        val from: Long = 0,
    )

    /** Where a tap on the open drop or on a notification goes; the last five only from a notification. */
    enum class Go { STUDY, WORKOUT, NIGHT, PROTECT, HOME, ALARMS, LIMITS, RULES, ACTIVITY, SETTINGS, PARTNER, REQUEST, NOTICES }

    /** What a press and hold on the drop does with a timer. Ending one is on its own page. */
    enum class Hold(val title: String, val hint: String, val icon: Glyph) {
        STUDY_BREAK("Take a 5-minute break", "Hold for a break", Glyph.PAUSE),
        STUDY_RESUME("Resume Study", "Hold to resume", Glyph.PLAY),
        WORKOUT_PAUSE("Pause the workout", "Hold to pause", Glyph.PAUSE),
        WORKOUT_RESUME("Resume the workout", "Hold to resume", Glyph.PLAY),
    }

    fun act(c: Context, h: Hold) {
        when (h) {
            Hold.STUDY_BREAK -> Study.takeBreak(c)
            Hold.STUDY_RESUME -> Study.resume(c)
            Hold.WORKOUT_PAUSE -> if (!WorkoutService.paused) WorkoutService.togglePause()
            Hold.WORKOUT_RESUME -> if (WorkoutService.paused) WorkoutService.togglePause()
        }
    }

    /**
     * What the drop beside the dock shows (NowBell.kt, [TimerDeck]): a clock down to [endsAt] (its ring drains from [from],
     * or shows part of an hour when that is 0), or a [count] of [unit]s. [hold]: what holding it does.
     * [id]: the same for as long as it is the same timer (a study session and its break are one).
     * [paused]: it stands still, a clock at [still] ms left.
     * Not [live]: more than an hour away ([Coming]), so the drop shows its time and not a countdown.
     * [text]: a line about it for the page Now and next.
     */
    data class Island(
        val title: String,
        val short: String,
        val icon: Glyph,
        val go: Go,
        val from: Long = 0,
        val endsAt: Long = 0,
        val count: Int? = null,
        val unit: String = "",
        val hold: Hold? = null,
        val more: Int = 0,
        val live: Boolean = true,
        val text: String = "",
        val id: String = title,
        val paused: Boolean = false,
        val still: Long = 0,
        /** It counts down to something that begins then (a lock, college), not to its own end. */
        val starts: Boolean = false,
        /** Its time running out is nothing done (the wake check): it leaves without a tick. */
        val lapses: Boolean = false,
    ) {
        /** A running clock that has an end to reach. */
        val ends: Boolean get() = live && count == null && !paused && endsAt > 0 && !lapses
    }

    /** Bumped by every [refresh], so the drop follows a start or an end at once. */
    val beat = mutableIntStateOf(0)

    /**
     * Everything running now, then everything [coming] up: a workout first, then the timed ones, most urgent
     * first, then the rest by time. Shown whatever "Show live alerts" says (that is about Android). Not the
     * app limit: its time only counts in the limited app, never while de-doom is in front.
     */
    fun all(c: Context, coming: List<Coming> = ComingUp.list(c)): List<Island> {
        val now = Clock.ms()
        val due = timed.filter { it.first != ID_LIMIT }.mapNotNull { (_, f) -> runCatching { f(c) }.getOrNull() }
        val workout = WorkoutService.type?.let { t ->
            val held = WorkoutService.paused
            Island(
                t.title, if (held) "Paused" else t.title, Glyph.BARBELL, Go.WORKOUT, count = WorkoutService.count, unit = t.unit,
                hold = if (held) Hold.WORKOUT_RESUME else Hold.WORKOUT_PAUSE, text = if (held) "Paused" else "Running now", id = "workout", paused = held,
            )
        }
        // A study break that is over: the session waits, its time standing still.
        val waiting = Study.pause(c)?.takeIf { !Study.onBreak(c) }?.let { b ->
            Island("Study is paused", "Study paused", Glyph.BOOK, Go.STUDY, hold = Hold.STUDY_RESUME, text = "Your break is over", id = "study", paused = true, still = b.left)
        }
        // One that is already a timed alert (a lock window in 10 minutes) isn't listed twice.
        val kinds = mapOf(Coming.Kind.WINDOW to ID_WINDOW, Coming.Kind.NIGHT to ID_NIGHT_SOON, Coming.Kind.COLLEGE to ID_COLLEGE)
        val rest = coming.filter { x -> x.at > now && due.none { it.id == kinds[x.kind] && it.endsAt == x.at } }
        return listOfNotNull(workout) + due.map { island(c, it) } + listOfNotNull(waiting) + rest.map { x ->
            Island(
                x.name, if (ComingCore.soon(x, now)) ComingCore.counting(x) else x.name, x.icon, x.go, endsAt = x.at, live = ComingCore.soon(x, now),
                text = x.text.ifEmpty { friendlyDayTime(Night.fromMillis(x.at), Night.now()) }, starts = !x.ends,
                id = if (x.kind in kinds && !x.ends) ComingCore.id(x.kind, x.at) else "${x.kind}:${x.name}:${x.at}",
                lapses = x.kind == Coming.Kind.WAKE_CHECK,
            )
        }
    }

    private fun goOf(id: Int): Go = when (id) {
        Notif.ID_STUDY, ID_BREAK -> Go.STUDY
        ID_NIGHT_SOON -> Go.NIGHT
        ID_COLLEGE -> Go.HOME
        ID_LIMIT, ID_WINDOW -> Go.LIMITS
        else -> Go.PROTECT
    }

    private fun island(c: Context, l: Live): Island {
        val go = goOf(l.id)
        val icon = when (l.id) {
            Notif.ID_STUDY -> Glyph.BOOK
            ID_BREAK -> Glyph.HOURGLASS
            ID_SOS, ID_UNLOCK -> Glyph.UNLOCK
            ID_WINDOW -> Glyph.LOCK
            ID_NIGHT_SOON -> Glyph.MOON
            ID_COLLEGE -> Glyph.SCHOOL
            else -> Glyph.CLOCK
        }
        val study = l.id == Notif.ID_STUDY
        val rest = if (l.id == ID_BREAK) Study.pause(c) else null
        return Island(
            ComingCore.words(l.title), ComingCore.words(l.short), icon, go,
            from = if (study) Study.startedAt(c) else rest?.at ?: l.from, endsAt = l.endsAt, text = l.text,
            hold = if (study) Hold.STUDY_BREAK else if (rest != null) Hold.STUDY_RESUME else null,
            // A session and its break are one timer; "leave by" and "college at" are two. One that begins at its time
            // keeps the name it had while it was coming up.
            id = when {
                study || rest != null -> "study"
                l.id == ID_WINDOW -> ComingCore.id(Coming.Kind.WINDOW, l.endsAt)
                l.id == ID_NIGHT_SOON -> ComingCore.id(Coming.Kind.NIGHT, l.endsAt)
                l.id == ID_COLLEGE -> ComingCore.id(Coming.Kind.COLLEGE, l.endsAt)
                else -> "live:${l.id}"
            },
            starts = l.id == ID_WINDOW || l.id == ID_NIGHT_SOON || l.id == ID_COLLEGE,
        )
    }

    /** In rank order: the first ones win when there are more than fit. */
    private val timed: List<Pair<Int, (Context) -> Live?>> = listOf(
        ID_SOS to ::sos,
        Notif.ID_STUDY to ::study,
        ID_PASS to ::pass,
        ID_LIMIT to ::limit,
        ID_UNLOCK to ::unlock,
        ID_BREAK to ::pomoBreak,
        ID_WINDOW to ::window,
        ID_NIGHT_SOON to ::nightSoon,
        ID_COLLEGE to ::college,
    )

    /** Puts up, updates or clears every timed live alert to match now. */
    fun refresh(c: Context) {
        // Settings › Notifications › Show live alerts off: none of them (each one already up is cleared).
        val due = if (!NotifStatus.liveOn(c)) emptyList() else timed.mapNotNull { (_, f) -> runCatching { f(c) }.getOrNull() }
        val slots = if (WorkoutService.type != null || wakeCheckOn) 1 else 2
        val shown = due.take(slots)
        val ids = shown.map { it.id }.toSet()
        for ((id, _) in timed) {
            if (id in ids || up?.contains(id) == false) continue
            runCatching { Notif.cancel(c, id) }
        }
        up = ids
        limitShown = ID_LIMIT in ids
        shown.forEach { runCatching { post(c, it) } }
        Notif.sweep(c)
        beat.intValue++
    }

    /** The lock guard saw [pkg] come to the front. Refreshes only when an app limit alert may change. */
    fun front(c: Context, pkg: String) {
        if (pkg == front) return
        front = pkg
        val limited = runCatching { Limits.limitFor(c, pkg) != null }.getOrDefault(false)
        if (limited || limitShown) refresh(c)
    }

    private fun at(ms: Long) = Night.fmtTime(ms)

    private fun sos(c: Context): Live? {
        if (!Rules.sosActive(c)) return null
        val end = Rules.sosUntil(c)
        return Live(ID_SOS, "🆘 Emergency unlock", "Everything is open until ${at(end)}.", "Timer until ${at(end)}.", end, short = "Unlocked")
    }

    /** The running session, with its progress; Study clears it when it ends. */
    private fun study(c: Context): Live? {
        if (!Study.active(c)) return null
        val start = Study.startedAt(c)
        val end = Study.until(c)
        if (start <= 0 || end <= start) return null
        val within = ((Clock.ms() - start).toFloat() / (end - start)).coerceIn(0f, 1f)
        val pomo = Study.kind(c) == "pomo"
        val done = Study.pomos(c, Rules.activityDay())
        val day = pomo && done < Study.POMOS_NEEDED
        return Live(
            Notif.ID_STUDY,
            title = when {
                day -> "🍅 Pomodoro ${done + 1} of ${Study.POMOS_NEEDED}"
                pomo -> "🍅 Pomodoro"
                else -> "📚 Studying"
            },
            text = "Distractions are locked until ${at(end)}.",
            discreet = "Focus session until ${at(end)}.",
            endsAt = end,
            progress = if (day) (done + within) / Study.POMOS_NEEDED else within,
            parts = if (day) Study.POMOS_NEEDED else 1,
            short = if (pomo) "Pomodoro" else "Study",
        )
    }

    private fun pass(c: Context): Live? {
        val now = Clock.ms()
        val passEnd = if (Night.passActive(c)) Store.passUntil(c) else 0L
        val peek = Limits.peek(c)
        val peekEnd = if (peek.running) peek.untilMs else 0L
        val end = maxOf(passEnd, peekEnd)
        if (end <= now) return null
        val isPass = passEnd >= peekEnd
        return Live(
            ID_PASS,
            if (isPass) "⏱️ Quick Peek" else "👀 Limit peek",
            "Locks again at ${at(end)}.",
            "Timer until ${at(end)}.",
            end,
            from = if (isPass) Store.lastPassStart(c) else peekEnd - Plan.PEEK_MS,
        )
    }

    /** The app in front, when 10 minutes or less of today's limit are left (time counts only while it's open). */
    private fun limit(c: Context): Live? {
        val pkg = front ?: return null
        if (Rules.sosActive(c) || Limits.peekOpenFor(c, pkg)) return null
        val row = Limits.rows(c).firstOrNull { it.pkg == pkg } ?: return null
        if (row.leftSec !in 1..LIMIT_LOW_SEC) return null
        val end = Clock.ms() + row.leftSec * 1000L
        return Live(ID_LIMIT, "⏳ ${row.label}", "Today's limit runs out at ${at(end)}.", "App timer until ${at(end)}.", end)
    }

    /** A bonus hour or the partner's extra time (an emergency unlock has its own). */
    private fun unlock(c: Context): Live? {
        if (Rules.sosActive(c)) return null
        val end = Db.long(c, "unlock_until")
        if (!Deadline.active(c, "unlock_until", end)) return null
        val extra = Rules.extraActive(c)
        return Live(
            ID_UNLOCK,
            if (extra) "🎁 Extra time" else "⭐ Bonus hour",
            (if (extra) "From your partner. " else "") + "Night and study locks are open until ${at(end)}.",
            "Timer until ${at(end)}.",
            end,
        )
    }

    private fun pomoBreak(c: Context): Live? {
        if (Study.active(c)) return null
        if (Study.onBreak(c)) {
            val b = Study.pause(c) ?: return null
            return Live(ID_BREAK, "☕ Study break", "Study is paused with ${Night.fmtWait(b.left)} left. Resume whenever you're ready.", "Break until ${at(b.until)}.", b.until, short = "Break")
        }
        val end = Study.breakUntil(c)
        if (end <= Clock.ms()) return null
        val done = Study.pomos(c, Rules.activityDay())
        return Live(
            ID_BREAK, "☕ Break",
            "Pomodoro $done of ${Study.POMOS_NEEDED} done. Next one at ${at(end)}.",
            "Break until ${at(end)}.",
            end,
            from = end - BREAK_MS,
        )
    }

    /** The soonest lock window starting within 15 minutes. */
    private fun window(c: Context): Live? {
        val t = Night.now()
        val now = Clock.ms()
        val (w, start) = DayPlan.windows(c)
            .filter { !WindowCore.active(it, t) }
            .mapNotNull { w -> WindowCore.nextStart(w, t)?.let { w to Night.millis(it) } }
            .filter { it.second - now in 1..SOON_MS }
            .minByOrNull { it.second } ?: return null
        return Live(ID_WINDOW, "🔒 Lock window at ${at(start)}", "Locking then: ${WindowCore.appsText(w)}.", "Reminder at ${at(start)}.", start, short = "Locks in")
    }

    private fun nightSoon(c: Context): Live? {
        val now = Clock.ms()
        val night = Night.isNight(c)
        val start = Night.millis(Night.nightStart(c, Night.morningOf(Night.now())))
        if (night || start <= now || start - now > WIND_DOWN_MS || Night.examNight(c) || Night.offTonight(c)) return null
        return Live(ID_NIGHT_SOON, "🌙 Night Lock at ${at(start)}", "Time to wind down. Apps lock at ${at(start)}.", "Evening reminder at ${at(start)}.", start, short = "Night Lock in")
    }

    /**
     * College mornings: "Leave by 7:00" from 15 minutes before the leave time, then "College at 8:00" until
     * the first lecture starts or the check-in is done. Not on holidays, paused or excused school days, or
     * the morning after an exam night (not an alarm day then).
     */
    private fun college(c: Context): Live? {
        val d = Clock.today()
        if (!ComingUp.collegeDay(c, d)) return null
        val now = Clock.ms()
        val leave = Night.millis(d.atStartOfDay().plusMinutes(Store.leaveMin(c).toLong()))
        val start = College.dueMs(c, d)
        if (now < leave - SOON_MS || now >= start) return null
        return if (now < leave && leave < start) {
            Live(ID_COLLEGE, "🎒 Leave by ${at(leave)}", "First lecture at ${at(start)}.", "Leave by ${at(leave)}.", leave, short = "Leave in")
        } else {
            Live(
                ID_COLLEGE, "🏫 College at ${at(start)}",
                if (College.configured(c)) "Check in when you get there." else "First lecture at ${at(start)}.",
                "Starts at ${at(start)}.",
                start,
                short = "College in",
            )
        }
    }

    private fun post(c: Context, l: Live) {
        val n = build(
            c, l.title, l.text, l.discreet,
            whenMs = l.endsAt, countDown = true, progress = l.progress, parts = l.parts, to = goOf(l.id),
        ).setTimeoutAfter((l.endsAt - Clock.ms()).coerceAtLeast(1_000L)) // gone by itself at its time
        notify(c, l.id, n.build())
    }

    /**
     * One live alert. [whenMs]: the clock it shows (counting down to it, or up from it); null: no clock.
     * [progress] 0..1 adds a bar in [parts] equal parts. [chip]: a short count for the status bar chip
     * ("32/50"), shown instead of the clock where the phone supports it. [to]: where a tap goes. With live alerts off in Settings
     * (the workout still needs its notification) it is a plain ongoing notification: no Live Update asked.
     */
    fun build(
        c: Context,
        title: String,
        text: String,
        discreet: String,
        whenMs: Long? = null,
        countDown: Boolean = false,
        progress: Float? = null,
        parts: Int = 1,
        chip: String? = null,
        to: Go? = null,
    ): Notification.Builder {
        Notif.ensureChannels(c)
        val hide = Discreet.on(c)
        val b = Notification.Builder(c, Notif.CH_LIVE)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(if (hide) Notif.DISCREET_TITLE else title)
            .setContentText(if (hide) discreet else text)
            .setContentIntent(Notif.openApp(c, to))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
        if (whenMs != null) {
            b.setWhen(whenMs).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(countDown)
        } else {
            b.setShowWhen(false)
        }
        if (Build.VERSION.SDK_INT >= 36 && NotifStatus.liveOn(c)) {
            // Asks for a Live Update (the platform's EXTRA_REQUEST_PROMOTED_ONGOING; its setter came after API 36).
            b.addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            if (chip != null && !hide) b.setShortCriticalText(chip)
            if (progress != null) {
                val n = parts.coerceAtLeast(1)
                b.setStyle(
                    Notification.ProgressStyle()
                        .setProgressSegments(List(n) { Notification.ProgressStyle.Segment(100) })
                        .setProgress((progress.coerceIn(0f, 1f) * 100 * n).toInt()),
                )
            }
        } else if (progress != null) {
            b.setProgress(100, (progress.coerceIn(0f, 1f) * 100).toInt(), false)
        }
        return b
    }

    fun notify(c: Context, id: Int, n: Notification) {
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: SecurityException) {
            // Notifications not allowed yet; the Setup tab asks for it.
        }
    }
}
