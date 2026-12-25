package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.channels.Channel

private val FocusRing = Color(0xFFE8B76A)

/** Tab labels: dark ink on light glass, warm off-white on smoked glass, each over a soft bed. */
private fun labelOn(dark: Boolean) = if (dark) LabelOn else Color(0xFF1C1916)
private fun labelOff(dark: Boolean) = if (dark) LabelOff else Color(0xFF3B332C)
private val LightHalo = androidx.compose.ui.graphics.Shadow(Color.White.copy(alpha = 0.9f), blurRadius = 8f)

/** The dock's touches and motion, shared with what draws its glass (GlassDock.kt) and the droplet (NowBell.kt). */
@Stable
class PillState(n: Int, actionIndex: Int = -1) {
    /** Which tab a touch means. */
    val sim = PillSim(n, actionIndex = actionIndex)
    /** What is seen. */
    val motion = DockMotion(n)
    /** Bumped once per animation frame; read only while drawing, so frames never recompose. */
    val tick = mutableIntStateOf(0)
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    /** Something may move: wakes the frame loop. */
    fun kick() { kicks.trySend(Unit) }

    /** The frame loop: runs only while something moves or a finger is down, then waits for the next [kick]. */
    suspend fun run() {
        for (k in kicks) {
            var last = System.nanoTime()
            while (true) {
                val t = withFrameNanos { it }
                motion.advance(((t - last) / 1e9).coerceIn(0.0, 0.05))
                last = t
                val done = motion.settled()
                tick.intValue++
                if (done) break
            }
        }
    }
}

/**
 * The dock's tabs. [PillSim] decides which one a touch means and [DockMotion] how the glass answers; this feeds
 * them touches and draws the icons and labels, which ride the glass. The glass itself, 4 dp taller on each side,
 * is drawn behind by glassDock.
 *
 * As wide as the caller says and at least 54 dp tall; it grows taller with enlarged text, so labels stay
 * readable and every tab stays a full-size touch target.
 *
 * Holding and sliding: a lens in the glass stays exactly under the finger, the icons near it grow and lean, and
 * each tab it crosses (past a small boundary buffer) opens at once, before release; the app fades straight to the
 * latest one, interrupting any fade still running. Release springs the glass back and the light into the tab.
 * All of it is drawn only: tab bounds, touch zones and accessibility targets never move.
 * Reduced motion: no lens; the light jumps to the new tab.
 * TalkBack and keyboards select tabs through normal tab semantics.
 *
 * [PillSim.actionIndex] (optional) makes one slot an action instead of a tab (the centre "New task"): a tap on
 * it, or a held drag released on it, calls [onAction] with the tab that was selected when the touch
 * began; sliding across it changes nothing. It reads as a button to TalkBack and keyboards.
 */
@Composable
fun PillDock(
    labels: List<String>,
    icons: List<NavIcon>,
    selected: Int,
    onSelect: (Int, Boolean) -> Unit,
    state: PillState,
    /** The glass's own stretch (a drop growing out of it), read while drawing. */
    pose: () -> DockPose,
    modifier: Modifier = Modifier,
    onAction: (origin: Int) -> Unit = {},
) {
    val n = labels.size
    val reduce = rememberReducedMotion()
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnAction by rememberUpdatedState(onAction)
    // The label shown as chosen: the selected tab, or the one under the finger during a held drag.
    val hover = remember { mutableIntStateOf(selected) }
    val sim = state.sim
    val tick = state.tick
    val motion = state.motion
    val kick: () -> Unit = remember(state) { { state.kick() } }
    val actionIndex = sim.actionIndex
    remember(sim) {
        sim.onSelect = { i, dragging -> currentOnSelect(i, dragging) }
        sim.onAction = { origin -> currentOnAction(origin) }
        sim.onHover = { i -> hover.intValue = i }
        // Before the first layout, so the light rests on this tab from the start (also after a rotation).
        sim.syncSelected(selected)
        sim
    }
    val density = LocalDensity.current.density
    LaunchedEffect(state) { state.run() }
    LaunchedEffect(sim, selected) { sim.syncSelected(selected); motion.select(selected); kick() }
    LaunchedEffect(sim, reduce) { sim.setReduce(reduce); motion.setReduce(reduce); kick() }

    Box(
        modifier
            .onSizeChanged {
                sim.layout(it.width / density.toDouble(), it.height / density.toDouble())
                motion.layout(it.width / density.toDouble(), sim.selected)
                kick()
            }
            .pointerInput(sim) {
                awaitEachGesture {
                    // Initial pass: the dock owns touches; the tab items keep their semantics for TalkBack/keyboard.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    BgMotion.onGlass()
                    val s = density.toDouble()
                    sim.slop = viewConfiguration.touchSlop / s
                    val y0 = down.position.y / s
                    sim.down(down.position.x / s, y0)
                    motion.down(down.position.x / s)
                    kick()
                    var clean = false
                    var upX = Double.NaN
                    var upY = Double.NaN
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            // One finger at a time: another one taps nothing here.
                            ev.changes.forEach { if (it.id != down.id) it.consume() }
                            // Someone else took it, Android took it away (an "up" already used), or the list has the screen: cancel.
                            if (ch.isConsumed || motion.taken) break
                            if (!ch.pressed) {
                                ch.consume(); clean = true
                                upX = ch.position.x / s; upY = ch.position.y / s
                                break
                            }
                            val moved = ch.positionChanged()
                            ch.consume()
                            if (moved) {
                                sim.move(ch.position.x / s, ch.position.y / s)
                                if (sim.dragging) motion.drag(ch.position.x / s, ch.position.y / s - y0)
                                kick()
                            }
                        }
                    } finally {
                        if (clean && sim.dragging) motion.drag(upX, upY - y0)
                        sim.up(cancelled = !clean, upX, upY)
                        motion.up(sim.selected)
                        kick()
                    }
                }
            },
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp).selectableGroup(), horizontalArrangement = Arrangement.Start) {
            labels.forEachIndexed { i, label ->
                val sel = i == hover.intValue
                var focused by remember { mutableStateOf(false) }
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        // Keyboard focus ring (the dock draws no ripple).
                        .drawBehind {
                            if (focused) {
                                val inset = 3.dp.toPx()
                                drawRoundRect(
                                    FocusRing, topLeft = Offset(inset, inset), size = Size(size.width - 2 * inset, size.height - 2 * inset),
                                    cornerRadius = CornerRadius((size.height - 2 * inset) / 2f), style = Stroke(2.dp.toPx()),
                                )
                            }
                        }
                        .onFocusChanged { focused = it.isFocused }
                        // Touch is handled by the dock above; this keeps tab semantics, focus and keyboard.
                        .then(
                            if (i == actionIndex) Modifier.clickable(
                                interactionSource = null,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = label,
                                onClick = {
                                    currentOnAction(if (sim.selected == actionIndex) sim.lastTab else sim.selected)
                                    kick()
                                },
                            ) else Modifier.selectable(
                                selected = i == selected,
                                interactionSource = null,
                                indication = null,
                                role = Role.Tab,
                                onClick = {
                                    if (i != sim.selected) sim.select(i, PillSim.Source.KEY) else onSelect(i, false)
                                    motion.select(sim.selected)
                                    kick()
                                },
                            )
                        )
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val dark = Look.dark.value
                    FrostNavGlyph(
                        icons[i], sel,
                        Modifier
                            .graphicsLayer {
                                tick.intValue
                                val p = pose()
                                val x = motion.centre(i).toFloat()
                                val b = p.g.at(x)
                                translationX = (p.carry(x) + b.shift) * this.density
                                translationY = (p.lift + b.y) * this.density
                                rotationZ = p.g.angle(x)
                                scaleX = p.g.iconScale(x)
                                scaleY = scaleX
                            },
                    )
                    Spacer(Modifier.size(3.dp))
                    val base = MaterialTheme.typography.labelMedium
                    // The label rides a cheap layer (travel and a slight stretch only, so it stays readable).
                    Box(
                        Modifier
                            // Five words in a pill sized for four: the label may use its slot's own 4 dp side
                            // padding plus a little of the gap to its neighbours, staying centred on the slot.
                            .layout { m, c ->
                                val room = if (c.hasBoundedWidth) c.maxWidth + LABEL_SPILL.roundToPx() else c.maxWidth
                                val p = m.measure(c.copy(minWidth = 0, maxWidth = room))
                                val w = p.width.coerceAtMost(c.maxWidth)
                                layout(w, p.height) { p.place((w - p.width) / 2, 0) }
                            },
                    ) {
                        BasicText(
                            label,
                            modifier = Modifier
                                .graphicsLayer {
                                    tick.intValue
                                    val p = pose()
                                    val x = motion.centre(i).toFloat()
                                    val b = p.g.at(x)
                                    translationX = (p.carry(x) + b.shift) * this.density
                                    translationY = (p.lift + b.y + .28f * b.thickness) * this.density
                                    scaleX = p.g.labelScale(x)
                                    scaleY = scaleX
                                }
                                .labelBed(if (dark) Color.Black else Color.White),
                            style = base.copy(
                                shadow = if (dark) LabelHalo else LightHalo,
                                color = if (sel) labelOn(dark) else labelOff(dark),
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = base.fontSize),
                        )
                    }
                }
            }
        }
    }
}

/** How far a pill label may reach past its slot's padded width (shared with neighbours' gaps). */
private val LABEL_SPILL = 6.dp
