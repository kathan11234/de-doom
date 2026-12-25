package com.dedoom.app

import android.content.Context
import java.time.LocalDate

/** Brings the phone in line with the rules: logs the night's start and keeps its one status note while the lock is on. */
object Enforcer {
    /** The night whose status note was put up, or [NO_NOTE]; empty before 0.6.2 (its notes had no fixed place). */
    private const val K_NOTE = "night_note"
    private const val NO_NOTE = "-"

    fun apply(c: Context) {
        // A night kept while the clock was ahead isn't one that has begun.
        Night.dropEarlyHold(c)
        val night = Night.isNight(c)

        // Black & white was removed (build 64). If the old version left the screen grey, switch it back once.
        if (Store.grayByUs(c)) GreyCleanup.run(c)

        if (night && Clock.ms() >= Store.testNightUntil(c)) {
            val morning = Night.morningOf(Night.now())
            val key = "night_logged_${morning.toEpochDay()}"
            if (!Store.flag(c, key)) {
                Store.setFlag(c, key)
                Store.log(
                    c, "NIGHT_START",
                    NightShare.over(c, morning)?.takeIf { it.start > 0 }?.let { o ->
                        "Started at ${Night.fmtTime(Night.millis(Night.nightStart(c, morning)))}, set by " +
                            if (NightShareCore.bySelf(o)) "you for tonight" else Roles.PARTNER_MID
                    } ?: Night.examMin(c, morning)?.let { "Exam night: start ${Night.fmtMin(it)}, set by ${Roles.PARTNER_MID}" }
                        ?: "Start ${Night.fmtMin(Night.cutoffMin(c, morning))}",
                )
                note(c, morning, first = true)
            } else note(c, morning, first = false)
        } else if (!Night.lockOn(c)) endNote(c)
    }

    /**
     * The status note of night [morning]: one place, put up once each time the lock turns on (swiped away, it stays
     * away) and gone with the lock. Not the night's [first]: it is in the app's list already.
     */
    private fun note(c: Context, morning: LocalDate, first: Boolean) {
        val was = Db.str(c, K_NOTE)
        if (!first && was == "$morning") return
        if (was.isEmpty()) Notif.cancel(c, Notif.ID_NIGHT)
        Db.setStr(c, K_NOTE, "$morning")
        val title = "🌙 Night Lock is on"
        val text = LockCopy.nightEnd(c, "The lock ends")
        Notif.show(
            c, Notif.ID_NIGHT, Notif.CH_NIGHT, title, text,
            discreet = "Evening routine started.",
            tap = Notif.openApp(c, LiveNow.Go.NIGHT),
            inbox = if (first) listOf(title to text) else emptyList(),
            tag = Notif.TAG_NIGHT,
            // Also when the guard isn't running at the scheduled end.
            goneAfterMs = (Night.millis(Night.autoEnd(c, morning)) - Clock.ms()).coerceAtLeast(1),
        )
    }

    /** The lock is off: its note goes, with any an older version left behind. */
    private fun endNote(c: Context) {
        if (Db.str(c, K_NOTE) == NO_NOTE) return
        Notif.cancel(c, Notif.ID_NIGHT)
        Db.setStr(c, K_NOTE, NO_NOTE)
    }
}
