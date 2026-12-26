package com.dedoom.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

/*
 * What Home's glass cards say (HomeLens.kt is the glass). Each one is the app's own content and actions: Adjust today
 * (TodayAdjust.kt), the routines (Today.kt, StudyPages.kt, WorkoutPage.kt) and the tasks (TaskSheets.kt, MyTasksPage.kt).
 */

/** [open] opens a page, [protect] the Protect tab. The card goes as they come. */
@Composable
internal fun LensScope.HomeCardContent(card: HomeCard, guardOn: Boolean, open: (Page) -> Unit, protect: () -> Unit) {
    when (card) {
        HomeCard.Guard -> CompactCard(
            if (guardOn) Glyph.SHIELD_PLAIN else Glyph.SHIELD, if (guardOn) "Guard on" else "Guard off", "Protect", "Open Protect",
            ink = if (guardOn) Pal.text else Pal.bad,
        ) { leave(); protect() }
        HomeCard.Adjust -> AdjustTodayCard { over -> back(over) }
        is HomeCard.Routine -> RoutineCard(card.id) { leave(); open(it) }
        HomeCard.Tasks -> MyTasksCard()
        is HomeCard.Add -> TaskCard(null, LocalDate.ofEpochDay(card.day)) { back(over = true) }
        is HomeCard.Task -> TaskCard(card.id, LocalDate.ofEpochDay(0)) { back(over = true) }
        HomeCard.Done -> TaskDonePill()
    }
}

/** A pill: a symbol, a few words and one button. */
@Composable
internal fun CompactCard(icon: Glyph, text: String, action: String, onClickLabel: String, modifier: Modifier = Modifier, ink: Color = Pal.text, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = HomeLensMorph.COMPACT_HEIGHT.dp).padding(start = 18.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FrostIcon(icon, size = 20.dp, ink = ink)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TideButton(action, style = TideButtonStyle.SECONDARY, onClickLabel = onClickLabel, onClick = onClick)
    }
}

/** A routine card's day and big time (or length). [center]: a session's, else at the start. */
@Composable
internal fun CardTime(label: String, value: String, state: String?, tone: Color = Pal.dim, center: Boolean = false) {
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 4.dp),
        horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val align = if (center) TextAlign.Center else TextAlign.Start
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, textAlign = align)
        Text(
            Plan.unbroken(value),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-1).sp, fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold, color = Pal.text, textAlign = align,
        )
        if (state != null) Text(Plan.unbroken(state), style = MaterialTheme.typography.bodyLarge, color = tone, textAlign = align)
    }
}

/** Rows made for a page's card, which have an edge of their own: here they line up with the card's title. */
internal fun Modifier.bleed(edge: Dp) = layout { m, k ->
    val px = edge.roundToPx()
    val a = m.measure(k.copy(minWidth = k.maxWidth + 2 * px, maxWidth = k.maxWidth + 2 * px))
    layout(k.maxWidth, a.height) { a.place(-px, 0) }
}

/** "Ends by ……… 7:00 am", with a hairline above. */
@Composable
internal fun CardRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        HorizontalDivider(thickness = Dp.Hairline, color = Pal.hairline)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
            Text(Plan.unbroken(value), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Pal.dim, textAlign = TextAlign.End)
        }
    }
}
