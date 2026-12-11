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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/**
 * Today: a date strip (large month, small year, swipeable day tiles, frosted month arrows, a way back
 * to today), then on today the routine as a glossy vertical timeline led by one clear next action,
 * App time and the warnings, then the private My Tasks checklist for the chosen day.
 *
 * [viewDay] is the date chosen on the strip (null = follow the current app day, which rolls over at
 * 5 am like every routine). Browsing another date only reads private tasks: routines are shown, and can
 * be acted on, for today only, so looking at a date never starts or changes anything.
 */
@Composable
fun TodayScreen(
    resume: Int,
    bottom: Dp,
    onOpenSetup: () -> Unit,
    open: (Page) -> Unit,
    viewDay: LocalDate? = null,
    onViewDay: (LocalDate?) -> Unit = {},
    onAddTask: (LocalDate) -> Unit = {},
) {
    val c = LocalContext.current
    rememberTicker()
    resume.hashCode()
    Sync.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val appDay = PrivateTasks.appDay()
    val selected = viewDay ?: appDay
    val live = selected == appDay
    // A chosen date that has become today (the 5 am rollover) is simply today again.
    LaunchedEffect(viewDay, appDay) { if (viewDay != null && viewDay == appDay) onViewDay(null) }
    val pick: (LocalDate) -> Unit = { d -> onViewDay(if (d == appDay) null else d) }
    val now = Night.now()
    val night = Night.isNight(c)
    val guardOn = guardEnabled(c)
    // Setup state only changes in system settings, so read it once per resume rather than on every
    // one-second tick (it is several system calls; on slow phones that stalls dragging along the dock).
    val pending = remember(resume) { setupChecks(c) }.filter { !it.done && !(it.optional && it.id == SetupId.CALLS) }
    val (lead, rest) = if (live) Plan.order(commitments(c, now, night)) { it.item } else null to emptyList()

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
                .padding(top = 0.dp, bottom = bottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = if (twoColumns) 1120.dp else 640.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (twoColumns) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            DateStrip(selected, appDay, pick)
                            if (live) {
                                RoutineTimeline(lead, rest, night, large, busy, act, holiday)
                                AppTimeRow(night)
                            } else BrowsingNote(selected)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            TodayAttention(pending, guardOn, onOpenSetup, open)
                            MyTasks(selected, appDay, onAddTask)
                            if (live) StreakAndPartner(open)
                        }
                    }
                } else {
                    DateStrip(selected, appDay, pick)
                    if (live) {
                        RoutineTimeline(lead, rest, night, large, busy, act, holiday)
                        AppTimeRow(night)
                    } else BrowsingNote(selected)
                    TodayAttention(pending, guardOn, onOpenSetup, open)
                    MyTasks(selected, appDay, onAddTask)
                    if (live) StreakAndPartner(open)
                }
            }
        }
    }
}

// ============================== date strip ==============================

private val monthFmt = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)
private val weekdayFmt = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
/** Days reachable on each side of today (two years). */
private const val STRIP_DAYS = 730L

@Composable
private fun DateStrip(selected: LocalDate, today: LocalDate, onPick: (LocalDate) -> Unit) {
    val c = LocalContext.current
    val ver = PrivateTasks.version.intValue
    val taskDays = remember(ver) { PrivateTasks.book(c).tasks.filter { !it.done }.mapTo(HashSet()) { it.day } }
    val first = today.minusDays(STRIP_DAYS)
    val last = today.plusDays(STRIP_DAYS)
    val count = (2 * STRIP_DAYS + 1).toInt()
    val index = (selected.toEpochDay() - first.toEpochDay()).toInt().coerceIn(0, count - 1)
    val clamp: (LocalDate) -> LocalDate = { d -> if (d.isBefore(first)) first else if (d.isAfter(last)) last else d }
    val reduce = rememberReducedMotion()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FrostArrowButton(FrostArrowDir.LEFT, "Previous month") { onPick(clamp(selected.minusMonths(1))) }
            Row(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) { heading(); contentDescription = "${selected.format(monthFmt)} ${selected.year}" },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    selected.format(monthFmt),
                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, shadow = SpaceTextShadow),
                    color = TideText,
                )
                Text(
                    "${selected.year}",
                    Modifier.padding(start = 6.dp, top = 3.dp),
                    style = MaterialTheme.typography.labelLarge.copy(shadow = SpaceTextShadow),
                    color = TideDim,
                )
            }
            FrostArrowButton(FrostArrowDir.RIGHT, "Next month") { onPick(clamp(selected.plusMonths(1))) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = 6.dp
            val tileW = ((maxWidth - gap * 6) / 7).coerceAtLeast(44.dp)
            val visible = ((maxWidth + gap) / (tileW + gap)).toInt().coerceAtLeast(1)
            val state = rememberLazyListState(initialFirstVisibleItemIndex = (index - visible / 2).coerceAtLeast(0))
            LaunchedEffect(index, visible) {
                val target = (index - visible / 2).coerceAtLeast(0)
                if (reduce) state.scrollToItem(target) else state.animateScrollToItem(target)
            }
            LazyRow(
                state = state,
                horizontalArrangement = Arrangement.spacedBy(gap),
                flingBehavior = rememberSnapFlingBehavior(state),
                modifier = Modifier.fillMaxWidth().selectableGroup(),
            ) {
                items(count, key = { it }) { i ->
                    val d = first.plusDays(i.toLong())
                    DateTile(d, d == selected, d == today, d.toEpochDay() in taskDays, tileW) { onPick(d) }
                }
            }
        }
        if (selected != today) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TideButton("Back to today", style = TideButtonStyle.QUIET, onClickLabel = "Show today") { onPick(today) }
            }
        }
    }
}

@Composable
private fun DateTile(d: LocalDate, selected: Boolean, today: Boolean, hasTasks: Boolean, width: Dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val ink = if (selected) FrostMintInk else TideText
    Column(
        Modifier
            .width(width)
            .heightIn(min = 60.dp)
            .frostFace(shape, if (selected) FrostTone.MINT else FrostTone.ICE)
            .then(if (today && !selected) Modifier.border(1.5.dp, TideMint.copy(alpha = 0.85f), shape) else Modifier)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = taskDayLong(d) + (if (today) ", today" else "") + (if (hasTasks) ", has open tasks" else "")
            }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(d.format(weekdayFmt), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, color = if (selected) Color(0xFF16453D) else TideDim)
        Text("${d.dayOfMonth}", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ink)
        Box(Modifier.size(4.dp).clip(CircleShape).background(if (!hasTasks) Color.Transparent else if (selected) FrostMintInk else TideMint))
    }
}

/** Shown instead of the routine while another date is chosen. */
@Composable
private fun BrowsingNote(day: LocalDate) {
    TideGroup(null) {
        TideRow(taskDayLong(day), subtitle = "Your routine shows on today. Go back to today to see it.")
    }
}

// ============================== routine timeline ==============================

private fun glyphFor(id: String) = when (id) {
    "wake", "wake_next" -> Glyph.SUN
    "leave" -> Glyph.LEAVE
    "college" -> Glyph.SCHOOL
    "workout" -> Glyph.BARBELL
    "study" -> Glyph.BOOK
    "cutoff" -> Glyph.MOON
    else -> Glyph.CLOCK
}

private fun toneFor(c: Commit) = when (c.tone) {
    TideDone -> FrostTone.DONE
    TideAttention -> FrostTone.WARN
    TideBad -> FrostTone.BAD
    TideUnverified, TideDim -> FrostTone.NEUTRAL
    else -> FrostTone.ICE
}

/** One stop on the timeline: a glossy bead on the rail at [beadY], the content to its right. */
@Composable
private fun TimelineStop(first: Boolean, last: Boolean, current: Boolean, beadY: Dp, content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val x = 10.dp.toPx()
                val y = beadY.toPx()
                val rail = Color(0x8C8EB5C8)
                val top = if (first) y else 0f
                val bottom = if (last) y else size.height
                if (bottom > top) drawLine(rail, Offset(x, top), Offset(x, bottom), 1.5.dp.toPx())
                val r = if (current) 6.dp.toPx() else 4.5.dp.toPx()
                val c = Offset(x, y)
                drawCircle(Color.Black.copy(alpha = 0.45f), r, c + Offset(0f, 1.5.dp.toPx()))
                if (current) drawCircle(TideMint.copy(alpha = 0.25f), r * 2.1f, c)
                drawCircle(
                    Brush.radialGradient(
                        if (current) listOf(Color(0xFFE0FFF4), Color(0xFF82F0CB), Color(0xFF3EAF94))
                        else listOf(Color(0xFFC8EAFF), Color(0xFF6C9BBF), Color(0xFF2E4C64)),
                        center = c + Offset(-r * 0.35f, -r * 0.55f), radius = r * 1.6f,
                    ),
                    r, c,
                )
                drawCircle(if (current) Color(0xFFCDFBEB) else Color(0x92C8EAFF), r, c, style = Stroke(1.dp.toPx()))
            }
            .padding(start = 28.dp),
    ) { Box(Modifier.weight(1f)) { content() } }
}

/** The routine as a glossy vertical timeline: the lead commitment with its one action, later ones under it. */
@Composable
private fun RoutineTimeline(lead: Commit?, rest: List<Commit>, night: Boolean, large: Boolean, busy: Boolean, act: (Act) -> Unit, holiday: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .tideHero(if (night) 0.28f else 0.40f)
            .padding(start = 14.dp, end = if (large) 26.dp else 18.dp, top = if (large) 22.dp else 18.dp, bottom = 8.dp),
    ) {
        TimelineStop(first = true, last = rest.isEmpty(), current = lead != null, beadY = 9.dp) {
            Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val running = lead != null && (lead.item.state == Plan.State.CHECK_IN || lead.item.state == Plan.State.RUNNING)
                    val kicker = if (lead == null) "Today" else if (running) "Now" else "Next up"
                    Text(
                        kicker.uppercase(),
                        Modifier.semantics { contentDescription = kicker },
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.6.sp),
                        fontWeight = FontWeight.Bold,
                        color = TideMint,
                    )
                    if (lead == null) {
                        Text("Nothing else due today", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TideText)
                        Text("Today is all settled.", style = MaterialTheme.typography.bodyLarge, color = TideDim)
                        return@Column
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FrostGlyph(glyphFor(lead.item.id), tone = toneFor(lead), size = 34.dp)
                        Text(
                            lead.title,
                            Modifier.weight(1f, fill = false),
                            style = (if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium)
                                .copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
                            color = TideText,
                        )
                    }
                    Text(lead.time, style = MaterialTheme.typography.titleMedium, color = TideText)
                    Spacer(Modifier.height(4.dp))
                    TideChip(lead.state, lead.tone)
                    if (lead.detail != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(lead.detail, style = MaterialTheme.typography.bodyMedium, color = TideDim)
                    }
                }
                if (lead?.action != null) {
                    Spacer(Modifier.height(10.dp))
                    val checking = busy && lead.action == Act.CHECK_IN
                    TideButton(if (checking) "Checking where you are…" else lead.action.label, Modifier.fillMaxWidth(), enabled = !checking) { act(lead.action) }
                    if (lead.action == Act.CHECK_IN) {
                        TideButton("No college today", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { holiday() }
                    }
                }
            }
        }
        if (rest.isNotEmpty()) {
            Text(
                "LATER",
                Modifier.padding(start = 28.dp, bottom = 2.dp).semantics { heading(); contentDescription = "Later" },
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp),
                fontWeight = FontWeight.SemiBold,
                color = SpaceLabel,
            )
        }
        rest.forEachIndexed { i, cm ->
            TimelineStop(first = false, last = i == rest.lastIndex, current = false, beadY = 28.dp) {
                val a = cm.action
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .then(
                            if (a != null) Modifier.clickable(onClickLabel = a.label, role = Role.Button) { act(a) }
                            else Modifier.semantics(mergeDescendants = true) {}
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FrostGlyph(glyphFor(cm.item.id), tone = toneFor(cm), size = 28.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(cm.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = TideText)
                        Text(
                            "${cm.time} · ${cm.state}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cm.item.state.settled) cm.tone else TideDim,
                        )
                    }
                    if (a != null) TideChevron()
                }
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
    // A plain read-only summary: no card, no chevron, nothing to tap.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text("App time", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = TideText)
        Text(
            lines.joinToString("\n"),
            style = MaterialTheme.typography.bodyMedium,
            color = if (tone == TideDim) TideDim else tone,
        )
    }
}

/**
 * Top-right of Today: the linked partner's name ("Partner" when the name isn't known yet) or
 * "Link partner". Opens the existing Partner page or the linking flow. Shows nothing private.
 */
@Composable
fun PartnerChip(open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    val paired = Link.paired(c)
    val name = if (!paired) "" else Db.partnerNick(c).ifBlank {
        Sync.partner(c)?.from?.name?.takeIf { it.isNotBlank() && it != "Me" } ?: ""
    }
    val label = when {
        !paired -> "Link partner"
        name.isBlank() -> "Partner"
        else -> name
    }
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(max = 180.dp)
            .clip(shape)
            .clickable(
                role = Role.Button,
                onClickLabel = if (paired) "Open partner" else "Link a partner",
            ) { open(if (paired) Page.PARTNER else Page.LINK) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .frostFace(shape, FrostTone.ICE)
                .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FrostIcon(if (paired) Glyph.PERSON else Glyph.LINK, size = 18.dp)
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = TideText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
            "Restored alarms, cutoff and locks stay off until you turn them on.",
            action = "Review", tint = TideAttention,
        ) { open(Page.ACCOUNT) }
    }
    val paired = Link.paired(c)
    val todo = Sync.todoCount(c)
    // Linking lives on the Partner chip at the top of Today; only reviews need a banner here.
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

// ============================== My Tasks ==============================

/**
 * The private checklist for [day]: a frosted ring with done / left counts for that day only, open tasks
 * first, completed ones behind a toggle, Undo after each tick, and the title opens the editor. Stored on
 * this phone only (PrivateTasks); never synced, backed up, logged or counted by the rules.
 */
@Composable
private fun MyTasks(day: LocalDate, today: LocalDate, onAdd: (LocalDate) -> Unit) {
    val c = LocalContext.current
    PrivateTasks.version.intValue
    val book = PrivateTasks.book(c)
    val openTasks = book.open(day)
    val doneTasks = book.completed(day)
    val total = openTasks.size + doneTasks.size
    var showDone by rememberSaveable(day) { mutableStateOf(false) }
    var undo by remember { mutableStateOf<TaskUndo?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var yesterday by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(day) { undo = null }
    LaunchedEffect(undo) { if (undo != null) { delay(8_000); undo = null } }
    val left = if (day == today) book.leftFrom(today) else emptyList()
    val toggle: (PrivateTask) -> Unit = { t ->
        val r = PrivateTasks.change(c) { it.toggle(t.id, Clock.ms()) }
        if (r is TaskBook.Result.Ok) undo = r.undo
    }

    Column(
        Modifier
            .fillMaxWidth()
            .tideHero(0.30f)
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "My Tasks",
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = TideText,
            )
            FrostBadge("Only you", FrostTone.NEUTRAL, glyph = Glyph.LOCK)
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FrostRing(
                if (total == 0) 0f else doneTasks.size / total.toFloat(),
                Modifier.semantics(mergeDescendants = true) { contentDescription = "${doneTasks.size} of $total done" },
            ) {
                Text(if (total > 0) "${doneTasks.size}/$total" else "–", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = TideText)
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("${doneTasks.size} done", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TideText)
                Text("${openTasks.size} left · ${relDay(day, today)}", style = MaterialTheme.typography.bodyMedium, color = TideDim)
            }
            TideButton("+ Add task", style = TideButtonStyle.SECONDARY, onClickLabel = "Add a task for ${relDay(day, today)}") { onAdd(day) }
        }
        if (total == 0) {
            Text(
                if (day == today) "No tasks for today." else "No tasks for ${taskDayText(day)}.",
                Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TideDim,
            )
        }
        openTasks.forEach { t -> TaskRow(t, { toggle(t) }) { editing = t.id } }
        undo?.let { u ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(u.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = TideDim)
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo: ${u.message}") {
                    PrivateTasks.change(c) { it.undo(u) }
                    undo = null
                }
            }
        }
        if (doneTasks.isNotEmpty()) {
            TaskTail(if (showDone) "Hide ${doneTasks.size} completed" else "Show ${doneTasks.size} completed", if (showDone) FrostArrowDir.UP else FrostArrowDir.DOWN, expanded = showDone) { showDone = !showDone }
            if (showDone) doneTasks.forEach { t -> TaskRow(t, { toggle(t) }) { editing = t.id } }
        }
        if (left.isNotEmpty()) {
            TaskTail("${left.size} left from yesterday", FrostArrowDir.RIGHT) { yesterday = true }
        }
        if (PrivateTasks.unavailable) {
            Text(
                "Tasks can't be saved on this phone right now. Changes last until the app closes.",
                Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = TideAttention,
            )
        }
    }

    editing?.let { id ->
        TaskSheet(id, day) { msg ->
            editing = null
            val u = TaskUndoBus.last
            TaskUndoBus.last = null
            // The Undo row already says what happened, so only plain saves get a toast.
            if (u != null) undo = u else if (msg != null && msg != "Task deleted.") Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
        }
    }
    if (yesterday) YesterdaySheet(onMoved = { undo = it }, onClose = { yesterday = false })
}

@Composable
private fun TaskRow(t: PrivateTask, onToggle: () -> Unit, onEdit: () -> Unit) {
    HorizontalDivider(thickness = Dp.Hairline, color = TideHairline)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(48.dp)
                .toggleable(value = t.done, role = Role.Checkbox, onValueChange = { onToggle() })
                .semantics { contentDescription = t.title },
            contentAlignment = Alignment.Center,
        ) { FrostCheck(t.done) }
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clickable(onClickLabel = "Edit task", role = Role.Button, onClick = onEdit)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                t.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (t.done) TideDim else TideText,
                textDecoration = if (t.done) TextDecoration.LineThrough else null,
            )
            if (t.note.isNotBlank()) {
                Text(t.note, style = MaterialTheme.typography.bodyMedium, color = TideDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TaskTail(text: String, arrow: FrostArrowDir, expanded: Boolean? = null, onClick: () -> Unit) {
    HorizontalDivider(thickness = Dp.Hairline, color = TideHairline)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (expanded != null) Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" } else Modifier)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = TideAccent)
        FrostArrow(arrow, size = 18.dp)
    }
}
