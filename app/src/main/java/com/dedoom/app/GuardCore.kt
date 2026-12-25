package com.dedoom.app

/**
 * What the lock guard decides, without a phone (unit-tested in GuardCoreTest): when the lock screen must get out of
 * the way, which app is really in front, and what counts as a new try to open a locked app.
 */
object GuardCore {
    /** Right after a block the app still closes behind the lock screen: other windows are looked at after this. */
    const val SETTLE_MS = 1_500L

    /** [call]: a phone or internet call rings or runs. [ringing]: an alarm or a ringtone is playing. */
    data class Phone(val screenOn: Boolean, val locked: Boolean, val call: Boolean, val ringing: Boolean) {
        /** The phone's own screens come first (its lock screen, calls, alarms): no lock screen over them. */
        val busy: Boolean get() = !screenOn || locked || call || ringing
    }

    /** An app window: [active] when it has the touches, [pip] when it is a small floating video. */
    data class Win(val pkg: String, val active: Boolean, val pip: Boolean)

    /** The app in front, from the visible app windows (topmost first). A floating video is never "in front". */
    fun front(wins: List<Win>): String? {
        val full = wins.filter { !it.pip }
        return (full.firstOrNull { it.active } ?: full.firstOrNull())?.pkg
    }

    /**
     * Whether the lock screen must go: the [phone] needs the screen, or another app is really open behind it.
     * [ignore]: the locked app itself, the home screen, the system and the keyboard. Nothing unlocks by this.
     */
    fun away(phone: Phone, shownForMs: Long, wins: List<Win>, ignore: Set<String>): Boolean =
        phone.busy || (shownForMs >= SETTLE_MS && wins.any { !it.pip && it.pkg !in ignore })

    /** Whether the lock screen for [v] still says the right thing for [now]. Study's note only says what the try cost. */
    fun sameLock(now: Verdict, v: Verdict): Boolean =
        now.why == v.why && now.mode == v.mode && now.target == v.target && (now.why == Why.STUDY || now.note == v.note)

    /**
     * Floating videos of locked apps on screen ([locked]): the ones to block now. Each is blocked once, however
     * often it is seen, until it has gone ([seen]: those there at the last look).
     */
    fun newPips(locked: Set<String>, seen: Set<String>): Set<String> = locked - seen
}

/** The counting part of [Usage]: how much time on screen to add, and from when to count on. */
object ScreenTimeCore {
    /** The guard looks every 15 s. A longer gap means it wasn't running: nothing is known about it, so nothing counts. */
    const val MAX_GAP_MS = 30_000L

    /** [last]: count on from here (0: not counting). */
    data class Step(val addSec: Int, val last: Long)

    /** [last], [now]: time since the phone started. [counting]: the display is on and the phone is unlocked. */
    fun step(last: Long, now: Long, counting: Boolean): Step = when {
        !counting -> Step(0, 0)
        last <= 0 || now < last || now - last > MAX_GAP_MS -> Step(0, now)
        // The rest of a second stays for the next look, so many short looks don't lose time.
        else -> ((now - last) / 1000).let { Step(it.toInt(), last + it * 1000) }
    }
}

/** Loosening a rule while the Night Lock is on counts at once and leaves a line in Activity (0.6.1). */
object LoosenCore {
    const val TYPE = "RULE_LOOSENED"

    fun looser(before: LockMode, after: LockMode): Boolean = after.ordinal < before.ordinal

    fun appLine(label: String, now: LockMode) = "$label set to ${LockShareCore.title(now)} during the Night Lock"
    const val GAMES_LINE = "“Lock all games” turned off during the Night Lock"

    /** Null when nothing got looser. A [site] can only be in one list, or in none. */
    fun siteLine(site: String, before: LockMode, after: LockMode): String? = when {
        !looser(before, after) -> null
        after == LockMode.OFF -> "$site removed from Blocked websites during the Night Lock"
        else -> "$site set to ${LockShareCore.title(after)} during the Night Lock"
    }
}

/** An app's rule in a few words, with its daily limit and lock windows (Protect). */
object RuleText {
    fun value(mode: LockMode, limitMin: Int?, usedUp: Boolean, window: Boolean): String {
        val also = listOfNotNull(
            limitMin?.let { if (usedUp) "Limit used up" else "$it min a day" },
            if (window) "Lock window" else null,
        )
        // "Always open" would be wrong for an app with a limit or a window.
        return (if (mode == LockMode.OFF && also.isNotEmpty()) also else listOf(LockShareCore.title(mode)) + also).joinToString(" · ")
    }

    /**
     * Whether a row's value goes under its name: always with large text ([fontScale] above 1.3), else only when both
     * don't fit side by side. [fixedDp]: everything in the row that isn't text; [name]: characters that must stay together.
     */
    fun stacked(widthDp: Int, fontScale: Float, fixedDp: Int, name: Int, value: Int): Boolean =
        fontScale > 1.3f || fixedDp + (name * 9.6f + value * 7.6f) * fontScale > widthDp
}
