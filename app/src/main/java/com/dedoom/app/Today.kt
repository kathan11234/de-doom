package com.dedoom.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import android.Manifest
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Job
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.CompositingStrategy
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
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
    /** While one runs: the tap opens its page and starts nothing. */
    WORKOUT_OPEN("Open", "Open the workout"),
    STUDY_OPEN("Open", "Open Study"),
    STUDY_RESUME("Resume", "Resume the study session"),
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
    /** Shown under the lead routine on Home: today's workout ("Today: 20 squats + 1 min jog"). */
    val plan: String? = null,
)

private fun dayTime(ms: Long, now: LocalDateTime): String = friendlyDayTime(Night.fromMillis(ms), now)

/** Today's commitments, read from what the app records. */
private fun commitments(c: Context, now: LocalDateTime, night: Boolean): List<Commit> {
    val nowMs = Clock.ms()
    val out = mutableListOf<Commit>()
    val today = Clock.today()
    val day = Rules.activityDay()
    // With the Alarms switch off nothing rings: the wake check still opens at the saved time.
    val alarmsOn = Alarms.on(c)
    val alarmWord = if (alarmsOn) "Alarm" else "From"

    // ---- wake check: completed by itself after 60 steps ----
    val wake = Night.wakeStatus(c, today)
    val alarmToday = Night.millis(Night.alarmTime(c, today))
    // While the Night Lock is on, an alarm morning's check is what opens the apps: first, with Start, before the alarm
    // and after it was missed or excused. (Mornings without an alarm have "Woke up early", TodayAdjust.kt.)
    val opens = night && Night.canDoWakeCheck(c) && Night.isAlarmDay(c, today) &&
        (wake != Night.Wake.WAITING || RoutineId.SLEEP in Rules.excusedOn(c, Rules.activityDay()))
    if (opens) out += Commit(
        Plan.Item("wake_open", alarmToday, Plan.State.CHECK_IN), "Wake check",
        if (wake == Night.Wake.MISSED) "Missed" else "$alarmWord ${Night.fmtTime(alarmToday)}",
        "${Night.STEPS_NEEDED} steps end Night Lock", if (wake == Night.Wake.MISSED) Pal.bad else Pal.greenInk,
        action = Act.WAKE_CHECK,
        plan = if (alarmsOn && alarmToday > nowMs) "Your alarm won't ring after it." else null,
    )
    when (wake) {
        Night.Wake.WAITING -> out += Commit(
            Plan.Item("wake", Night.wakeDeadline(c, today), Plan.State.CHECK_IN), "Wake check",
            "Due ${Night.fmtTime(Night.wakeDeadline(c, today))}",
            "Walk ${Night.STEPS_NEEDED} steps · ${Night.fmtWait(Night.wakeDeadline(c, today) - nowMs)} left", Pal.attention,
            action = Act.WAKE_CHECK,
        )
        Night.Wake.ON_TIME -> out += Commit(Plan.Item("wake", alarmToday, Plan.State.DONE), "Wake check", "$alarmWord ${Night.fmtTime(alarmToday)}", "Done · on time", Pal.done)
        Night.Wake.LATE -> out += Commit(Plan.Item("wake", alarmToday, Plan.State.LATE), "Wake check", "$alarmWord ${Night.fmtTime(alarmToday)}", "Done late", Pal.attention)
        Night.Wake.MISSED -> out += Commit(
            Plan.Item("wake", alarmToday, Plan.State.MISSED), "Wake check", "$alarmWord ${Night.fmtTime(alarmToday)}", "Missed", Pal.bad,
            action = if (!opens && Night.canDoWakeCheck(c)) Act.WAKE_CHECK else null,
        )
        else -> {}
    }
    // The next alarm, when it isn't the one above.
    Scheduler.nextWake(c, now)?.let { t ->
        val ms = Night.millis(t)
        if ((wake == Night.Wake.WAITING || opens) && t.toLocalDate() == today) return@let
        out += Commit(
            Plan.Item("wake_next", ms, Plan.State.UPCOMING), "Next wake check", "$alarmWord ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", Pal.greenInk,
            detail = "Then walk ${Night.STEPS_NEEDED} steps within ${Night.WAKE_WINDOW_MS / 60_000} min.",
        )
    }

    // ---- leaving: a reminder, shown while it is still ahead (only when it will ring) ----
    if (alarmsOn) Scheduler.nextLeave(c, now)?.let { t ->
        val ms = Night.millis(t)
        if (ms - nowMs < 18 * 3600_000L) out += Commit(
            Plan.Item("leave", ms, Plan.State.UPCOMING), "Leave for college", "At ${dayTime(ms, now)}",
            "in ${Plan.inText(ms - nowMs)}", Pal.greenInk,
        )
    }

    // ---- college: a tap to check in, 10 minutes from the start time, then Unverified ----
    // Marked "No college today": nothing about it here (the card says so, with Undo).
    if (College.configured(c) && Night.isAlarmDay(c, today) && !College.holiday(c, today)) {
        val due = College.dueMs(c, today)
        val time = "Due ${Night.fmtTime(due)}"
        out += when (College.arrival(c, today)) {
            Plan.Arrival.BEFORE -> Commit(
                Plan.Item("college", due, Plan.State.UPCOMING), "College check-in", time, "in ${Plan.inText(due - nowMs)}", Pal.greenInk,
                detail = "One location check, nothing tracked.", action = Act.CHECK_IN,
            )
            Plan.Arrival.WINDOW -> Commit(
                Plan.Item("college", due, Plan.State.CHECK_IN), "College check-in", time,
                "Check in · ${Night.fmtWait(due + Plan.CHECK_IN_WINDOW_MS - nowMs)} left", Pal.attention,
                action = Act.CHECK_IN,
            )
            Plan.Arrival.ON_TIME -> Commit(Plan.Item("college", due, Plan.State.DONE), "College check-in", time, "Arrived ${College.checkInText(c, today)}", Pal.done)
            Plan.Arrival.LATE -> Commit(Plan.Item("college", due, Plan.State.LATE), "College check-in", time, "Checked in late (${College.checkInText(c, today)})", Pal.attention)
            Plan.Arrival.UNVERIFIED -> Commit(
                Plan.Item("college", due, Plan.State.UNVERIFIED), "College check-in", time, "Unverified", Pal.dim,
                detail = "No check-in, so arrival is unknown. Not a broken rule, and no penalty by itself.",
            )
        }
    }

    // ---- workout and study: due by bedtime, counted by the sensors and the timer ----
    val deadline = Night.millis(Rules.deadline(c, day))
    val judged = day.isAfter(Store.installDay(c))
    val wDone = Workout.done(c, day)
    // Today's workout as planned (a one-off move, swap or excuse shows with it).
    val wPlan = "Today: " + Workout.todayText(c, day) + (DayPlan.once(c, RoutineId.WORKOUT, day)?.let { " · " + onceText(it) } ?: "")
    // On a rest day a workout planned for it all the same shows as a plan ([withSchedule]) instead of this row.
    if (wDone || WorkoutService.type != null || Rules.isWorkoutDay(c, day) || runCatching { Schedule.occurrence(c, RoutineId.WORKOUT, day) }.getOrNull() == null) out += when {
        WorkoutService.type != null -> Commit(
            Plan.Item("workout", deadline, Plan.State.RUNNING), "Workout", if (Rules.isWorkoutDay(c, day)) "Due ${dayTime(deadline, now)}" else "Rest day",
            if (WorkoutService.paused) "Paused" else "Counting now", if (WorkoutService.paused) Pal.attention else Pal.greenInk,
            action = Act.WORKOUT_OPEN, plan = "$wPlan · So far: ${Workout.summary(c, day)}",
        )
        wDone -> Commit(Plan.Item("workout", deadline, Plan.State.DONE), "Workout", "Due ${dayTime(deadline, now)}", "Done", Pal.done, detail = "$wPlan · So far: ${Workout.summary(c, day)}", plan = wPlan)
        // A day the Workout schedule leaves out: nothing is due and nothing is judged.
        !Rules.isWorkoutDay(c, day) -> Commit(Plan.Item("workout", deadline, Plan.State.EXCUSED), "Workout", "Not scheduled today", "Rest day", Pal.dim)
        nowMs >= deadline -> Commit(
            Plan.Item("workout", deadline, Plan.State.MISSED), "Workout", "Due ${dayTime(deadline, now)}",
            if (judged) "Not done" else "Not done (first day isn't judged)", if (judged) Pal.bad else Pal.dim, detail = "$wPlan · So far: ${Workout.summary(c, day)}", plan = wPlan,
        )
        else -> Commit(
            Plan.Item("workout", deadline, Plan.State.DUE), "Workout", "Due ${dayTime(deadline, now)}",
            "in ${Plan.inText(deadline - nowMs)}", Pal.greenInk, detail = "$wPlan · So far: ${Workout.summary(c, day)}", action = Act.WORKOUT, plan = wPlan,
        )
    }
    // A running session shows on every day, also one without a study goal.
    if (Rules.isStudyDay(c, day) || Study.active(c) || Study.paused(c)) {
        val sTime = if (Rules.isStudyDay(c, day)) "Due ${dayTime(deadline, now)}" else "Started ${Night.fmtTime(Study.startedAt(c))}"
        val soFar = "So far: ${Study.summary(c, day)}"
        val goal = "${Study.goalMin(c)} min"
        out += when {
            Study.active(c) -> Commit(
                Plan.Item("study", deadline, Plan.State.RUNNING), "Study", sTime,
                "Session until ${Night.fmtTime(Study.until(c))}", Pal.greenInk, action = Act.STUDY_OPEN, plan = soFar,
            )
            Study.paused(c) -> Commit(
                Plan.Item("study", deadline, Plan.State.RUNNING), "Study", sTime,
                if (Study.onBreak(c)) "Break until ${Night.fmtTime(Study.pause(c)?.until ?: 0)}" else "Paused, ${Night.fmtWait(Study.pause(c)?.left ?: 0)} left",
                Pal.attention, action = Act.STUDY_RESUME, plan = soFar,
            )
            Study.done(c, day) -> Commit(Plan.Item("study", deadline, Plan.State.DONE), "Study", "Due ${dayTime(deadline, now)}", "Done", Pal.done, detail = "So far: ${Study.summary(c, day)}")
            nowMs >= deadline -> Commit(
                Plan.Item("study", deadline, Plan.State.MISSED), "Study", "Due ${dayTime(deadline, now)}",
                if (judged) "Not done" else "Not done (first day isn't judged)", if (judged) Pal.bad else Pal.dim, detail = "So far: ${Study.summary(c, day)}",
            )
            else -> Commit(
                Plan.Item("study", deadline, Plan.State.DUE), "Study", "Due ${dayTime(deadline, now)}",
                "in ${Plan.inText(deadline - nowMs)}", Pal.greenInk, action = Act.STUDY, dur = goal, plan = soFar,
            )
        }
    }

    // ---- the night lock ----
    if (!night) Scheduler.nextNightStart(c, now)?.let { t ->
        val ms = Night.millis(t)
        val off = Night.offTonight(c, now)
        out += Commit(
            Plan.Item("cutoff", ms, Plan.State.UPCOMING), "Night Lock", if (off) "Off tonight" else "Starts ${dayTime(ms, now)}",
            if (off) "next ${dayTime(ms, now)}" else "in ${Plan.inText(ms - nowMs)}", Pal.greenInk, detail = "Locked apps close until your morning check.",
        )
    }
    return withSchedule(c, now, night, out)
}

private fun routineOf(id: String): RoutineId? = when (id) {
    // Sleep excused today covers this morning's wake check (tonight's sleep belongs to tomorrow's).
    "wake", "wake_next" -> RoutineId.SLEEP
    "college", "school" -> RoutineId.SCHOOL
    "workout" -> RoutineId.WORKOUT
    "study" -> RoutineId.STUDY
    else -> null
}

private fun minsOf(t: LocalDateTime?) = t?.let { it.hour * 60 + it.minute } ?: DayGroup.NO_END

private fun Occurrence.text() = SchedCore.timeText(minsOf(start), minsOf(end))

/**
 * The weekly schedule on top of what the rules track: workout and study show their planned time and
 * sort by it (still due by bedtime), routines with a time but no tracked item (School without the
 * check-in, Study on a non-study day, a Sleep start different from the Night Lock) show as plain plan
 * items that never turn Missed, and routines excused in Adjust today show as Excused (the rules don't
 * judge them today, see [JudgeCore]).
 */
private fun withSchedule(c: Context, now: LocalDateTime, night: Boolean, list: List<Commit>): List<Commit> {
    val nowMs = Clock.ms()
    val day = Rules.activityDay()
    // Adjust today, a one-off skip (partner controls), a paused routine, or a sick day.
    fun excusedOn(d: LocalDate): Set<RoutineId> =
        if (Rules.sickOn(c, d)) RoutineId.entries.toSet()
        else runCatching { Rules.excusedOn(c, d) }.getOrDefault(emptySet()) + listOf(RoutineId.STUDY, RoutineId.SCHOOL).filter { Rules.pausedOn(c, it, d) }
    val excused = excusedOn(day)
    // A wake check and the college check-in belong to their own date, the rest to the day that turns over at 5 am.
    fun dayOf(cm: Commit): LocalDate = when (cm.item.id) {
        "wake", "college" -> now.toLocalDate()
        "wake_next" -> Night.fromMillis(cm.item.dueMs).toLocalDate()
        else -> day
    }
    fun occ(r: RoutineId) = runCatching { Schedule.occurrence(c, r, day) }.getOrNull()
    fun excuse(cm: Commit): Commit {
        val r = routineOf(cm.item.id)
        val d = dayOf(cm)
        val sickDay = Rules.sickOn(c, d)
        val paused = !sickDay && r != null && Rules.pausedOn(c, r, d)
        val once = r?.let { DayPlan.once(c, it, d) }?.takeIf { it.kind == CtlCore.Once.SKIP }
        // Not judged, but it still ends the Night Lock: then its Start stays.
        val opens = cm.item.id == "wake" && night && Night.canDoWakeCheck(c)
        val why = when {
            opens -> "Not judged today. Doing it still opens your apps."
            sickDay -> "Sick day: nothing is judged."
            paused -> "Paused: not judged until resumed."
            once != null -> (if (once.by == ByWho.PARTNER) "Excused by ${Roles.PARTNER_MID}" else "Skipped") + " for today" + (once.reason.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ".")
            else -> "Adjusted for today."
        }
        return cm.copy(
            item = cm.item.copy(state = if (opens) Plan.State.CHECK_IN else Plan.State.EXCUSED),
            state = if (sickDay) "Sick day, not judged" else if (paused) "Paused" else "Excused", tone = Pal.dim,
            detail = why, plan = if (opens) why else cm.plan?.let { why },
            // Before its time the check still opens the phone after the night, excused or not.
            action = if (opens) Act.WAKE_CHECK else cm.action.takeIf { cm.item.id == "wake_next" },
        )
    }
    val out = list.map { cm ->
        val r = routineOf(cm.item.id)
        val o = r?.let { occ(it) }
        when {
            // One still counting, or finished before a sick day was taken, stays as it is.
            r != null && r in (if (dayOf(cm) == day) excused else excusedOn(dayOf(cm))) &&
                !(cm.item.state == Plan.State.RUNNING || cm.item.state == Plan.State.DONE && Rules.sickOn(c, dayOf(cm))) -> excuse(cm)
            (r == RoutineId.WORKOUT || r == RoutineId.STUDY) && o != null &&
                (cm.item.state == Plan.State.DUE || cm.item.state == Plan.State.UPCOMING) -> {
                val start = Night.millis(o.start)
                val due = cm.time.replaceFirstChar { it.lowercase() }
                when (Plan.slot(start, o.end?.let { Night.millis(it) }, nowMs)) {
                    Plan.Slot.BEFORE -> cm.copy(item = cm.item.copy(dueMs = start), time = o.text(), state = "in ${Plan.inText(start - nowMs)}", detail = cm.detail?.let { "$it · $due" } ?: due)
                    // Its own time: it leads as Now, with its button, until its planned end.
                    Plan.Slot.NOW -> cm.copy(item = cm.item.copy(dueMs = start, state = Plan.State.RUNNING), time = o.text(), state = cm.time)
                    Plan.Slot.AFTER -> cm.copy(time = o.text(), state = cm.time)
                }
            }
            else -> cm
        }
    }.toMutableList()

    fun plan(id: String, r: RoutineId, o: Occurrence, act: Act?, done: Boolean) {
        val start = Night.millis(o.start)
        val end = Night.millis(o.end ?: o.start.plusHours(1))
        when {
            r in excused -> out += excuse(Commit(Plan.Item(id, start, Plan.State.UPCOMING), r.title, o.text(), "", Pal.dim))
            done -> out += Commit(Plan.Item(id, start, Plan.State.DONE), r.title, o.text(), "Done", Pal.done)
            nowMs < start -> out += Commit(Plan.Item(id, start, Plan.State.UPCOMING), r.title, o.text(), "in ${Plan.inText(start - nowMs)}", Pal.greenInk, action = act)
            nowMs < end -> out += Commit(Plan.Item(id, start, Plan.State.RUNNING), r.title, o.text(), "Until ${Night.fmtTime(end)}", Pal.greenInk, action = act)
            // Past its time: a plan item drops off; it is never judged.
        }
    }
    if (out.none { it.item.id == "college" } && !College.holiday(c, day)) occ(RoutineId.SCHOOL)?.let { plan("school", RoutineId.SCHOOL, it, null, false) }
    // Planned on a rest day all the same (a one-off move, or a schedule changed today): a plan, never due.
    if (out.none { it.item.id == "workout" }) occ(RoutineId.WORKOUT)?.let { plan("workout", RoutineId.WORKOUT, it, Act.WORKOUT, false) }
    if (out.none { it.item.id == "study" }) occ(RoutineId.STUDY)?.let { plan("study", RoutineId.STUDY, it, Act.STUDY, Study.done(c, day)) }
    if (!night) occ(RoutineId.SLEEP)?.let { o ->
        val lock = out.firstOrNull { it.item.id == "cutoff" }?.item?.dueMs
        val start = Night.millis(o.start)
        if (start > nowMs && (lock == null || abs(lock - start) >= 60_000L)) {
            out += Commit(Plan.Item("sleep", start, Plan.State.UPCOMING), "Sleep", o.text(), "in ${Plan.inText(start - nowMs)}", Pal.greenInk)
        }
    }
    return out
}

/** Home's day: the one that leads, the rest of today's, what Later shows, and each of them by its id for its card. */
private class HomeDay(val lead: Commit?, val rest: List<Commit>, val later: List<Commit>, more: List<Commit>) {
    private val all = listOfNotNull(lead) + rest + more

    /** The commitment [id], or the same routine under the name it goes on with (tomorrow's wake check once it rings). */
    fun find(id: String): Commit? = all.firstOrNull { it.item.id == id }
        ?: base(id).let { b -> all.firstOrNull { base(it.item.id) == b && !it.item.state.settled } ?: all.firstOrNull { base(it.item.id) == b } }

    private fun base(id: String) = id.removeSuffix("_next").removeSuffix("_open")
}

private fun homeDay(c: Context, now: LocalDateTime, night: Boolean): HomeDay {
    val (lead, rest) = Plan.order(commitments(c, now, night)) { it.item }
    val more = tomorrow(c, now, night, (listOfNotNull(lead) + rest).filter { !it.item.state.settled }.mapTo(HashSet()) { it.item.id })
    // A bedtime of one's own says more than the schedule's Sleep.
    val ahead = if (more.any { it.item.id == "bedtime" }) rest.filter { it.item.id != "sleep" } else rest
    val end = Night.millis(now.toLocalDate().plusDays(2).atTime(5, 0))
    return HomeDay(lead, rest, Plan.later(ahead, more, end, { it.action != null }) { it.item }, more)
}

/**
 * What is still ahead beyond today's commitments ([have]: the ids of those still open), each routine's next time only:
 * the bedtime, and tomorrow's workout, study, college and Night Lock where today's are over. The same rules decide which
 * days have them as everywhere else. Nothing here can be done yet, so none has an action.
 */
private fun tomorrow(c: Context, now: LocalDateTime, night: Boolean, have: Set<String>): List<Commit> {
    val nowMs = Night.millis(now)
    val next = Rules.activityDay(now).plusDays(1)
    val out = mutableListOf<Commit>()
    fun add(id: String, title: String, at: LocalDateTime, time: String, detail: String? = null, plan: String? = null) {
        val ms = Night.millis(at)
        if (ms > nowMs) out += Commit(Plan.Item(id, ms, Plan.State.UPCOMING), title, time, "in ${Plan.inText(ms - nowMs)}", Pal.greenInk, detail = detail, plan = plan)
    }
    fun free(r: RoutineId) = !Rules.sickOn(c, next) && r !in Rules.excusedOn(c, next) && !Rules.pausedOn(c, r, next)
    fun occ(r: RoutineId) = runCatching { Schedule.occurrence(c, r, next) }.getOrNull()

    Store.bedtimeMin(c).takeIf { it >= 0 }?.let { m ->
        val t = now.toLocalDate().atStartOfDay().plusMinutes(m.toLong()).let { if (it.isAfter(now)) it else it.plusDays(1) }
        add("bedtime", "Bedtime", t, "Your bedtime")
    }
    for (r in listOf(RoutineId.WORKOUT, RoutineId.STUDY)) {
        if (r.key in have || !free(r)) continue
        val o = occ(r)
        val due = Rules.deadline(c, next)
        val counts = if (r == RoutineId.WORKOUT) Rules.isWorkoutDay(c, next) else Rules.isStudyDay(c, next)
        if (o == null && !counts) continue
        val by = "Due ${friendlyDayTime(due, now)}"
        add("${r.key}_next", r.title, o?.start ?: due, o?.text() ?: by, detail = by.takeIf { o != null && counts })
    }
    if (Alarms.on(c) && "leave" !in have) Scheduler.nextLeave(c, now)?.let { add("leave_next", "Leave for college", it, "At ${friendlyDayTime(it, now)}") }
    if (College.configured(c)) {
        val d = now.toLocalDate().plusDays(1)
        if ("college" !in have && ComingUp.collegeDay(c, d)) {
            val due = Night.fromMillis(College.dueMs(c, d))
            add("college_next", "College check-in", due, "Due ${friendlyDayTime(due, now)}", detail = "One location check, nothing tracked.")
        }
    } else if ("school" !in have && free(RoutineId.SCHOOL) && !College.holiday(c, next)) occ(RoutineId.SCHOOL)?.let { add("school_next", RoutineId.SCHOOL.title, it.start, it.text()) }
    // On now: the next one is tomorrow's.
    if (night) Scheduler.nextNightStart(c, now)?.let { add("cutoff_next", "Night Lock", it, "Starts ${friendlyDayTime(it, now)}", detail = "Locked apps close until your morning check.") }
    return out
}

/** The Home tab. The header above it (date and Guard status) belongs to the app shell. */
@Composable
fun HomeScreen(
    resume: Int,
    bottom: Dp,
    open: (Page) -> Unit,
) {
    val c = LocalContext.current
    val home = LocalHomeLens.current ?: rememberHomeLens()
    // Read again every 3 s, and every second only while something here counts down (a check-in or the wake check).
    var counting by remember { mutableStateOf(false) }
    val tick = key(counting) { rememberTicker(if (counting) 1_000L else SLOW_TICK_MS) }
    val versions = Triple(Sync.version.intValue, Schedule.version.intValue, Alarms.version.intValue)
    var v by remember { mutableIntStateOf(0) }
    val minute = Clock.ms() / 60_000
    // The same object for a whole minute, so what is below isn't drawn again for nothing.
    val now = remember(minute) { Night.now() }
    val night = Night.isNight(c)
    // The look too: the items carry its colours.
    val list = remember(tick, counting, v, resume, versions, night, Look.dark.value, LiveNow.beat.intValue, home.changed.intValue) { homeDay(c, Night.now(), night) }
    val lead = list.lead
    val rest = list.rest
    val counts = (listOfNotNull(lead) + rest).any { it.item.state == Plan.State.CHECK_IN && it.tone == Pal.attention }
    SideEffect { counting = counts }
    // The day turns at 5:00 am, also under a Home left open overnight.
    val day = PrivateTasks.appDay().toEpochDay()

    val holiday: (Boolean) -> Unit = { off -> if (off) College.markHoliday(c, Clock.today()) else College.clearHoliday(c, Clock.today()); v++ }
    val noCollege = remember(tick, v, resume) { College.holiday(c, Clock.today()) }

    Column(
        Modifier
            .fillMaxSize()
            .pageScroll()
            .padding(top = 6.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SafetyNets(night)
        YourDay(lead, rest, list.later, now, day, home, noCollege, holiday, open)
        MyTasks(day, now.hour * 60 + now.minute, home)
    }
}

/** The college check-in and the wake check: what their buttons on a card do. [home] hears of the answer, also after the card is gone. */
@Composable
private fun rememberRoutineAct(home: HomeLens): (Act) -> Unit {
    val c = LocalContext.current
    val ask = rememberPermission { home.changed.intValue++ }
    return { a ->
        if (a == Act.WAKE_CHECK) c.startActivity(Intent(c, WakeCheckActivity::class.java))
        if (a == Act.CHECK_IN) ask(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), "Precise location") {
            if (!home.checking) {
                home.checking = true
                val tapped = Clock.ms()
                College.locate(c) { loc ->
                    home.checking = false
                    Toast.makeText(c, if (loc == null) College.noFixText(c) else College.checkIn(c, loc, tapped), Toast.LENGTH_LONG).show()
                    home.changed.intValue++
                }
            }
        }
    }
}

/** "Today", "Tonight", "Tomorrow" or the weekday, and the date: "Tomorrow · Sun 27 Dec". */
private fun dayWords(at: LocalDateTime, now: LocalDateTime): String {
    val word = when {
        Rules.activityDay(at) == Rules.activityDay(now) && (at.hour >= 18 || at.hour < 5) -> "Tonight"
        at.toLocalDate() == now.toLocalDate() -> "Today"
        at.toLocalDate() == now.toLocalDate().plusDays(1) -> "Tomorrow"
        else -> null
    }
    return listOfNotNull(word, taskDayText(at.toLocalDate())).joinToString(" · ")
}

/**
 * One routine on Home's glass card, whether it leads or waits in Later: its day, time and state, what belongs to it, and
 * what can be done about it now. [open] opens a page.
 */
@Composable
internal fun LensScope.RoutineCard(id: String, open: (Page) -> Unit) {
    val c = LocalContext.current
    val home = LocalHomeLens.current ?: return
    var counting by remember { mutableStateOf(false) }
    val tick = key(counting) { rememberTicker(if (counting) 1_000L else SLOW_TICK_MS) }
    val night = Night.isNight(c)
    val versions = Triple(Sync.version.intValue, Schedule.version.intValue, Alarms.version.intValue)
    val found = remember(tick, counting, versions, night, Look.dark.value, LiveNow.beat.intValue, home.changed.intValue) { homeDay(c, Night.now(), night).find(id) }
    // Over while it is open (the time to leave came): the card goes back, still saying what it said.
    val last = remember { arrayOfNulls<Commit>(1) }
    if (found != null) last[0] = found
    LaunchedEffect(found == null) { if (found == null) back(over = true) }
    val cm = found ?: last[0] ?: return
    SideEffect { counting = cm.item.state == Plan.State.CHECK_IN || Study.active(c) || Study.onBreak(c) }
    val act = rememberRoutineAct(home)
    val now = Night.now()
    val at = Night.fromMillis(cm.item.dueMs)
    val changed: () -> Unit = { home.changed.intValue++ }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SheetHeader(shortTitle(cm)) { back() }
        val r = cm.item.id.removeSuffix("_next")
        // Not on its own time but by bedtime: the time says so.
        val due = cm.time.startsWith("Due")
        val said = listOfNotNull(if (due) "Due by then" else null, cm.state.takeIf { it.isNotEmpty() && !it.startsWith("Due") }).joinToString(" · ")
        val tone = if (cm.tone == Pal.greenInk) Pal.dim else cm.tone
        when (r) {
            "workout" -> WorkoutCard(if (cm.item.id == r) Rules.activityDay(now) else Rules.activityDay(now).plusDays(1), cm.action != null, { open(Page.WORKOUT) }, changed) {
                CardTime(dayWords(at, now), Night.fmtTime(cm.item.dueMs), said, tone)
                Notes(cm, due)
            }
            "study" -> StudyCard(cm.action == Act.STUDY, { open(Page.STUDY) }, changed) {
                val goal = if (cm.item.id == r) Study.goalMin(c) else Study.goalFor(c, Rules.activityDay(now).plusDays(1))
                CardTime("Focus session", Study.goalText(goal), null, center = true)
                CardRow(if (due) "Due by" else dayWords(at, now), if (due) friendlyDayTime(at, now) else cm.time)
                if (cm.action == null) CardRow("Status", cm.state)
                Notes(cm, true)
            }
            else -> {
                CardTime(dayWords(at, now), Night.fmtTime(cm.item.dueMs), said, tone)
                rowsOf(c, cm, now).forEach { (label, value) -> CardRow(label, value) }
                Notes(cm, true)
                when (cm.action) {
                    Act.WAKE_CHECK -> TideButton("Start wake check", Modifier.fillMaxWidth(), onClickLabel = Act.WAKE_CHECK.label) { act(Act.WAKE_CHECK); hide(over = true) }
                    Act.CHECK_IN -> TideButton(
                        if (home.checking) "Checking…" else "Check in", Modifier.fillMaxWidth(), enabled = !home.checking, onClickLabel = Act.CHECK_IN.label,
                    ) { act(Act.CHECK_IN) }
                    else -> {}
                }
                when (r) {
                    "cutoff" -> "Open Night Lock" to Page.NIGHT
                    "bedtime" -> "Change bedtime" to Page.BEDTIME
                    "wake" -> if (cm.action == null) "Open My alarms" to Page.MY_ALARMS else null
                    "sleep", "school" -> "Open Schedule" to Page.SCHEDULE
                    else -> null
                }?.let { (text, page) -> TideButton(text, Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { open(page) } }
            }
        }
    }
}

/** What the commitment says about itself; [plan]: also what it asks for today. */
@Composable
private fun Notes(cm: Commit, plan: Boolean) {
    listOfNotNull(cm.detail, cm.plan.takeIf { plan && cm.detail?.contains(it.orEmpty()) != true }).forEach {
        Text(Plan.unbroken(it), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
    }
}

/** What belongs to a routine besides its time, from what the app already knows. */
private fun rowsOf(c: Context, cm: Commit, now: LocalDateTime): List<Pair<String, String>> {
    val at = Night.fromMillis(cm.item.dueMs)
    fun school(d: LocalDate) = runCatching { Schedule.occurrence(c, RoutineId.SCHOOL, d) }.getOrNull()
    return when (cm.item.id.removeSuffix("_next").removeSuffix("_open")) {
        "cutoff" -> listOf("Ends by" to friendlyDayTime(Night.autoEnd(c, Night.morningOf(at)), now))
        "wake" -> listOf(
            "Alarm" to if (Alarms.on(c)) Night.fmtTime(Night.millis(Night.alarmTime(c, at.toLocalDate()))) else "Off",
            "Goal" to "${Night.STEPS_NEEDED} steps",
        )
        "leave" -> listOfNotNull(school(at.toLocalDate())?.let { (if (College.configured(c)) "College check-in" else RoutineId.SCHOOL.title) to Night.fmtTime(Night.millis(it.start)) })
        "college" -> listOf("Check-in window" to "${Plan.CHECK_IN_WINDOW_MS / 60_000} min")
        "bedtime", "sleep" -> listOfNotNull(
            if (!Alarms.on(c)) null else Scheduler.nextWake(c, now)?.let { "Next wake alarm" to friendlyDayTime(it, now) },
        )
        "school" -> listOfNotNull(school(at.toLocalDate())?.end?.let { "Ends" to Night.fmtTime(Night.millis(it)) })
        else -> emptyList()
    }
}

/** A tile and a card say when by themselves: tomorrow's wake check needs no "Next". */
private fun shortTitle(cm: Commit) = if (cm.item.id == "wake_next") "Wake check" else cm.title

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
private fun YourDay(
    lead: Commit?, rest: List<Commit>, later: List<Commit>, now: LocalDateTime, day: Long, home: HomeLens,
    noCollege: Boolean, holiday: (Boolean) -> Unit, open: (Page) -> Unit,
) {
    val c = LocalContext.current
    Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(top = 20.dp, bottom = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Your day",
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Pal.text,
            )
            AdjustTodayButton(day) { seed -> home.show(HomeCard.Adjust, "adjust", 50.dp, seed = seed) }
        }
        Spacer(Modifier.height(12.dp))
        WakeCheckRow()
        SleepRow()
        // When the next routine changes, its words and action crossfade in place (one block).
        // Nothing at all today (no routine planned, nothing later): point to Schedule instead of "All settled".
        val empty = lead == null && rest.isEmpty()
        Swap(lead, Modifier.fillMaxWidth(), key = { it?.item?.id }) { lead -> Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val running = lead != null && (lead.item.state == Plan.State.CHECK_IN || lead.item.state == Plan.State.RUNNING)
                Kicker(if (lead == null) "Today" else if (running) "Now" else "Next up")
                Text(
                    lead?.title ?: if (empty) "Nothing planned" else "All settled",
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, letterSpacing = (-0.3).sp),
                    fontWeight = FontWeight.Bold,
                    color = Pal.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val line = if (lead == null) (if (empty) "Plan your routines in Schedule." else "Nothing else is due today.") else listOf(lead.time, lead.dur ?: lead.state).joinToString(" · ")
                Text(
                    Plan.unbroken(line),
                    // Same routine, new status (done, late, …): only this line settles in, once.
                    Modifier.statusSettle(lead?.item?.state),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (lead != null && lead.tone != Pal.greenInk) lead.tone else Pal.dim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                lead?.plan?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            val a = lead?.action
            if (lead == null && empty) {
                LensButton("Schedule", bed = LensBed.CARD, onClickLabel = "Open Schedule") { open(Page.SCHEDULE) }
            } else if (a != null) {
                val word = if (home.checking && a == Act.CHECK_IN) "Checking…" else a.short
                LensButton(word, Modifier.lensSource("lead"), bed = LensBed.CARD, onClickLabel = "Open ${lead.title} details") {
                    home.show(HomeCard.Routine(lead.item.id), "lead", 50.dp) { SeedWords(word, MaterialTheme.typography.titleMedium) }
                }
            }
        }
        // From the morning on, also while it is still time to leave: that is when the reminder can be spared.
        // Something running (or a session waiting after its break) goes before it: then it is offered under that.
        val college = { x: Commit -> x.action == Act.CHECK_IN || x.item.id == "leave" && Night.fromMillis(x.item.dueMs).toLocalDate() == now.toLocalDate() }
        // College with neither a reminder nor a check-in to show here still counts down in the pill: offered on its own.
        val unseen = !(lead?.let(college) ?: false) && rest.none(college) && now.hour * 60 + now.minute >= Night.EARLIEST_CHECK_MIN &&
            Clock.ms() < College.dueMs(c, now.toLocalDate()) && ComingUp.collegeDay(c, now.toLocalDate())
        if (unseen || lead != null && (college(lead) || lead.item.state == Plan.State.RUNNING && rest.any(college))) {
            TideButton("No college today", Modifier.padding(start = 6.dp), style = TideButtonStyle.QUIET) { holiday(true) }
        }
        } }
        // All day, so the choice can be taken back at any time.
        Swap(noCollege, Modifier.fillMaxWidth()) { off ->
            if (off) Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 22.dp, end = 10.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FrostIcon(Glyph.SCHOOL, size = 20.dp, ink = Pal.dim)
                Text(
                    "No college today", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge, color = Pal.dim,
                )
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo no college today") { holiday(false) }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 22.dp, vertical = 16.dp), thickness = Dp.Hairline, color = Pal.hairline)
        val strip = rememberLazyListState()
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Kicker("Later", Modifier.weight(1f))
            if (later.size > 1) LaterArrows(strip)
        }
        Spacer(Modifier.height(4.dp))
        // Empty and filled swap as one quick fade, the height easing between them.
        Swap(later.isEmpty(), Modifier.fillMaxWidth()) { LaterStrip(later, now, strip, home) }
    }
}

/** The words of a control on the glass that leaves it, where they were on it. */
@Composable
private fun SeedWords(text: String, style: androidx.compose.ui.text.TextStyle) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = style, fontWeight = FontWeight.SemiBold, color = Pal.text, maxLines = 1, softWrap = false)
    }
}

/** Back and on through Later, two tiles at a time; faint at an end. Quick taps add up. */
@Composable
private fun LaterArrows(strip: LazyListState) {
    val scope = rememberCoroutineScope()
    val reduce = rememberReducedMotion()
    val to = remember { intArrayOf(-1) }
    fun move(by: Int) {
        val from = if (strip.isScrollInProgress && to[0] >= 0) to[0] else strip.firstVisibleItemIndex + if (by < 0 && strip.firstVisibleItemScrollOffset > 0) 1 else 0
        val goal = (from + by).coerceIn(0, (strip.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
        to[0] = goal
        scope.launch { if (reduce) strip.scrollToItem(goal) else strip.animateScrollToItem(goal) }
    }
    listOf(FrostArrowDir.LEFT to -2, FrostArrowDir.RIGHT to 2).forEach { (dir, by) ->
        val can by remember(strip) { derivedStateOf { if (by < 0) strip.canScrollBackward else strip.canScrollForward } }
        val source = remember { MutableInteractionSource() }
        Box(
            Modifier
                .size(width = 44.dp, height = 40.dp)
                .pressBounce(source, can)
                .clip(CircleShape)
                .clickable(interactionSource = source, indication = GlassFocusIndication, enabled = can, role = Role.Button) { move(by) }
                .semantics { contentDescription = if (by < 0) "Earlier routines" else "Later routines" },
            contentAlignment = Alignment.Center,
        ) { FrostArrow(dir, size = 18.dp, ink = Pal.text.copy(alpha = if (can) .9f else .28f)) }
    }
}

/** A Later tile's words. */
@Composable
private fun TileWords(cm: Commit, now: LocalDateTime, narrow: Boolean) {
    val line = if (cm.item.state.settled) cm.state else laterTime(Night.fromMillis(cm.item.dueMs), now, if (narrow) "\n" else " · ")
    Column(
        Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        val style = MaterialTheme.typography.titleMedium
        // A little smaller rather than cut off: "Leave for college" on a narrow phone.
        BasicText(
            shortTitle(cm), style = style.copy(fontWeight = FontWeight.SemiBold, color = Pal.text), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = with(LocalDensity.current) { minOf(12.dp.toSp().value, style.fontSize.value).sp }, maxFontSize = style.fontSize, stepSize = .5.sp),
        )
        Text(
            line,
            Modifier.statusSettle(cm.item.state),
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 18.sp),
            color = if (cm.item.state.settled && cm.tone != Pal.greenInk) cm.tone else Pal.dim,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "7:00 pm", "12:30 am tonight", "Tomorrow · 7:00 am", or a dated time. */
private fun laterTime(at: LocalDateTime, now: LocalDateTime, between: String): String = friendlyDayTime(at, now).let {
    if (it.endsWith(" tomorrow")) "Tomorrow$between${it.removeSuffix(" tomorrow").replace(' ', '\u00A0')}" else it
}

/**
 * Later: one row of tiles that swipes sideways; two fit, the next one's edge shows (wider ones with large text). It follows
 * the finger and, let go, glides to rest with a tile's edge at the start. Each tile opens into its own card.
 */
@Composable
private fun LaterStrip(rest: List<Commit>, now: LocalDateTime, list: LazyListState, home: HomeLens) {
    val scope = rememberCoroutineScope()
    val tileH = scaled(84.dp)
    if (rest.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(tileH).padding(horizontal = 22.dp), contentAlignment = Alignment.CenterStart) {
            Text("Nothing else later today.", style = MaterialTheme.typography.bodyLarge, color = Pal.dim)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 10.dp
        val scale = LocalDensity.current.fontScale
        val tileW = ((maxWidth - 44.dp - gap) / 2 * scale.coerceIn(1f, 1.6f)).coerceIn(104.dp, minOf(maxWidth - 44.dp, 260.dp))
        val narrow = tileW / scale < 158.dp
        LazyRow(
            Modifier.fillMaxWidth(),
            state = list,
            flingBehavior = rememberSnapFlingBehavior(list, SnapPosition.Start),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            itemsIndexed(rest, key = { _, it -> it.item.id }) { i, cm ->
                val key = "later:${cm.item.id}"
                val source = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        // A routine joining or leaving Later fades, and the others glide over (no bounce).
                        .animateItem(
                            fadeInSpec = tween(Motion.SWAP, easing = LinearEasing),
                            placementSpec = spring(dampingRatio = 1f, stiffness = 500f, visibilityThreshold = androidx.compose.ui.unit.IntOffset(1, 1)),
                            fadeOutSpec = tween(Motion.SWAP * 2 / 3, easing = LinearEasing),
                        )
                        .width(tileW)
                        .height(tileH)
                        .lensSource(key)
                        .pressBounce(source)
                        .liquidGlass(Corners.menu)
                        .clip(Corners.menu)
                        .clickable(interactionSource = source, indication = GlassFocusIndication, onClickLabel = "Open ${shortTitle(cm)} details", role = Role.Button) {
                            home.show(HomeCard.Routine(cm.item.id), key, 20.dp) { TileWords(cm, now, narrow) }
                            // One that was only partly in view comes in whole, for its card to go back to.
                            val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }
                            if (seen != null && (seen.offset < 0 || seen.offset + seen.size > list.layoutInfo.viewportEndOffset - list.layoutInfo.afterContentPadding)) {
                                scope.launch { list.animateScrollToItem(if (seen.offset < 0) i else (i - 1).coerceAtLeast(0)) }
                            }
                        },
                ) { TileWords(cm, now, narrow) }
            }
        }
    }
}

// ============================== header pieces ==============================

/**
 * Top right on every screen: opens the Partner hub (link status, requests, app time) from every tab. The
 * page grows out of this glass (PartnerMorph.kt): a tap opens it, a drag down pulls it out. [onHold]: held for half a second.
 */
@Composable
fun <T : Any> PartnerButton(nav: SlideNav<T>, page: T, onHold: (() -> Unit)? = null, onBounds: (Rect) -> Unit) {
    // The 48 dp box keeps the layout; the glass itself is the button (its touch area is widened to 48 dp),
    // so nothing clips the glass's soft shadow.
    val source = remember { MutableInteractionSource() }
    val focus = remember { FocusRequester() }
    val open = nav.top == page
    // Closed by Back from inside the page: a keyboard's focus returns here.
    val was = remember { booleanArrayOf(open) }
    LaunchedEffect(open) {
        if (was[0] && !open && nav.isEmpty) runCatching { focus.requestFocus() }
        was[0] = open
    }
    Box(Modifier.heightIn(min = 48.dp).pullOpen(nav, page, onHold), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .onGloballyPositioned { onBounds(it.boundsInRoot()) }
                .graphicsLayer {
                    alpha = nav.pillAlpha
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                .pressBounce(source)
                .lensGlass(CircleShape)
                .clip(CircleShape)
                .focusRequester(focus)
                .clickable(
                    interactionSource = source,
                    indication = GlassFocusIndication,
                    role = Role.Button,
                    onClickLabel = "Open partner",
                ) { nav.push(page) }
                .then(if (onHold == null) Modifier else Modifier.semantics { onLongClick("Show the partner dashboard") { onHold(); true } }),
        ) {
            // On the opening glass the same words ride along; two sets would ghost.
            PartnerWords(Modifier.graphicsLayer { alpha = if (nav.morphing) 0f else 1f })
        }
    }
}

/** "Guard on" / "Guard off" next to the date on Home. On: its glass becomes a pill with Protect; off: Setup. */
@Composable
fun GuardChip(on: Boolean, setup: () -> Unit) {
    val home = LocalHomeLens.current
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .pressBounce(source)
            .clip(CircleShape)
            .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.Button, onClickLabel = if (on) "Show guard status" else "Turn the guard on") {
                if (on) home?.show(HomeCard.Guard, "guard", 50.dp) { GuardWords(true) } else setup()
            },
        contentAlignment = Alignment.Center,
    ) {
        GuardWords(on, Modifier.lensSource("guard").glassFace(CircleShape, tint = if (on) null else Pal.bad.copy(alpha = 0.11f)))
    }
}

@Composable
private fun GuardWords(on: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FrostIcon(if (on) Glyph.SHIELD_PLAIN else Glyph.SHIELD, size = 20.dp, ink = if (on) Pal.text else Pal.bad)
        Text(if (on) "Guard on" else "Guard off", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = if (on) Pal.text else Pal.bad)
    }
}

/**
 * Quiet lines about what still protects the user, only when they apply: the practice week after linking
 * (no penalties yet), free sick days left once one is used this month, and at night that an emergency
 * unlock is always on the lock screen. Plain dim text, no card.
 */
@Composable
private fun SafetyNets(night: Boolean) {
    val c = LocalContext.current
    val slow = rememberTicker(SLOW_TICK_MS)
    val lines = remember(slow, night, Sync.version.intValue) {
        val now = Clock.ms()
        buildList {
            if (Link.paired(c) && Rules.practiceUntil(c) == Long.MAX_VALUE) add("Practice week starts when your partner joins. No penalties yet.")
            else if (Link.paired(c) && Rules.inPractice(c, now)) {
                val days = ((Rules.practiceUntil(c) - now + Penalties.DAY_MS - 1) / Penalties.DAY_MS).coerceAtLeast(1)
                add("Practice week: $days day${if (days == 1L) "" else "s"} left. No penalties yet.")
            }
            val used = Rules.sickUsedThisMonth(c)
            if (used > 0) {
                val left = (Rules.SICK_FREE_PER_MONTH - used).coerceAtLeast(0)
                add("Free sick days left this month: $left of ${Rules.SICK_FREE_PER_MONTH}.")
            }
            if (night) add("Emergency unlock is always on the lock screen.")
        }
    }
    if (lines.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = Pal.dim) }
    }
}

// ============================== My Tasks ==============================

private val TicketH = 100.dp

/**
 * Fixed heights that hold text grow with the phone's font size (up to 1.6×), so large text isn't cut off
 * and layouts built on the height (the ticket stack) still line up.
 */
@Composable
private fun scaled(h: androidx.compose.ui.unit.Dp) = h * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
/** Room above the front ticket for the sage peek (and its tap target). */
private val TicketTop = 16.dp
private val TicketStub = 72.dp
private val TicketCorner = 22.dp
/** How far the next ticket's top-right corner shows above the front one. */
private val TicketPeek = 12.dp
/** How far the sage corner rises while a finger holds it (0.3.7); it stays inside [TicketTop]. */
private val PeekLift = 2.dp

/** Room around a ticket inside its layer, for the glass shadow (9 dp blur, 4 dp drop). */
private val TicketBleed = 14.dp

/**
 * A ticket's own offscreen layer, [TicketBleed] larger on every side than the ticket and laid out at
 * the ticket's size. Drawn upright in the layer and turned as a whole, a tilted ticket keeps GPU clips
 * (a turned notched clip is masked on the CPU every frame), and a still one is reused as it is.
 */
private fun Modifier.ticketLayer(block: GraphicsLayerScope.() -> Unit): Modifier = this
    .layout { measurable, c ->
        val b = TicketBleed.roundToPx()
        val p = measurable.measure(c.offset(2 * b, 2 * b))
        layout(p.width - 2 * b, p.height - 2 * b) { p.place(-b, -b) }
    }
    .graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        block()
    }
    .padding(TicketBleed)

/** Muted sage for the ticket waiting behind, top and bottom, in both looks. */
private fun sageColors(dark: Boolean) =
    if (dark) Color(0xFF6F7E5E) to Color(0xFF5A6849) else Color(0xFFC6D1B2) to Color(0xFFAEBC98)

/** The sage ticket's own edge line (0.3.7), just inside its rim, so the peeking corner reads as a thing to tap. */
private fun sageEdge(dark: Boolean) =
    if (dark) Color(0xFFA9BA92).copy(alpha = 0.55f) else Color(0xFF82936A).copy(alpha = 0.70f)

/**
 * The next ticket's pose behind the front one ([p] = 0), straightening into the front's place as [p]
 * reaches 1. It tilts about a point 40 % along its top edge and is a little smaller, so only its
 * top-right corner shows (by [TicketPeek]); its left end, right edge and bottom stay behind the front.
 */
private fun GraphicsLayerScope.peekPose(p: Float) {
    // The layer has TicketBleed around the ticket (see ticketLayer); pivot on the ticket itself.
    val b = TicketBleed.toPx()
    val w = (size.width - 2 * b).coerceAtLeast(1f)
    val tilt = Math.toDegrees(asin((TicketPeek.toPx() / (w * 0.6f)).coerceIn(0f, 0.2f).toDouble())).toFloat()
    transformOrigin = TransformOrigin((b + 0.4f * w) / size.width.coerceAtLeast(1f), b / size.height.coerceAtLeast(1f))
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
private fun MyTasks(day: Long, nowMin: Int, home: HomeLens) {
    val c = LocalContext.current
    PrivateTasks.version.intValue
    val today = LocalDate.ofEpochDay(day)
    val book = PrivateTasks.book(c)
    val open = book.open(today)
    var frontId by rememberSaveable { mutableStateOf<String?>(null) }
    var yesterday by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(home.undo) { if (home.undo != null) { delay(8_000); home.undo = null } }
    // Brought back by Undo: in front again.
    LaunchedEffect(home.front) { home.front?.let { frontId = it; home.front = null } }
    val left = book.leftEarlier(today)
    val fi = open.indexOfFirst { it.id == frontId }.let { if (it < 0) 0 else it }
    val cur = open.getOrNull(fi)
    val next = if (open.size > 1) open[(fi + 1) % open.size] else null
    val prev = if (open.size > 1) open[(fi - 1 + open.size) % open.size] else null
    val after = if (open.size > 2) open[(fi + 2) % open.size] else null
    // A task just saved from the add sheet (after the sheet has closed): it settles into the front slot.
    var arrival by remember { mutableIntStateOf(0) }
    val arrived = TaskArrival.arrived.value
    LaunchedEffect(arrived) {
        if (arrived == null) return@LaunchedEffect
        TaskArrival.arrived.value = null
        if (open.any { it.id == arrived }) { frontId = arrived; arrival++ }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // The header opens every task (Upcoming, Overdue, any day).
            val openSource = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .pressBounce(openSource)
                    .clip(CircleShape)
                    .clickable(interactionSource = openSource, indication = GlassFocusIndication, role = Role.Button, onClickLabel = "Open all tasks") {
                        home.show(HomeCard.Tasks, "tasks", 24.dp) { TasksTitle() }
                    }
                    .semantics(mergeDescendants = true) { heading(); contentDescription = "My Tasks. Private: only on this phone" },
                verticalAlignment = Alignment.CenterVertically,
            ) { TasksTitle(Modifier.lensSource("tasks")) }
            val addSource = remember { MutableInteractionSource() }
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .lensSource("add")
                        .pressBounce(addSource)
                        .lensGlass(CircleShape)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = addSource,
                            indication = GlassFocusIndication,
                            role = Role.Button,
                            onClickLabel = "Add a task",
                        ) { home.show(HomeCard.Add(PrivateTasks.appDay().toEpochDay()), "add", 50.dp) { AddWords() } },
                ) { AddWords() }
            }
        }
        TicketStack(
            cur, next, prev, after, open.size,
            late = { book.late(it, today, nowMin) },
            earlier = left.isNotEmpty(),
            onComplete = { t, at ->
                val nextId = next?.id
                val r = PrivateTasks.change(c) { it.toggle(t.id, Clock.ms()) }
                if (r is TaskBook.Result.Ok) {
                    home.undo = r.undo
                    frontId = nextId
                    home.show(HomeCard.Done, null, 50.dp, at) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { FrostIcon(Glyph.CHECK, size = 20.dp) } }
                }
                r is TaskBook.Result.Ok
            },
            onBrowse = { forward -> frontId = (if (forward) next else prev)?.id },
            onEdit = { t -> home.show(HomeCard.Task(t.id), "ticket", 22.dp) { TicketWords(t, open.size, false) } },
            arrival = arrival,
        )
        // A completed task's pill says it first; this line stays for the rest of its time.
        home.undo?.takeIf { !home.done }?.let { u ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(u.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo: ${u.message}") { undoTask(c, home) }
            }
        }
        if (left.isNotEmpty()) {
            TideButton(
                "${left.size} left from " + if (left.all { it.day == day - 1 }) "yesterday" else "earlier days",
                style = TideButtonStyle.QUIET,
                onClickLabel = "Show tasks left from earlier days",
            ) { yesterday = true }
        }
        if (PrivateTasks.unavailable) {
            Text(
                "Tasks can't be saved on this phone right now. Changes last until the app closes.",
                Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.attention,
            )
        }
    }

    if (yesterday) YesterdaySheet(onMoved = { home.undo = it }, onClose = { yesterday = false })
}

@Composable
private fun TasksTitle(modifier: Modifier = Modifier) {
    Row(modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("My Tasks", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Pal.text)
        TideChevron()
        FrostIcon(Glyph.LOCK, size = 16.dp, ink = Pal.dim)
        Text("Private", style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 1)
    }
}

@Composable
private fun AddWords() {
    Row(
        Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FrostIcon(Glyph.PLUS, size = 16.dp)
        Text("Add", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
    }
}

/** A ticket on its way out of the front slot: browsed away, or completed (with its checkmark). */
private class Leaving(val task: PrivateTask, val count: Int, val done: Boolean, x: Float) {
    var x by mutableFloatStateOf(x)
    var fade by mutableFloatStateOf(1f)
    var check by mutableFloatStateOf(0f)
}

/**
 * The front ticket, the next one waiting behind it in sage, and (while a swipe goes on) the ticket that
 * swipe would bring in. Left browses to the next ticket, right to the previous one; neither ever
 * completes anything. The front ticket follows the finger 1:1 with a little tilt, staying readable;
 * the incoming ticket straightens progressively during the drag. Let go: far enough or flicked (and not
 * flicked back), the incoming one settles into the front slot with a little give; otherwise the front
 * one springs back. A new touch grabs the front ticket wherever it is (mid spring-back included), and
 * tickets already on their way out keep going, so nothing ever waits, jumps or queues. Tapping the sage
 * corner does exactly what a committed left swipe does. A task added from the sheet settles into the
 * front slot ([arrival]). One readable ticket, one angled peek, fixed height.
 */
@Composable
private fun TicketStack(
    cur: PrivateTask?,
    next: PrivateTask?,
    prev: PrivateTask?,
    after: PrivateTask?,
    count: Int,
    /** Past its due time. */
    late: (PrivateTask) -> Boolean,
    /** Tasks from earlier days are still open: an empty stack is then not "all caught up". */
    earlier: Boolean,
    /** Marks the task done, from the checkbox at this place in the root; false if that didn't happen (then nothing animates). */
    onComplete: (PrivateTask, Rect) -> Boolean,
    /** Browse: true = to the next ticket, false = to the previous one. Only the front ticket changes. */
    onBrowse: (forward: Boolean) -> Unit,
    onEdit: (PrivateTask) -> Unit,
    /** Bumped when a newly added task has just been put in front. */
    arrival: Int,
) {
    val reduce = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // The front ticket's sideways position (px), how far it has come forward from the peek (1 = in
    // place), and how far a newly added ticket has settled in (1 = in place).
    val off = remember { mutableFloatStateOf(0f) }
    val ent = remember { mutableFloatStateOf(1f) }
    val arrive = remember { mutableFloatStateOf(1f) }
    val leaving = remember { mutableStateListOf<Leaving>() }
    val offJob = remember { arrayOfNulls<Job>(1) }
    val entJob = remember { arrayOfNulls<Job>(1) }
    val widthPx = remember { floatArrayOf(1f) }
    val curNow by rememberUpdatedState(cur)
    val nextNow by rememberUpdatedState(next)
    val countNow by rememberUpdatedState(count)
    val reduceNow by rememberUpdatedState(reduce)
    val browseNow by rememberUpdatedState(onBrowse)
    val completeNow by rememberUpdatedState(onComplete)
    // Previous and next are different tickets only with three or more; with two they are the same one.
    val prevDistinct = prev != null && prev.id != next?.id
    // The sage corner's press (0.3.7): it rises a little and brightens while held, and settles back on
    // release (as that ticket comes forward) or when the press is cancelled (a swipe or scroll took over).
    val peekSource = remember { MutableInteractionSource() }
    val lift = remember { Animatable(0f) }
    LaunchedEffect(peekSource) {
        val presses = ArrayList<PressInteraction.Press>(1)
        // The wanted state is kept here, not read from lift.targetValue: a quick tap sends Press and
        // Release together, before the first animation has started, and must still end at rest.
        var want = 0f
        var job: Job? = null
        peekSource.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> presses += i
                is PressInteraction.Release -> presses -= i.press
                is PressInteraction.Cancel -> presses -= i.press
            }
            val to = if (presses.isNotEmpty()) 1f else 0f
            if (to != want) {
                want = to
                job?.cancel()
                job = launch { lift.animateTo(to, tween(if (to > 0f) 90 else 180, easing = Motion.Settle)) }
            }
        }
    }
    /** The lift in px for [lift] = [l]; none with reduced motion (the highlight alone shows the press). */
    fun liftPx(l: Float) = if (reduceNow) 0f else -l * with(density) { PeekLift.toPx() }

    /** How far the incoming ticket has straightened for the front one at [x]. */
    fun progress(x: Float) = if (countNow > 1) (abs(x) / (widthPx[0] * 0.5f)).coerceIn(0f, 1f) else 0f

    fun setOff(job: Job?) { offJob[0]?.cancel(); offJob[0] = job }
    fun setEnt(job: Job?) { entJob[0]?.cancel(); entJob[0] = job }

    /** Sends a ticket out of the front slot; it removes itself when it is gone (never more than three). */
    fun leave(lv: Leaving, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        while (leaving.size >= 3) leaving.removeAt(0)
        leaving += lv
        scope.launch {
            try { block() } finally { leaving.remove(lv) }
        }
    }

    /** The incoming ticket settles into the front slot from [from], with a little elastic give. */
    fun settleIn(from: Float) {
        ent.floatValue = from
        setEnt(scope.launch { animate(from, 1f, animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f)) { v, _ -> ent.floatValue = v } })
    }

    /** The incoming ticket comes forward; the front one leaves toward [dir] (-1 left, 1 right) from where it is. */
    fun commit(forward: Boolean, dir: Float, velocity: Float) {
        val old = curNow ?: return
        val w = widthPx[0]
        val x = off.floatValue
        val p = progress(x)
        setOff(null)
        arrive.floatValue = 1f
        browseNow(forward) // browsing: only the front ticket changes
        off.floatValue = 0f
        if (reduceNow) { setEnt(null); ent.floatValue = 1f; return }
        settleIn(p)
        val lv = Leaving(old, countNow, done = false, x = x)
        leave(lv) {
            val target = dir * w * 1.15f
            val speed = maxOf(abs(velocity), 2400f * density.density / 2.6f)
            val ms = ((abs(target - x) / speed) * 1000f).toInt().coerceIn(120, 240)
            animate(x, target, animationSpec = tween(ms, easing = LinearOutSlowInEasing)) { v, _ -> lv.x = v }
        }
    }

    /** A cancelled or too-short drag: back to the slot with a little give, keeping the finger's speed. */
    fun springBack(velocity: Float) {
        if (reduceNow) { setOff(null); off.floatValue = 0f; return }
        val from = off.floatValue
        setOff(scope.launch { animate(from, 0f, velocity, spring(dampingRatio = 0.62f, stiffness = 520f)) { v, _ -> off.floatValue = v } })
    }

    /** The sage corner, or TalkBack's "Next task": exactly a committed swipe to the left. */
    fun browseTap(forward: Boolean) {
        if (countNow <= 1) return
        commit(forward, if (forward) -1f else 1f, 0f)
    }

    /** The round button: done now; a quick checkmark, then the ticket slips away and the next settles in. */
    fun complete(t: PrivateTask, at: Rect) {
        val hadNext = nextNow != null
        if (!completeNow(t, at)) return // the task is marked done at once; what follows only shows it
        val x = off.floatValue
        setOff(null)
        off.floatValue = 0f
        arrive.floatValue = 1f
        setEnt(null)
        ent.floatValue = if (hadNext && !reduceNow) 0f else 1f
        val lv = Leaving(t, countNow, done = true, x = x)
        leave(lv) {
            animate(0f, 1f, animationSpec = tween(if (reduceNow) 0 else 150, easing = Motion.Settle)) { v, _ -> lv.check = v }
            if (hadNext && !reduceNow) settleIn(0f)
            animate(1f, 0f, animationSpec = tween(if (reduceNow) 150 else 220, easing = LinearEasing)) { v, _ -> lv.fade = v }
        }
    }

    // A task just added: the ticket that was in front fades out where it is while the new one settles in.
    val shown = remember { arrayOfNulls<PrivateTask>(1) }
    val ghostFade = remember { mutableFloatStateOf(0f) }
    val ghost = remember(arrival) {
        val g = if (arrival == 0) null else shown[0]?.takeIf { it.id != cur?.id }
        if (arrival != 0) {
            // Set before this frame is drawn, so the new ticket never shows a frame early at rest.
            arrive.floatValue = if (reduce) 1f else 0f
            ghostFade.floatValue = if (g != null && !reduce) 1f else 0f
        }
        g
    }
    SideEffect { shown[0] = cur }
    LaunchedEffect(arrival) {
        if (arrival == 0) return@LaunchedEffect
        setOff(null); off.floatValue = 0f
        setEnt(null); ent.floatValue = 1f
        if (reduce) { arrive.floatValue = 1f; ghostFade.floatValue = 0f; return@LaunchedEffect }
        launch { animate(ghostFade.floatValue, 0f, animationSpec = tween(160, easing = LinearEasing)) { v, _ -> ghostFade.floatValue = v } }
        animate(arrive.floatValue, 1f, animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f)) { v, _ -> arrive.floatValue = v }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(TicketTop + scaled(TicketH))
            .pointerInput(Unit) {
                val fling = 650.dp.toPx() // px per second
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Grab the front ticket where it is: a spring-back still running stops under the finger.
                    setOff(null)
                    if (curNow == null) return@awaitEachGesture
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    val resist = { r: Float -> if (countNow > 1) r else r * 0.3f }
                    val unresist = { o: Float -> if (countNow > 1) o else o / 0.3f }
                    val grabbed = off.floatValue
                    var raw = unresist(grabbed)
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { ch, over ->
                        ch.consume()
                        raw += over
                    }
                    if (start == null) {
                        // A tap, or the page scrolling: a ticket caught mid spring-back finishes its way home.
                        if (off.floatValue != 0f) springBack(0f)
                        return@awaitEachGesture
                    }
                    tracker.addPosition(start.uptimeMillis, start.position)
                    off.floatValue = resist(raw)
                    val ended = horizontalDrag(start.id) { ch ->
                        raw += ch.positionChange().x
                        off.floatValue = resist(raw)
                        tracker.addPosition(ch.uptimeMillis, ch.position)
                        ch.consume()
                    }
                    val v = if (ended) tracker.calculateVelocity().x else 0f
                    val x = off.floatValue
                    val w = widthPx[0]
                    val flickedBack = abs(v) > fling && sign(v) != sign(x)
                    val committed = ended && countNow > 1 && !flickedBack &&
                        (abs(x) > w * 0.30f || (abs(v) > fling && abs(x) > 12.dp.toPx()))
                    // Left (x < 0) goes to the next ticket, right to the previous one.
                    if (committed) commit(forward = x < 0f, dir = sign(x), velocity = v) else springBack(if (ended) v else 0f)
                }
            },
    ) {
        widthPx[0] = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val w = widthPx[0]
        val slot = Modifier.padding(top = TicketTop)
        if (cur == null) {
            // Nothing left: the empty state shows as the last completed ticket fades away.
            Box(slot.graphicsLayer { alpha = 1f - (leaving.lastOrNull { it.done }?.fade ?: 0f) }) { EmptyTicket(earlier) }
        } else {
            // Waits behind the incoming ticket during a left swipe, so the peek is never empty.
            if (after != null) {
                Ticket(
                    after, count, null, null,
                    slot.clearAndSetSemantics {}.ticketLayer {
                        val x = off.floatValue
                        alpha = if (ent.floatValue < 1f || x >= 0f) 0f else progress(x)
                        peekPose(0f)
                    },
                    sage = { 1f },
                    seen = { ent.floatValue >= 1f && off.floatValue < 0f },
                )
            }
            // The incoming ticket: next for a left swipe (and at rest, as the sage peek), previous for a
            // right swipe. Behind the sage wash the two look the same, so the switch is never seen.
            if (next != null) {
                Ticket(
                    next, count, null, null,
                    slot.clearAndSetSemantics {}.ticketLayer {
                        val x = off.floatValue
                        val mine = x <= 0f || !prevDistinct
                        alpha = if (mine) ent.floatValue.coerceIn(0f, 1f) else 0f
                        peekPose(if (mine) progress(x) else 0f)
                        if (mine) translationY = liftPx(lift.value)
                    },
                    sage = { if (off.floatValue <= 0f || !prevDistinct) 1f - progress(off.floatValue) else 1f },
                    lit = { lift.value },
                )
            }
            if (prevDistinct) {
                Ticket(
                    prev!!, count, null, null,
                    slot.clearAndSetSemantics {}.ticketLayer {
                        val x = off.floatValue
                        alpha = if (x > 0f) ent.floatValue.coerceIn(0f, 1f) else 0f
                        peekPose(if (x > 0f) progress(x) else 0f)
                    },
                    sage = { if (off.floatValue > 0f) 1f - progress(off.floatValue) else 1f },
                    seen = { off.floatValue > 0f },
                )
            }
            Ticket(
                cur, count,
                onComplete = { complete(cur, it) },
                onEdit = { onEdit(cur) },
                modifier = slot
                    .ticketLayer {
                        val e = ent.floatValue
                        val x = off.floatValue
                        // Coming forward from the peek (with a little overshoot), and/or under the finger.
                        // Tapped from the corner: it starts from the corner's lift and settles down from it.
                        if (e != 1f) {
                            peekPose(e)
                            translationY = liftPx(lift.value) * (1f - e).coerceIn(0f, 1f)
                        }
                        translationX = x
                        rotationZ += x / w * 6f
                        alpha = 1f - (abs(x) / w).coerceIn(0f, 1f) * 0.5f
                        val a = arrive.floatValue
                        if (a != 1f) {
                            // A new task settles into the slot: rises a little, grows to size, one soft overshoot.
                            alpha *= (a * 1.6f).coerceIn(0f, 1f)
                            val s = 0.94f + 0.06f * a
                            scaleX *= s
                            scaleY *= s
                            translationY += (1f - a) * 14.dp.toPx()
                        }
                    }
                    .semantics {
                        if (count > 1) customActions = listOf(
                            CustomAccessibilityAction("Next task") { browseTap(true); true },
                            CustomAccessibilityAction("Previous task") { browseTap(false); true },
                        )
                    },
                sage = { 1f - ent.floatValue.coerceIn(0f, 1f) },
                late = late(cur),
            )
            // The ticket that was in front when a new one was added: fades out where it is.
            if (ghost != null && ghostFade.floatValue > 0f) {
                Ticket(ghost, count, null, null, slot.clearAndSetSemantics {}.ticketLayer { alpha = ghostFade.floatValue })
            }
            // The sage corner peeking above the front ticket: a tap brings that ticket forward.
            if (next != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .width(minOf(maxWidth * 0.42f, 180.dp))
                        .height(TicketTop + 8.dp)
                        // Its press shows on the sage ticket itself (lift, highlight); only browses, never completes.
                        .clickable(interactionSource = peekSource, indication = null) { browseTap(true) }
                        .clearAndSetSemantics {},
                )
            }
        }
        for (lv in leaving) {
            key(lv) {
                Ticket(
                    lv.task, lv.count, null, null,
                    slot.clearAndSetSemantics {}.ticketLayer {
                        val x = lv.x
                        val f = lv.fade
                        translationX = x
                        rotationZ = x / w * 6f
                        alpha = (1f - (abs(x) / w).coerceIn(0f, 1f) * 0.6f) * f
                        if (lv.done) {
                            // Slips away: a touch smaller and lower as it fades.
                            val s = 1f - (1f - f) * 0.04f
                            scaleX = s
                            scaleY = s
                            translationY = (1f - f) * 8.dp.toPx()
                        }
                    },
                    check = { lv.check },
                )
            }
        }
    }
}

/**
 * One ticket in the lens finish: translucent cream glass (smoked glass in the dark look) with the
 * perforated stub. Without [onComplete] and [onEdit] it is a picture only (the ones behind the front).
 * [sage] (read while drawing) washes it in muted sage and hides its words: 1 while it waits behind.
 * [check] (read while drawing) fills the round button and draws its checkmark: 1 once completed.
 */
@Composable
private fun Ticket(
    t: PrivateTask,
    count: Int,
    onComplete: ((Rect) -> Unit)?,
    onEdit: (() -> Unit)?,
    modifier: Modifier = Modifier,
    sage: () -> Float = { 0f },
    check: () -> Float = { 0f },
    /** (Read while drawing) brightens the sage wash and its edge light: 1 while the sage corner is held. */
    lit: () -> Float = { 0f },
    late: Boolean = false,
    /** (Read while drawing) false while its layer is fully see-through: its glass then stands still. */
    seen: (() -> Boolean)? = null,
) {
    val shape = remember { TicketShape(TicketStub, TicketCorner) }
    val dark = Look.dark.value
    val perforation = Pal.text.copy(alpha = 0.22f)
    val ring = Pal.text.copy(alpha = 0.85f)
    val green = Pal.green
    val onGreen = Pal.onGreen
    val discVeil = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.55f)
    val discPath = remember { Path() }
    val (sageTop, sageBottom) = sageColors(dark)
    val sageLine = sageEdge(dark)
    val sageLight = Color.White.copy(alpha = if (dark) 0.12f else 0.30f)
    Box(
        modifier
            .fillMaxWidth()
            .height(scaled(TicketH))
            .lensGlass(shape, LensBed.WALL, tint = ticketTint(dark), corner = TicketCorner, seen = seen)
            .drawWithCache {
                val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
                val cut = LensCut(shape, size, this)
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
                        val l = lit().coerceIn(0f, 1f)
                        // The glass clips to the ticket already.
                        drawPath(cut.box, sageBrush, alpha = 0.95f * k)
                        if (l > 0f) drawPath(cut.box, sageLight, alpha = l * k)
                        // A clearer edge at rest: a sage line just inside the rim (the glass clips the outer half).
                        cut.stroke(this, androidx.compose.ui.graphics.SolidColor(sageLine), k, 2.6.dp.toPx())
                        drawLensEdges(path, dark, 1.05f + 0.35f * l, alpha = k, cut = cut)
                    }
                }
            },
    ) {
        Row(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - sage().coerceIn(0f, 1f) }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(TicketStub).fillMaxHeight(), contentAlignment = Alignment.Center) {
                val box = remember { arrayOf(Rect.Zero) }
                Box(
                    Modifier
                        .size(48.dp)
                        .onGloballyPositioned { box[0] = it.boundsInRoot() }
                        .clip(CircleShape)
                        .then(
                            if (onComplete != null) Modifier.clickable(role = Role.Checkbox, onClickLabel = "Complete") { onComplete(box[0]) }
                                .semantics { contentDescription = "Complete ${t.title}" }
                            else Modifier
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    // The round checkbox on a small glass disc (the lens edge light), drawn in the same canvas.
                    Canvas(Modifier.size(28.dp)) {
                        val k = check().coerceIn(0f, 1f)
                        val r = size.minDimension / 2f
                        val stroke = 1.8.dp.toPx()
                        if (k < 1f) {
                            discPath.reset()
                            discPath.addOval(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
                            drawCircle(discVeil, r, alpha = 1f - k)
                            drawLensEdges(discPath, dark, 0.75f, alpha = 1f - k)
                        }
                        if (k > 0f) drawCircle(green, r, alpha = k)
                        drawCircle(if (k > 0f) lerp(ring, green, k) else ring, r - stroke / 2f, style = Stroke(stroke))
                        if (k > 0f) {
                            // The tick draws itself: down to the corner, then up.
                            val w = size.width
                            val a = Offset(w * 0.28f, w * 0.52f)
                            val b = Offset(w * 0.44f, w * 0.67f)
                            val e = Offset(w * 0.73f, w * 0.36f)
                            val s1 = (k / 0.4f).coerceIn(0f, 1f)
                            val s2 = ((k - 0.4f) / 0.6f).coerceIn(0f, 1f)
                            val ts = 2.2.dp.toPx()
                            drawLine(onGreen, a, a + (b - a) * s1, ts, cap = StrokeCap.Round)
                            if (s2 > 0f) drawLine(onGreen, b, b + (e - b) * s2, ts, cap = StrokeCap.Round)
                        }
                    }
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(if (onEdit != null) Modifier.clickable(onClickLabel = "Edit task", role = Role.Button) { onEdit() }.lensSource("ticket") else Modifier),
            ) { TicketWords(t, count, late) }
        }
    }
}

/** A ticket's title, count and due time or note. */
@Composable
private fun TicketWords(t: PrivateTask, count: Int, late: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(start = 16.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                t.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp),
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text("$count open", style = MaterialTheme.typography.labelLarge, color = Pal.dim, maxLines = 1)
        }
        when {
            t.due >= 0 -> Text("Due ${Night.fmtMin(t.due)}", style = MaterialTheme.typography.bodyMedium, color = if (late) Pal.attention else Pal.dim)
            t.note.isNotBlank() -> Text(t.note, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Cream over the light glass, smoke over the dark glass. */
private fun ticketTint(dark: Boolean) =
    if (dark) Color(0xFF0B0908).copy(alpha = 0.22f) else Color(0xFFFFF0DA).copy(alpha = 0.24f)

/** No open tasks today. With some still open from [earlier] days, no green tick. */
@Composable
private fun EmptyTicket(earlier: Boolean) {
    val shape = remember { TicketShape(TicketStub, TicketCorner) }
    val perforation = Pal.text.copy(alpha = 0.18f)
    Row(
        Modifier
            .fillMaxWidth()
            .height(scaled(TicketH))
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
            if (earlier) FrostGlyph(Glyph.CALENDAR, tone = FrostTone.NEUTRAL, size = 34.dp, circle = true)
            else FrostGlyph(Glyph.CHECK, tone = FrostTone.DONE, size = 34.dp, circle = true)
        }
        Text(
            if (earlier) "Nothing left for today." else "All caught up.",
            Modifier.padding(start = 16.dp, end = 18.dp).widthIn(min = 0.dp),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp),
            fontWeight = FontWeight.SemiBold,
            color = Pal.text,
        )
    }
}
