package com.dedoom.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * Which timer the drop shows, and the swipe between them (0.6.0). No Android here, unit-tested in TimerDeckTest.
 *
 * [current] is at [offset] card widths from its place (0: at rest, negative: pushed left). While it is off its place [side] is the
 * card beside it, on the side it left free. Passing to the neighbour swaps the two names and moves [offset]
 * by one, so nothing on screen jumps, and a finger can take the cards again at any moment.
 *
 * While the cards move, the order stays as it was: a timer that starts or ends meanwhile counts once they rest.
 * A timer that reaches its end stays for [DONE_MS] as [done], then the next one comes in.
 */
class TimerDeck {
    var current by mutableStateOf<LiveNow.Island?>(null)
        private set
    var side by mutableStateOf<LiveNow.Island?>(null)
        private set
    /** [current] has just reached its end. */
    var done by mutableStateOf(false)
        private set
    /** [side] is one that has. */
    var sideDone by mutableStateOf(false)
        private set
    var offset by mutableFloatStateOf(0f)
        private set
    var held = false
        private set
    /** Bumped when the cards should run back to their place ([settle]). */
    var runs by mutableStateOf(0)
        private set

    /** Rises whenever another timer takes [current]'s place by moving there: its face is a new one, not a change of the old. */
    var turn by mutableStateOf(0)
        private set

    private var order = emptyList<LiveNow.Island>()
    private var latest = emptyList<LiveNow.Island>()
    private var picked: String? = null
    private var doneAt = 0L

    /** How many others can be swiped to. */
    val others: Int get() = (order.size - 1).coerceAtLeast(0)
    val moving: Boolean get() = held || offset != 0f

    private fun at(i: LiveNow.Island) = order.indexOfFirst { it.id == i.id }
    private fun beside(step: Int): LiveNow.Island? {
        val c = current ?: return null
        val i = at(c)
        return if (order.size < 2 || i < 0) null else order[(i + step).mod(order.size)]
    }

    /** [all]: what runs and comes up now ([LiveNow.all]). */
    fun update(all: List<LiveNow.Island>, now: Long) {
        val live = all.filter { it.live }
        latest = live.ifEmpty { all.take(1) }
        // Clocks and counts stay right while the cards move; which cards there are waits.
        fun fresh(i: LiveNow.Island?) = i?.let { x -> latest.firstOrNull { it.id == x.id && !ended(x, it, now) } ?: x }
        if (moving) {
            if (!done) current = fresh(current)
            if (!sideDone) side = fresh(side)
            return
        }
        rest(now)
    }

    /** [was] came to its end, rather than being stopped, moved or taken over by [same]. */
    private fun ended(was: LiveNow.Island, same: LiveNow.Island?, now: Long): Boolean =
        was.ends && was.endsAt <= now + SLACK_MS && (same == null || same.paused || same.endsAt <= now + SLACK_MS)

    private fun rest(now: Long) {
        val c = current
        if (c == null) { take(latest.firstOrNull()); return }
        if (done) {
            if (now - doneAt in 0 until DONE_MS) {
                // It keeps its place among the ones still there.
                val i = at(c).coerceAtLeast(0)
                val rest = latest.filter { it.id != c.id }
                order = rest.toMutableList().apply { add(i.coerceAtMost(size), c) }
                return
            }
            val i = at(c)
            order = latest
            val same = latest.firstOrNull { it.id == c.id }
            // A break that is over leaves Study waiting: one that still runs goes before it.
            val running = if (same?.paused == true) latest.firstOrNull { it.live && !it.paused && it.id != c.id } else null
            // Else its own next state, or the one after it.
            if (running != null) slide(running)
            else if (same != null) { done = false; current = same }
            else slide(latest.getOrNull(if (i in latest.indices) i else 0))
            return
        }
        val same = latest.firstOrNull { it.id == c.id }
        // Long over (de-doom was closed): nothing to celebrate.
        if (ended(c, same, now) && now - c.endsAt < LATE_MS) {
            done = true
            doneAt = now
            return
        }
        val i = at(c)
        order = latest
        if (same != null && (picked == c.id || latest.first().id == c.id)) current = same
        else if (same == null) slide(latest.getOrNull(if (picked != null && i in latest.indices) i else 0))
        else slide(latest.first())
    }

    /** Shows [to] at once. */
    private fun take(to: LiveNow.Island?) {
        order = latest
        current = to
        if (to?.id == latest.firstOrNull()?.id) picked = null
        done = false
        side = null
        sideDone = false
        offset = 0f
    }

    /** [to] comes in from the right, over what is shown. */
    private fun slide(to: LiveNow.Island?) {
        val from = current
        if (to == null || from == null || !to.live || !from.live) { take(to); return }
        side = from
        sideDone = done
        done = false
        current = to
        picked = to.id.takeIf { it != latest.firstOrNull()?.id }
        offset = 1f
        turn++
        runs++
    }

    // ---------------- the finger ----------------

    /** A sideways pull begins; false: nothing to pull. */
    fun grab(): Boolean {
        if (current?.live != true) return false
        held = true
        return true
    }

    /** The finger moved by [d] card widths. */
    fun drag(d: Float) {
        if (!held) return
        val was = offset
        var o = offset + d
        if (o == 0f) { side = null; offset = 0f; return }
        // Crossing its own place: the other side opens up.
        if (side == null || was < 0 != o < 0) { side = beside(if (o < 0) 1 else -1); sideDone = false }
        if (side == null) { offset = (offset + d * GIVE).coerceIn(-GIVE, GIVE); return }
        if (abs(o) >= 1f) {
            if (!pass()) { offset = o.coerceIn(-1f, 1f); return }
            o += if (o < 0) 1f else -1f
            // Pulled on past it: the one after that is next.
            side = if (o == 0f) null else beside(if (o < 0) 1 else -1)
            sideDone = false
        }
        offset = o
    }

    /** Let go at [speed] card widths a second: on to the neighbour past a third of the way or with a flick, else back. */
    fun release(speed: Float) {
        if (!held) return
        held = false
        val way = if (offset < 0) -1 else 1
        val flick = speed * way
        if (side != null && offset != 0f && (flick > FLICK || abs(offset) > .35f && flick > -FLICK) && pass()) offset -= way
        runs++
    }

    /** The next one, for TalkBack and keys. */
    fun next(now: Long) {
        if (moving || order.size < 2) return
        beside(1)?.let { slide(it) }
        if (!moving) rest(now)
    }

    /** [side] becomes [current]; false when it has ended meanwhile. */
    private fun pass(): Boolean {
        val s = side ?: return false
        val to = latest.firstOrNull { it.id == s.id } ?: return false
        val from = current
        val fromDone = done
        current = to
        side = from
        sideDone = fromDone
        done = false
        picked = to.id
        turn++
        return true
    }

    /** One frame of running back: [to] is the new offset. At 0 the cards rest and what changed meanwhile applies. */
    fun settle(to: Float, now: Long) {
        if (held) return
        offset = to
        if (to != 0f) return
        side = null
        sideDone = false
        rest(now)
    }

    companion object {
        const val DONE_MS = 2_000L
        private const val SLACK_MS = 400L
        private const val LATE_MS = 5_000L
        private const val FLICK = 2.2f
        /** How far a lone timer gives under a sideways pull. */
        private const val GIVE = .14f
    }
}

/** A press that is held on purpose: filling over [MS], done once full, gone when let go. */
object HoldPress {
    /** Before this nothing shows: a tap never flashes it. */
    const val WAIT_MS = 160L
    const val MS = 650L

    /** How full the ring is [heldMs] into the press. */
    fun part(heldMs: Long): Float = ((heldMs - WAIT_MS).toFloat() / (MS - WAIT_MS)).coerceIn(0f, 1f)
}
