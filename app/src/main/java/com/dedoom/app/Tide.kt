package com.dedoom.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Tide, in the liquid glass look ==============================
// The shared building blocks of every page: glass groups (Look.kt), sentence-case labels, rows that
// are one large touch target, and glass buttons. The names stay "Tide" so every page picks the look
// up without being rewritten. All colours come from Pal, so light and dark both follow the switch.
// Words always carry the meaning; colour only supports it.

/** The corner sizes the app uses. Every rounded shape comes from here. */
object Corners {
    /** The main card on a screen, dialogs and sheets. */
    val hero = RoundedCornerShape(28.dp)
    /** Glass groups. */
    val group = RoundedCornerShape(24.dp)
    /** Menus and small floating cards. */
    val menu = RoundedCornerShape(20.dp)
    /** Text fields, tiles and row faces. */
    val field = RoundedCornerShape(16.dp)
    /** Code boxes and small inset faces. */
    val small = RoundedCornerShape(12.dp)
}

/** The spacing every row and group shares. */
object Dimens {
    /** Left and right padding inside a group. */
    val inset = 20.dp
    /** The smallest row height (one large touch target). */
    val rowMin = 56.dp
    /** The smallest touch target for buttons and pills. */
    val touch = 48.dp
}

/** A glass card. [tint] adds a soft corner light in that colour (banners that need attention). */
fun Modifier.tideCard(shape: Shape = Corners.group, tint: Color? = null): Modifier = liquidGlass(shape, tint = tint)

/** The main card on a screen: the same glass, a little rounder. [strength] is kept for callers. */
@Suppress("UNUSED_PARAMETER")
fun Modifier.tideHero(strength: Float, shape: Shape = Corners.hero): Modifier = liquidGlass(shape)

/** Section label inside a group, sentence case, read as a heading. */
@Composable
fun TideHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = Dimens.inset, end = Dimens.inset, top = 16.dp, bottom = 2.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = if (LocalPartnerInk.current) titleInk() else Pal.label,
    )
}

/**
 * A glass group: optional label at the top inside, rows separated by [TideDivider]s. Rows press inside the
 * group's rounded corners, and plain text in it takes the text colour.
 */
@Composable
fun TideGroup(header: String?, modifier: Modifier = Modifier, tint: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides Pal.text) {
        Column(modifier.fillMaxWidth().tideCard(tint = tint).clip(Corners.group)) {
            if (header != null) TideHeader(header)
            content()
        }
    }
}

@Composable
fun TideDivider() {
    HorizontalDivider(Modifier.padding(horizontal = Dimens.inset), thickness = Dp.Hairline, color = Pal.hairline)
}

/** A row at least 56dp tall; the whole row is the touch target when [onClick] is set, else read as one item. */
@Composable
fun TideRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = subInk(),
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
            .heightIn(min = Dimens.rowMin)
            .then(action)
            .padding(horizontal = Dimens.inset, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleInk(), fontWeight = FontWeight.Medium)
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
fun TideInfoRow(label: String, value: String, valueColor: Color = titleInk(), note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.rowMin)
            .padding(horizontal = Dimens.inset, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = subInk())
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, fontWeight = FontWeight.Medium)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = subInk())
    }
}

/** Free text inside a Tide group, with the group's padding. */
@Composable
fun TideNote(text: String, color: Color = subInk()) {
    Text(
        EventText.unbroken(text),
        Modifier.fillMaxWidth().padding(horizontal = Dimens.inset, vertical = 10.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = color,
    )
}

enum class TideButtonStyle { PRIMARY, SECONDARY, QUIET, DANGER }

/**
 * A glass button at least 48 dp tall, in the Start button's finish (0.3.6): see-through glass, a thin
 * reflective rim, a soft shadow, and a small press with one short bounce. PRIMARY: green words, exactly
 * as Start. SECONDARY: the same glass with words in the text colour (quieter). DANGER: a rose wash and
 * rose words. QUIET (back, close, undo, cancel): a compact, lighter face on the same 48 dp target, so a
 * small action still reads as a button, never as a link. On a sheet or dialog the glass sits on the
 * sheet ([OnSheet]).
 */
@Composable
fun TideButton(
    text: String,
    modifier: Modifier = Modifier,
    style: TideButtonStyle = TideButtonStyle.PRIMARY,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) = GlassButtonBox(style, modifier, enabled, onClickLabel, onClick) {
    Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = weightOf(style), color = LocalContentColor.current, textAlign = TextAlign.Center)
}

/**
 * In place of Material's TextButton (dialog actions, small inline actions): the same glass button, with
 * [content] as its label (a Text there takes the button's ink and type).
 */
@Composable
fun GlassTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: TideButtonStyle = TideButtonStyle.PRIMARY,
    content: @Composable RowScope.() -> Unit,
) = GlassButtonBox(style, modifier, enabled, null, onClick) {
    CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(fontWeight = weightOf(style))) {
        Row(verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/**
 * A centred dialog on the same smoked glass as the sheets ([glassPanel]), its controls on the glass
 * ([OnSheet]). Every confirmation in the app uses it.
 */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = OnSheet {
    val page = LocalSaveableStateRegistry.current
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = Modifier.glassPanel(Corners.hero),
        dismissButton = dismissButton,
        title = title,
        text = text?.let { { KeptWith(page, it) } },
        shape = Corners.hero,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
    )
}

private fun inkOf(style: TideButtonStyle): Color = when (style) {
    TideButtonStyle.PRIMARY -> Pal.greenInk
    TideButtonStyle.SECONDARY, TideButtonStyle.QUIET -> Pal.text
    TideButtonStyle.DANGER -> Pal.bad
}

private fun weightOf(style: TideButtonStyle) =
    if (style == TideButtonStyle.PRIMARY || style == TideButtonStyle.DANGER) FontWeight.SemiBold else FontWeight.Medium

@Composable
private fun GlassButtonBox(
    style: TideButtonStyle,
    modifier: Modifier,
    enabled: Boolean,
    onClickLabel: String?,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val bed = LocalGlassBed.current
    // Disabled (build 64): a flatter face with secondary-text words, instead of the whole button at 45%,
    // so the words stay readable and it still looks unavailable.
    val face = if (!enabled) Modifier.glassFace(CircleShape, bed, edge = 0.5f, depth = 0.4f) else when (style) {
        TideButtonStyle.PRIMARY, TideButtonStyle.SECONDARY -> Modifier.glassFace(CircleShape, bed)
        TideButtonStyle.DANGER -> Modifier.glassFace(CircleShape, bed, tint = Pal.bad.copy(alpha = 0.10f))
        TideButtonStyle.QUIET -> Modifier.glassFace(CircleShape, bed, edge = 0.8f, depth = 0.55f, inset = QuietInset)
    }
    val source = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides if (enabled) inkOf(style) else Pal.dim) {
        Box(
            modifier
                .pressBounce(source, enabled = enabled)
                .heightIn(min = Dimens.touch)
                .then(face)
                .clip(CircleShape)
                .clickable(
                    interactionSource = source,
                    indication = GlassFocusIndication, // the bounce is the press; no ripple on top
                    enabled = enabled,
                    onClickLabel = onClickLabel,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = if (style == TideButtonStyle.QUIET) 18.dp else 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** A dialog's action, as a glass button on the dialog (confirm: PRIMARY or DANGER; dismiss: QUIET). */
@Composable
fun DialogButton(
    text: String,
    style: TideButtonStyle = TideButtonStyle.PRIMARY,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = OnSheet { TideButton(text, style = style, enabled = enabled, onClick = onClick) }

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
fun TideBanner(title: String, text: String, action: String, tint: Color = Pal.greenInk, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .tideCard(tint = tint)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .heightIn(min = Dimens.rowMin)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        // The action on a small glass pill, so it reads as a button (the whole card is the target).
        Row(
            Modifier
                .padding(top = 4.dp)
                .glassFace(CircleShape, LocalGlassBed.current, tint = tint.copy(alpha = 0.10f), depth = 0.6f)
                .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(action, style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
            FrostArrow(FrostArrowDir.RIGHT, size = 14.dp, ink = tint)
        }
    }
}

/**
 * Single-choice pill on glass, 48dp touch target, selection exposed to TalkBack. Chosen: a green wash and a tick.
 * [compact]: a 40dp face (filters and choices inside sheets), still a 48dp touch target.
 */
@Composable
fun TideSelect(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .then(if (compact) Modifier.minimumInteractiveComponentSize() else Modifier)
            .pressBounce(source)
            .heightIn(min = if (compact) 40.dp else 48.dp)
            .glassFace(CircleShape, LocalGlassBed.current, tint = if (selected) Pal.green.copy(alpha = 0.16f) else null)
            .clip(CircleShape)
            .selectable(selected = selected, enabled = enabled, interactionSource = source, indication = GlassFocusIndication, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = if (compact) 16.dp else 18.dp, vertical = if (compact) 8.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            style = MaterialTheme.typography.labelLarge,
            color = if (!enabled) Pal.dim else if (selected) FrostTone.MINT_SOFT.ink else Pal.text,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

/** A row whose whole surface toggles the switch (one 56dp+ target, read as a switch). */
@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    // One source for the row's glass press and the switch's thumb, which stretches while pressed.
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.rowMin)
            .toggleable(value = checked, interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = Dimens.inset, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Pal.text)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            }
        }
        FrostSwitch(checked, press = source)
    }
}

/** Neutral state label with a coloured dot; the words carry the meaning, not the colour. */
@Composable
fun StatusPill(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .frostFace(CircleShape, FrostTone.ICE)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Pal.text)
    }
}
