package com.dedoom.app

import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Tide, in the liquid glass look ==============================
// The shared building blocks of every page: glass groups (Look.kt), sentence-case labels, rows that
// are one large touch target, and glass buttons. The names stay "Tide" so every page picks the look
// up without being rewritten. All colours come from Pal, so light and dark both follow the switch.

/** Text on cards. */
val TideText: Color get() = Pal.text
/** Secondary text. */
val TideDim: Color get() = Pal.dim
val TideHairline: Color get() = Pal.hairline

/** The green of "on" (tracks, ticks, the cursor), with [TideOnMint] on it. */
val TideMint: Color get() = Pal.green
val TideOnMint: Color get() = Pal.onGreen

/** Running timers, countdowns and links. */
val TideAccent: Color get() = Pal.greenInk

// State colours. Words always carry the meaning; colour only supports it.
val TideDone: Color get() = Pal.done
val TideAttention: Color get() = Pal.attention
val TideBad: Color get() = Pal.bad
/** Unverified: neutral, deliberately not the red of a broken rule. */
val TideUnverified: Color get() = Pal.dim

val TideHeroShape = RoundedCornerShape(28.dp)
val TideGroupShape = RoundedCornerShape(24.dp)

/** A glass card. [tint] adds a soft corner light in that colour (banners that need attention). */
fun Modifier.tideCard(shape: Shape = TideGroupShape, tint: Color? = null): Modifier = liquidGlass(shape, tint = tint)

/** The main card on a screen: the same glass, a little rounder. [strength] is kept for callers. */
@Suppress("UNUSED_PARAMETER")
fun Modifier.tideHero(strength: Float, shape: Shape = TideHeroShape): Modifier = liquidGlass(shape)

/** Section label inside a group, sentence case, read as a heading. */
@Composable
fun TideHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 2.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = SpaceLabel,
    )
}

/** A glass group: optional label at the top inside, rows separated by [TideDivider]s. */
@Composable
fun TideGroup(header: String?, modifier: Modifier = Modifier, tint: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().tideCard(tint = tint)) {
        if (header != null) TideHeader(header)
        content()
    }
}

@Composable
fun TideDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = Dp.Hairline, color = TideHairline)
}

/** A row at least 56dp tall; the whole row is the touch target when [onClick] is set, else read as one item. */
@Composable
fun TideRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = TideDim,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val action = if (onClick != null) {
        Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
    } else Modifier.semantics(mergeDescendants = true) {}
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(action)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TideText, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = subtitleColor)
        }
        trailing?.invoke(this)
    }
}

/** Row chevron (decorative; the row carries the action label). */
@Composable
fun TideChevron() = FrostArrow(FrostArrowDir.RIGHT, size = 18.dp)

/** Label on top, value below, read as one item. */
@Composable
fun TideInfoRow(label: String, value: String, valueColor: Color = TideText, note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TideDim)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, fontWeight = FontWeight.Medium)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = TideDim)
    }
}

/** Free text inside a Tide group, with the group's padding. */
@Composable
fun TideNote(text: String, color: Color = TideDim) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = color,
    )
}

/** State label: a coloured dot and the words, on a small glass pill. */
@Composable
fun TideChip(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .frostFace(CircleShape, FrostTone.ICE)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = TideText)
    }
}

enum class TideButtonStyle { PRIMARY, SECONDARY, QUIET, DANGER }

/**
 * A glass button at least 48dp tall. PRIMARY: glass with a faint green light and green words (one per
 * card). SECONDARY: clear glass. DANGER: glass with rose words. QUIET: words only, for back / close / undo.
 */
@Composable
fun TideButton(
    text: String,
    modifier: Modifier = Modifier,
    style: TideButtonStyle = TideButtonStyle.PRIMARY,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val face = when (style) {
        TideButtonStyle.PRIMARY -> Modifier.frostFace(CircleShape, FrostTone.MINT_SOFT)
        TideButtonStyle.SECONDARY -> Modifier.frostFace(CircleShape, FrostTone.ICE)
        TideButtonStyle.DANGER -> Modifier.frostFace(CircleShape, FrostTone.BAD)
        TideButtonStyle.QUIET -> Modifier
    }
    val ink = when (style) {
        TideButtonStyle.PRIMARY -> Pal.greenInk
        TideButtonStyle.SECONDARY -> TideText
        TideButtonStyle.DANGER -> Pal.bad
        TideButtonStyle.QUIET -> TideAccent
    }
    // Glass buttons give a small press and one short bounce (0.3.2); quiet text buttons stay still.
    val source = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(
            modifier
                .pressBounce(source, enabled = enabled && style != TideButtonStyle.QUIET)
                .alpha(if (enabled) 1f else 0.45f)
                .heightIn(min = 48.dp)
                .then(face)
                .clip(CircleShape)
                .clickable(
                    interactionSource = source,
                    // Glass styles: the bounce is the press (no ripple on top). Quiet text keeps the ripple.
                    indication = if (style == TideButtonStyle.QUIET) LocalIndication.current else GlassFocusIndication,
                    enabled = enabled,
                    onClickLabel = onClickLabel,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ink)
        }
    }
}

/** Buttons in a row that wraps at large font sizes, inset to sit inside a group. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TideButtons(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** A tappable call to action, lit from the corner in its [tint]. */
@Composable
fun TideBanner(title: String, text: String, action: String, tint: Color = TideAccent, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .tideCard(tint = tint)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = TideText)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = TideDim)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(action, style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
            FrostArrow(FrostArrowDir.RIGHT, size = 14.dp, ink = tint)
        }
    }
}

/** Single-choice pill on glass, 48dp touch target, selection exposed to TalkBack. */
@Composable
fun TideSelect(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .heightIn(min = 48.dp)
            .frostFace(CircleShape, if (selected) FrostTone.MINT_SOFT else FrostTone.ICE)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) FrostTone.MINT_SOFT.ink else TideText,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
