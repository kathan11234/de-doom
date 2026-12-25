package com.dedoom.app

import java.time.LocalDate
import java.time.LocalDateTime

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
        "ERROR", "GREY_OFF", "GUARD_GAP", "EXPORT", "LINK_CANCEL",
    )

    fun view(type: String): View = when {
        type in LOGS || type.startsWith("SYNC_") || type.startsWith("BACKUP_") || type.startsWith("APP_UPDATE") -> View.LOGS
        else -> View.ACTIVITY
    }

    /** The morning's own entries: a wake check at 4:40 am belongs to the day it starts. */
    private val MORNING = setOf("WAKE_ON_TIME", "WAKE_LATE", "WAKE_MISSED", "WAKE_DONE", "WOKE_UP", "WOKE_EARLY", "SLEEP")

    /** The day [e] is listed under, [at] being its local time: the app's day, which turns over at 5:00 am ([Rules.activityDay]). */
    fun dayOf(e: Event, at: LocalDateTime): LocalDate =
        if (e.type in MORNING || brokenWake(e)) at.toLocalDate() else Rules.activityDay(at)

    /** The broken rule a late or missed wake check adds by itself (not one the partner reported). */
    fun brokenWake(e: Event): Boolean =
        e.type == "BREAK" && (e.detail.startsWith("${Rule.WAKE.title}: No wake check") || e.detail.startsWith("${Rule.WAKE.title}: Wake check late"))

    /** [view]'s events on [day] ([dayOf] gives an event's date), newest first. */
    fun forDay(events: List<Event>, view: View, day: LocalDate, dayOf: (Event) -> LocalDate): List<Event> =
        events.filter { view(it.type) == view && dayOf(it) == day }.sortedByDescending { it.at }

    /** [day] is from before the oldest entry of a list that is full ([max]): its entries were dropped, not missing. */
    fun dropped(kept: List<Event>, max: Int, day: LocalDate, dayOf: (Event) -> LocalDate): Boolean =
        kept.size >= max && day.isBefore(dayOf(kept.minBy { it.at }))

    /** For an empty day of the partner's: whether their newest update ([last], null: none) could know about it yet. */
    fun partnerEmpty(last: LocalDate?, day: LocalDate, today: LocalDate, plain: String): String =
        if (!day.isAfter(today) && (last == null || last.isBefore(day))) EventText.NOTHING_YET else plain
}

/** One day of one view, sorted out in a single pass: finished time spans, and every other entry. Newest first. */
data class DayEntries(val spans: List<Pair<String, SpanRec>>, val rows: List<Event>) {
    companion object {
        private val SPANS = setOf(SpanRec.SYNC_OFFLINE, SpanRec.PARTNER_GAP)

        fun of(events: List<Event>, view: EventKinds.View, day: LocalDate, dayOf: (Event) -> LocalDate): DayEntries {
            val spans = ArrayList<Pair<String, SpanRec>>()
            val rows = ArrayList<Event>()
            for (e in EventKinds.forDay(events, view, day, dayOf)) {
                val span = if (e.type in SPANS) SpanRec.parse(e.detail) else null
                if (span != null) spans += e.type to span else rows += e
            }
            return DayEntries(spans, join(rows))
        }

        /** A late or missed wake check breaks its rule too, which is logged on its own: one row says both. */
        private fun join(rows: List<Event>): List<Event> {
            val broken = rows.firstOrNull { EventKinds.brokenWake(it) } ?: return rows
            val check = rows.firstOrNull { it.type == "WAKE_MISSED" || it.type == "WAKE_LATE" } ?: return rows
            val practice = if (broken.detail.endsWith("(practice)")) " (practice)" else ""
            return rows.filter { it !== broken }.map { if (it === check) it.copy(detail = "${it.detail} · rule broken$practice") else it }
        }
    }
}
