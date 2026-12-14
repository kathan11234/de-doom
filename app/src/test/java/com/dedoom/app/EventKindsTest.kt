package com.dedoom.app

import org.junit.Assert.assertEquals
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
            "SYNC_FIRST", "SYNC_LOST", "SYNC_BACK", "SYNC_ERROR", "SYNC_REVOKED", "ERROR",
        )) assertEquals(t, L, v(t))
    }

    @Test fun unknownTypesStayInActivityAndTestNotificationsNowhere() {
        assertEquals(A, v("SOMETHING_NEW"))
        assertEquals(EventKinds.View.HIDDEN, v("NOTIF"))
    }

    @Test fun aDayWithEverythingSplitsCleanlyAndNewestFirst() {
        val d = LocalDate.of(2026, 12, 15)
        val dayOf = { at: Long -> d.plusDays(at / 1000) }
        val events = listOf(
            Event(10, "WORKOUT", "20 push-ups"),
            Event(20, "BREAK", "Workout: reported"),
            Event(30, "EXAM", "Exam night asked"),
            Event(40, "APP_INSTALLED", "Version 0.4.0"),
            Event(50, "NOTIF", "x"),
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

    // ---------------- sync trouble ----------------

    @Test fun aShortDropIsNotLoggedALastingOneOnceAndItsEnd() {
        var s = SyncTrouble.State()
        var r = SyncTrouble.failed(s, 1_000)
        assertNull(r.second)
        s = r.first
        r = SyncTrouble.worked(s)
        assertNull(r.second) // back within the grace time: nothing logged
        s = r.first
        r = SyncTrouble.failed(s, 10_000); s = r.first
        r = SyncTrouble.failed(s, 10_000 + SyncTrouble.LOST_AFTER_MS)
        assertEquals(SyncTrouble.Line.Lost, r.second); s = r.first
        r = SyncTrouble.failed(s, 10_000 + 5 * SyncTrouble.LOST_AFTER_MS)
        assertNull(r.second); s = r.first // once per run
        r = SyncTrouble.worked(s)
        assertEquals(SyncTrouble.Line.Back, r.second)
        assertEquals(SyncTrouble.State(), r.first)
    }
}
