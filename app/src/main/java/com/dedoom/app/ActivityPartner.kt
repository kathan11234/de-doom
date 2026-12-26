package com.dedoom.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt

/*
 * Partner activity: Activity › Partner, and the same view as a page from Partner › their activity. It shows only what the partner's
 * phone chose to share: each shared routine on the chosen day as Done (with its time), Missed, Excused or
 * Upcoming. Nothing is inferred here: a routine the partner's phone didn't report is "Not logged", never
 * Missed, and stale or missing data never turns into Missed. Private tasks are never sent; an excuse's
 * reason shows only in its Activity entry.
 */

/**
 * Activity › Me / Partner: two segments on one glass lens, like the theme switch. Back on the Activity
 * tab in Dec 2026 at the user's ask; Partner › their activity › Activity & logs stays too (the same partner view as a page).
 */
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
 * The date row of Activity (0.4.0): the date chip on the left and, on Me, Activity | Logs on the right.
 * The full switch is used only when it fits beside the widest date label at the current text size, so
 * it never flips as the date changes; otherwise one chip names the view and opens both choices. Either
 * way the row is no taller than the date chip, so hiding the filter (Partner) moves nothing.
 */
@Composable
internal fun DateFilterRow(showFilter: Boolean, logs: Boolean, onPick: (Boolean) -> Unit, dateChip: @Composable () -> Unit) {
    val tm = rememberTextMeasurer()
    val density = LocalDensity.current
    val chipStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    val segStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    fun textDp(t: String, style: TextStyle) = with(density) { tm.measure(t, style, maxLines = 1).size.width.toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        // The date chip's frame (4 + 14 + icon 20 + 10 + 10 + arrow 16 + 12) around its widest label.
        val widestDate = textDp("Yesterday · 30 Dec", chipStyle) + 86.dp
        val a = maxOf(56.dp, textDp("Activity", segStyle) + 28.dp)
        val l = maxOf(56.dp, textDp("Logs", segStyle) + 28.dp)
        val fits = widestDate + 8.dp + a + l + 8.dp <= maxWidth
        Box(Modifier.align(Alignment.CenterStart)) { dateChip() }
        if (showFilter) Box(Modifier.align(Alignment.CenterEnd)) {
            if (fits) ActivityLogsSwitch(logs, a, l, onPick) else ActivityLogsChip(logs, onPick)
        }
    }
}

/** Activity | Logs: the glass segments of [MePartnerSwitch], each as wide as its label, so it fits the date row. */
@Composable
private fun ActivityLogsSwitch(logs: Boolean, a: Dp, l: Dp, onPick: (Boolean) -> Unit) {
    val reduce = rememberReducedMotion()
    val t by animateFloatAsState(
        if (logs) 1f else 0f,
        if (reduce) snap() else spring(dampingRatio = 0.8f, stiffness = 700f),
        label = "logs-segment",
    )
    val h = 40.dp
    Box(Modifier.lensGlass(CircleShape).padding(3.dp).selectableGroup()) {
        Box(
            Modifier
                .offset { IntOffset((t * (a + 2.dp).toPx()).roundToInt(), 0) }
                .size(width = lerp(a, l, t), height = h)
                .lensGlass(CircleShape, LensBed.INSET, tint = Pal.green.copy(alpha = 0.14f)),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Segment("Activity", !logs, a, h) { onPick(false) }
            Segment("Logs", logs, l, h) { onPick(true) }
        }
    }
}

/** Narrow screens or large text: one glass chip naming the view; it opens Activity and Logs. */
@Composable
private fun ActivityLogsChip(logs: Boolean, onPick: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Box {
        Row(
            Modifier
                .pressBounce(source)
                .lensGlass(CircleShape, LensBed.CARD)
                .clip(CircleShape)
                .clickable(interactionSource = source, indication = GlassFocusIndication, role = Role.DropdownList, onClickLabel = "Choose Activity or Logs") { open = true }
                .heightIn(min = 44.dp)
                .padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (logs) "Logs" else "Activity",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
                maxLines = 1,
            )
            FrostArrow(FrostArrowDir.DOWN, size = 14.dp)
        }
        DropdownMenu(
            open,
            onDismissRequest = { open = false },
            // The menu sits on the sheets' smoked glass (the glass draws its own shadow).
            modifier = Modifier.glassPanel(Corners.menu),
            shape = Corners.menu,
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            for ((label, v) in listOf("Activity" to false, "Logs" to true)) {
                DropdownMenuItem(
                    text = { Text(label, style = MaterialTheme.typography.bodyLarge, color = Pal.text) },
                    trailingIcon = { FrostRadio(v == logs) },
                    onClick = { open = false; onPick(v) },
                    modifier = Modifier.semantics { selected = v == logs },
                )
            }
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
            color = if (selected) Pal.text else Pal.dim,
            // The compact switch keeps one line.
            maxLines = if (height < 44.dp) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    }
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
    val today = Rules.activityDay()
    val linked = Link.paired(c)
    val w = if (linked) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    // Gap records from this phone's own log: kept here, never sent; shown above the routines.
    // Only this partner's: a gap from an earlier link (another code) isn't theirs.
    val kept = Store.eventsRaw(c).second // read again only when something was logged
    val dayGaps = remember(day, kept) { partnerGaps(c, day) }
    val gaps = if (linked) Link.scopeIn(c).let { s -> dayGaps.filter { s.has(it.end) } } else emptyList()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        gaps.forEach { PartnerGapCard(it) }
        if (linked && w != null && w.sharing.isNotEmpty()) {
            Text(
                "Shared routines",
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Pal.text,
            )
        }
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 10.dp)) {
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
                            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = Dp.Hairline, color = Pal.hairline)
                            PartnerRow(r, ShareCore.shown(r, today))
                        }
                    }
                }
            }
            if (linked && w != null) LastUpdate(name)
        }
    }
}

/** How old the partner's data is: with their Activity and with their Logs. */
@Composable
internal fun LastUpdate(name: String) {
    val last = Sync.lastSync(LocalContext.current)
    val stale = AppTimeView.stale(last, Clock.ms())
    Text(
        "Last update from ${mid(name)}: ${ago(last)}" + if (stale) " · may be out of date" else "",
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (stale) Pal.attention else Pal.dim,
    )
}

@Composable
private fun Message(title: String, text: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
        if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
    }
}

@Composable
private fun PartnerRow(r: SharedRoutine, s: SharedStatus) {
    val id = RoutineId.of(r.id) ?: return
    val (tone, ink) = when (s) {
        SharedStatus.DONE -> FrostTone.DONE to Pal.done
        SharedStatus.MISSED -> FrostTone.WARN to Pal.attention
        SharedStatus.EXCUSED -> FrostTone.NEUTRAL to Pal.dim
        // Upcoming is neutral: nothing has happened yet, good or bad.
        SharedStatus.UPCOMING -> FrostTone.NEUTRAL to Pal.dim
        SharedStatus.NOT_LOGGED -> FrostTone.NEUTRAL to Pal.dim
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
        val zone = java.time.ZoneId.systemDefault()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(id.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(
                ShareCore.line(r, { Night.fmtTime(it) }, s) { a, b -> SpanFmt.range(a, b, zone) },
                style = MaterialTheme.typography.bodyMedium,
                color = ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Done with reliable session times: how long, beside the line (breaks excluded for Study).
        val spent = if (s == SharedStatus.DONE) RoutineTimes.activeMs(r) else null
        if (spent != null) {
            Text(
                SpanFmt.duration(spent),
                Modifier
                    .lensGlass(CircleShape, LensBed.CARD)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Pal.text,
                maxLines = 1,
            )
        }
    }
}

/**
 * A completed span on its own glass card (Me › Logs and Activity › Partner): an icon, what it was, when
 * it ran and for how long, and how it ended. Gap records only: never a claim about why.
 */
@Composable
internal fun SpanCard(g: Glyph, tone: FrostTone, title: String, rec: SpanRec, sub: String) {
    val zone = java.time.ZoneId.systemDefault()
    val range = SpanFmt.range(rec.start, rec.end, zone)
    val length = SpanFmt.duration(rec.shownMs)
    Row(
        Modifier
            .fillMaxWidth()
            .liquidGlass(Corners.hero)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LensGlyph(g, tone, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(EventText.unbroken("$range ($length)"), style = MaterialTheme.typography.bodyLarge, color = Pal.text)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
    }
}

/** The card for a partner update gap: its range, the checked length, and any time this phone couldn't check. */
@Composable
internal fun PartnerGapCard(rec: SpanRec) {
    val excluded = rec.excludedMs
    val sub = if (excluded >= 60_000L) "Updates resumed · this phone couldn't check for ${SpanFmt.duration(excluded)} of it" else "Updates resumed"
    SpanCard(Glyph.CLOCK, FrostTone.WARN, "No updates from partner", rec, sub)
}

/** This phone's partner update gaps that ended on [day] ([Store.techEvents]), newest first. */
internal fun partnerGaps(c: android.content.Context, day: LocalDate): List<SpanRec> =
    Store.techEvents(c)
        .filter { it.type == SpanRec.PARTNER_GAP && Rules.activityDay(Night.fromMillis(it.at)) == day }
        .sortedByDescending { it.at }
        .mapNotNull { SpanRec.parse(it.detail) }
