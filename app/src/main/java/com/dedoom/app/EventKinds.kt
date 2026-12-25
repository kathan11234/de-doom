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
 * Linked phones share both views for the last week (LogShareCore.kt). New technical entries go to their own list ([Store.logTech]), so they never push activity history out of
 * the 300 entries [Store.log] keeps.
 */
object EventKinds {
    enum class View { ACTIVITY, LOGS }

    private val LOGS = setOf(
        "APP_UPDATE_START", "APP_UPDATED", "APP_INSTALLED", "APP_UPDATE_DOWNLOADED", "APP_UPDATE_FAILED",
        "BACKUP_SAVED", "BACKUP_FAILED", "RESTORE", "RESTORE_ON", "RESTORE_SKIP",
        "SYNC_FIRST", "SYNC_LOST", "SYNC_BACK", "SYNC_ERROR", "SYNC_REVOKED", "SYNC_OFFLINE", "PARTNER_GAP",
        "ERROR", "GREY_OFF", "GUARD_GAP", "EXPORT",
    )

    fun view(type: String): View = when {
        type in LOGS || type.startsWith("SYNC_") || type.startsWith("BACKUP_") || type.startsWith("APP_UPDATE") -> View.LOGS
        else -> View.ACTIVITY
    }

    /** [view]'s events on [day] ([dayOf] gives an event's date), newest first. */
    fun forDay(events: List<Event>, view: View, day: LocalDate, dayOf: (Long) -> LocalDate): List<Event> =
        events.filter { view(it.type) == view && dayOf(it.at) == day }.sortedByDescending { it.at }
}

/** One day of one view, sorted out in a single pass: finished time spans, and every other entry. Newest first. */
data class DayEntries(val spans: List<Pair<String, SpanRec>>, val rows: List<Event>) {
    companion object {
        private val SPANS = setOf(SpanRec.SYNC_OFFLINE, SpanRec.PARTNER_GAP)

        fun of(events: List<Event>, view: EventKinds.View, day: LocalDate, dayOf: (Long) -> LocalDate): DayEntries {
            val spans = ArrayList<Pair<String, SpanRec>>()
            val rows = ArrayList<Event>()
            for (e in EventKinds.forDay(events, view, day, dayOf)) {
                val span = if (e.type in SPANS) SpanRec.parse(e.detail) else null
                if (span != null) spans += e.type to span else rows += e
            }
            return DayEntries(spans, rows)
        }
    }
}
