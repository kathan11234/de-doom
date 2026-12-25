package com.dedoom.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** What a lock screen says. Shared by the real lock screen (BlockOverlay) and the test-build preview. */
object LockCopy {
    const val SOS_LINE = "Needs a reason. Opens every lock now; your partner reviews it later."
    const val SOS_INFO = "Every app and call opens now, penalties included. Your partner reviews it later. " +
        "Not an emergency? You lose your streak, and they may pick one penalty from your list."
    const val NOT_LINKED = "Asking for more time needs the partner link (Partner › Link partner)."

    fun why(c: Context, v: Verdict): Pair<String, String> = when (v.why) {
        Why.PENALTY -> "⚖️" to "Penalty: ${v.note}"
        Why.LIMIT -> "⏳" to "Daily limit used up: ${v.note}"
        // [Verdict.note]: this try really made the session longer (tries within 10 seconds count once).
        Why.STUDY -> "📚" to "You're studying until ${Night.fmtTime(Study.until(c))}." +
            if (v.note == STUDY_ADDED) " Trying a locked app added ${Study.ADD_MIN} minutes." else ""
        Why.NIGHT -> "🔒" to "It's after your cutoff."
        Why.WINDOW -> "🔒" to "Lock window: locked ${v.note}."
    }

    const val STUDY_ADDED = "added"

    /** When this lock lifts by itself, or null when the reason already says it. */
    fun reset(c: Context, v: Verdict): String? = when (v.why) {
        Why.NIGHT -> if (Night.testing(c)) "Test lock. Opens again in ${Night.fmtWait(Store.testNightUntil(c) - Clock.ms())}."
        else nightEnd(c, "Opens again")
        Why.LIMIT -> "Your daily time resets at ${Limits.resetText()}, or earlier in the morning once your wake-up is recorded."
        else -> null
    }

    /** How the current night ends, after [verb] ("Opens again", "Ends"). It names only what can be done this morning. */
    fun nightEnd(c: Context, verb: String): String {
        val morning = Night.morningOf(Night.now())
        val end = Night.autoEnd(c, morning)
        return NightEndText.of(
            verb, Night.fmtTime(Night.millis(end)),
            alarmMorning = Night.isAlarmDay(c, morning),
            wakeDone = Store.wakeDoneAt(c, morning) != null,
            early = Night.fmtMin(Night.EARLIEST_CHECK_MIN).takeIf { end.isAfter(morning.atStartOfDay().plusMinutes(Night.EARLIEST_CHECK_MIN.toLong())) },
        )
    }

    /** What still locks an app whose daily limit is used up: a peek would open nothing. */
    fun also(v: Verdict): String = when (v.why) {
        Why.NIGHT -> "Also locked by the Night Lock."
        Why.WINDOW -> "Also locked by a lock window."
        Why.STUDY -> "Also locked while you study."
        Why.PENALTY, Why.LIMIT -> "Also locked by a penalty."
    }

    /** Quick Peek line for a soft night lock: (can start, text). */
    fun pass(c: Context): Pair<Boolean, String> {
        val info = Night.passInfo(c)
        return if (info.allowed) true to "Quick Peek: ${Night.PASS_MS / 60_000} min " +
            if (Night.testing(c)) "(test, not counted)" else "(${Night.MAX_PASSES - info.used} left tonight)"
        else false to info.reason + if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
    }

    /** Peek line for a used-up daily limit: (can start, text). Every 20 minutes, no approval. */
    fun peek(c: Context): Pair<Boolean, String> {
        val s = Limits.peek(c)
        return if (s.available) true to "Limit peek: ${Plan.PEEK_MS / 60_000} min"
        else false to Limits.peekLine(c)
    }

    /** What a request for more time is for: the Night Lock, a lock window (the same approval opens both), or an app. */
    const val WINDOW_LABEL = "Lock window"
    fun moreLabel(r: Request): String = when {
        r.more != Request.MORE_NIGHT || r.label == WINDOW_LABEL -> r.label
        else -> "Night Lock"
    }

    fun askInfo(label: String): String =
        "Your partner gets a request for more time on ${if (label == "Night Lock") "the Night Lock" else if (label == WINDOW_LABEL) "the lock window" else label}. Locked until they approve."

    fun waitingLine(r: Request): String =
        "Waiting for approval: ${r.minutes} more min, asked at ${Night.fmtTime(r.at)}. Stays locked until then."

    /** Why [pkg] opened while its lock screen was still up, with the time left where there is one. */
    fun openBecause(c: Context, pkg: String): String {
        val now = Clock.ms()
        return when {
            Rules.sosActive(c) -> "Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - now)} left"
            Limits.peekOpenFor(c, pkg) -> Limits.peekLine(c)
            Rules.extraActive(c) -> "Extra time from ${Roles.PARTNER_MID} · ${Night.fmtWait(Rules.extraUntil(c) - now)} left"
            Rules.unlockActive(c) -> "Bonus hour · ${Night.fmtWait(Rules.unlockUntil(c) - now)} left"
            Night.passActive(c) -> "Quick Peek · ${Night.fmtWait(Store.passUntil(c) - now)} left"
            else -> Limits.rows(c).firstOrNull { it.pkg == pkg }?.let { "${(it.leftSec + 59) / 60} min left today" } ?: "The lock is over."
        }
    }
}

/** The pure part of [LockCopy.nightEnd]. */
object NightEndText {
    /**
     * [end]: when the night ends by itself. On an alarm morning the wake check can end it before; on other mornings
     * "Woke up early" on Home can, from [early] on (null: the night ends before that). After either, only the time counts.
     */
    fun of(verb: String, end: String, alarmMorning: Boolean, wakeDone: Boolean, early: String?): String = when {
        wakeDone -> "$verb at $end."
        alarmMorning -> "$verb after your wake check, or by itself at $end."
        early != null -> "$verb at $end, or earlier with “Woke up early” in de-doom from $early."
        else -> "$verb at $end."
    }
}
