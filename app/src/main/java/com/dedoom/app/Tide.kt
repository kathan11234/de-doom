package com.dedoom.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ============================== Tide, in the Space Glass look ==============================
// Navy translucent cards over the space wallpaper (SpaceGlass.kt), a thin icy rim, small uppercase
// labels in ice blue, and crisp mint for the one action that matters. The names stay "Tide" so
// every screen picks the look up without being rewritten.
//
// GPU: no blur and no offscreen layers. Every card is one cached gradient fill and a hairline rim;
// the hero adds one soft radial light. The dock uses none of this.

val TideCardTop = SpaceNavyTop.copy(alpha = SPACE_CARD_ALPHA)
val TideCardBottom = SpaceNavyBottom.copy(alpha = SPACE_CARD_ALPHA + 0.04f)
val TideHeroBase = SpaceNavyBottom.copy(alpha = 0.84f)
val TideTeal = Color(0xFF22B8A6)
val TideBlue = Color(0xFF5C8FD6)

/** Text on cards: about 14:1 even where the wallpaper behind the card is brightest. */
val TideText = Color(0xFFF1F5FB)
/** Secondary text: about 8:1 on a card, also over the brightest part of the wallpaper. */
val TideDim = Color(0xFFB5C2D3)
val TideHairline = SpaceIce.copy(alpha = 0.10f)

/** Crisp mint: primary actions only, with [TideOnMint] text on it (about 13:1). */
val TideMint = Color(0xFF7EF2C8)
val TideOnMint = Color(0xFF04241A)

/** Running timers, countdowns and links on Tide cards (about 9:1). */
val TideAccent = Color(0xFF7FD8E6)

// State colours. Words always carry the meaning; colour only supports it.
val TideDone = Color(0xFF8FE3B4)
val TideAttention = Color(0xFFF2C46D)
val TideBad = Color(0xFFFF968A)
/** Unverified: neutral slate, deliberately not the red of a broken rule. */
val TideUnverified = Color(0xFFB7C2D8)

val TideHeroShape = RoundedCornerShape(28.dp)
val TideGroupShape = RoundedCornerShape(24.dp)

/** A Space Glass card: navy translucent fill, lit faintly from the top, and a thin icy rim. [tint] adds a corner light. */
fun Modifier.tideCard(shape: Shape = TideGroupShape, tint: Color? = null): Modifier {
    val edge = Brush.verticalGradient(
        if (tint != null) listOf(tint.copy(alpha = 0.55f), tint.copy(alpha = 0.16f))
        else listOf(SpaceIce.copy(alpha = 0.34f), SpaceIce.copy(alpha = 0.08f))
    )
    return this
        .clip(shape)
        .drawWithCache {
            val fill = Brush.linearGradient(
                listOf(TideCardTop, TideCardBottom),
                start = Offset.Zero,
                end = Offset(size.width * 0.4f, size.height),
            )
            val sheen = tint?.let {
                Brush.radialGradient(
                    listOf(it.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.1f, 0f),
                    radius = maxOf(size.width * 0.85f, 1f),
                )
            }
            onDrawBehind {
                drawRect(fill)
                if (sheen != null) drawRect(sheen)
            }
        }
        .border(1.dp, edge, shape)
}

/**
 * The hero card: navy glass a little denser than a group, an icy rim that is brightest along the
 * top, and one soft cool light from the top right. [strength] dims the light (lower at night).
 */
fun Modifier.tideHero(strength: Float, shape: Shape = TideHeroShape): Modifier {
    val s = strength.coerceIn(0f, 1f)
    val edge = Brush.verticalGradient(listOf(SpaceIce.copy(alpha = 0.42f), SpaceIce.copy(alpha = 0.10f)))
    return this
        .clip(shape)
        .drawWithCache {
            val big = maxOf(size.width, size.height, 1f)
            val fill = Brush.linearGradient(
                listOf(SpaceNavyTop.copy(alpha = 0.84f), SpaceNavyBottom.copy(alpha = 0.88f)),
                start = Offset.Zero,
                end = Offset(size.width * 0.4f, size.height),
            )
            val light = Brush.radialGradient(
                listOf(TideBlue.copy(alpha = (s * 0.5f).coerceAtMost(0.20f)), Color.Transparent),
                center = Offset(size.width * 0.95f, 0f),
                radius = big * 0.8f,
            )
            onDrawBehind {
                drawRect(fill)
                drawRect(light)
            }
        }
        .border(1.dp, edge, shape)
}

/** Small uppercase label in ice blue, read as a heading (TalkBack reads the words, not the caps). */
@Composable
fun TideHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp).semantics { heading(); contentDescription = text },
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp, shadow = SpaceTextShadow),
        fontWeight = FontWeight.SemiBold,
        color = SpaceLabel,
    )
}

/** A navy glass group: optional uppercase label at the top inside, rows separated by [TideDivider]s. */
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

/** Row chevron: a small iced arrow (decorative; the row carries the action label). */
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

/** State label: a coloured dot and the words. */
@Composable
fun TideChip(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(SpaceIce.copy(alpha = 0.08f))
            .border(1.dp, SpaceIce.copy(alpha = 0.20f), CircleShape)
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
 * A button at least 48dp tall, in frosted glass. PRIMARY: glossy mint with dark ink (one per card).
 * SECONDARY: iced glass with light text. DANGER: iced glass with a rose rim and rose text (delete,
 * never a solid alarm block). QUIET: text only, for back / close / cancel.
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
        TideButtonStyle.PRIMARY -> Modifier.frostFace(CircleShape, FrostTone.MINT)
        TideButtonStyle.SECONDARY -> Modifier.frostFace(CircleShape, FrostTone.ICE)
        TideButtonStyle.DANGER -> Modifier.frostFace(CircleShape, FrostTone.BAD)
        TideButtonStyle.QUIET -> Modifier
    }
    val ink = when (style) {
        TideButtonStyle.PRIMARY -> TideOnMint
        TideButtonStyle.SECONDARY -> TideText
        TideButtonStyle.DANGER -> FrostTone.BAD.ink
        TideButtonStyle.QUIET -> TideAccent
    }
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(
            modifier
                .alpha(if (enabled) 1f else 0.45f)
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .then(face)
                .clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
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
        Text("$action ›", style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

/** Single-choice pill on Tide cards, 48dp touch target, selection exposed to TalkBack. */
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
