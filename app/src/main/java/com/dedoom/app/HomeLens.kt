@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.dedoom.app

import android.graphics.RuntimeShader
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Home's controls and the liquid glass card each turns into (the approved Home preview, 26 Dec 2026). One piece of glass
 * from the control's own bounds to the card and back, on one spring that can turn round anywhere: its words ride along,
 * then the card's content comes in. HomeLensMorph.kt has the arithmetic, HomeCards.kt what the cards say.
 */

/** One control on its way into its card, open, or on its way back. */
@Stable
internal class Lens(
    first: HomeCard,
    /** The control it comes from ([lensSource]); null when that isn't there any more. */
    val source: String?,
    from: Rect,
    /** The control's own corners. */
    val round: Dp,
    /** The control's words, which ride on the glass. */
    val seed: (@Composable () -> Unit)?,
    private val host: HomeLens,
    private val scope: CoroutineScope,
    /** It was open before the screen was turned. */
    private val kept: Boolean = false,
) {
    /** What it shows, the last one on top: a task opened from the list goes back to the list. */
    val cards = mutableStateListOf(first)
    val card: HomeCard get() = cards.last()
    val modal = first.modal
    /** Where it is heading. */
    var open by mutableStateOf(true)
        private set
    /** Saved, deleted or on to another page: nothing to open again. */
    var over = false
        private set
    /** Where its glass comes from and goes back to, px in the root. */
    var from by mutableStateOf(from)
        private set
    /** Where it rests, px in the root. */
    var rest = Rect.Zero

    /** 0 the control .. 1 the card, and how far the content may show. Read while drawing. */
    private val way = Animatable(if (kept) 1f else 0f)
    private val words = Animatable(if (kept) 1f else 0f)
    private val fade = Animatable(1f)
    val p get() = way.value
    val said get() = words.value
    val seen get() = fade.value
    /** Far enough open for its buttons: a second quick tap on the control must not reach one of them. */
    val ready get() = open && words.value > .6f

    /** A finger is on the glass on its way back: it doesn't vanish from under it. */
    var held by mutableStateOf(false)

    private var job: Job? = null
    private var begun = kept

    /** Its place is known now. */
    fun begin() {
        if (begun) return
        begun = true
        if (open) go(true)
    }

    /** Back into the control. [over]: for good. */
    fun hide(over: Boolean = false) {
        if (over) this.over = true
        if (!open) return
        host.bounds(source)?.let { from = it }
        open = false
        if (begun) go(false) else end()
    }

    /** Caught on its way back: it opens again from where it is. */
    fun again() { if (!open && !over) { open = true; go(true) } }

    /** Back, ✕ and saving: to the card under this one, else into the control. */
    fun back(over: Boolean = false) { if (cards.size > 1) cards.removeAt(cards.lastIndex) else hide(over) }

    /** Another page comes: it goes where it is. */
    fun leave() {
        over = true
        open = false
        job?.cancel()
        job = scope.launch {
            if (!host.reduce) fade.animateTo(0f, tween(150))
            end()
        }
    }

    /** At once. */
    fun end() {
        job?.cancel()
        open = false
        host.lenses.remove(this)
        TaskArrival.land()
    }

    private fun go(to: Boolean) {
        job?.cancel()
        val goal = if (to) 1f else 0f
        job = scope.launch {
            if (host.reduce) { way.snapTo(goal); words.snapTo(goal) } else coroutineScope {
                launch {
                    way.animateTo(
                        goal,
                        if (to) spring(dampingRatio = .6f, stiffness = 490f, visibilityThreshold = .0008f)
                        else spring(dampingRatio = 1f, stiffness = 520f, visibilityThreshold = .004f),
                    )
                }
                launch { words.animateTo(goal, if (to) tween(180, delayMillis = if (words.value == 0f) 110 else 0) else tween(140)) }
            }
            if (!to) { snapshotFlow { held }.first { !it }; job = null; end() }
        }
    }
}

/** Home's cards. Held by the app's shell, as they lie over the dock too. */
@Stable
internal class HomeLens(private val scope: CoroutineScope) {
    val lenses = mutableStateListOf<Lens>()
    /** Something a card changed: Home reads its day again. */
    val changed = mutableIntStateOf(0)
    /** The one location check of the college check-in is running. */
    var checking by mutableStateOf(false)
    /** What a completed, moved or deleted task can go back to; one for Home and the list. */
    var undo by mutableStateOf<TaskUndo?>(null)
    /** The task that was just brought back, for the front ticket. */
    var front by mutableStateOf<String?>(null)
    var reduce = false
    private val at = HashMap<String, LayoutCoordinates>()

    /** An open card: the rest of the app waits. */
    val covered get() = lenses.any { it.modal && it.open }
    val done get() = lenses.any { it.card == HomeCard.Done && it.open }

    internal fun put(key: String, c: LayoutCoordinates) { at[key] = c }
    internal fun drop(key: String) { if (at[key]?.isAttached != true) at.remove(key) }
    fun bounds(key: String?): Rect? = at[key]?.takeIf { it.isAttached }?.let { c -> Rect(c.positionInRoot(), c.size.toSize()).takeIf { !it.isEmpty } }

    /**
     * Opens [card] out of the control [source], or out of [from] (px in the root). Nothing while another card is open. A
     * control tapped while its glass is still coming back opens it again from there.
     */
    fun show(card: HomeCard, source: String?, round: Dp, from: Rect? = null, seed: (@Composable () -> Unit)? = null) {
        if (card.modal && covered) return
        lenses.filter { it.card == HomeCard.Done }.forEach { it.hide(over = true) }
        val old = source?.let { s -> lenses.firstOrNull { it.source == s } }
        if (old != null) {
            if (old.card == card && !old.over) return old.again()
            old.end()
        }
        val start = from ?: at[source]?.takeIf { it.isAttached }?.let { it.boundsInRoot().takeIf { r -> !r.isEmpty } ?: bounds(source) } ?: return
        lenses += Lens(card, source, start, round, seed, this, scope)
    }

    /** Another page, tab or the notifications came to the front. */
    fun leave() { lenses.toList().forEach { it.leave() } }

    /** How much of the control [key] itself shows: its glass is away while its card is there. Read while drawing. */
    fun control(key: String): Float = lenses.firstOrNull { it.source == key }?.let { l ->
        maxOf(1 - HomeLensMorph.ease(l.p / .16f), 1 - l.seen)
    } ?: 1f

    companion object {
        fun saver(scope: CoroutineScope) = Saver<HomeLens, ArrayList<String>>(
            save = { h -> h.lenses.lastOrNull { it.modal && it.open }?.let { l -> ArrayList(listOf(l.source.orEmpty()) + l.cards.map(HomeCard::encode)) } ?: arrayListOf() },
            restore = { s ->
                HomeLens(scope).also { h ->
                    val cards = s.drop(1).mapNotNull(HomeCard::decode)
                    if (cards.isNotEmpty()) h.lenses += Lens(cards.first(), s[0].ifEmpty { null }, Rect.Zero, 24.dp, null, h, scope, kept = true).also { it.cards.addAll(cards.drop(1)) }
                }
            },
        )
    }
}

/** Null outside the app's shell. */
internal val LocalHomeLens = staticCompositionLocalOf<HomeLens?> { null }

@Composable
internal fun rememberHomeLens(): HomeLens {
    val scope = rememberCoroutineScope()
    return rememberSaveable(saver = HomeLens.saver(scope)) { HomeLens(scope) }
}

/** This control's glass is what its card grows out of: it is out of sight while that is away. */
@Composable
internal fun Modifier.lensSource(key: String): Modifier {
    val home = LocalHomeLens.current ?: return this
    DisposableEffect(home, key) { onDispose { home.drop(key) } }
    return onGloballyPositioned { home.put(key, it) }.graphicsLayer {
        alpha = home.control(key)
        // No offscreen copy: that would cut the glass's shadow.
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** On the whole app: a touch anywhere else sends the completion pill away, and still does what it does there. */
internal fun Modifier.hidesDonePill(home: HomeLens): Modifier = pointerInput(home) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        home.lenses.filter { it.card == HomeCard.Done && it.open && !it.rest.contains(down.position) }.forEach { it.hide(over = true) }
    }
}

/** What a card's content can do with the glass it is on. */
internal class LensScope(private val lens: Lens, private val home: HomeLens) {
    /** To what lies under this card, else back into its control. [over]: it is finished, so it can't be caught and opened again. */
    fun back(over: Boolean = false) = lens.back(over)
    fun hide(over: Boolean = false) = lens.hide(over)
    /** Another card on the same glass. (Not "to": in a Column that is Kotlin's own, which makes a Pair and does nothing.) */
    fun turnTo(card: HomeCard) { if (lens.ready) lens.cards += card }
    fun leave() = home.leave()
    val closing get() = !lens.open
}

/** Home's cards over the whole [stage] (px), dock included. [content] says what is on one. */
@Composable
internal fun HomeLensOverlay(home: HomeLens, backdrop: Backdrop?, stage: Size, content: @Composable LensScope.(HomeCard) -> Unit) {
    for (l in home.lenses) key(l) { LensCard(l, home, backdrop, stage, content) }
}

/** How tall this phone's keyboard was the last time a card saw it, px. */
private var keyboardWas = 0

@Composable
private fun LensCard(l: Lens, home: HomeLens, backdrop: Backdrop?, stage: Size, content: @Composable LensScope.(HomeCard) -> Unit) {
    val density = LocalDensity.current
    val d = density.density
    val dark = Look.dark.value
    val card = l.card
    val scope = remember(l) { LensScope(l, home) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val status = WindowInsets.statusBars.getTop(density)
    val bar = WindowInsets.navigationBars.getBottom(density)
    // Where the keyboard is going, not where it is: the card moves there once, together with it.
    val keyboard = if (card.compact) 0 else WindowInsets.imeAnimationTarget.getBottom(density)
    // A new task opens with the keyboard: its card goes straight to its place above it.
    var expected by remember(l) { mutableStateOf(card is HomeCard.Add) }
    LaunchedEffect(keyboard > 0) { if (keyboard > 0) expected = false }
    if (keyboard > 0) keyboardWas = keyboard
    LaunchedEffect(l) { if (expected) { delay(900); expected = false } }
    val under = maxOf(bar, if (expected) keyboardWas.takeIf { it > 0 } ?: (stage.height * .36f).roundToInt() else keyboard)
    val roof = status + 8 * d
    val floor = stage.height - under - 14 * d
    val w = HomeLensMorph.width(stage.width / d, card.compact, density.fontScale) * d
    var tall by remember { mutableStateOf(0) }
    val from = l.from.takeIf { !it.isEmpty } ?: home.bounds(l.source) ?: Rect(Offset(stage.width / 2 - 20 * d, stage.height / 2 - 20 * d), Size(40 * d, 40 * d))
    val goal = HomeLensMorph.place(from.translate(-origin), w, tall.toFloat(), stage.width, roof, floor, card.compact, 12 * d)
    l.rest = goal.translate(origin)
    // Taller or shorter content, or the keyboard: the glass goes there on a spring of its own.
    val top = remember { Animatable(0f) }
    val height = remember { Animatable(0f) }
    LaunchedEffect(goal.top, tall) {
        if (tall == 0) return@LaunchedEffect
        if (height.value == 0f || home.reduce) {
            top.snapTo(goal.top)
            height.snapTo(tall.toFloat())
            l.begin()
        } else {
            launch { top.animateTo(goal.top, spring(dampingRatio = .9f, stiffness = 460f, visibilityThreshold = .5f)) }
            launch { height.animateTo(tall.toFloat(), spring(dampingRatio = .9f, stiffness = 460f, visibilityThreshold = .5f)) }
        }
    }
    val morph = {
        val a = from.translate(-origin)
        HomeLensMorph(a, min(l.round.value * d, a.height / 2), Rect(goal.left, top.value, goal.left + w, top.value + height.value), l.p, d)
    }

    val focus = LocalFocusManager.current
    val keys = LocalSoftwareKeyboardController.current
    LaunchedEffect(l.open) {
        if (!l.open && l.modal) { focus.clearFocus(force = true); keys?.hide() }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        if (l.modal) {
            // Also while it closes: a second Back mustn't leave the app.
            BackHandler { if (l.open) l.back() }
            val veil = if (dark) Color(0x33080B14) else Color(0x1C243341)
            Box(
                Modifier.fillMaxSize()
                    .drawBehind { drawRect(veil, alpha = HomeLensMorph.ease(l.p) * l.seen) }
                    // On its way back the rest of Home takes touches again.
                    .then(if (l.open) Modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Close") { l.hide() } else Modifier)
                    .clearAndSetSemantics {},
            )
        }
        Box(Modifier.fillMaxSize().lensSkin(backdrop, dark, l, { origin }, morph))
        val room = (floor - roof).roundToInt().coerceAtLeast(0)
        Box(
            Modifier
                .graphicsLayer {
                    val m = morph()
                    translationX = m.skin.left
                    translationY = m.skin.top
                    clip = true
                    shape = CardShape(m.skin.width, m.skin.height, m.corner)
                    alpha = m.content * l.said * l.seen
                }
                .pointerInput(l) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (l.ready) return@awaitEachGesture
                        // Not there yet, or on its way back: a tap on the glass opens it again and nothing in it is pressed.
                        val back = !l.open
                        down.consume()
                        var tapped = false
                        // The glass moves under the finger: how far that went is told on the screen, not on the glass.
                        val start = down.position + morph().skin.topLeft
                        l.held = back
                        try {
                            do {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                val ch = e.changes.firstOrNull { it.id == down.id }
                                if (ch != null && !ch.pressed) tapped = !ch.isConsumed && (ch.position + morph().skin.topLeft - start).getDistance() < viewConfiguration.touchSlop
                                e.changes.forEach { it.consume() }
                            } while (e.changes.any { it.pressed })
                            if (back && tapped) l.again()
                        } finally { l.held = false }
                    }
                }
                .layout { m, _ ->
                    val a = m.measure(Constraints(minWidth = w.roundToInt(), maxWidth = w.roundToInt(), minHeight = if (card.compact) (HomeLensMorph.COMPACT_HEIGHT * d).roundToInt() else 0, maxHeight = maxOf(room, (HomeLensMorph.COMPACT_HEIGHT * d).roundToInt())))
                    layout(a.width, a.height) { a.place(0, 0) }
                }
                .onSizeChanged { tall = it.height }
                .semantics {
                    paneTitle = card.title
                    if (l.modal) dismiss { l.hide(); true }
                },
        ) {
            val holder = rememberSaveableStateHolder()
            // The list keeps its place while one of its tasks is open over it.
            key(card) {
                val come = remember { Animatable(if (l.cards.size > 1 || l.said > 0f) 0f else 1f) }
                LaunchedEffect(Unit) { if (come.value < 1f) come.animateTo(1f, tween(if (home.reduce) 0 else 180)) }
                Box(Modifier.graphicsLayer {
                    alpha = come.value
                    translationY = 7 * density.density * (1 - l.said)
                }) {
                    CompositionLocalProvider(LocalGlassBed provides LensBed.SHEET, LocalContentColor provides Pal.text) {
                        holder.SaveableStateProvider(card.encode()) { scope.content(card) }
                    }
                }
            }
        }
        l.seed?.let { words ->
            Box(
                Modifier
                    .graphicsLayer {
                        val m = morph()
                        translationX = m.skin.center.x - size.width / 2
                        translationY = m.skin.center.y - size.height / 2
                        alpha = m.seed * l.seen
                    }
                    .layout { m, _ ->
                        val a = m.measure(Constraints.fixed(from.width.roundToInt(), from.height.roundToInt()))
                        layout(a.width, a.height) { a.place(0, 0) }
                    }
                    .clearAndSetSemantics {},
            ) { words() }
        }
    }
}

// ============================== the glass ==============================

private val FilmDark = arrayOf(0f to Color(0xD6455363), .45f to Color(0xB31B2633), .78f to Color(0xC0172332), 1f to Color(0xCC3A4A5A))
private val FilmLight = arrayOf(0f to Color(0xE6FFFFFF), .43f to Color(0xBFF7FBFF), .78f to Color(0xC4ECF3FC), 1f to Color(0xDBFFFFFF))
private const val BLUR_DP = 12f
/** The page behind the glass is blurred, and bent at the rim, at a third of its size. */
private const val SMALL = 3f
private const val BAND_DP = 23f
private const val BEND_DP = 30f

/** The glass of [l]: its shadow, the page behind it blurred and bent at the rim, its smoke or milk, and the bright edge. */
@Composable
private fun Modifier.lensSkin(backdrop: Backdrop?, dark: Boolean, l: Lens, origin: () -> Offset, morph: () -> HomeLensMorph): Modifier {
    val pane = rememberGraphicsLayer()
    val tools = remember { GlassTools() }
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && lensShadersSupported) runCatching { RuntimeShader(LENS_LAYER_AGSL) }.getOrNull() else null
    }
    return drawWithCache {
        val soft = if (backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) softened(BLUR_DP * density / SMALL) else null
        if (backdrop != null) {
            pane.clip = true
            val at = backdrop.origin - origin()
            pane.record(this, layoutDirection, IntSize((size.width / SMALL).roundToInt(), (size.height / SMALL).roundToInt())) {
                scale(1f / SMALL, Offset.Zero) { translate(at.x, at.y) { drawLayer(backdrop.layer) } }
            }
            if (soft != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) pane.renderEffect = soft.asComposeRenderEffect()
        }
        // Without the blur the film alone keeps the page's words out.
        val film = (if (dark) FilmDark else FilmLight).map { (at, c) -> at to if (backdrop == null) c.copy(alpha = .97f) else c }.toTypedArray()
        val veil = if (dark) Color(0x33080B14) else Color(0x1C243341)
        val shadow = if (dark) Color(0x6B02050C) else Color(0x3325384B)
        val line = Color.White.copy(alpha = if (dark) .62f else .9f)
        var bent = Rect.Zero
        onDrawBehind {
            val m = morph()
            val k = m.body * l.seen
            if (k <= 0f) return@onDrawBehind
            val r = m.skin
            tools.path.rewind()
            tools.path.addRoundRect(RoundRect(r, CornerRadius(m.corner)))
            drawLensShadow(tools.path, (6 + 14 * m.shade).dp, (2.5f + 9.5f * m.shade).dp, shadow.copy(alpha = shadow.alpha * k), tools.paint)
            clipPath(tools.path) {
                if (backdrop != null) {
                    if (shader != null && soft != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && r != bent) {
                        bent = r
                        pane.renderEffect = bent(shader, soft, r, m.corner, density).asComposeRenderEffect()
                    }
                    pane.alpha = k
                    scale(SMALL, Offset.Zero) { drawLayer(pane) }
                    drawRect(veil.copy(alpha = veil.alpha * m.shade * k), r.topLeft, r.size)
                }
                drawRect(cssLinear(145f, r, *film), r.topLeft, r.size, alpha = k)
            }
            drawLensEdges(tools.path, dark, 1.15f, r.topLeft, r.size, k)
            drawPath(tools.path, line, alpha = k * (.35f + .65f * m.shade), style = Stroke(1.3f * density))
        }
    }
}

/** Blurred by [sigma] px and richer in colour. */
@RequiresApi(Build.VERSION_CODES.S)
private fun softened(sigma: Float): android.graphics.RenderEffect {
    // CSS blurs by a deviation, Android by a radius.
    val radius = ((sigma - .5f) / .57735f).coerceAtLeast(.1f)
    val rich = android.graphics.ColorMatrix().apply { setSaturation(1.75f) }
    return android.graphics.RenderEffect.createColorFilterEffect(
        android.graphics.ColorMatrixColorFilter(rich),
        android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP),
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun bent(rs: RuntimeShader, soft: android.graphics.RenderEffect, r: Rect, corner: Float, d: Float): android.graphics.RenderEffect {
    rs.setFloatUniform("center", r.center.x / SMALL, r.center.y / SMALL)
    rs.setFloatUniform("halfSize", r.width / 2 / SMALL, r.height / 2 / SMALL)
    rs.setFloatUniform("radius", corner / SMALL)
    val band = min(BAND_DP * d, min(r.width, r.height) * .42f).coerceAtLeast(1f)
    rs.setFloatUniform("band", band / SMALL)
    rs.setFloatUniform("strength", band * (BEND_DP / BAND_DP) / SMALL)
    return android.graphics.RenderEffect.createChainEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(rs, "content"), soft)
}
