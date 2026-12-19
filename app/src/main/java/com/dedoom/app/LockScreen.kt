package com.dedoom.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** What a lock screen says. Shared by the real lock screen (BlockOverlay) and the test-build preview. */
object LockCopy {
    const val SOS_LINE = "Needs a reason. Opens every lock now; your partner reviews it later."
    const val SOS_INFO = "Every app and call opens now, penalties included. Your partner reviews it later. " +
        "Not an emergency? You lose your streak, and they may pick one penalty from your list."
    const val NOT_LINKED = "Asking for more time needs the partner link (Settings › Partner link)."

    fun why(c: Context, v: Verdict): Pair<String, String> = when (v.why) {
        Why.PENALTY -> "⚖️" to "Penalty: ${v.note}"
        Why.LIMIT -> "⏳" to "Daily limit used up: ${v.note}"
        Why.STUDY -> "📚" to "You're studying until ${Night.fmtTime(Study.until(c))}. " +
            "Trying a locked app added ${Study.ADD_MIN} minutes."
        Why.NIGHT -> "🔒" to "It's after your cutoff."
        Why.WINDOW -> "🔒" to "Lock window: locked ${v.note}."
    }

    /** When this lock lifts by itself, or null when the reason already says it. */
    fun reset(c: Context, v: Verdict): String? = when (v.why) {
        Why.NIGHT -> {
            val end = Night.autoEnd(c, Night.morningOf(Night.now()))
            "Opens again after your morning check, or by itself at ${Night.fmtTime(Night.millis(end))}."
        }
        Why.LIMIT -> "Your daily time resets at ${Limits.resetText()}, or when you do the wake check."
        else -> null
    }

    /** Quick pass line for a soft night lock: (can start, text). */
    fun pass(c: Context): Pair<Boolean, String> {
        val info = Night.passInfo(c)
        return if (info.allowed) true to "Quick pass: ${Night.PASS_MS / 60_000} min (${Night.MAX_PASSES - info.used} left tonight)"
        else false to info.reason + if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
    }

    /** Peek line for a used-up daily limit: (can start, text). Every 20 minutes, no approval. */
    fun peek(c: Context): Pair<Boolean, String> {
        val s = Limits.peek(c)
        return if (s.available) true to "Peek for ${Plan.PEEK_MS / 60_000} min"
        else false to Limits.peekLine(c)
    }

    fun askInfo(label: String, target: String): String =
        (if (target == Request.MORE_NIGHT) "Your partner gets a request for more time on the night lock."
        else "Your partner gets a request for more time on $label.") +
            " Locked until they approve."

    fun waitingLine(r: Request): String =
        "Waiting for approval: ${r.minutes} more min, asked at ${Night.fmtTime(r.at)}. Stays locked until then."

    /** Why an app that is normally locked at night is open right now (preview only). */
    fun openBecause(c: Context): String {
        val now = Clock.ms()
        return when {
            Rules.sosActive(c) -> "Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - now)} left"
            Night.passActive(c) -> "Quick pass · ${Night.fmtWait(Store.passUntil(c) - now)} left"
            Rules.extraActive(c) -> "Extra time from ${Roles.PARTNER_MID} · ${Night.fmtWait(Rules.extraUntil(c) - now)} left"
            Rules.unlockActive(c) -> "Bonus hour · ${Night.fmtWait(Rules.unlockUntil(c) - now)} left"
            !Night.isNight(c) -> "Day: no night lock"
            else -> "Not locked"
        }
    }
}
