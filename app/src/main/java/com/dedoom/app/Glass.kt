package com.dedoom.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Ink glass (screen content only) ==============================
// A deep ink base, light that stays local to the card it belongs to, and fine silver edges.
// No live blur anywhere: every layer is a cached gradient, so cards cost the same as a flat
// background and look identical on every Android version. Static, so reduced motion has nothing
// to turn off. The app shell, the backdrop the dock samples and the dock itself use none of this:
// the page background (and so the band under the dock) stays as it was.

val GlassInk = Color(0xFF0A0F1F)
val GlassInkHigh = Color(0xFF131B34)
val GlassGroupLit = Color(0xFF1B2236)
val GlassGroupTop = Color(0xFF161C2D)
val GlassGroupBottom = Color(0xFF121726)
val GlassCobalt = Color(0xFF3F6CFF)
val GlassCyan = Color(0xFF52D3EA)
val GlassViolet = Color(0xFF8B6BFF)

/** Cool white for text on glass (about 15:1 on the group fill). */
val GlassText = Color(0xFFEEF2FA)

/** Secondary text on glass (about 9:1 on the group fill, still over 6:1 where the light is brightest). */
val GlassTextDim = Color(0xFFB3BCCE)
val GlassHairline = Color.White.copy(alpha = 0.08f)

/** Periwinkle for neutral highlights on glass: running timers, links, meters (about 9:1 on the group fill). */
val GlassAccent = Color(0xFFA9B8FF)

/** The main card on a screen. Shared by the glow behind it, so the light never shows past its corners. */
val GlassHeroShape = RoundedCornerShape(28.dp)
val GlassGroupShape = RoundedCornerShape(24.dp)

/** How much a card stands out: one [HERO] per screen, [GROUP] for the restrained cards under it. */
enum class GlassTier { HERO, GROUP }

/**
 * The glass material on any shape: ink fill lit faintly from the top-left, and a silver edge
 * brighter at the top. One fill pass per card (the sheen is part of the fill), so a screen of
 * cards costs about the same as flat ones on a slow GPU. A [tint] adds its own corner light, for
 * the few banners that need attention. The hero card uses [GlassHeroBackdrop] instead.
 */
fun Modifier.inkGlass(shape: Shape, tier: GlassTier = GlassTier.GROUP, tint: Color? = null): Modifier {
    val edge = Brush.verticalGradient(
        if (tint != null) listOf(tint.copy(alpha = 0.50f), tint.copy(alpha = 0.16f))
        else if (tier == GlassTier.HERO) listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.05f))
        else listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.035f))
    )
    return this
        .clip(shape)
        .drawWithCache {
            val fill = Brush.linearGradient(
                listOf(GlassGroupLit, GlassGroupTop, GlassGroupBottom),
                start = Offset.Zero,
                end = Offset(size.width * 0.55f, size.height),
            )
            val sheen = tint?.let {
                Brush.radialGradient(
                    listOf(it.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.12f, 0f),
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

/** A glass card holding free content. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    tier: GlassTier = GlassTier.GROUP,
    shape: Shape = if (tier == GlassTier.HERO) GlassHeroShape else GlassGroupShape,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.inkGlass(shape, tier), content = content)
}

/**
 * Everything behind the hero card's content: cobalt, violet and cyan light pooled on an ink base,
 * the translucent glass over it, its sheen and silver edge. Drawn as one cached layer: the GPU
 * renders it once and reuses the texture while the page scrolls, instead of six full-card passes
 * every frame. Put it under the content with matchParentSize. [strength] dims the light (lower at night).
 */
@Composable
fun GlassHeroBackdrop(modifier: Modifier, strength: Float, shape: Shape = GlassHeroShape) {
    val s = strength.coerceIn(0f, 1f)
    val edge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.05f)))
    Box(
        modifier
            .graphicsLayer {
                this.shape = shape
                clip = true
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithCache {
                val big = maxOf(size.width, size.height, 1f)
                val cobalt = Brush.radialGradient(
                    listOf(GlassCobalt.copy(alpha = (s * 1.7f).coerceAtMost(0.62f)), Color.Transparent),
                    center = Offset(size.width * 0.86f, size.height * 0.16f),
                    radius = big * 0.68f,
                )
                val violet = Brush.radialGradient(
                    listOf(GlassViolet.copy(alpha = (s * 1.2f).coerceAtMost(0.45f)), Color.Transparent),
                    center = Offset(size.width * 0.08f, size.height * 0.98f),
                    radius = big * 0.55f,
                )
                val cyan = Brush.radialGradient(
                    listOf(GlassCyan.copy(alpha = (s * 0.8f).coerceAtMost(0.30f)), Color.Transparent),
                    center = Offset(size.width * 0.98f, 0f),
                    radius = big * 0.30f,
                )
                val glass = Brush.verticalGradient(listOf(GlassInkHigh.copy(alpha = 0.62f), GlassInk.copy(alpha = 0.76f)))
                val sheen = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.06f), Color.Transparent),
                    center = Offset(size.width * 0.12f, 0f),
                    radius = maxOf(size.width * 0.85f, 1f),
                )
                onDrawBehind {
                    drawRect(GlassInk)
                    drawRect(cobalt)
                    drawRect(violet)
                    drawRect(cyan)
                    drawRect(glass)
                    drawRect(sheen)
                }
            }
            .border(1.dp, edge, shape)
    )
}

/** A restrained glass group: optional small header outside, rows separated by [GlassDivider]s inside. */
@Composable
fun GlassGroup(
    header: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) GlassHeader(header)
        Column(Modifier.fillMaxWidth().inkGlass(GlassGroupShape), content = content)
    }
}

/** Small section label above a glass group. */
@Composable
fun GlassHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 12.dp, top = 6.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = GlassTextDim,
    )
}

@Composable
fun GlassDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = Dp.Hairline, color = GlassHairline)
}

/**
 * A row on glass, at least 56dp tall. The whole row is the touch target when [onClick] is set;
 * without one the label and value are read as one item. Text wraps rather than truncates, so it
 * holds at large font sizes.
 */
@Composable
fun GlassRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = GlassTextDim,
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
            Text(title, style = MaterialTheme.typography.bodyLarge, color = GlassText, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = subtitleColor)
            }
        }
        trailing?.invoke(this)
    }
}

@Composable
fun GlassChevron() = Text("›", style = MaterialTheme.typography.headlineSmall, color = GlassTextDim)

/** A tappable call to action on glass, lit from the corner in its [tint] (the words carry the meaning). */
@Composable
fun GlassBanner(title: String, text: String, action: String, tint: Color = GlassAccent, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .inkGlass(GlassGroupShape, tint = tint)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = GlassText)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = GlassTextDim)
        Text("$action ›", style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

/** Label on top, value below, read as one item: stacks cleanly at large font sizes. */
@Composable
fun GlassInfoRow(label: String, value: String, valueColor: Color = GlassText, note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = GlassTextDim)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, fontWeight = FontWeight.Medium)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = GlassTextDim)
    }
}

/** State label on glass: a coloured dot, the words carry the meaning. */
@Composable
fun GlassChip(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = GlassText)
    }
}

/**
 * A button on glass, at least 48dp tall. Filled: a bright silver face with ink text (the one action
 * that matters). Otherwise: clear glass with a silver edge and white text.
 */
@Composable
fun GlassButton(
    text: String,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val face = if (filled) {
        Modifier.background(Brush.verticalGradient(listOf(Color(0xFFF7F9FF), Color(0xFFD9E0F0))))
    } else {
        Modifier
            .background(Color.White.copy(alpha = 0.07f))
            .border(
                1.dp,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f))),
                CircleShape,
            )
    }
    val ink = if (filled) GlassInk else GlassText
    // The press ripple follows the content colour, so it stays visible on the bright face.
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(
            modifier
                .alpha(if (enabled) 1f else 0.45f)
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .then(face)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ink)
        }
    }
}

/** Glass buttons in a row that wraps at large font sizes, inset to sit inside a group. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassButtons(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}
