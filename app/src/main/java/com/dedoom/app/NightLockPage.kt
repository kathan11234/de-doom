package com.dedoom.app

import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDate

/**
 * Night Lock, the only place to manage it (Settings has Bedtime instead): tonight's lock as this phone
 * enforces it, with "Lock starts at" and "Lock ends at" together at the top (build 62), a one-night change of
 * its own, then the weekly start plan (the cutoff for each week, its start date and restart).
 */
@Composable
internal fun NightLockPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    val say: (NightSchedule.Result) -> Unit = { r ->
        Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
        if (r.ok) changed()
    }
    val now = Night.now()
    val tonight = Night.morningOf(now)
    val week = Night.rampWeek(c, tonight) + 1
    val ramp = Store.cutoffRamp(c)
    val end = Store.nightEndMin(c)
    PageColumn(bottom) {
        TonightNightLock(v, onChanged = changed)
        TideNote(
            "Locked apps close at the start time and open again at the end time, or earlier with your morning check. " +
                if (week >= ramp.size) "You're on the final start time." else "Week $week of ${ramp.size}."
        )
        // A partner's change to the weekly plan: who, why and when, above the plan.
        Controls.version.intValue
        Controls.history(c).firstOrNull { it.dir == CtlCore.Dir.IN && it.area == Area.NIGHT.key && it.st == CtlCore.St.OK && it.what.startsWith("Night Lock weekly plan") }?.let { h ->
            TideNote(
                "Weekly plan changed by ${mid(Sync.partnerName(c))}, ${atText(h.at)}" + (if (h.reason.isNotBlank()) ". Reason: ${h.reason}" else "") + ".",
                Pal.attention,
            )
        }
        TideGroup("Weekly start plan") {
            Text(
                "When the lock starts. It moves earlier each week, then stays at the last one.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
            )
            ramp.forEachIndexed { i, m ->
                if (i > 0) TideDivider()
                TimeRow("Week ${i + 1}" + if (i == ramp.size - 1) "+" else "", m) { new ->
                    // New starts only from 9:00 pm to 9:00 am (build 61), and before the end time (build 62); a
                    // time saved earlier stays as it is. A night already begun keeps its times.
                    say(NightSchedule.setPlan(c, ramp.toMutableList().also { it[i] = new }))
                }
            }
            Text(
                CutoffWindow.TEXT + if (end >= 0) " The lock ends by ${Night.fmtMin(end)} every morning (Lock ends at, above)."
                else " The morning unlock on days without an alarm stays at ${Night.fmtMin(Store.noAlarmUnlockMin(c))}.",
                Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Pal.dim,
            )
            TideDivider()
            TideRow("Week 1 started", subtitle = "${CtlCore.dayShort(Store.rampStart(c))}. Restarting also restarts the workout plan's weeks.")
            TideButton(
                "Restart plan from today",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                style = TideButtonStyle.SECONDARY,
            ) { say(NightSchedule.restartPlan(c)) }
        }
        // Build 67: moved here from Settings › Routines › Morning. Used only while no end time is saved.
        if (end < 0) {
            TideGroup("Days without a wake alarm") {
                TimeRow("Lock ends at", Store.noAlarmUnlockMin(c)) {
                    NightSchedule.setNoAlarmUnlock(c, it)?.let { msg -> Toast.makeText(c, msg, Toast.LENGTH_LONG).show() }
                    Scheduler.scheduleAll(c)
                    Enforcer.apply(c)
                    changed()
                }
            }
        }
    }
}

/**
 * Tonight's Night Lock: whether it is scheduled, on or off, "Lock starts at" and "Lock ends at" with tonight's actual
 * times (what the lock uses: [NightShare.tonightView], [Night.autoEnd]), who changed the start (and the partner's
 * reason, in full), the phone-free time before Bedtime if one is set, and Change tonight's cutoff, which opens in the
 * card itself (no sheet), in the weekly plan's own time pill and glass buttons. "Lock ends at" opens the time picker
 * and saves the end for every morning ([NightSchedule.setEnd]). Redrawn each minute and whenever a change arrives.
 */
@Composable
private fun TonightNightLock(planVersion: Int, onChanged: () -> Unit) {
    val c = LocalContext.current
    val nv = NightShare.version.intValue
    // A partner's change (Lock ends at, the weekly plan) arrives through Partner controls.
    val cv = Controls.version.intValue
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            tick++
        }
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    val (morning, t) = remember(planVersion, nv, tick, Sync.version.intValue) { NightShare.tonightView(c) }
    val nowMs = Clock.ms()
    val testOn = nowMs < Store.testNightUntil(c)
    val fmt: (Long) -> String = { Night.fmtTime(it) }
    val who = when (t.source) {
        NightShareCore.Source.PARTNER -> "Changed by ${Roles.PARTNER_MID}"
        NightShareCore.Source.SELF -> "Changed by you"
        NightShareCore.Source.PLAN -> null
    }
    val status = listOfNotNull(
        when (t.state) {
            NightShareCore.State.ACTIVE -> "Active since ${fmt(t.since)}"
            NightShareCore.State.OFF -> "Off tonight"
            NightShareCore.State.SCHEDULED -> "Scheduled"
        },
        who,
    ).joinToString(" · ")
    // A night that had begun when the schedule was edited keeps its times; the settings count from the next one.
    val held = remember(planVersion, nv, cv, tick, morning) { Night.held(c, morning) }
    val endMin = remember(planVersion, cv) { Store.nightEndMin(c) }
    val endBy = remember(planVersion, cv) { Store.nightEndByPartner(c) }
    val endAt = remember(planVersion, nv, cv, tick, morning) { Night.millis(Night.autoEnd(c, morning)) }
    val next = remember(planVersion, nv, cv, tick, morning, held) {
        held?.let {
            val n = morning.plusDays(1)
            val s = Night.millis(Night.planStart(c, n))
            val e = Night.millis(Night.settingsEnd(c, n))
            if (s - Night.millis(n.minusDays(1).atStartOfDay()) != it.start - Night.millis(morning.minusDays(1).atStartOfDay()) ||
                e - Night.millis(n.atStartOfDay()) != it.end - Night.millis(morning.atStartOfDay())
            ) s to e else null
        }
    }
    // The weekly plan's own cutoff, to tell a penalty's earlier start from the plan.
    val base = remember(planVersion, morning) { Night.millis(RulesCore.startAt(morning, Night.cutoffMin(c, morning))) }
    // An approved exam night starts at the time the partner picked.
    val exam = remember(planVersion, nv, cv, tick, morning) { Night.examMin(c, morning) }
    val earlier = if (held != null || exam != null) 0 else ((base - t.planned) / 60_000).coerceAtLeast(0)
    val plan = (if (exam != null) "Exam night ${fmt(t.planned)}" else "Weekly plan ${fmt(t.planned)}") +
        if (earlier > 0) " (${NightShareCore.fmtGap(earlier)} earlier: penalty)" else ""
    val source = when (t.source) {
        NightShareCore.Source.PLAN -> when {
            held != null -> "From your weekly plan, as it was when tonight began"
            exam != null -> "Exam night: the time ${Roles.PARTNER_MID} picked · no quick passes"
            earlier > 0 -> "From your weekly plan, ${NightShareCore.fmtGap(earlier)} earlier (penalty)"
            else -> "From your weekly plan"
        }
        NightShareCore.Source.SELF -> listOfNotNull(
            if (t.setAt > 0) "You set it at ${fmt(t.setAt)}" else "You set it",
            "tonight only",
            plan,
        ).joinToString(" · ")
        NightShareCore.Source.PARTNER -> listOfNotNull(
            if (t.state == NightShareCore.State.OFF && t.off > 0) "Turned off at ${fmt(t.off)}" else null,
            if (t.setAt > 0) "Changed at ${fmt(t.setAt)}" else null,
            "tonight only",
            plan,
        ).joinToString(" · ")
    }
    val bed = Store.bedtimeMin(c)
    val gap = if (bed >= 0 && t.state != NightShareCore.State.OFF) NightShareCore.gapMin(morning, Night.fromMillis(t.start), bed) else null
    val locked = t.state == NightShareCore.State.ACTIVE || testOn

    TideGroup("Tonight's Night Lock") {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp).semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FrostIcon(Glyph.MOON, size = 24.dp, modifier = Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(status, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
                if (t.source == NightShareCore.Source.PARTNER) {
                    Text(
                        t.reason?.let { "Reason: $it" } ?: "No reason provided",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (t.reason != null) Pal.text else Pal.dim,
                    )
                }
                if (testOn) Text("Test lock on · ${Night.fmtWait(Store.testNightUntil(c) - nowMs)} left", style = MaterialTheme.typography.bodyMedium, color = Pal.greenInk)
            }
        }
        TideDivider()
        NightTimeRow(
            "Lock starts at", fmt(t.start), source,
            onClickLabel = "Change tonight's Night Lock cutoff",
            onClick = if (locked) null else ({ editing = true }),
        )
        TideDivider()
        NightTimeRow(
            "Lock ends at", fmt(endAt), "Unlocks by this time. The wake check can unlock earlier.",
            onClickLabel = "Change when Night Lock ends",
        ) {
            val cur = if (endMin >= 0) endMin else Night.fromMillis(endAt).let { it.hour * 60 + it.minute }
            showTimePicker(c, cur) { m ->
                val r = NightSchedule.setEnd(c, m)
                Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
                if (r.ok) onChanged()
            }
        }
        val notes = buildList {
            if (endMin < 0) {
                add(
                    "No end time set: it ends by 12:00 pm on alarm days and ${Night.fmtMin(Store.noAlarmUnlockMin(c))} on other days " +
                        "(Days without a wake alarm, below). Set one to use the same time every morning." to Pal.dim,
                )
            } else {
                add("Every morning, alarm or not. This is the only automatic unlock time." to Pal.dim)
                // Build 63: set by the partner, with their reason.
                endBy?.let { add(("Set by ${Roles.PARTNER_MID}" + if (it.isNotBlank()) ". Reason: $it" else "") to Pal.text) }
            }
            next?.let { (s, e) ->
                add(
                    "Tonight had already begun when the schedule changed, so it keeps these times. " +
                        "From the next night: ${fmt(s)} to ${fmt(e)}." to Pal.attention,
                )
            }
            if (bed >= 0 && t.state != NightShareCore.State.OFF) {
                add(
                    (if (gap != null) "${NightShareCore.fmtGap(gap)} phone-free before bedtime (${Night.fmtMin(bed)})"
                    else "Bedtime ${Night.fmtMin(bed)} is at or before tonight's cutoff: no phone-free time") to
                        (if (gap != null) Pal.greenInk else Pal.attention),
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            notes.forEach { (s, col) -> Text(s, style = MaterialTheme.typography.bodyMedium, color = col) }
        }
        if (endMin >= 0) {
            TideButton(
                "Remove end time",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp),
                style = TideButtonStyle.QUIET,
                onClickLabel = "Remove Night Lock's end time",
            ) {
                val r = NightSchedule.setEnd(c, NightEnd.NOT_SET)
                Toast.makeText(c, r.text, Toast.LENGTH_LONG).show()
                if (r.ok) onChanged()
            }
        }
        val open = editing && !locked
        AnimatedVisibility(
            visible = !open,
            enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        ) {
            Column {
                TideButton(
                    "Change tonight's cutoff",
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = if (locked) 4.dp else 16.dp),
                    style = TideButtonStyle.SECONDARY,
                    enabled = !locked,
                    onClickLabel = "Change tonight's Night Lock cutoff",
                ) { editing = true }
                if (locked) {
                    Text(
                        "Night Lock is on now, so tonight's cutoff can't be changed until it ends.",
                        Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Pal.dim,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = open,
            enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        ) {
            OwnCutoffEditor(morning, t, endAt, onDone = { editing = false })
        }
    }
}

/** A time in the smoked-glass pill, as [TimeRow] shows it, with a line under the label; [onClick] null: shown only. */
@Composable
private fun NightTimeRow(label: String, time: String, sub: String, onClickLabel: String, onClick: (() -> Unit)?) {
    TideRow(label, subtitle = sub, onClick = onClick, onClickLabel = onClickLabel) {
        Text(
            time,
            Modifier
                .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = Pal.text,
        )
    }
}

/**
 * Change tonight's cutoff on this phone, inside the Tonight card: the weekly plan's time pill for a one-night
 * time, then Save for tonight, Use weekly plan tonight (when tonight differs) or Cancel. The plan itself is untouched.
 * [endAt]: when tonight ends by itself; a start at or after it is refused.
 */
@Composable
private fun OwnCutoffEditor(morning: LocalDate, t: NightShareCore.Tonight, endAt: Long, onDone: () -> Unit) {
    val c = LocalContext.current
    var pick by rememberSaveable { mutableIntStateOf(Night.fromMillis(t.start).let { it.hour * 60 + it.minute }) }
    val at = NightShare.startAt(morning, pick)
    val passed = at <= Clock.ms()
    val done: (NightShareCore.OwnNo?, String) -> Unit = { no, ok ->
        Toast.makeText(
            c,
            when (no) {
                null -> ok
                NightShareCore.OwnNo.LOCKED -> "Night Lock is on now. Tonight's cutoff can't be changed until it ends."
                NightShareCore.OwnNo.OUTSIDE -> "That time isn't part of tonight."
                NightShareCore.OwnNo.WINDOW -> CutoffWindow.TEXT
                NightShareCore.OwnNo.AFTER_END -> "Tonight's lock ends at ${Night.fmtTime(endAt)}. Pick a start before it."
            },
            Toast.LENGTH_SHORT,
        ).show()
        onDone()
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        TideDivider()
        TimeRow("Tonight only", pick) { pick = it }
        Text(
            when {
                at >= endAt -> "That's at or after tonight's end (${Night.fmtTime(endAt)}). Pick an earlier start."
                passed -> "That time has passed: Night Lock starts as soon as you save."
                else -> "Your weekly plan (${Night.fmtTime(t.planned)}) and your partner link stay as they are."
            },
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (passed || at >= endAt) Pal.attention else Pal.dim,
        )
        if (t.source != NightShareCore.Source.PLAN) {
            TideButton(
                "Use weekly plan tonight",
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = TideButtonStyle.SECONDARY,
            ) { done(NightShare.setOwn(c, 0), "Tonight follows your weekly plan: ${Night.fmtTime(t.planned)}") }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TideButton("Cancel", Modifier.weight(1f), style = TideButtonStyle.QUIET) { onDone() }
            TideButton("Save for tonight", Modifier.weight(1f)) { done(NightShare.setOwn(c, at), "Tonight's cutoff: ${Night.fmtTime(at)}") }
        }
    }
}

/**
 * Bedtime: when you plan to fall asleep. Only shown next to tonight's cutoff as phone-free time; it changes
 * no lock, alarm or morning check, and it starts unset (never taken from the cutoff).
 */
@Composable
internal fun BedtimePage(bottom: Dp) {
    val c = LocalContext.current
    var bed by remember { mutableIntStateOf(Store.bedtimeMin(c)) }
    val nv = NightShare.version.intValue
    val view = remember(bed, nv) { NightShare.tonightView(c) }
    PageColumn(bottom) {
        TideGroup(null) {
            TideRow(
                "I plan to sleep at",
                subtitle = if (bed < 0) "Not set" else null,
                onClick = {
                    val cur = if (bed >= 0) bed else 0
                    showTimePicker(c, cur) { m ->
                        Store.setBedtimeMin(c, m)
                        bed = Store.bedtimeMin(c)
                    }
                },
                onClickLabel = if (bed < 0) "Set bedtime" else "Change bedtime",
            ) {
                Text(
                    if (bed >= 0) Night.fmtMin(bed) else "Set",
                    Modifier
                        .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = Pal.text,
                )
            }
            if (bed >= 0) {
                val (morning, t) = view
                TideDivider()
                val line = if (t.state == NightShareCore.State.OFF) "Night Lock is off tonight."
                else NightShareCore.gapMin(morning, Night.fromMillis(t.start), bed)
                    ?.let { "Tonight: ${NightShareCore.fmtGap(it)} phone-free (Night Lock ${Night.fmtTime(t.start)})." }
                    ?: "Tonight's Night Lock (${Night.fmtTime(t.start)}) starts at or after your bedtime: no phone-free time."
                TideRow(line)
                TideButton(
                    "Clear bedtime",
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    style = TideButtonStyle.QUIET,
                ) {
                    Store.setBedtimeMin(c, -1)
                    bed = Store.bedtimeMin(c)
                }
            }
        }
        TideNote("Bedtime is only for you: it shows how long you're off your phone before sleep. It doesn't change Night Lock, your alarms or your morning check. Night Lock is in Protect.")
    }
}
