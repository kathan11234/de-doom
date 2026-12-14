package com.dedoom.app

import java.time.LocalDate

/*
 * Activity › Me › Activity | Logs (0.4.0). Plain Kotlin, unit-tested in EventKindsTest.
 *
 * Every stored event goes to one view by its type, so history from before 0.4.0 sorts the same way as
 * new entries. Activity: the day as lived (wake checks, workouts, study, routines, rule breaks,
 * penalties, requests, sharing choices). Logs: the app itself (updates downloaded and installed,
 * backups and restores, sync trouble, errors). A type not named here stays in Activity, as before.
 *
 * Neither view is ever sent to the partner: the event lists aren't part of the partner state. New
 * technical entries go to their own list ([Store.logTech]), so they never push activity history out of
 * the 300 entries [Store.log] keeps.
 */
object EventKinds {
    enum class View { ACTIVITY, LOGS, HIDDEN }

    private val LOGS = setOf(
        "APP_UPDATE_START", "APP_UPDATED", "APP_INSTALLED", "APP_UPDATE_DOWNLOADED", "APP_UPDATE_FAILED",
        "BACKUP_SAVED", "BACKUP_FAILED", "RESTORE", "RESTORE_ON", "RESTORE_SKIP",
        "SYNC_FIRST", "SYNC_LOST", "SYNC_BACK", "SYNC_ERROR", "SYNC_REVOKED",
        "ERROR",
    )

    /** Fixture builds' stand-in for notifications: never listed (as before 0.4.0). */
    private val HIDDEN = setOf("NOTIF")

    fun view(type: String): View = when {
        type in HIDDEN -> View.HIDDEN
        type in LOGS || type.startsWith("SYNC_") || type.startsWith("BACKUP_") || type.startsWith("APP_UPDATE") -> View.LOGS
        else -> View.ACTIVITY
    }

    /** [view]'s events on [day] ([dayOf] gives an event's date), newest first. */
    fun forDay(events: List<Event>, view: View, day: LocalDate, dayOf: (Long) -> LocalDate): List<Event> =
        events.filter { view(it.type) == view && dayOf(it.at) == day }.sortedByDescending { it.at }
}

/**
 * Sync trouble worth a log line: only a failure that lasts ([LOST_AFTER_MS]) and its end, never every
 * retry. Plain state so it is testable; [Sync] keeps it in preferences.
 */
object SyncTrouble {
    const val LOST_AFTER_MS = 2 * 60_000L

    /** [failSince]: when the current run of failures began (0: none). [logged]: its "lost" line was written. */
    data class State(val failSince: Long = 0, val logged: Boolean = false)

    sealed interface Line {
        data object Lost : Line
        data object Back : Line
    }

    fun failed(s: State, now: Long): Pair<State, Line?> {
        val since = if (s.failSince > 0) s.failSince else now
        return if (!s.logged && now - since >= LOST_AFTER_MS) State(since, true) to Line.Lost else State(since, s.logged) to null
    }

    fun worked(s: State): Pair<State, Line?> = State() to (if (s.logged) Line.Back else null)
}
