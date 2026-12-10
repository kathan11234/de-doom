@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime

// ============================== Today ==============================
// Leads with the next real commitment (title, due time, state, one action), then one compact row
// of real app time left, then the later commitments. Everything shown is read from what the app
// already records; nothing is guessed. Completion is automatic where the app can see it (steps
// for the wake check, sensors for the workout, the study timer). College arrival can't be seen
// without tracking, so it is a tap to check in (one location fix, no live location): 10 minutes
// from the start time, then "Unverified" (not a broken rule, no penalty by itself).

/** The one action a commitment can offer. */
private enum class Act(val label: String) {
    WAKE_CHECK("Do my wake check"),
    CHECK_IN("I'm at college"),
    WORKOUT("Start workout"),
    STUDY("Start focus"),
}

private data class Commit(
    val item: Plan.Item,
    val title: String,
    /** "Due 11:00 pm", "Alarm 6:20 am", … */
    val time: String,
    /** Short state in words: "in 2 h 5 min", "Done", "Unverified", … */
    val state: String,
    val tone: Color,
    val detail: String? = null,
    val action: Act? = null,
)

/** "9:30 pm", "12:30 am tomorrow", or a dated time further out. */
private fun dayTime(ms: Long, now: LocalDateTime): String {
    val t = Night.fromMillis(ms)
    val time = Night.fmtTime(ms)
    return when (t.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()) {
        0L -> time
        1L -> "$time tomorrow"
        else -> Night.fmtDayTime(t)
    }
}

/** Display only. Same rule Scheduler uses for the leave reminder: alarm days, at the leave time. */
private fun nextLeave(c: Context, now: LocalDateTime): LocalDateTime? {
    for (i in 0..7) {
        val d = now.toLocalDate().plusDays(i.toLong())
        if (!Night.isAlarmDay(c, d)) continue
        val t = d.atStartOfDay().plusMinutes(Store.leaveMin(c).toLong())
        if (t.isAfter(now)) return t
    }
    return null
}

/** Today's commitments, read from what the app records. */
private fun commitments(c: Context, now: LocalDateTime, night: Boolean): List<Commit> {
    val nowMs = Clock.ms()
    val out = mutableListOf<Commit>()
    val today = Clock.today()
    val day = Rules.activityDay()

    // ---- wake check: completed by itself after 60 steps ----
    val wake = Night.wakeStatus(c, today)
    val alarmToday = Night.millis(Night.alarmTime(c, today))
    when (wake) {
        Night.Wake.WAITING -> out += Commit(
            Plan.Item("wake", Night.wakeDeadline(c, today), Plan.State.CHECK_IN), "Wake check",
            "Due ${Night.fmtTime(Night.wakeDeadline(c, today))}",
            "Walk ${Night.STEPS_NEEDED} steps · ${Night.fmtWait(Night.wakeDeadline(c, today) - nowMs)} left", TideAttention,
            detail = "Counts by itself once you've walked.", action = Act.WAKE_CHECK,
        )
        Night.Wake.ON_TIME -> out += Commit(Plan.Item("wake", alarmToday, Plan.State.DONE), "Wake check", "Alarm ${Night.fmtTime(alarmToday)}", "Done · on time", TideDone)
        Night.Wake.LATE -> out += Commit(Plan.Item("wake", alarmToday, Plan.State.LATE), "Wake check", "Alarm ${Night.fmtTime(alarmToday)}", "Done late", TideAttention)
        Night.Wake.MISSED -> out += Commit(
            Plan.Item("wake", alarmToday, Plan.State.MISSED), "Wake check", "Alarm ${Night.fmtTime(alarmToday)}", "Missed", TideBad,
            action = if (Night.canDoWakeCheck(c)) Act.WAKE_CHECK else null,
        )
        else -> {}
    }
    // The next alarm, when it isn't the one above.
    Scheduler.nextWake(c, now)?.let { t ->
        val ms = Night.millis(t)
        if (wake == Night.Wake.WAITING && t.toLocalDate() == today) return@let
        out += Commit(
            Plan.Item("wake_next", ms, Plan.State.UPCOMING), "Wake check", "Alarm ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", TideAccent,
            detail = "Then walk ${Night.STEPS_NEEDED} steps within ${Night.WAKE_WINDOW_MS / 60_000} min. It counts by itself.",
            action = if (night && Night.canDoWakeCheck(c)) Act.WAKE_CHECK else null,
        )
    }

    // ---- leaving: a reminder, shown while it is still ahead ----
    nextLeave(c, now)?.let { t ->
        val ms = Night.millis(t)
        if (ms - nowMs < 18 * 3600_000L) out += Commit(
            Plan.Item("leave", ms, Plan.State.UPCOMING), "Leave for college", "At ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", TideAccent, detail = "A reminder rings then.",
        )
    }

    // ---- college: a tap to check in, 10 minutes from the start time, then Unverified ----
    if (College.configured(c) && Night.isAlarmDay(c, today)) {
        val due = College.dueMs(c, today)
        val time = "Due ${Night.fmtTime(due)}"
        out += if (College.holiday(c, today)) {
            Commit(Plan.Item("college", due, Plan.State.DONE), "College check-in", time, "No college today", TideDim)
        } else when (College.arrival(c, today)) {
            Plan.Arrival.BEFORE -> Commit(
                Plan.Item("college", due, Plan.State.UPCOMING), "College check-in", time, "in ${Plan.inText(due - nowMs)}", TideAccent,
                detail = "Tap when you're there: one location check, nothing tracked.", action = Act.CHECK_IN,
            )
            Plan.Arrival.WINDOW -> Commit(
                Plan.Item("college", due, Plan.State.CHECK_IN), "College check-in", time,
                "Check in · ${Night.fmtWait(due + Plan.CHECK_IN_WINDOW_MS - nowMs)} left", TideAttention,
                detail = "Arrival can't be seen by itself, so you have 10 minutes to check in.", action = Act.CHECK_IN,
            )
            Plan.Arrival.ON_TIME -> Commit(Plan.Item("college", due, Plan.State.DONE), "College check-in", time, "Arrived ${College.checkInText(c, today)}", TideDone)
            Plan.Arrival.LATE -> Commit(Plan.Item("college", due, Plan.State.LATE), "College check-in", time, "Checked in late (${College.checkInText(c, today)})", TideAttention)
            Plan.Arrival.UNVERIFIED -> Commit(
                Plan.Item("college", due, Plan.State.UNVERIFIED), "College check-in", time, "Unverified", TideUnverified,
                detail = "No check-in, so arrival is unknown. Not a broken rule, and no penalty by itself.",
            )
        }
    }

    // ---- workout and study: due by bedtime, counted by the sensors and the timer ----
    val deadline = Night.millis(Rules.deadline(c, day))
    val judged = day.isAfter(Store.installDay(c))
    val wDone = Workout.done(c, day)
    out += when {
        wDone -> Commit(Plan.Item("workout", deadline, Plan.State.DONE), "Workout", "Due ${dayTime(deadline, now)}", "Done", TideDone, detail = "So far: ${Workout.summary(c, day)}")
        WorkoutService.type != null -> Commit(
            Plan.Item("workout", deadline, Plan.State.RUNNING), "Workout", "Due ${dayTime(deadline, now)}",
            "Counting now", TideAccent, detail = "So far: ${Workout.summary(c, day)}", action = Act.WORKOUT,
        )
        nowMs >= deadline -> Commit(
            Plan.Item("workout", deadline, Plan.State.MISSED), "Workout", "Due ${dayTime(deadline, now)}",
            if (judged) "Not done" else "Not done (first day isn't judged)", if (judged) TideBad else TideDim, detail = "So far: ${Workout.summary(c, day)}",
        )
        else -> Commit(
            Plan.Item("workout", deadline, Plan.State.DUE), "Workout", "Due ${dayTime(deadline, now)}",
            "in ${Plan.inText(deadline - nowMs)}", TideAccent, detail = "So far: ${Workout.summary(c, day)}", action = Act.WORKOUT,
        )
    }
    if (Rules.isStudyDay(c, day)) {
        out += when {
            Study.active(c) -> Commit(
                Plan.Item("study", deadline, Plan.State.RUNNING), "Study", "Due ${dayTime(deadline, now)}",
                "Session until ${Night.fmtTime(Study.until(c))}", TideAccent, detail = "So far: ${Study.summary(c, day)}", action = Act.STUDY,
            )
            Study.done(c, day) -> Commit(Plan.Item("study", deadline, Plan.State.DONE), "Study", "Due ${dayTime(deadline, now)}", "Done", TideDone, detail = "So far: ${Study.summary(c, day)}")
            nowMs >= deadline -> Commit(
                Plan.Item("study", deadline, Plan.State.MISSED), "Study", "Due ${dayTime(deadline, now)}",
                if (judged) "Not done" else "Not done (first day isn't judged)", if (judged) TideBad else TideDim, detail = "So far: ${Study.summary(c, day)}",
            )
            else -> Commit(
                Plan.Item("study", deadline, Plan.State.DUE), "Study", "Due ${dayTime(deadline, now)}",
                "in ${Plan.inText(deadline - nowMs)}", TideAccent, detail = "So far: ${Study.summary(c, day)}", action = Act.STUDY,
            )
        }
    }

    // ---- the night cutoff ----
    if (!night) Scheduler.nextNightStart(c, now)?.let { t ->
        val ms = Night.millis(t)
        out += Commit(
            Plan.Item("cutoff", ms, Plan.State.UPCOMING), "Night cutoff", "Starts ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", TideAccent, detail = "Locked apps close until your morning check.",
        )
    }
    return out
}

@Composable
fun TodayScreen(resume: Int, bottom: Dp, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker()
    resume.hashCode()
    Sync.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val now = Night.now()
    val night = Night.isNight(c)
    val guardOn = guardEnabled(c)
    // Setup state only changes in system settings, so read it once per resume rather than on every
    // one-second tick (it is several system calls; on slow phones that stalls dragging along the dock).
    val pending = remember(resume) { setupChecks(c) }.filter { !it.done && !(it.optional && it.id == SetupId.CALLS) }
    val (lead, rest) = Plan.order(commitments(c, now, night)) { it.item }

    var busy by remember { mutableStateOf(false) }
    val askLoc = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { v++ }
    val act: (Act) -> Unit = { a ->
        when (a) {
            Act.WAKE_CHECK -> c.startActivity(Intent(c, WakeCheckActivity::class.java))
            Act.WORKOUT -> open(Page.WORKOUT)
            Act.STUDY -> open(Page.STUDY)
            Act.CHECK_IN -> if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                askLoc.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else if (!busy) {
                busy = true
                College.locate(c) { loc ->
                    busy = false
                    val msg = if (loc == null) "Couldn't get your location. Turn on Location and try again." else College.checkIn(c, loc)
                    Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
                    v++
                }
            }
        }
    }
    val holiday: () -> Unit = { College.markHoliday(c, Clock.today()); v++ }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoColumns = maxWidth >= 840.dp
        val large = maxWidth >= 600.dp
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = bottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = if (twoColumns) 1120.dp else 640.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (twoColumns) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            NextCommitment(lead, night, large, busy, act, holiday)
                            AppTimeRow(night)
                            LaterCommitments(rest, act)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            TodayAttention(pending, guardOn, onOpenSetup, open)
                            StreakAndPartner(open)
                        }
                    }
                } else {
                    NextCommitment(lead, night, large, busy, act, holiday)
                    AppTimeRow(night)
                    TodayAttention(pending, guardOn, onOpenSetup, open)
                    LaterCommitments(rest, act)
                    StreakAndPartner(open)
                }
            }
        }
    }
}

/** The lead card: title, due time, state, one action. */
@Composable
private fun NextCommitment(lead: Commit?, night: Boolean, large: Boolean, busy: Boolean, act: (Act) -> Unit, holiday: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .tideHero(if (night) 0.28f else 0.40f)
            .padding(horizontal = if (large) 28.dp else 22.dp, vertical = if (large) 26.dp else 22.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "NEXT UP",
                Modifier.semantics { contentDescription = "Next up" },
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.8.sp),
                fontWeight = FontWeight.SemiBold,
                color = SpaceLabel,
            )
            if (lead == null) {
                Text("Nothing else due today", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
                Text("Everything that can be counted today is settled.", style = MaterialTheme.typography.bodyLarge, color = TideDim)
                return@Column
            }
            Text(
                lead.title,
                style = (if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineLarge)
                    .copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
                color = TideText,
            )
            Text(lead.time, style = MaterialTheme.typography.titleMedium, color = TideText)
            Spacer(Modifier.height(6.dp))
            TideChip(lead.state, lead.tone)
            if (lead.detail != null) {
                Spacer(Modifier.height(4.dp))
                Text(lead.detail, style = MaterialTheme.typography.bodyMedium, color = TideDim)
            }
        }
        if (lead?.action != null) {
            Spacer(Modifier.height(12.dp))
            val checking = busy && lead.action == Act.CHECK_IN
            TideButton(if (checking) "Checking where you are…" else lead.action.label, Modifier.fillMaxWidth(), enabled = !checking) { act(lead.action) }
            if (lead.action == Act.CHECK_IN) {
                TideButton("No college today", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { holiday() }
            }
        }
    }
}

/** One compact row: real app time left, from the limits and locks that are on right now. */
@Composable
private fun AppTimeRow(night: Boolean) {
    val c = LocalContext.current
    // Own ticker: the input rarely changes, so Compose would skip this row and freeze its countdowns.
    rememberTicker()
    Sync.version.intValue
    val now = Clock.ms()
    val limits = Limits.rows(c)
    val lines = mutableListOf<String>()
    var tone = TideDim
    when {
        Rules.sosActive(c) -> { lines += "Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - now)} left · reviewed later"; tone = TideAttention }
        Rules.extraActive(c) -> { lines += "Extra time · ${Night.fmtWait(Rules.extraUntil(c) - now)} left"; tone = TideDone }
        Night.passActive(c) -> { lines += "Quick pass · ${Night.fmtWait(Store.passUntil(c) - now)} left"; tone = TideAccent }
        Rules.unlockActive(c) -> { lines += "Bonus time · ${Night.fmtWait(Rules.unlockUntil(c) - now)} left"; tone = TideAccent }
    }
    for (r in limits.take(3)) {
        lines += if (r.leftSec > 0) "${r.label} · ${Plan.inText(r.leftSec * 1000L)} left today"
        else "${r.label} · used up · resets ${Limits.resetText()}"
    }
    if (limits.any { it.leftSec <= 0 }) lines += Limits.peekLine(c)
    Limits.pendingMore(c, Request.MORE_NIGHT)?.let { lines += "Waiting for approval: ${it.minutes} more min (night lock)" }
    limits.forEach { r -> Limits.pendingMore(c, r.pkg)?.let { lines += "Waiting for approval: ${it.minutes} more min for ${r.label}" } }
    if (night) {
        val pass = Night.passInfo(c)
        lines += "Night lock on · ${pass.used} of ${Night.MAX_PASSES} quick passes used"
    } else if (limits.isEmpty()) {
        lines += Scheduler.nextNightStart(c, Night.now())?.let { "No daily limits · locked apps close in ${Plan.inText(Night.millis(it) - now)}" }
            ?: "No daily limits right now"
    }
    TideGroup(null) {
        TideRow("App time", subtitle = lines.joinToString("\n"), subtitleColor = if (tone == TideDim) TideDim else tone)
    }
}

@Composable
private fun LaterCommitments(rest: List<Commit>, act: (Act) -> Unit) {
    if (rest.isEmpty()) return
    TideGroup("Later") {
        rest.forEachIndexed { i, cm ->
            if (i > 0) TideDivider()
            val a = cm.action
            TideRow(
                cm.title,
                subtitle = "${cm.time} · ${cm.state}",
                subtitleColor = if (cm.item.state.settled) cm.tone else TideDim,
                onClick = a?.let { { act(it) } },
                onClickLabel = a?.label,
            ) { if (a != null) TideChevron() }
        }
    }
}

/** Setup, partner decisions, penalties and broken rules: only when they need something. */
@Composable
private fun TodayAttention(pending: List<SetupCheck>, guardOn: Boolean, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    if (pending.isNotEmpty()) {
        val title = when {
            !guardOn -> "⚠️ Lock guard is OFF, so apps won't lock."
            pending.all { it.optional } -> "Optional setup left"
            else -> "Setup needs attention"
        }
        TideBanner(
            title,
            "${pending.size} step${if (pending.size == 1) "" else "s"} left: " +
                pending.joinToString(", ") { it.short + if (it.optional) " (optional)" else "" },
            action = "Open Setup",
            tint = if (!guardOn) TideBad else TideAttention,
            onClick = onOpenSetup,
        )
    }
    Account.version.intValue
    if (Account.hasHeld(c)) {
        TideBanner(
            "Restored routines are off",
            "Alarms, bedtime cutoff and locks from your backup wait until you turn them on.",
            action = "Review", tint = TideAttention,
        ) { open(Page.ACCOUNT) }
    }
    val paired = Link.paired(c)
    val todo = Sync.todoCount(c)
    if (!paired) {
        TideBanner("Link with your partner", "Share a code once. Then you see each other's day and review each other's requests.", action = "Set up the link") { open(Page.LINK) }
    } else if (todo > 0) {
        TideBanner(
            "${Roles.PARTNER} needs a review",
            "$todo thing${if (todo == 1) "" else "s"} to decide: requests, appeals or penalties to pick.",
            action = "Review",
        ) { open(Page.PARTNER) }
    }
    val waiting = Penalties.waiting(c)
    val myOpen = Rules.breaks(c).filter { it.status == BStatus.OPEN || it.status == BStatus.DENIED }
    if (waiting.isNotEmpty()) {
        TideBanner(
            "Penalty picked from your list",
            waiting.joinToString(" + ") { it.option.label } + ". Accept it, or it starts by itself in an hour.",
            tint = TideBad, action = "See it",
        ) { open(Page.ME) }
    } else if (myOpen.isNotEmpty()) {
        TideBanner(
            "${myOpen.size} rule${if (myOpen.size == 1) "" else "s"} broken",
            myOpen.joinToString(", ") { it.rule.title.lowercase() } + ". You can appeal with a reason.",
            tint = TideBad, action = "See it",
        ) { open(Page.ME) }
    }
}

@Composable
private fun StreakAndPartner(open: (Page) -> Unit) {
    val c = LocalContext.current
    rememberTicker(10_000)
    Sync.version.intValue
    val streak = Rules.streak(c)
    val active = Penalties.active(c)
    TideGroup(null) {
        TideRow(
            "Streak",
            subtitle = "$streak day${if (streak == 1) "" else "s"} in a row" +
                (if (Rules.inPractice(c) && Link.paired(c)) " · practice week" else "") +
                (if (active.isNotEmpty()) " · ${active.size} penalt${if (active.size == 1) "y" else "ies"} on" else ""),
            onClick = { open(Page.ME) },
            onClickLabel = "Open my rules and requests",
        ) { TideChevron() }
        val partner = Sync.partner(c)
        if (Link.paired(c) && partner == null) {
            // Linked, nothing heard yet: Partner stays one tap from Today.
            TideDivider()
            TideRow(
                "Partner",
                subtitle = "Linked · waiting for their first update",
                onClick = { open(Page.PARTNER) },
                onClickLabel = "Open partner reviews",
            ) { TideChevron() }
        }
        if (Link.paired(c) && partner != null) {
            TideDivider()
            val l = partner.live
            val bits = buildList {
                if (l.wake.isNotEmpty()) add("Wake: ${l.wake}")
                if (l.college.isNotEmpty()) add("College: ${l.college}")
                add(if (l.workoutDone) "Workout done" else "Workout open")
                add(if (l.studyDone) "Study done" else "Study ${l.studyMin} min")
            }
            TideRow(
                "Partner · ${partner.streak}-day streak" + if (!partner.guardOn) " · guard off" else "",
                subtitle = bits.joinToString(" · ") + "\nUpdated ${ago(partner.ts)}",
                onClick = { open(Page.PARTNER) },
                onClickLabel = "Open partner reviews",
            ) { TideChevron() }
        }
    }
}

/** Kept for the earlier Today in MainActivity.kt, which is no longer shown. */
@Composable
fun TodayStage2(open: (Page) -> Unit) {
    TodayAttention(emptyList(), true, {}, open)
    StreakAndPartner(open)
}
