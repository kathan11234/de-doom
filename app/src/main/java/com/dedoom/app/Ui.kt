package com.dedoom.app

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// ============================== Material colours ==============================
// Every colour comes from Pal (Look.kt) and follows the light / dark switch. Material parts (dialogs,
// menus, text fields) get an opaque cream or charcoal surface, so nothing muddy shows through them.

private fun colorsFor(dark: Boolean) = if (dark) darkColorScheme(
    primary = Pal.green,
    onPrimary = Pal.onGreen,
    primaryContainer = Pal.green.copy(alpha = 0.35f),
    onPrimaryContainer = Pal.text,
    secondary = Pal.greenInk,
    onSecondary = Pal.onGreen,
    secondaryContainer = Pal.green.copy(alpha = 0.30f),
    onSecondaryContainer = Pal.text,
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
    secondaryContainer = Pal.green.copy(alpha = 0.30f),
    onSecondaryContainer = Pal.text,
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
    small = Corners.small,
    medium = RoundedCornerShape(18.dp),
    large = Corners.group,
    extraLarge = Corners.hero,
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

/** How often heavier data (breaks, penalties, limits, the streak, Home's list) is read again on a page. */
const val SLOW_TICK_MS = 3_000L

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

// ============================== Frost ==============================

/** A liquid glass card holding free content. [alpha] is kept for callers. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun FrostSurface(
    modifier: Modifier = Modifier,
    shape: Shape = Corners.hero,
    alpha: Float = 0.78f,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.liquidGlass(shape), content = content)
}

// ============================== Navigation ==============================

enum class NavIcon { TODAY, APPS, LOG, SETTINGS }

/** True when the phone asks for reduced motion (animations off). */
@Composable
fun rememberReducedMotion(): Boolean = ReducedMotion.state(LocalContext.current).value

/** One app-wide reading of the system's "remove animations", kept current by a settings observer. */
object ReducedMotion {
    private var state: androidx.compose.runtime.MutableState<Boolean>? = null

    private fun read(c: Context) =
        Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    @Synchronized
    fun state(c: Context): androidx.compose.runtime.State<Boolean> {
        state?.let { return it }
        val app = c.applicationContext
        val s = mutableStateOf(read(app))
        app.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false,
            object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { s.value = read(app) }
            },
        )
        state = s
        return s
    }
}

