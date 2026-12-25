package com.dedoom.app

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

// ============================== Glass sheets, dialogs and pickers (0.4.6) ==============================
// Every bottom sheet, dialog and menu sits on the same smoked glass as the cards (glassPanel): the
// wallpaper shows through it while the scrim dims the page around it.

/** Bottom sheets: rounded along the top. */
val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/**
 * A modal bottom sheet on smoked glass: the one sheet every screen uses. [content] gets the full width
 * (pad it yourself) and is placed under a drag handle.
 *
 * Insets have one owner each. The keyboard belongs to the sheet itself: its window pads for it and the
 * sheet's resting place follows it frame by frame, so content must not pad for the keyboard again. The
 * status and navigation bars are padded here, inside the glass, so content needs no bar padding either.
 *
 * [keyboardOpening]: the sheet opens with the keyboard (its content asks for focus as it opens), with
 * a state from [rememberKeyboardSheetState]. Material's own opening is a spring towards
 * the sheet's resting place; while the keyboard rises that place moves every frame and the spring
 * restarts each time, so the sheet fell behind the keyboard and then popped up after it (0.4.5).
 * Here the sheet starts in place and rises with the keyboard itself: as the keyboard comes up, the
 * glass comes up out of it, in step, and both stop together.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    keyboardOpening: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) = OnSheet {
    val page = LocalSaveableStateRegistry.current
    val rising = keyboardOpening && !rememberReducedMotion()
    // Material fades its scrim in with its spring; a sheet that starts in place fades it in here.
    val scrimIn = remember { Animatable(if (rising) 0f else 1f) }
    LaunchedEffect(Unit) { scrimIn.animateTo(1f, tween(220)) }
    val scrim = BottomSheetDefaults.ScrimColor
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        scrimColor = scrim.copy(alpha = scrim.alpha * scrimIn.value),
        // The glass is drawn by the content below (the container is laid out before the sheet's
        // offset, so it can't draw a surface that moves with the sheet).
        containerColor = Color.Transparent,
        contentColor = Pal.text,
        tonalElevation = 0.dp,
        shape = SheetShape,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        val density = LocalDensity.current
        val ime = WindowInsets.ime
        // Closing with the keyboard up: Material slides the sheet down only to the keyboard's top edge and
        // removes its window while the keyboard is still up, so the keyboard, going down, uncovered the
        // sheet's last frame, frozen low on the screen. Here, however it closes (X, Save, the handle, a
        // tap outside, a swipe), the keyboard goes down at once and the glass sinks out of its own edge
        // faster than Material's slide, so nothing is left behind. A swipe let go brings it back.
        val sink = remember { Animatable(0f) }
        LaunchedEffect(sheetState) {
            snapshotFlow { sheetState.targetValue }
                .dropWhile { it == SheetValue.Hidden }
                .collectLatest { v ->
                    if (v == SheetValue.Hidden) {
                        val keyboardUp = ime.getBottom(density) > 0
                        focus.clearFocus(force = true)
                        keyboard?.hide()
                        if (keyboardUp) sink.animateTo(1f, tween(90, easing = FastOutLinearInEasing))
                    } else if (sink.value > 0f) {
                        sink.animateTo(0f, tween(150))
                    }
                }
        }
        val rise = if (rising) rememberKeyboardRise() else null
        Column(
            Modifier
                .fillMaxWidth()
                // How far the glass sits below its place: rising with the keyboard, or sinking as it closes.
                .layout { m, c ->
                    val p = m.measure(c)
                    layout(p.width, p.height) {
                        p.place(0, (p.height * maxOf(rise?.below() ?: 0f, sink.value)).roundToInt())
                    }
                }
                .glassPanel(SheetShape)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom)),
        ) {
            SheetHandle(sheetState, onDismissRequest)
            KeptWith(page) { content() }
        }
    }
}

/**
 * [content] in a window of its own keeps what is typed there with the page it was opened from ([page]). A window
 * brings its own store, which goes with it: behind the PIN screen everything filled in on a sheet was lost.
 */
@Composable
internal fun KeptWith(page: SaveableStateRegistry?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalSaveableStateRegistry provides page, content = content)

/** A sheet state for [GlassSheet] with keyboardOpening: it starts in place (see there), never springs open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberKeyboardSheetState(): SheetState {
    val density = LocalDensity.current
    val positional = { with(density) { 56.dp.toPx() } }
    val velocity = { with(density) { 125.dp.toPx() } }
    return rememberSaveable(saver = SheetState.Saver(true, positional, velocity, { true }, false)) {
        SheetState(true, positional, velocity, initialValue = SheetValue.Expanded)
    }
}

/**
 * Only a safety net: if no keyboard starts rising this long after the sheet's window has focus (a
 * hardware keyboard, or none installed), the sheet slides up by itself. Normally the keyboard's own
 * start moves it, well inside this.
 */
private const val KEYBOARD_WAIT_MS = 700L

/** How far the glass is still below its place while the sheet opens with the keyboard. */
private class KeyboardRise(private val ime: WindowInsets, private val target: WindowInsets, private val density: Density) {
    var following by mutableStateOf(false)
    var done by mutableStateOf(false)
    val alone = Animatable(1f)

    /** 1: all of the glass below its place (out of sight), 0: in place. Read while placing. */
    fun below(): Float = when {
        done -> 0f
        following -> {
            val t = target.getBottom(density)
            if (t <= 0) 0f else (1f - ime.getBottom(density).toFloat() / t).coerceIn(0f, 1f)
        }
        else -> alone.value
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberKeyboardRise(): KeyboardRise {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val target = WindowInsets.imeAnimationTarget
    val window = LocalWindowInfo.current
    val rise = remember { KeyboardRise(ime, target, density) }
    LaunchedEffect(rise) {
        if (ime.getBottom(density) == 0) {
            snapshotFlow { window.isWindowFocused }.first { it }
            val started = withTimeoutOrNull(KEYBOARD_WAIT_MS) {
                snapshotFlow { target.getBottom(density) }.first { it > 0 }
            }
            if (started != null) {
                rise.following = true
                // Up (or called off): from here the sheet simply sits on the keyboard.
                snapshotFlow { ime.getBottom(density) to target.getBottom(density) }.first { (now, end) -> end <= 0 || now >= end }
                rise.done = true
                return@LaunchedEffect
            }
        }
        rise.alone.animateTo(0f, tween(300, easing = FastOutSlowInEasing))
        rise.done = true
    }
    return rise
}

/**
 * The sheet's drag handle, inside the glass. Like Material's: a tap closes the sheet, and TalkBack
 * offers Dismiss on it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.SheetHandle(state: SheetState, onDismissRequest: () -> Unit) {
    val scope = rememberCoroutineScope()
    val close: () -> Unit = {
        scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) onDismissRequest() }
    }
    Box(
        Modifier
            .align(Alignment.CenterHorizontally)
            .sizeIn(minWidth = 48.dp)
            .clickable(onClickLabel = "Close the sheet", indication = GlassFocusIndication, interactionSource = null) { close() }
            .semantics(mergeDescendants = true) {
                contentDescription = "Drag handle"
                dismiss("Close the sheet") { close(); true }
            }
            .padding(vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 32.dp, height = 4.dp).background(Pal.dim.copy(alpha = 0.5f), CircleShape))
    }
}

/**
 * Android's clock time picker in the app's colours (warm glass-like card, green hand and buttons),
 * light or dark as the app is, not as the phone is. [minutes] after midnight in, and out via [onPick].
 */
fun showTimePicker(c: Context, minutes: Int, onPick: (Int) -> Unit) {
    val m = Math.floorMod(minutes, 24 * 60)
    val theme = if (Look.dark.value) R.style.DeDoomTimePicker_Dark else R.style.DeDoomTimePicker_Light
    OpenPicker { TimePickerDialog(c, theme, { _, h, min -> onPick(h * 60 + min) }, m / 60, m % 60, false) }.show()
}

private var openPicker: OpenPicker? = null

/** The time picker on screen; forgotten as soon as it closes. */
private class OpenPicker(private val make: () -> TimePickerDialog) {
    private var dialog = make()

    fun show() {
        openPicker = this
        val d = dialog
        d.setOnDismissListener { if (openPicker === this && dialog === d) openPicker = null }
        d.show()
    }

    fun close() = dialog.dismiss()

    /** Another layout for the other orientation, with the time picked so far. */
    fun turn() {
        val old = dialog
        val picked = old.onSaveInstanceState()
        dialog = make()
        old.dismiss()
        dialog.onRestoreInstanceState(picked)
        show()
    }
}

/** Closes the time picker without a change: it is its own window and would stay in front of the PIN screen. */
internal fun closeTimePicker() { runCatching { openPicker?.close() } }

/** The phone was turned: Android's picker is made for one orientation. */
internal fun turnTimePicker() { runCatching { openPicker?.turn() } }
