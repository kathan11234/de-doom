package com.dedoom.app

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The Partner button held for half a second on Home: the partner's dashboard alone, as a card over a dimmed and softened
 * Home, and it stays there. It is the very dashboard of the Partner page (PartnerDash.kt) on the same wallpaper glass, with
 * its four controls and their cards (PartnerDrop.kt). A tap and a pull on the button open the page as ever (PartnerMorph.kt).
 */

/** Held this long the button shows the dashboard instead of opening the page. */
internal const val PARTNER_HOLD_MS = 500L

/** Whether the dashboard is over Home, and how far. Held by the app's shell. */
@Stable
internal class PeekState(private val scope: CoroutineScope) {
    var open by mutableStateOf(false)
        private set
    /** Any of it is there. */
    var shown by mutableStateOf(false)
        private set
    /** 0 the button .. 1 the card. Read while drawing. */
    private val way = Animatable(0f)
    val p get() = way.value
    /** Far enough open for its controls. */
    val ready get() = open && p > .8f
    var reduce = false
    private var job: Job? = null

    fun show() = go(true)
    fun hide() { if (open) go(false) }

    /** Another page came. */
    fun gone() {
        job?.cancel()
        open = false
        shown = false
        job = scope.launch { way.snapTo(0f) }
    }

    private fun go(to: Boolean) {
        job?.cancel()
        open = to
        shown = true
        job = scope.launch {
            val goal = if (to) 1f else 0f
            val part = kotlin.math.abs(goal - way.value).coerceIn(.3f, 1f)
            if (reduce) way.snapTo(goal)
            else way.animateTo(goal, tween(((if (to) 390 else 240) * part).toInt(), easing = if (to) Rise else Fall))
            if (!to) shown = false
        }
    }

    private companion object {
        val Rise = CubicBezierEasing(.19f, .9f, .22f, 1f)
        val Fall = CubicBezierEasing(.4f, 0f, .3f, 1f)
    }
}

/** The glass on its way from the button [from] to the card [to] at [p]; px. */
internal fun peekSkin(from: Rect, to: Rect, p: Float): Rect {
    fun mix(a: Float, b: Float) = a + (b - a) * p
    return Rect(mix(from.left, to.left), mix(from.top, to.top), mix(from.right, to.right), mix(from.bottom, to.bottom))
}

private const val BLUR_DP = 6f

/** On everything under the dashboard: softly blurred as far as it is open (Android 12 on). */
internal fun Modifier.underPeek(peek: PeekState): Modifier {
    var last = 0f
    var effect: RenderEffect? = null
    return graphicsLayer {
        // In steps: a new effect only where the eye could tell.
        val step = if (!peek.shown) 0f else (peek.p.coerceIn(0f, 1f) * 20).roundToInt() / 20f
        if (step != last) {
            effect = if (step > 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val radius = ((BLUR_DP * density * step - .5f) / .57735f).coerceAtLeast(.1f)
                android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP).asComposeRenderEffect()
            } else null
            last = step
        }
        renderEffect = effect
    }
}

/** A rounded rectangle anywhere, also outside the bounds it clips. */
private data class SkinShape(val r: Rect, val corner: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(RoundRect(r, CornerRadius(corner)))
}

/**
 * The dashboard over Home, out of the button at [pill] (px in the root) and just under it. A tap outside or Back closes it;
 * while one of its controls is a card, that card (over this) takes both. [open]: to the page the link card offers.
 */
@Composable
internal fun PartnerPeek(peek: PeekState, drops: DropState, pill: Rect, maxWidth: Dp, open: (Page) -> Unit) {
    if (!peek.shown) return
    val c = LocalContext.current
    val density = LocalDensity.current
    val d = density.density
    val dark = Look.dark.value
    var origin by remember { mutableStateOf(Offset.Zero) }
    var card by remember { mutableStateOf(Rect.Zero) }
    val sampler = remember { LensSampler() }
    val tools = remember { GlassTools() }
    val skin = {
        val to = card.translate(-origin)
        if (card.isEmpty) Rect.Zero else peekSkin(pill.translate(-origin), to, peek.p)
    }
    val corner = { r: Rect -> min(r.height / 2, pill.height / 2 + (28 * d - pill.height / 2) * peek.p) }
    // Also while it closes: a second Back mustn't leave the app.
    BackHandler { peek.hide() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        Box(
            Modifier.fillMaxSize()
                .drawBehind { drawRect(if (dark) Color(0x570A121D) else Color(0x3D0D1827), alpha = peek.p.coerceIn(0f, 1f)) }
                .then(if (peek.open) Modifier.clickable(interactionSource = null, indication = null, onClickLabel = "Close") { peek.hide() } else Modifier)
                .clearAndSetSemantics {},
        )
        Box(Modifier.fillMaxSize().drawBehind {
            // The wallpaper itself behind the dashboard, as on its page: Home's words never show through it.
            BgMotion.frame.intValue
            val r = skin()
            if (r.isEmpty) return@drawBehind
            tools.path.rewind()
            tools.path.addRoundRect(RoundRect(r, CornerRadius(corner(r))))
            drawLensShadow(tools.path, (6 + 12 * peek.p).dp, (3 + 8 * peek.p).dp, Color(if (dark) 0x8002050C else 0x3D25384B), tools.paint)
            clipPath(tools.path) {
                inset(r.left, r.top, size.width - r.right, size.height - r.bottom) {
                    sampler.draw(this, origin + r.topLeft, corner(r), null, dark)
                }
                drawRect(if (dark) Color(0x240B1018) else Color(0x24FFFFFF), r.topLeft, r.size)
            }
        })
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = with(density) { (pill.bottom - origin.y).coerceAtLeast(0f).toDp() } + 8.dp)
                .padding(horizontal = 16.dp)
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .onGloballyPositioned { card = Rect(it.positionInRoot(), it.size.toSize()) }
                .graphicsLayer {
                    val r = skin()
                    if (peek.p < 1f) {
                        clip = true
                        shape = SkinShape(r.translate(origin - card.topLeft), corner(r))
                    }
                    alpha = DropMorph.ease((peek.p - .12f) / .6f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }
                // Touches between its controls stay on it; until it is there it takes none for them.
                .pointerInput(peek) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).let { if (!peek.ready) it.consume() }
                    }
                }
                .semantics { paneTitle = "Partner dashboard"; dismiss { peek.hide(); true } },
        ) {
            CompositionLocalProvider(LocalDrops provides drops, LocalPartnerInk provides true) {
                Sync.version.intValue
                val s = rememberPartnerStatus()
                if (s == null) LinkCard(linkState(c), open) else Dashboard(s)
            }
        }
    }
}
