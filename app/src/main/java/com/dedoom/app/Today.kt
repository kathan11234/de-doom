package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sign

// ============================== Home ==============================
// Under the header (date and Guard status): anything that needs attention, then the Your Day card
// (one pinned next routine with its time and Start action, and a Later strip that swipes sideways, so
// the card never grows), then My Tasks as one private ticket with the next one, in sage, peeking out behind it.
// Everything shown is read from what the app already records; nothing is guessed. Completion is
// automatic where the app can see it (steps for the wake check, sensors for the workout, the study
// timer). College arrival can't be seen without tracking, so it is a tap to check in (one location
// fix, no live location): 10 minutes from the start time, then "Unverified" (no penalty by itself).
// App time is not shown here (see Activity). Tasks never touch partner data or routines.

/** The one action a commitment can offer: [short] on the button, [label] for TalkBack. */
private enum class Act(val short: String, val label: String) {
    WAKE_CHECK("Start", "Do my wake check"),
    CHECK_IN("Check in", "I'm at college: check in"),
    WORKOUT("Start", "Start workout"),
    STUDY("Start", "Start focus"),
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
    /** How long it takes, where that is known ("45 min"). */
    val dur: String? = null,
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
                detail = "You have 10 minutes to check in.", action = Act.CHECK_IN,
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
        val goal = "${Study.goalMin(c)} min"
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
                "in ${Plan.inText(deadline - nowMs)}", TideAccent, detail = "So far: ${Study.summary(c, day)}", action = Act.STUDY, dur = goal,
            )
        }
    }

    // ---- the night lock ----
    if (!night) Scheduler.nextNightStart(c, now)?.let { t ->
        val ms = Night.millis(t)
        out += Commit(
            Plan.Item("cutoff", ms, Plan.State.UPCOMING), "Night Lock", "Starts ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", TideAccent, detail = "Locked apps close until your morning check.",
        )
    }
    return out
}

/** The Home tab. The header above it (date and Guard status) belongs to the app shell. */
@Composable
fun HomeScreen(
    resume: Int,
    bottom: Dp,
    onOpenSetup: () -> Unit,
    open: (Page) -> Unit,
    onAddTask: (LocalDate) -> Unit = {},
) {
    val c = LocalContext.current
    rememberTicker()
    resume.hashCode()
    Sync.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val now = Night.now()
    val night = Night.isNight(c)
    // Setup state only changes in system settings, so read it once per resume rather than on every
    // one-second tick (it is several system calls; on slow phones that stalls dragging along the dock).
    val guardOn = remember(resume) { guardEnabled(c) }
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

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 6.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        TodayAttention(pending, guardOn, onOpenSetup, open)
        YourDay(lead, rest, now, busy, act, holiday)
        MyTasks(onAddTask)
    }
}

// ============================== Your day ==============================

/** Small uppercase label inside a card; TalkBack reads the words, not the capitals. */
@Composable
private fun Kicker(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier.semantics { heading(); contentDescription = text },
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
        fontWeight = FontWeight.SemiBold,
        color = Pal.label,
    )
}

/**
 * One pinned next routine (title, time and duration or state, and its one action), then Later: one
 * horizontal strip of tiles with the next tile's edge peeking in. The card's height never depends on
 * how many routines there are.
 */
@Composable
private fun YourDay(lead: Commit?, rest: List<Commit>, now: LocalDateTime, busy: Boolean, act: (Act) -> Unit, holiday: () -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(top = 20.dp, bottom = 20.dp)) {
        Text(
            "Your day",
            Modifier.padding(horizontal = 22.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = TideText,
        )
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val running = lead != null && (lead.item.state == Plan.State.CHECK_IN || lead.item.state == Plan.State.RUNNING)
                Kicker(if (lead == null) "Today" else if (running) "Now" else "Next up")
                Text(
                    lead?.title ?: "All settled",
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, letterSpacing = (-0.3).sp),
                    fontWeight = FontWeight.Bold,
                    color = TideText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (lead == null) "Nothing else is due today." else listOf(lead.time, lead.dur ?: lead.state).joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (lead != null && lead.tone != TideAccent) lead.tone else TideDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val a = lead?.action
            if (a != null) {
                val checking = busy && a == Act.CHECK_IN
                LensButton(
                    if (checking) "Checking…" else a.short,
                    bed = LensBed.CARD,
                    enabled = !checking,
                    onClickLabel = a.label,
                ) { act(a) }
            }
        }
        if (lead?.action == Act.CHECK_IN) {
            TideButton("No college today", Modifier.padding(start = 6.dp), style = TideButtonStyle.QUIET) { holiday() }
        }
        HorizontalDivider(Modifier.padding(horizontal = 22.dp, vertical = 16.dp), thickness = Dp.Hairline, color = TideHairline)
        Kicker("Later", Modifier.padding(horizontal = 22.dp))
        Spacer(Modifier.height(10.dp))
        LaterStrip(rest, now, act)
    }
}

/** Later: one row of tiles that swipes sideways; about two fit, the next one's edge shows. */
@Composable
private fun LaterStrip(rest: List<Commit>, now: LocalDateTime, act: (Act) -> Unit) {
    val tileH = 84.dp
    if (rest.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(tileH).padding(horizontal = 22.dp), contentAlignment = Alignment.CenterStart) {
            Text("Nothing else later today.", style = MaterialTheme.typography.bodyLarge, color = TideDim)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 12.dp
        val tileW = ((maxWidth - 22.dp - gap * 2) / 2.25f).coerceIn(120.dp, 220.dp)
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            items(rest, key = { it.item.id }) { cm ->
                val a = cm.action
                val line = if (cm.item.state.settled) cm.state else dayTime(cm.item.dueMs, now)
                Column(
                    Modifier
                        .width(tileW)
                        .height(tileH)
                        .liquidGlass(RoundedCornerShape(20.dp))
                        .then(
                            if (a != null) Modifier.clickable(onClickLabel = a.label, role = Role.Button) { act(a) }
                            else Modifier.semantics(mergeDescendants = true) {}
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Text(cm.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TideText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (cm.item.state.settled && cm.tone != TideAccent) cm.tone else TideDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ============================== header pieces ==============================

/** Top right on every screen: opens the partner's page when linked, the linking flow when not. */
@Composable
fun PartnerButton(open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    val paired = Link.paired(c)
    // The 48 dp box keeps the layout; the glass itself is the button (its touch area is widened to 48 dp),
    // so nothing clips the glass's soft shadow.
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .lensGlass(CircleShape)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = if (paired) "Open partner" else "Link a partner") {
                    open(if (paired) Page.PARTNER else Page.LINK)
                }
                .padding(start = 14.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FrostIcon(Glyph.PEOPLE, size = 20.dp)
            Text("Partner", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = TideText, maxLines = 1)
        }
    }
}

/** "Guard on" / "Guard off" next to the date on Home. Opens Protect (or Setup when the guard is off). */
@Composable
fun GuardChip(on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = if (on) "Open Protect" else "Turn the guard on") { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .frostFace(CircleShape, if (on) FrostTone.ICE else FrostTone.BAD)
                .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FrostIcon(if (on) Glyph.SHIELD_PLAIN else Glyph.SHIELD, size = 20.dp, ink = if (on) Pal.text else Pal.bad)
            Text(if (on) "Guard on" else "Guard off", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = if (on) TideText else Pal.bad)
        }
    }
}

/** Setup, restored routines, partner decisions, penalties and broken rules: only when they need something. */
@Composable
private fun TodayAttention(pending: List<SetupCheck>, guardOn: Boolean, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    if (pending.isNotEmpty()) {
        val title = when {
            !guardOn -> "Lock guard is off, so apps won't lock"
            pending.all { it.optional } -> "Optional setup left"
            else -> "Setup needs attention"
        }
        TideBanner(
            title,
            "${pending.size} step${if (pending.size == 1) "" else "s"} left: " +
                pending.joinToString(", ") { it.short + if (it.optional) " (optional)" else "" },
            action = "Open setup",
            tint = if (!guardOn) TideBad else TideAttention,
            onClick = onOpenSetup,
        )
    }
    Account.version.intValue
    if (Account.hasHeld(c)) {
        TideBanner(
            "Restored routines are off",
            "Restored alarms, cutoff and locks stay off until you turn them on.",
            action = "Review", tint = TideAttention,
        ) { open(Page.ACCOUNT) }
    }
    val paired = Link.paired(c)
    val todo = Sync.todoCount(c)
    if (paired && todo > 0) {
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

// ============================== My Tasks ==============================

private val TicketH = 100.dp
private val TicketStub = 72.dp
private val TicketCorner = 22.dp
/** How far the next ticket's top-right corner shows above the front one. */
private val TicketPeek = 12.dp

/** Muted sage for the ticket waiting behind, top and bottom, in both looks. */
private fun sageColors(dark: Boolean) =
    if (dark) Color(0xFF6F7E5E) to Color(0xFF5A6849) else Color(0xFFC6D1B2) to Color(0xFFAEBC98)

/**
 * The next ticket's pose behind the front one ([p] = 0), straightening into the front's place as [p]
 * reaches 1. It tilts about a point 40 % along its top edge and is a little smaller, so only its
 * top-right corner shows (by [TicketPeek]); its left end, right edge and bottom stay behind the front.
 */
private fun GraphicsLayerScope.peekPose(p: Float) {
    val w = size.width.coerceAtLeast(1f)
    val tilt = Math.toDegrees(asin((TicketPeek.toPx() / (w * 0.6f)).coerceIn(0f, 0.2f).toDouble())).toFloat()
    transformOrigin = TransformOrigin(0.4f, 0f)
    rotationZ = lerp(-tilt, 0f, p)
    // A touch narrower and shorter, so the tilted right edge and the bottom stay behind the front one.
    scaleX = lerp(0.98f, 1f, p)
    scaleY = lerp(0.9f, 1f, p)
}

/**
 * The private checklist for today as one ticket: a perforated stub with the round completion control,
 * the title, an optional due time and how many are open. The next ticket waits behind it in muted sage,
 * tilted so only its top-right corner shows; a sideways swipe brings it forward and straightens it in
 * the same place. Completing one brings the next forward too. The stack never grows. Stored on this
 * phone only (PrivateTasks): never synced, backed up, logged or counted by the rules.
 */
@Composable
private fun MyTasks(onAdd: (LocalDate) -> Unit) {
    val c = LocalContext.current
    PrivateTasks.version.intValue
    val today = PrivateTasks.appDay()
    val book = PrivateTasks.book(c)
    val open = book.open(today)
    var frontId by rememberSaveable { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<TaskUndo?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var yesterday by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(undo) { if (undo != null) { delay(8_000); undo = null } }
    val left = book.leftFrom(today)
    val fi = open.indexOfFirst { it.id == frontId }.let { if (it < 0) 0 else it }
    val cur = open.getOrNull(fi)
    val next = if (open.size > 1) open[(fi + 1) % open.size] else null
    val after = if (open.size > 2) open[(fi + 2) % open.size] else null

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("My Tasks", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = TideText)
            Row(
                Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "Private: only on this phone" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FrostIcon(Glyph.LOCK, size = 16.dp, ink = TideDim)
                Text("Private", style = MaterialTheme.typography.bodyMedium, color = TideDim)
            }
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Row(
                    Modifier
                        .lensGlass(CircleShape)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = "Add a task") { onAdd(today) }
                        .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FrostIcon(Glyph.PLUS, size = 16.dp)
                    Text("Add", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = TideText)
                }
            }
        }
        TicketStack(
            cur, next, after, open.size,
            onComplete = { t ->
                val nextId = next?.id
                val r = PrivateTasks.change(c) { it.toggle(t.id, Clock.ms()) }
                if (r is TaskBook.Result.Ok) { undo = r.undo; frontId = nextId }
            },
            onAdvance = { frontId = next?.id },
            onEdit = { editing = it.id },
        )
        undo?.let { u ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(u.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = TideDim)
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo: ${u.message}") {
                    PrivateTasks.change(c) { it.undo(u) }
                    frontId = u.id
                    undo = null
                }
            }
        }
        if (left.isNotEmpty()) {
            TideButton(
                "${left.size} left from yesterday",
                style = TideButtonStyle.QUIET,
                onClickLabel = "Show tasks left from yesterday",
            ) { yesterday = true }
        }
        if (PrivateTasks.unavailable) {
            Text(
                "Tasks can't be saved on this phone right now. Changes last until the app closes.",
                Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TideAttention,
            )
        }
    }

    editing?.let { id ->
        TaskSheet(id, today) { msg ->
            editing = null
            val u = TaskUndoBus.last
            TaskUndoBus.last = null
            // The Undo row already says what happened, so only plain saves get a toast.
            if (u != null) undo = u else if (msg != null && msg != "Task deleted.") Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
    }
    if (yesterday) YesterdaySheet(onMoved = { undo = it }, onClose = { yesterday = false })
}

/** The front ticket, the next one waiting behind it in sage, and the one after that fading in while the next comes forward. */
@Composable
private fun TicketStack(
    cur: PrivateTask?,
    next: PrivateTask?,
    after: PrivateTask?,
    count: Int,
    onComplete: (PrivateTask) -> Unit,
    onAdvance: () -> Unit,
    onEdit: (PrivateTask) -> Unit,
) {
    val reduce = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val promote = remember { Animatable(0f) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        if (cur == null) {
            EmptyTicket()
            return@BoxWithConstraints
        }
        // Brings the next ticket forward: the front one slides away, the next straightens into its place.
        val advance: (dir: Float, then: () -> Unit) -> Unit = { dir, then ->
            scope.launch {
                if (!reduce) coroutineScope {
                    launch { drag.animateTo(dir * widthPx * 1.15f, tween(230)) }
                    launch { promote.animateTo(1f, tween(270)) }
                }
                then()
                drag.snapTo(0f)
                promote.snapTo(0f)
            }
        }
        if (after != null) {
            Ticket(
                after, count, null, null,
                Modifier.clearAndSetSemantics {}.graphicsLayer {
                    alpha = promote.value
                    peekPose(0f)
                },
                sage = { 1f },
            )
        }
        if (next != null) {
            Ticket(
                next, count, null, null,
                Modifier.clearAndSetSemantics {}.graphicsLayer { peekPose(promote.value) },
                sage = { 1f - promote.value },
            )
        }
        Ticket(
            cur, count,
            onComplete = { if (next != null) advance(-1f) { onComplete(cur) } else onComplete(cur) },
            onEdit = { onEdit(cur) },
            modifier = Modifier
                .graphicsLayer {
                    translationX = drag.value
                    rotationZ = drag.value / widthPx * 6f
                    alpha = 1f - (abs(drag.value) / widthPx).coerceIn(0f, 1f) * 0.5f
                }
                .semantics {
                    if (count > 1) customActions = listOf(CustomAccessibilityAction("Next task") { advance(-1f, onAdvance); true })
                }
                .pointerInput(cur.id, count) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (count > 1 && abs(drag.value) > widthPx * 0.25f) advance(sign(drag.value), onAdvance)
                            else scope.launch { drag.animateTo(0f, spring()) }
                        },
                        onDragCancel = { scope.launch { drag.animateTo(0f, spring()) } },
                    ) { change, dx ->
                        change.consume()
                        scope.launch { drag.snapTo(drag.value + dx) }
                    }
                },
        )
    }
}

/**
 * One ticket in the lens finish: translucent cream glass (smoked glass in the dark look) with the
 * perforated stub. Without [onComplete] and [onEdit] it is a picture only (the ones behind the front).
 * [sage] (read while drawing) washes it in muted sage and hides its words: 1 while it waits behind.
 */
@Composable
private fun Ticket(
    t: PrivateTask,
    count: Int,
    onComplete: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    modifier: Modifier = Modifier,
    sage: () -> Float = { 0f },
) {
    val shape = remember { TicketShape(TicketStub, TicketCorner) }
    val dark = Look.dark.value
    val perforation = Pal.text.copy(alpha = 0.22f)
    val (sageTop, sageBottom) = sageColors(dark)
    Box(
        modifier
            .fillMaxWidth()
            .height(TicketH)
            .lensGlass(shape, LensBed.WALL, tint = ticketTint(dark), corner = TicketCorner)
            .drawWithCache {
                val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
                val sageBrush = Brush.verticalGradient(listOf(sageTop, sageBottom))
                val x = TicketStub.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
                onDrawBehind {
                    val k = sage().coerceIn(0f, 1f)
                    if (k < 1f) drawLine(
                        perforation, Offset(x, 12.dp.toPx()), Offset(x, size.height - 12.dp.toPx()), 1.2.dp.toPx(),
                        pathEffect = dash, alpha = 1f - k,
                    )
                    if (k > 0f) {
                        drawPath(path, sageBrush, alpha = 0.95f * k)
                        drawLensEdges(path, dark, 0.8f, alpha = k)
                    }
                }
            },
    ) {
        Row(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - sage().coerceIn(0f, 1f) }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(TicketStub).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .then(
                            if (onComplete != null) Modifier.clickable(role = Role.Checkbox, onClickLabel = "Complete") { onComplete() }
                                .semantics { contentDescription = "Complete ${t.title}" }
                            else Modifier
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(28.dp).border(1.8.dp, Pal.text.copy(alpha = 0.85f), CircleShape))
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(if (onEdit != null) Modifier.clickable(onClickLabel = "Edit task", role = Role.Button) { onEdit() } else Modifier)
                    .padding(start = 16.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        t.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = TideText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("$count open", style = MaterialTheme.typography.labelLarge, color = TideDim, maxLines = 1)
                }
                when {
                    t.due >= 0 -> Text("Due ${Night.fmtMin(t.due)}", style = MaterialTheme.typography.bodyMedium, color = TideDim)
                    t.note.isNotBlank() -> Text(t.note, style = MaterialTheme.typography.bodyMedium, color = TideDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Cream over the light glass, smoke over the dark glass. */
private fun ticketTint(dark: Boolean) =
    if (dark) Color(0xFF0B0908).copy(alpha = 0.22f) else Color(0xFFFFF0DA).copy(alpha = 0.24f)

/** No open tasks today. */
@Composable
private fun EmptyTicket() {
    val shape = remember { TicketShape(TicketStub, TicketCorner) }
    val perforation = Pal.text.copy(alpha = 0.18f)
    Row(
        Modifier
            .fillMaxWidth()
            .height(TicketH)
            .lensGlass(shape, LensBed.WALL, tint = ticketTint(Look.dark.value), corner = TicketCorner)
            .drawBehind {
                val x = TicketStub.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
                drawLine(perforation, Offset(x, 12.dp.toPx()), Offset(x, size.height - 12.dp.toPx()), 1.2.dp.toPx(), pathEffect = dash)
            }
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(TicketStub), contentAlignment = Alignment.Center) {
            FrostGlyph(Glyph.CHECK, tone = FrostTone.DONE, size = 34.dp, circle = true)
        }
        Text(
            "All caught up.",
            Modifier.padding(start = 16.dp, end = 18.dp).widthIn(min = 0.dp),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp),
            fontWeight = FontWeight.SemiBold,
            color = TideText,
        )
    }
}
