package com.dedoom.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The opacities of the tabs while one replaces another. Plain Kotlin, unit-tested in TabFadeTest. */
object TabFadeCore {
    /** The opacities as a pick finds them: tab [from], leaving, only as far as it was [seen] beside or under an open page. */
    fun start(now: List<Float>, from: Int, seen: Float): List<Float> = now.mapIndexed { i, a -> if (i == from) a * seen else a }

    /**
     * [k] (0..1) of the way from [start] to tab [to] alone. What it still lacks is what the others give up, so together
     * they keep the same opacity however often the change is interrupted: the wallpaper never shows through more.
     */
    fun at(start: List<Float>, to: Int, k: Float): List<Float> = start.mapIndexed { i, a -> if (i == to) a + (1f - a) * k else a * (1f - k) }

    /** The rest of a fade of [full] ms for a tab already at [alpha]. */
    fun ms(full: Int, alpha: Float): Int = (full * (1f - alpha)).toInt()
}

/**
 * One fade for all the tabs, started in the same moment the tab is picked: they used to run one each, on their own
 * clocks, so quick changes left them all faint at once and the wallpaper flashed through.
 */
@Stable
class TabFade(count: Int, shown: Int, private val scope: CoroutineScope) {
    private val alphas = List(count) { mutableFloatStateOf(if (it == shown) 1f else 0f) }
    private var job: Job? = null

    /** Tab [i]'s opacity. Read while drawing. */
    fun alpha(i: Int): Float = alphas[i].floatValue

    private fun set(a: List<Float>) = a.forEachIndexed { i, v -> alphas[i].floatValue = v }

    /** Tab [to] was picked while [from] was the one shown, [seen] of it in view. The next pick goes on from where this one is. */
    fun pick(from: Int, to: Int, seen: Float, reduce: Boolean) {
        if (from == to) return
        job?.cancel()
        val start = TabFadeCore.start(alphas.map { it.floatValue }, from, seen)
        set(start)
        val spec = if (reduce) tween<Float>(Motion.REDUCED, easing = FastOutSlowInEasing) else tween(TabFadeCore.ms(Motion.TAB_FADE, start[to]), easing = LinearEasing)
        job = scope.launch { animate(0f, 1f, animationSpec = spec) { k, _ -> set(TabFadeCore.at(start, to, k)) } }
    }
}
