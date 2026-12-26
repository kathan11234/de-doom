package com.dedoom.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * A Home control at [p] of its way into its glass card (0 the control at [from], 1 the card at [to]; a soft spring goes a
 * little past 1), in any one unit with [unit] of it to a dp: the approved preview's lens. While it travels the glass
 * stretches sideways and its corners swell. Everything comes from [p] alone, so it can turn back anywhere without a jump.
 * Unit-tested in HomeLensMorphTest.
 */
class HomeLensMorph(from: Rect, fromCorner: Float, to: Rect, p: Float, unit: Float = 1f) {
    private val p = p.coerceIn(0f, 1.3f)
    private val k = this.p.coerceAtMost(1f)
    private val swell = sin(k * PI.toFloat())

    val skin: Rect = run {
        fun mix(a: Float, b: Float) = a + (b - a) * this.p
        val w = (mix(from.width, to.width) + STRETCH * unit * swell).coerceAtLeast(1f)
        val h = mix(from.height, to.height).coerceAtLeast(1f)
        Rect(Offset(mix(from.left, to.left) - STRETCH * unit * swell / 2, mix(from.top, to.top)), Size(w, h))
    }

    val corner: Float = min(fromCorner + (CORNER * unit - fromCorner) * k + SWELL * unit * swell, min(skin.width, skin.height) / 2)

    /** The lens's glass and the control's own: they trade places as it leaves, so nothing jumps. */
    val body = ease(k / .14f)
    val control = 1 - ease(k / .16f)
    /** The control's words, which ride along until the card's own come in. */
    val seed = body * ease(1 - k / .55f)
    /** The card's content, as far as the shape allows it. */
    val content = ease((k - .45f) / .45f)
    /** How far the screen behind is dimmed. */
    val shade = ease(k)

    companion object {
        const val CORNER = 31f
        const val COMPACT_HEIGHT = 62f
        const val COMPACT_WIDTH = 285f
        private const val STRETCH = 13f
        private const val SWELL = 22f

        fun ease(v: Float): Float = v.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        /** How wide the card is on a screen [screen] dp wide: nearly all of it, or a compact pill. */
        fun width(screen: Float, compact: Boolean, fontScale: Float = 1f): Float =
            if (compact) min(screen - 24, COMPACT_WIDTH * fontScale.coerceIn(1f, 1.5f)) else min(screen - 28, 480f)

        /**
         * Where a card [w] by [h] comes to rest: a compact pill around its control, a card just over halfway to the middle of
         * the room between [roof] and [floor]; both always inside it. All in one unit, [margin] kept free at the sides.
         */
        fun place(from: Rect, w: Float, h: Float, screen: Float, roof: Float, floor: Float, compact: Boolean, margin: Float): Rect {
            val left = (from.center.x - w / 2).coerceIn(margin, maxOf(margin, screen - w - margin))
            val middle = from.center.y.let { if (compact) it else it + ((roof + floor) / 2 - it) * .55f }
            val top = (middle - h / 2).coerceIn(roof, maxOf(roof, floor - h))
            return Rect(Offset(left, top), Size(w, h))
        }
    }
}

/** Which of Home's cards is open. [encode]d so an open card is still there after the screen was turned. */
sealed interface HomeCard {
    val title: String
    /** A pill around its control instead of a card. */
    val compact: Boolean get() = false
    /** The rest of Home waits while it is open. */
    val modal: Boolean get() = true

    data object Guard : HomeCard { override val title = "Guard"; override val compact = true }
    data object Adjust : HomeCard { override val title = "Adjust today" }
    /** The commitment with this id (Today.kt). */
    data class Routine(val id: String) : HomeCard { override val title get() = "Routine details" }
    data object Tasks : HomeCard { override val title = "My Tasks" }
    /** A new task for this day (epoch day). */
    data class Add(val day: Long) : HomeCard { override val title get() = "New task" }
    data class Task(val id: String) : HomeCard { override val title get() = "Task details" }
    /** A task was just completed: says so, with Undo, and leaves by itself. */
    data object Done : HomeCard { override val title = "Task complete"; override val compact = true; override val modal = false }

    fun encode(): String = when (this) {
        Guard -> "guard"
        Adjust -> "adjust"
        is Routine -> "routine:$id"
        Tasks -> "tasks"
        is Add -> "add:$day"
        is Task -> "task:$id"
        Done -> "done"
    }

    companion object {
        /** Null for one that isn't kept (the completion pill). */
        fun decode(s: String): HomeCard? = when (val rest = s.substringAfter(':', "")) {
            "" -> when (s) { "guard" -> Guard; "adjust" -> Adjust; "tasks" -> Tasks; else -> null }
            else -> when (s.substringBefore(':')) {
                "routine" -> Routine(rest)
                "add" -> rest.toLongOrNull()?.let(::Add)
                "task" -> Task(rest)
                else -> null
            }
        }
    }
}
