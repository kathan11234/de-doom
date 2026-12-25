package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SpanCoreTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun t(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val MIN = 60_000L

    // ---------------- formatting ----------------

    @Test fun sameDayRangeAndDuration() {
        assertEquals("9:00 pm–10:31 pm", SpanFmt.range(t(14, 21, 0), t(14, 22, 31), zone))
        assertEquals("1 h 31 min", SpanFmt.duration(t(14, 22, 31) - t(14, 21, 0)))
        assertEquals("25 min", SpanFmt.duration(25 * MIN))
        assertEquals("2 h", SpanFmt.duration(120 * MIN))
        assertEquals("under 1 min", SpanFmt.duration(30_000))
        assertEquals("2 min", SpanFmt.duration(2 * MIN + 59_000)) // whole minutes, rounded down
    }

    @Test fun pastMidnightReadsAsTimesAndLongSpansNameTheDays() {
        assertEquals("11:40 pm–12:35 am", SpanFmt.range(t(14, 23, 40), t(15, 0, 35), zone))
        assertEquals("55 min", SpanFmt.duration(t(15, 0, 35) - t(14, 23, 40)))
        // Across dates and 12 h or more: weekdays, so it never reads as a short span.
        assertEquals("Mon 9:00 pm–Tue 9:10 am", SpanFmt.range(t(14, 21, 0), t(15, 9, 10), zone))
        assertEquals("Mon 9:00 pm–Wed 8:10 am", SpanFmt.range(t(14, 21, 0), t(16, 8, 10), zone))
        assertEquals("1 d 11 h", SpanFmt.duration(t(16, 8, 10) - t(14, 21, 0)))
        assertEquals("2 d", SpanFmt.duration(48 * 60 * MIN))
        // Same date, however long: times only.
        assertEquals("1:00 am–11:30 pm", SpanFmt.range(t(14, 1, 0), t(14, 23, 30), zone))
    }

    @Test fun spanRecordsRoundTripAndRejectNonsense() {
        val r = SpanRec(t(14, 21, 0), t(14, 22, 31))
        assertEquals(r, SpanRec.parse(r.encode()))
        val g = SpanRec(t(14, 20, 50), t(14, 22, 31), 71 * MIN)
        assertEquals(g, SpanRec.parse(g.encode()))
        assertEquals(71 * MIN, g.shownMs)
        assertEquals(30 * MIN, g.excludedMs)
        assertEquals(0L, r.excludedMs)
        assertNull(SpanRec.parse("Couldn't reach the sync server. It keeps trying.")) // old free-text details
        assertNull(SpanRec.parse("5,4"))
        assertNull(SpanRec.parse("0,4"))
        assertNull(SpanRec.parse("1,2,3,4"))
    }

    // ---------------- my connection ----------------

    @Test fun aBriefDropLeavesNothing() {
        var s = SyncTrouble.failed(SyncTrouble.State(), 1_000)
        s = SyncTrouble.failed(s, 60_000)
        val (next, span) = SyncTrouble.worked(s, 1_000 + SyncTrouble.LOST_AFTER_MS) // exactly 2 min: not more
        assertNull(span)
        assertEquals(SyncTrouble.State(), next)
    }

    @Test fun aLastingOutageIsOneSpanFromFirstFailureToFirstSuccess() {
        val start = t(14, 21, 0)
        var s = SyncTrouble.failed(SyncTrouble.State(), start)
        for (m in 1..90) s = SyncTrouble.failed(s, start + m * MIN) // retries keep the first failure
        assertEquals(start, s.failSince)
        val (next, span) = SyncTrouble.worked(s, t(14, 22, 31))
        assertEquals(SpanRec(start, t(14, 22, 31)), span)
        assertEquals(SyncTrouble.State(), next)
        // A success with no outage running writes nothing.
        assertNull(SyncTrouble.worked(next, t(14, 23, 0)).second)
    }

    @Test fun aClockSetBackNeverMakesANegativeSpan() {
        val s = SyncTrouble.failed(SyncTrouble.State(), t(14, 21, 0))
        assertNull(SyncTrouble.worked(s, t(14, 20, 0)).second)
    }

    // ---------------- partner update gap ----------------

    /** Good checks every [stepMin] minutes for [mins] minutes. */
    private fun watch(s0: PartnerGap.State, mins: Int, stepMin: Int = 1): PartnerGap.State {
        var s = s0
        repeat(mins / stepMin) { s = PartnerGap.checked(s, stepMin * MIN) }
        return s
    }

    @Test fun aShortSilenceRecordsNothing() {
        var s = PartnerGap.fresh(PartnerGap.State(), t(14, 20, 50), t(14, 20, 50), first = true).first
        s = watch(s, 40)
        val (next, span) = PartnerGap.fresh(s, t(14, 21, 30), t(14, 21, 30), first = false)
        assertNull(span)
        assertEquals(PartnerGap.State(t(14, 21, 30), 0), next)
    }

    @Test fun aLongSilenceWhileCheckingIsOneSpanFromTheLastGoodUpdateToTheArrival() {
        var s = PartnerGap.fresh(PartnerGap.State(), t(14, 20, 50), t(14, 20, 50), first = false).first
        s = watch(s, 101)
        // Nothing while it goes on: only fresh() records.
        assertEquals(101 * MIN, s.checked)
        val (next, span) = PartnerGap.fresh(s, t(14, 22, 31), t(14, 22, 31), first = false)
        assertEquals(SpanRec(t(14, 20, 50), t(14, 22, 31), 101 * MIN), span)
        assertEquals("8:50 pm–10:31 pm", SpanFmt.range(span!!.start, span.end, zone))
        assertEquals("1 h 41 min", SpanFmt.duration(span.shownMs))
        assertEquals(0L, span.excludedMs)
        assertEquals(0L, next.checked)
    }

    @Test fun myPhoneOfflineForTheWholeGapRecordsNoPartnerGap() {
        // Last good update 8:50 pm; this phone couldn't check from 8:52 to 10:30 (failed checks break the chain).
        var s = PartnerGap.fresh(PartnerGap.State(), t(14, 20, 50), t(14, 20, 50), first = false).first
        s = watch(s, 2)
        s = PartnerGap.checked(s, null) // first good check after the outage: starts a new chain
        s = watch(s, 1)
        assertNull(PartnerGap.fresh(s, t(14, 22, 31), t(14, 22, 31), first = false).second)
    }

    @Test fun timeThisPhoneCouldNotCheckIsLeftOutOfTheLength() {
        // 8:50 pm last update; checking 40 min, then 30 min unable to check, then checking 31 min.
        var s = PartnerGap.fresh(PartnerGap.State(), t(14, 20, 50), t(14, 20, 50), first = false).first
        s = watch(s, 40)
        s = PartnerGap.checked(s, 30 * MIN) // too far apart to be one watch: not counted
        s = watch(s, 31)
        val span = PartnerGap.fresh(s, t(14, 22, 31), t(14, 22, 31), first = false).second
        assertNotNull(span)
        assertEquals(71 * MIN, span!!.shownMs)
        assertEquals(30 * MIN, span.excludedMs)
        assertEquals("1 h 11 min", SpanFmt.duration(span.shownMs))
    }

    @Test fun justOverTheLimitCountsJustUnderDoesNot() {
        fun gap(checkedMin: Int): SpanRec? {
            var s = PartnerGap.fresh(PartnerGap.State(), t(14, 20, 0), t(14, 20, 0), first = false).first
            s = watch(s, checkedMin)
            return PartnerGap.fresh(s, t(14, 20, 0) + checkedMin * MIN, t(14, 20, 0) + checkedMin * MIN, first = false).second
        }
        assertNull(gap(65))
        assertNotNull(gap(66))
    }

    @Test fun duplicateOrOlderUpdatesAreNotFresh() {
        assertTrue(PartnerGap.isFresh(null, 5))
        assertTrue(PartnerGap.isFresh(5, 6))
        assertFalse(PartnerGap.isFresh(6, 6)) // the same state again
        assertFalse(PartnerGap.isFresh(6, 5)) // a late older copy
    }

    @Test fun aDelayedUpdateStartsTheNextGapAtItsOwnTimeNotTheArrival() {
        // Made at 9:00 pm, arrived at 9:20 pm: the next silence starts at 9:00 (never looks fresher).
        val (next, _) = PartnerGap.fresh(PartnerGap.State(), t(14, 21, 20), t(14, 21, 0), first = true)
        assertEquals(t(14, 21, 0), next.since)
        // A partner clock ahead of this phone's never starts a gap in the future.
        assertEquals(t(14, 21, 20), PartnerGap.fresh(PartnerGap.State(), t(14, 21, 20), t(14, 23, 0), first = true).first.since)
    }

    @Test fun theFirstUpdateOnALinkAndChecksBeforeAnyUpdateRecordNothing() {
        // No last good update yet: checks don't count.
        assertEquals(PartnerGap.State(), watch(PartnerGap.State(), 200))
        var s = PartnerGap.State(since = t(14, 18, 0))
        s = watch(s, 120)
        assertNull(PartnerGap.fresh(s, t(14, 20, 0), t(14, 20, 0), first = true).second)
    }

    @Test fun gapStateBelongsToOneLink() {
        val s = PartnerGap.State(t(14, 20, 50), 12 * MIN)
        val v = PartnerGap.encode("abc", s)
        assertEquals(s, PartnerGap.decode("abc", v))
        assertEquals(PartnerGap.State(), PartnerGap.decode("other", v))
        assertEquals(PartnerGap.State(), PartnerGap.decode("abc", ""))
    }

    // ---------------- shared routine times ----------------

    private val d = "2026-12-14"
    private val fmt: (Long) -> String = { SpanFmt.time(it, zone) }
    private val range: (Long, Long) -> String = { a, b -> SpanFmt.range(a, b, zone) }

    @Test fun sessionsMergeIntoFirstStartLastFinishAndTimeSpent() {
        var sp = RoutineSpan.add(null, t(14, 22, 5), t(14, 22, 35))
        sp = RoutineSpan.add(sp, t(14, 22, 50), t(14, 23, 10)) // a 15-min break between
        assertEquals(RoutineSpan(t(14, 22, 5), t(14, 23, 10), 50 * MIN), sp)
        assertEquals(sp, RoutineSpan.parse(sp!!.encode()))
        // Nonsense sessions are left out.
        assertEquals(sp, RoutineSpan.add(sp, t(14, 23, 10), t(14, 23, 0)))
        assertEquals(sp, RoutineSpan.add(sp, 0, t(14, 23, 0)))
        assertEquals(sp, RoutineSpan.add(sp, t(14, 1, 0), t(14, 1, 0) + 13 * 60 * MIN))
        assertNull(RoutineSpan.parse("garbage"))
    }

    @Test fun aDoneWorkoutWithTimesShowsItsSpanAndLength() {
        val r = SharedRoutine(d, "workout", "done", at = t(14, 15, 0), startAt = t(14, 14, 40), endAt = t(14, 15, 5), activeMin = 25)
        assertEquals("Done · 2:40 pm–3:05 pm", ShareCore.line(r, fmt, range = range))
        assertEquals("25 min", SpanFmt.duration(RoutineTimes.activeMs(r)!!))
    }

    @Test fun splitStudyShowsFirstStartLastFinishAndOnlyTheMinutesStudied() {
        val r = SharedRoutine(d, "study", "done", at = t(14, 23, 0), startAt = t(14, 22, 5), endAt = t(14, 23, 40), activeMin = 70)
        assertEquals("Done · 10:05 pm–11:40 pm", ShareCore.line(r, fmt, range = range))
        assertEquals("1 h 10 min", SpanFmt.duration(RoutineTimes.activeMs(r)!!))
        // Past midnight.
        val late = r.copy(startAt = t(14, 23, 50), endAt = t(15, 0, 20), activeMin = 30)
        assertEquals("Done · 11:50 pm–12:20 am", ShareCore.line(late, fmt, range = range))
    }

    @Test fun olderOrMissingDataShowsTheSingleRecordedTime() {
        // An older partner app: no session fields.
        val old = SharedRoutine(d, "workout", "done", at = t(14, 15, 5))
        assertEquals("Done · 3:05 pm", ShareCore.line(old, fmt, range = range))
        assertNull(RoutineTimes.activeMs(old))
        // Missing start.
        assertEquals("Done · 3:05 pm", ShareCore.line(old.copy(endAt = t(14, 15, 5)), fmt, range = range))
        // Finish before start, or a span too long to believe.
        assertEquals("Done · 3:05 pm", ShareCore.line(old.copy(startAt = t(14, 16, 0), endAt = t(14, 15, 0)), fmt, range = range))
        assertEquals("Done · 3:05 pm", ShareCore.line(old.copy(startAt = t(13, 15, 0), endAt = t(14, 15, 5)), fmt, range = range))
        // A one-tap check-in never has a span.
        assertEquals("Done · 7:58 am", ShareCore.line(SharedRoutine(d, "school", "done", at = t(14, 7, 58)), fmt, range = range))
        // Without a range formatter (older callers): unchanged.
        val withTimes = old.copy(startAt = t(14, 14, 40), endAt = t(14, 15, 5), activeMin = 25)
        assertEquals("Done · 3:05 pm", ShareCore.line(withTimes, fmt))
        // Not done: no span, whatever was sent.
        assertEquals("Upcoming", ShareCore.line(withTimes.copy(status = "upcoming"), fmt, range = range))
    }

    @Test fun studyKeepsOnlyTheMinutesEachSessionCredited() {
        // 22:05–22:35 credited 28 min (2 added for trying a locked app), 22:50–23:10 credited all 20.
        var sp = RoutineSpan.add(null, t(14, 22, 5), t(14, 22, 35), counted = 28 * MIN)
        sp = RoutineSpan.add(sp, t(14, 22, 50), t(14, 23, 10), counted = 20 * MIN)
        assertEquals(RoutineSpan(t(14, 22, 5), t(14, 23, 10), 48 * MIN), sp)
        // A count can never be more than the session or below zero.
        assertEquals(30 * MIN, RoutineSpan.add(null, t(14, 22, 5), t(14, 22, 35), counted = 99 * MIN)!!.activeMs)
        assertEquals(0L, RoutineSpan.add(null, t(14, 22, 5), t(14, 22, 35), counted = -5)!!.activeMs)
    }

    @Test fun aSessionUnderAMinuteShowsTheSingleTimeNotAnEmptyRange() {
        val r = SharedRoutine(d, "workout", "done", at = t(14, 14, 41), startAt = t(14, 14, 40), endAt = t(14, 14, 40) + 40_000, activeMin = 0)
        assertNull(RoutineTimes.span(r))
        assertNull(RoutineTimes.activeMs(r))
        assertEquals("Done · 2:41 pm", ShareCore.line(r, fmt, range = range))
    }

    @Test fun aBadMinuteCountFallsBackToTheSpan() {
        val r = SharedRoutine(d, "workout", "done", startAt = t(14, 14, 40), endAt = t(14, 15, 5), activeMin = 300)
        assertEquals(25 * MIN, RoutineTimes.activeMs(r))
        assertEquals(25 * MIN, RoutineTimes.activeMs(r.copy(activeMin = -1)))
    }

    @Test fun olderAppsReadTheNewFieldsAsUnknownAndNewAppsReadOldStates() {
        val withTimes = SharedRoutine(d, "workout", "done", at = 5, startAt = 1, endAt = 5, activeMin = 4)
        val json = JsonCfg.encodeToString(SharedRoutine.serializer(), withTimes)
        assertEquals(withTimes, JsonCfg.decodeFromString(SharedRoutine.serializer(), json))
        val old = JsonCfg.decodeFromString(SharedRoutine.serializer(), """{"day":"$d","id":"workout","status":"done","at":5}""")
        assertEquals(0L, old.startAt)
        assertEquals(-1, old.activeMin)
    }

    @Test fun datesAndMonths() {
        assertEquals("Mon 14 Dec", SpanFmt.date(java.time.LocalDate.of(2026, 12, 14)))
        assertEquals("December 2026", SpanFmt.month("2026-12"))
        assertEquals("soon", SpanFmt.month("soon"))
    }
}
