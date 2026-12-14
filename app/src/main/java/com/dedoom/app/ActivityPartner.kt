package com.dedoom.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt

/*
 * Activity › Me / Partner (0.3.9). Partner shows only what the partner's phone chose to share: each
 * shared routine on the chosen day as Done (with its time), Missed, Excused or Upcoming. Nothing is
 * inferred here: a routine the partner's phone didn't report is "Not logged", never Missed, and stale
 * or missing data never turns into Missed. No private tasks or Adjust today reasons are ever sent.
 */

/** Me / Partner: two segments on one glass lens, like the theme switch. */
@Composable
internal fun MePartnerSwitch(partner: Boolean, onPick: (Boolean) -> Unit) {
    val reduce = rememberReducedMotion()
    val t by animateFloatAsState(
        if (partner) 1f else 0f,
        if (reduce) snap() else spring(dampingRatio = 0.8f, stiffness = 700f),
        label = "segment",
    )
    val seg = 112.dp
    Box(Modifier.lensGlass(CircleShape).padding(3.dp).selectableGroup()) {
        Box(
            Modifier
                .offset { IntOffset((t * (seg + 2.dp).toPx()).roundToInt(), 0) }
                .size(width = seg, height = 44.dp)
                .lensGlass(CircleShape, LensBed.INSET, tint = Pal.green.copy(alpha = 0.14f)),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Segment("Me", !partner, seg) { onPick(false) }
            Segment("Partner", partner, seg) { onPick(true) }
        }
    }
}

/**
 * Activity | Logs (0.4.0), under the date in Activity › Me: the same glass segments as [MePartnerSwitch],
 * smaller, so it reads as a filter of Me rather than a third place.
 */
@Composable
internal fun ActivityLogsSwitch(logs: Boolean, onPick: (Boolean) -> Unit) {
    val reduce = rememberReducedMotion()
    val t by animateFloatAsState(
        if (logs) 1f else 0f,
        if (reduce) snap() else spring(dampingRatio = 0.8f, stiffness = 700f),
        label = "logs-segment",
    )
    val seg = 96.dp
    val h = 38.dp
    Box(Modifier.lensGlass(CircleShape).padding(3.dp).selectableGroup()) {
        Box(
            Modifier
                .offset { IntOffset((t * (seg + 2.dp).toPx()).roundToInt(), 0) }
                .size(width = seg, height = h)
                .lensGlass(CircleShape, LensBed.INSET, tint = Pal.green.copy(alpha = 0.14f)),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Segment("Activity", !logs, seg, h) { onPick(false) }
            Segment("Logs", logs, seg, h) { onPick(true) }
        }
    }
}

@Composable
private fun Segment(text: String, selected: Boolean, width: Dp, height: Dp = 44.dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = width, height = height)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) TextMain else TextSecondary,
            // The compact switch keeps one line; Me / Partner is as before.
            maxLines = if (height < 44.dp) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Asks Activity to open on Partner (Partner › View activity). Bumped; the tab and Activity both follow it. */
object ActivityNav {
    val showPartner = androidx.compose.runtime.mutableIntStateOf(0)
    /** The last request the tab switch, and the Activity tab, acted on (each acts once). */
    var tabHandled = 0
    var bodyHandled = 0
}

/**
 * The partner's shared routines on [day], or the state that explains why there are none: not linked,
 * no update received yet, no routines shared, or no data for this date. The heading and the card are one
 * column, so the heading never sits over the first row (0.3.10 drew both in the same box).
 */
@Composable
internal fun PartnerActivity(day: LocalDate, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(30_000)
    val today = Clock.today()
    val linked = Link.paired(c)
    val w = if (linked) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (linked && w != null && w.sharing.isNotEmpty()) {
            Text(
                "Shared routines",
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = TextMain,
            )
        }
        Column(Modifier.fillMaxWidth().liquidGlass(TideHeroShape).padding(vertical = 10.dp)) {
            when {
                !linked -> {
                    Message("Not linked yet", null)
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                        TideButton("Link partner", style = TideButtonStyle.SECONDARY) { open(Page.LINK) }
                    }
                }
                w == null -> Message("No update received yet", "Their phone hasn't sent anything since you linked.")
                w.sharing.isEmpty() -> Message("No routines shared", "$name hasn't chosen any routines to share.")
                else -> {
                    val rows = ShareCore.forDay(w.routines, w.sharing, day)
                    if (rows.isEmpty()) {
                        Message("No data for this date", "Nothing was sent for this day: none scheduled, or outside the two weeks their phone sends.")
                    } else {
                        rows.forEachIndexed { i, r ->
                            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = Dp.Hairline, color = Hairline)
                            PartnerRow(r, ShareCore.shown(r, today))
                        }
                    }
                }
            }
            if (linked && w != null) {
                val last = Sync.lastSync(c)
                val stale = AppTimeView.stale(last, Clock.ms())
                Text(
                    "Last update from $name: ${ago(last)}" + if (stale) " · may be out of date" else "",
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stale) TideAttention else TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun Message(title: String, text: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TextMain)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    }
}

@Composable
private fun PartnerRow(r: SharedRoutine, s: SharedStatus) {
    val id = RoutineId.of(r.id) ?: return
    val (tone, ink) = when (s) {
        SharedStatus.DONE -> FrostTone.DONE to TideDone
        SharedStatus.MISSED -> FrostTone.WARN to TideAttention
        SharedStatus.EXCUSED -> FrostTone.NEUTRAL to TextSecondary
        // Upcoming is neutral: nothing has happened yet, good or bad.
        SharedStatus.UPCOMING -> FrostTone.NEUTRAL to TextSecondary
        SharedStatus.NOT_LOGGED -> FrostTone.NEUTRAL to TextSecondary
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LensGlyph(id.glyph(), tone, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(id.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = TextMain)
            Text(
                ShareCore.line(r, { Night.fmtTime(it) }, s),
                style = MaterialTheme.typography.bodyMedium,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
