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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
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

// ============================== "Amber Frost" palette ==============================
// Warm charcoal surfaces, off-white text, one muted amber accent used for selection,
// the primary action and the Today hero glow.

val Accent = Color(0xFFE8B76A)
val Good = Color(0xFF8ED6A2)
val Bad = Color(0xFFFF8F84)

val Charcoal = Color(0xFF121110)
val CardColor = Color(0xFF1C1A17)
val CardHigh = Color(0xFF25221E)
val CardHighest = Color(0xFF2E2A25)
val Hairline = Color(0xFF34302A)
val TextMain = Color(0xFFF3EEE7)
val TextSecondary = Color(0xFFBEB5A8)
val AccentContainer = Color(0xFF3D2F18)
val OnAccentContainer = Color(0xFFFFDDA8)

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF2B1D07),
    primaryContainer = AccentContainer,
    onPrimaryContainer = OnAccentContainer,
    secondary = Accent,
    onSecondary = Color(0xFF2B1D07),
    secondaryContainer = AccentContainer,
    onSecondaryContainer = OnAccentContainer,
    background = Charcoal,
    onBackground = TextMain,
    surface = Charcoal,
    onSurface = TextMain,
    surfaceVariant = CardColor,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = Charcoal,
    surfaceContainerLow = CardColor,
    surfaceContainer = CardColor,
    surfaceContainerHigh = CardHigh,
    surfaceContainerHighest = CardHighest,
    outline = Color(0xFF7A7063),
    outlineVariant = Hairline,
    error = Bad,
    onError = Color(0xFF3A0B07),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun DeDoomTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Colors, shapes = AppShapes, content = content)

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
    Surface(modifier.fillMaxWidth(), shape = GroupShape, color = CardColor, contentColor = TextMain) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

/** Small section label above a grouped card. */
@Composable
fun GroupHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 12.dp, top = 6.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = TextSecondary,
    )
}

/** A roomy rounded card holding rows separated by [InsetDivider]s. */
@Composable
fun GroupCard(
    header: String?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) GroupHeader(header)
        Surface(Modifier.fillMaxWidth(), shape = GroupShape, color = CardColor, contentColor = TextMain) {
            Column(content = content)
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
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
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
        Switch(checked = checked, onCheckedChange = null)
    }
}

// ============================== Pills ==============================

/** Neutral state label with a coloured dot; the words carry the meaning, not the colour. */
@Composable
fun StatusPill(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = TextMain)
    }
}

/** Single-choice pill (filters). 48dp touch target, selected state exposed to TalkBack. */
@Composable
fun SelectPill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .background(if (selected) AccentContainer else CardColor)
            .border(1.dp, if (selected) Accent.copy(alpha = 0.6f) else Hairline, CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) OnAccentContainer else TextSecondary,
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

/** Translucent warm tint with a soft top edge highlight; opaque on older Android. */
@Composable
fun FrostSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    alpha: Float = 0.78f,
    content: @Composable BoxScope.() -> Unit,
) {
    val fill: Brush = if (FrostSupported) {
        Brush.verticalGradient(
            listOf(CardHighest.copy(alpha = (alpha + 0.06f).coerceAtMost(1f)), CardHigh.copy(alpha = alpha))
        )
    } else SolidColor(CardHigh)
    val edge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.04f)))
    Box(
        modifier
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, edge, shape),
        content = content,
    )
}

/** A static, Gaussian-blurred warm glow drawn behind the Today hero. Nothing on older Android. */
@Composable
fun AmberGlow(modifier: Modifier, strength: Float) {
    if (!FrostSupported) return
    Canvas(modifier.blur(56.dp, BlurredEdgeTreatment.Unbounded)) {
        drawCircle(
            Accent.copy(alpha = strength),
            radius = size.minDimension * 0.42f,
            center = Offset(size.width * 0.80f, size.height * 0.30f),
        )
        drawCircle(
            Color(0xFF8A5A2B).copy(alpha = strength * 0.8f),
            radius = size.minDimension * 0.34f,
            center = Offset(size.width * 0.15f, size.height * 0.85f),
        )
    }
}

// ============================== Navigation ==============================

enum class NavIcon { TODAY, APPS, LOG, SETTINGS }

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

