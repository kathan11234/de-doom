package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class EventKindsTest {
    private val v = EventKinds::view
    private val A = EventKinds.View.ACTIVITY
    private val L = EventKinds.View.LOGS

    @Test fun theDayAsLivedIsActivity() {
        for (t in listOf(
            "WAKE_ON_TIME", "WAKE_LATE", "WAKE_MISSED", "WAKE_DONE", "WOKE_UP", "WORKOUT_START", "WORKOUT", "FITNESS",
            "STUDY_START", "STUDY_DONE", "STUDY_STOP", "COLLEGE_IN", "BREAK", "APPEAL", "APPEAL_OK", "PENALTY_PICKED",
            "PENALTY_ON", "PENALTY_ENDED", "EXAM", "SICK", "MORE_ASKED", "MORE_OK", "MORE_NO", "REQUEST_OK", "REQUEST_NO",
            "UNLOCK", "EXTRA_TIME", "EXTRA_GIVEN", "NIGHT_START", "QUICK_PASS", "GUARD_OFF", "UNLINK",
            "APP_SHARE_ON", "APP_SHARE_ALL", "APP_SHARE_OFF", "SCHEDULE", "SHARE",
        )) assertEquals(t, A, v(t))
    }

    @Test fun theAppItselfIsLogs() {
        // Including entries written by 0.3.x into the activity history.
        for (t in listOf(
            "APP_UPDATE_START", "APP_UPDATED", "APP_INSTALLED", "APP_UPDATE_DOWNLOADED", "APP_UPDATE_FAILED",
            "BACKUP_SAVED", "BACKUP_FAILED", "RESTORE", "RESTORE_ON", "RESTORE_SKIP",
            "SYNC_FIRST", "SYNC_LOST", "SYNC_BACK", "SYNC_ERROR", "SYNC_REVOKED", "ERROR", "LINK_CANCEL",
        )) assertEquals(t, L, v(t))
    }

    @Test fun unknownTypesStayInActivity() {
        assertEquals(A, v("SOMETHING_NEW"))
    }

    @Test fun aDayWithEverythingSplitsCleanlyAndNewestFirst() {
        val d = LocalDate.of(2026, 12, 15)
        val dayOf = { e: Event -> d.plusDays(e.at / 1000) }
        val events = listOf(
            Event(10, "WORKOUT", "20 push-ups"),
            Event(20, "BREAK", "Workout: reported"),
            Event(30, "EXAM", "Exam night asked"),
            Event(40, "APP_INSTALLED", "Version 0.4.0"),
            Event(1500, "WORKOUT", "another day"),
        )
        assertEquals(listOf("EXAM", "BREAK", "WORKOUT"), EventKinds.forDay(events, A, d, dayOf).map { it.type })
        assertEquals(listOf("APP_INSTALLED"), EventKinds.forDay(events, L, d, dayOf).map { it.type })
        assertEquals(emptyList<Event>(), EventKinds.forDay(events, L, d.plusDays(1), dayOf))
    }

    @Test fun technicalLogsAreNeverBackedUp() {
        // Only the activity history ("events") is in a backup; the technical list stays on the phone.
        assertEquals(BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.STORE, "events"))
        for (k in listOf("tech_events", "ran_vc", "ran_name")) assertNull(k, BackupSchema.kind(BackupSchema.STORE, k))
        for (k in listOf("sync_fail_since", "sync_fail_logged", "sync_read_bad")) assertNull(k, BackupSchema.kind(BackupSchema.DB, k))
    }

    // ---------------- sync trouble: see SpanCoreTest ----------------

    @Test fun gapRecordsAreLogsAndNeverBackedUp() {
        assertEquals(L, v("SYNC_OFFLINE"))
        assertEquals(L, v("PARTNER_GAP"))
        for (k in listOf("partner_gap", "sync_too_large")) assertNull(k, BackupSchema.kind(BackupSchema.DB, k))
        assertEquals(BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.DB, "span_workout_2026-12-14"))
        assertEquals(BackupSchema.Kind.HISTORY, BackupSchema.kind(BackupSchema.DB, "span_study_2026-12-14"))
        assertNull(BackupSchema.kind(BackupSchema.DB, "span_school_2026-12-14"))
    }

    private fun at(s: String) = java.time.LocalDateTime.parse(s)
    private fun dayOf(type: String, s: String, detail: String = "") = EventKinds.dayOf(Event(0, type, detail), at(s)).toString()

    @Test fun theDayTurnsOverAtFive() {
        assertEquals("2026-12-24", dayOf("NIGHT_START", "2026-12-25T00:30:00"))
        assertEquals("2026-12-24", dayOf("STUDY_DONE", "2026-12-25T04:59:00"))
        assertEquals("2026-12-25", dayOf("STUDY_DONE", "2026-12-25T05:00:00"))
        // An early wake check starts its own day, with the rule it broke.
        assertEquals("2026-12-25", dayOf("WAKE_LATE", "2026-12-25T04:40:00"))
        assertEquals("2026-12-25", dayOf("BREAK", "2026-12-25T04:40:00", "Wake check: Wake check late (4:40 am)"))
        assertEquals("2026-12-24", dayOf("BREAK", "2026-12-25T04:40:00", "Wake check: Reported by your partner: slept in"))
    }

    private val d25 = LocalDate.of(2026, 12, 25)
    private fun rows(vararg e: Event) = DayEntries.of(e.toList(), A, d25) { d25 }.rows

    @Test fun aMissedWakeCheckIsOneRow() {
        val both = rows(Event(1, "WAKE_MISSED", "No wake check by 6:23 am"), Event(2, "BREAK", "Wake check: No wake check"), Event(3, "BREAK", "Workout: Workout not done"))
        assertEquals(listOf("BREAK", "WAKE_MISSED"), both.map { it.type })
        assertEquals("No wake check by 6:23 am · rule broken", both.last().detail)
        assertEquals("Wake check at 7:00 am · rule broken (practice)", rows(Event(1, "WAKE_LATE", "Wake check at 7:00 am"), Event(2, "BREAK", "Wake check: Wake check late (7:00 am) (practice)")).single().detail)
        assertEquals("on its own it stays", 1, rows(Event(2, "BREAK", "Wake check: No wake check")).size)
    }

    @Test fun droppedDaysAreNotEmptyDays() {
        val dayOf = { e: Event -> d25.plusDays(e.at) }
        val kept = (0L..4L).map { Event(it, "WORKOUT", "") }
        assertTrue(EventKinds.dropped(kept, 5, d25.minusDays(1), dayOf))
        assertTrue("the oldest day may be cut, but is there", !EventKinds.dropped(kept, 5, d25, dayOf))
        assertTrue("room left: nothing was dropped", !EventKinds.dropped(kept, 6, d25.minusDays(1), dayOf))
    }

    @Test fun anEmptyPartnerDaySaysWhetherAnythingCame() {
        assertEquals(EventText.NOTHING_YET, EventKinds.partnerEmpty(d25.minusDays(1), d25, d25, "none"))
        assertEquals(EventText.NOTHING_YET, EventKinds.partnerEmpty(null, d25, d25, "none"))
        assertEquals("none", EventKinds.partnerEmpty(d25, d25, d25, "none"))
        assertEquals("none", EventKinds.partnerEmpty(d25, d25.plusDays(1), d25, "none"))
    }

    @Test fun aDayIsSortedOutInOnePass() {
        val day = java.time.LocalDate.of(2026, 12, 25)
        var asked = 0
        val dayOf = { e: Event -> asked++; day.plusDays(e.at / 100) }
        val events = listOf(Event(1, "SYNC_ERROR", "a"), Event(2, SpanRec.SYNC_OFFLINE, "not a span"), Event(3, "WORKOUT", ""), Event(101, "SYNC_ERROR", "b"))
        val logs = DayEntries.of(events, EventKinds.View.LOGS, day, dayOf)
        assertTrue(logs.spans.isEmpty())
        assertEquals(listOf(2L, 1L), logs.rows.map { it.at })
        assertTrue(asked <= events.size)
        assertEquals(listOf(3L), DayEntries.of(events, EventKinds.View.ACTIVITY, day, dayOf).rows.map { it.at })
    }
}
