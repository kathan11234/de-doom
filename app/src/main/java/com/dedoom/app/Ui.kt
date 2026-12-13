package com.dedoom.app

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// ============================== palette aliases ==============================
// The liquid glass palette lives in Look.kt (Pal). These older names stay so every page keeps
// working; each one follows the light / dark switch. Material parts (dialogs, menus, text fields)
// get an opaque cream or charcoal surface, so nothing muddy shows through them.

val Accent: Color get() = Pal.greenInk
val Good: Color get() = Pal.done
val Bad: Color get() = Pal.bad

/** Inset wells (code boxes). */
val Charcoal: Color get() = Pal.well
/** Card fill (translucent glass). */
val CardColor: Color get() = Pal.glassTop
/** Dialogs and raised surfaces: opaque. */
val CardHigh: Color get() = Pal.dialog
val CardHighest: Color get() = Pal.dialogHigh
val Hairline: Color get() = Pal.hairline
val TextMain: Color get() = Pal.text
val TextSecondary: Color get() = Pal.dim
val AccentContainer: Color get() = Pal.green.copy(alpha = 0.30f)
val OnAccentContainer: Color get() = Pal.text

private fun colorsFor(dark: Boolean) = if (dark) darkColorScheme(
    primary = Pal.green,
    onPrimary = Pal.onGreen,
    primaryContainer = Pal.green.copy(alpha = 0.35f),
    onPrimaryContainer = Pal.text,
    secondary = Pal.greenInk,
    onSecondary = Pal.onGreen,
    secondaryContainer = AccentContainer,
    onSecondaryContainer = OnAccentContainer,
    background = Pal.dialog,
    onBackground = Pal.text,
    surface = Pal.dialog,
    onSurface = Pal.text,
    surfaceVariant = Pal.dialogHigh,
    onSurfaceVariant = Pal.dim,
    surfaceContainerLowest = Pal.dialog,
    surfaceContainerLow = Pal.dialog,
    surfaceContainer = Pal.dialog,
    surfaceContainerHigh = Pal.dialog,
    surfaceContainerHighest = Pal.dialogHigh,
    outline = Color(0xFF8C8177),
    outlineVariant = Color(0xFF443D36),
    error = Pal.bad,
    onError = Color(0xFF2A0A05),
) else lightColorScheme(
    primary = Pal.green,
    onPrimary = Pal.onGreen,
    primaryContainer = Pal.green.copy(alpha = 0.25f),
    onPrimaryContainer = Pal.text,
    secondary = Pal.greenInk,
    onSecondary = Color.White,
    secondaryContainer = AccentContainer,
    onSecondaryContainer = OnAccentContainer,
    background = Pal.dialog,
    onBackground = Pal.text,
    surface = Pal.dialog,
    onSurface = Pal.text,
    surfaceVariant = Pal.dialogHigh,
    onSurfaceVariant = Pal.dim,
    surfaceContainerLowest = Pal.dialogHigh,
    surfaceContainerLow = Pal.dialog,
    surfaceContainer = Pal.dialog,
    surfaceContainerHigh = Pal.dialog,
    surfaceContainerHighest = Pal.dialogHigh,
    outline = Color(0xFF8B7F73),
    outlineVariant = Color(0xFFD9CBBE),
    error = Pal.bad,
    onError = Color.White,
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** The app theme: the saved look (light or dark), the matching Material colours and status bar icons. */
@Composable
fun DeDoomTheme(content: @Composable () -> Unit) {
    val c = LocalContext.current
    remember { Look.load(c) }
    val dark = Look.dark.value
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(colorScheme = colorsFor(dark), shapes = AppShapes) {
        // Rows, tiles and other tappable surfaces press as glass (0.3.6), not with a ripple.
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides GlassPressIndication, content = content)
    }
}

/**
 * Whether the surrounding tab is on screen. Tabs stay composed while hidden (see App); a hidden one
 * should not keep refreshing. A State, so showing or hiding a tab does not recompose it.
 */
val LocalTabShown = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>> { mutableStateOf(true) }

/** Re-reads state every second so countdowns and statuses stay fresh (paused while the tab is hidden). */
@Composable
fun rememberTicker(periodMs: Long = 1000): Int {
    var t by remember { mutableIntStateOf(0) }
    val shown = LocalTabShown.current
    LaunchedEffect(shown) {
        while (true) {
            delay(periodMs)
            if (shown.value) t++
        }
    }
    return t
}

// ============================== Cards and rows ==============================

private val GroupShape = RoundedCornerShape(24.dp)

@Composable
fun InfoCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth().tideCard(GroupShape), shape = GroupShape, color = Color.Transparent, contentColor = TextMain) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

/** Small uppercase section label (same as [TideHeader]). */
@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier) = TideHeader(text, modifier)

/** A roomy navy glass card: optional uppercase label at the top, rows separated by [InsetDivider]s. */
@Composable
fun GroupCard(
    header: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth().tideCard(GroupShape), shape = GroupShape, color = Color.Transparent, contentColor = TextMain) {
        Column {
            if (header != null) GroupHeader(header)
            content()
        }
    }
}

/** One slice of a grouped card, for rows inside lazy lists. */
@Composable
fun GroupSegment(index: Int, count: Int, content: @Composable ColumnScope.() -> Unit) {
    val r = 24.dp
    val first = index == 0
    val last = index == count - 1
    val shape = RoundedCornerShape(
        topStart = if (first) r else 0.dp,
        topEnd = if (first) r else 0.dp,
        bottomStart = if (last) r else 0.dp,
        bottomEnd = if (last) r else 0.dp,
    )
    Surface(Modifier.fillMaxWidth(), shape = shape, color = CardColor, contentColor = TextMain) {
        Column {
            content()
            if (!last) InsetDivider()
        }
    }
}

@Composable
fun InsetDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = Dp.Hairline, color = Hairline)
}

/** A list row at least 56dp tall; the whole row is the touch target when [onClick] is set. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = TextSecondary,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val click = if (onClick != null) {
        Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
    } else Modifier
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(click)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextMain)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = subtitleColor)
            }
        }
        trailing?.invoke(this)
    }
}

/** Label on top, value below: stacks cleanly at large font sizes. */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = TextMain, note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor, fontWeight = FontWeight.Medium)
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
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
            .heightIn(min = 56.dp)
            .toggleable(value = checked, interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextMain)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
        }
        FrostSwitch(checked, press = source)
    }
}

// ============================== Pills ==============================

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
        Text(text, style = MaterialTheme.typography.labelLarge, color = TextMain)
    }
}

/** Single-choice pill (filters) in the glass finish. 48dp touch target, selected state exposed to TalkBack. */
@Composable
fun SelectPill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .pressBounce(source)
            .glassFace(CircleShape, LocalGlassBed.current, tint = if (selected) Pal.green.copy(alpha = 0.16f) else null)
            .clip(CircleShape)
            .selectable(selected = selected, interactionSource = source, indication = GlassFocusIndication, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) FrostTone.MINT_SOFT.ink else TextMain,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

// ============================== Frost ==============================

/**
 * Smoked glass is only drawn where real blur exists (Android 12+). Older phones get an opaque
 * surface instead, so text never sits on a muddy see-through panel.
 */
val FrostSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** A liquid glass card holding free content. [alpha] is kept for callers. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun FrostSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    alpha: Float = 0.78f,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.liquidGlass(shape), content = content)
}

/** Was a blurred glow behind the old hero card; the liquid glass look draws none. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun AmberGlow(modifier: Modifier, strength: Float) {
}

// ============================== Navigation ==============================

enum class NavIcon { TODAY, APPS, NEW_TASK, LOG, SETTINGS }

/** Original line icons, drawn crisp at any density (no icon font or library). */
@Composable
fun NavGlyph(icon: NavIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val s = size.minDimension
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val c = Offset(size.width / 2, size.height / 2)
        when (icon) {
            NavIcon.TODAY -> {
                drawCircle(color, radius = s * 0.2f, center = c, style = stroke)
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0)
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    drawLine(
                        color, Offset(c.x + dx * s * 0.33f, c.y + dy * s * 0.33f),
                        Offset(c.x + dx * s * 0.45f, c.y + dy * s * 0.45f), stroke.width, StrokeCap.Round,
                    )
                }
            }
            NavIcon.APPS -> {
                val box = s * 0.36f
                val gap = s * 0.12f
                val start = (s - box * 2 - gap) / 2
                for (r in 0..1) for (col in 0..1) {
                    drawRoundRect(
                        color,
                        topLeft = Offset(start + col * (box + gap), start + r * (box + gap)),
                        size = Size(box, box),
                        cornerRadius = CornerRadius(s * 0.09f),
                        style = stroke,
                    )
                }
            }
            NavIcon.NEW_TASK -> {
                drawLine(color, Offset(s * 0.22f, c.y), Offset(s * 0.78f, c.y), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(c.x, s * 0.22f), Offset(c.x, s * 0.78f), stroke.width, StrokeCap.Round)
            }
            NavIcon.LOG -> {
                for (k in 0..2) {
                    val y = s * (0.24f + k * 0.26f)
                    drawCircle(color, radius = s * 0.055f, center = Offset(s * 0.16f, y))
                    drawLine(color, Offset(s * 0.34f, y), Offset(s * (if (k == 2) 0.70f else 0.88f), y), stroke.width, StrokeCap.Round)
                }
            }
            NavIcon.SETTINGS -> {
                // Two sliders: tuning, not a gear.
                val knobs = listOf(0.66f, 0.32f)
                knobs.forEachIndexed { k, kx ->
                    val y = s * (0.32f + k * 0.36f)
                    val r = s * 0.13f
                    // The line stops at the knob, so the knob is see-through on glass.
                    drawLine(color, Offset(s * 0.08f, y), Offset(s * kx - r, y), stroke.width, StrokeCap.Round)
                    drawLine(color, Offset(s * kx + r, y), Offset(s * 0.92f, y), stroke.width, StrokeCap.Round)
                    drawCircle(color, radius = r, center = Offset(s * kx, y), style = stroke)
                }
            }
        }
    }
}

/** True when the phone asks for reduced motion (animations off). */
@Composable
fun rememberReducedMotion(): Boolean {
    val c = LocalContext.current
    // Read on every recomposition (cheap, cached by the system) so a change applies without a restart.
    return Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}

