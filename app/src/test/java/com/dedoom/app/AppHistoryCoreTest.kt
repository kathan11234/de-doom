package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AppHistoryCoreTest {
    private val m = 60_000L
    private val h = 3600_000L
    private val d0 = LocalDate.of(2026, 12, 14)
    private val base = 1_800_000_000_000L
    private fun start(d: LocalDate) = base + (d.toEpochDay() - d0.toEpochDay()) * 24 * h
    private fun at(day: Int, hour: Int, min: Int = 0) = base + day * 24 * h + hour * h + min * m
    private fun day(n: Int) = d0.plusDays(n.toLong())

    private class Mem : HistStore {
        val metas = HashMap<String, HistMeta>()
        val mine = HashMap<Pair<String, String>, HistDay>()
        val theirs = HashMap<Triple<String, String, String>, HistDay>()
        val acks = HashMap<Pair<String, String>, Int>()
        override fun meta(link: String) = metas[link]
        override fun setMeta(link: String, m: HistMeta) { metas[link] = m }
        override fun links() = metas.keys.toList()
        override fun mine(link: String, day: String) = mine[link to day]
        override fun putMine(link: String, d: HistDay) { mine[link to d.day] = d }
        override fun mineAfter(link: String, rev: Int) = mine.filterKeys { it.first == link }.values.filter { it.rev > rev }.sortedBy { it.rev }
        override fun mineRev(link: String) = mine.filterKeys { it.first == link }.values.maxOfOrNull { it.rev } ?: 0
        override fun theirs(link: String, day: String) = theirs.filterKeys { it.first == link && it.third == day }.entries.associate { it.key.second to it.value }
        override fun putTheirs(link: String, src: String, days: List<HistDay>) { days.forEach { theirs[Triple(link, src, it.day)] = it } }
        override fun ack(link: String, src: String) = acks[link to src] ?: 0
        override fun setAck(link: String, src: String, rev: Int) { acks[link to src] = rev }
        fun got(link: String) = theirs.filterKeys { it.first == link }.map { it.key.third to it.value }.toMap()
    }

    /** One second of use per minute in every app of [apps]; [asked]: every window it was asked about. */
    private inner class Phone(var apps: Set<String> = setOf("insta", "yt"), val link: String = "L1", src: String = "me") {
        val store = Mem().apply { setMeta(link, HistMeta(src)) }
        val asked = mutableListOf<Pair<Long, Long>>()
        var access = true
        var consent: AppShareConsent? = null

        fun set(now: Long, on: Boolean, l: String = link) {
            consent = if (on) AppShareCore.toAll(consent, l, "P", now) else null
            align(now, l)
        }
        fun align(now: Long, l: String = link) {
            val was = store.meta(l) ?: HistMeta("me-$l")
            store.setMeta(l, was.copy(spans = AppHistoryCore.align(was.spans, consent, now)))
        }
        fun record(today: Int, now: Long, l: String = link) = AppHistoryCore.record(store, l, day(today), now, ::start, { it.uppercase() }) { a, b ->
            asked += a to b
            if (!access) null else apps.associateWith { (b - a) / m }
        }
        fun page(ack: HistAck?, today: Int, now: Long, max: Int = AppHistoryCore.MAX_PAGE_BYTES, l: String = link) =
            AppHistoryCore.page(store, l, ack, day(today), now, max)
    }

    // ---------------- consent boundaries ----------------

    @Test fun theFirstDayCountsOnlyFromConfirmation() {
        val p = Phone()
        p.set(at(0, 15), true)
        p.record(0, at(0, 17))
        assertTrue("never asked about earlier time", p.asked.all { it.first >= at(0, 15) })
        val row = p.store.mine("L1", day(0).toString())!!
        assertEquals(240, row.total) // two apps, 2 h each
        assertEquals(at(0, 15), row.from)
        assertFalse(row.gaps)
        assertNull("no row for a day before sharing", p.store.mine("L1", day(-1).toString()))
        // The next day is a whole one, midnight to midnight.
        p.record(1, at(1, 6))
        val next = p.store.mine("L1", day(1).toString())!!
        assertEquals(0L, next.from)
        assertEquals(2 * 6 * 60, next.total)
        val first = p.store.mine("L1", day(0).toString())!!
        assertEquals(2 * 9 * 60, first.total)
        assertTrue(first.done)
    }

    @Test fun timeWithSharingOffIsNeverCounted() {
        val p = Phone(setOf("a"))
        p.set(at(0, 10), true)
        p.set(at(0, 12), false)
        p.set(at(0, 20), true)
        p.record(0, at(0, 21))
        val row = p.store.mine("L1", day(0).toString())!!
        assertEquals(180, row.total)
        assertEquals(at(0, 10), row.from)
        assertTrue(row.gaps)
        assertTrue(p.asked.none { it.second > at(0, 12) && it.first < at(0, 20) })
        // Off for whole days: no row, which isn't a zero.
        p.set(at(0, 22), false)
        p.set(at(3, 9), true)
        p.record(3, at(3, 10))
        assertNull(p.store.mine("L1", day(1).toString()))
        assertNull(p.store.mine("L1", day(2).toString()))
        assertEquals(60, p.store.mine("L1", day(3).toString())!!.total)
    }

    @Test fun aConsentFromAnOlderVersionStartsAtItsOwnTime() {
        val old = AppShareConsent("L1", "P", listOf(SharedApp("yt", "YouTube", at(0, 8))), allSince = at(0, 12))
        val spans = AppHistoryCore.align(emptyList(), old, at(2, 9))
        assertEquals(setOf(HistSpan(at(0, 8), at(0, 12), listOf("yt")), HistSpan(at(0, 12))), spans.toSet())
        assertEquals("asking again changes nothing", spans, AppHistoryCore.align(spans, old, at(2, 10)))
        val row = AppHistoryCore.count(day(0), spans, at(0, 14), ::start, null, { it }) { a, b -> mapOf("yt" to (b - a) / m, "insta" to (b - a) / m) }!!
        assertEquals(mapOf("yt" to 360, "insta" to 120), row.apps.associate { it.pkg to it.secs })
        assertEquals(480, row.total)
    }

    @Test fun selectedAppsStaySelected() {
        val old = AppShareConsent("L1", "P", listOf(SharedApp("yt", "YouTube", at(0, 8)), SharedApp("mail", "Mail", at(0, 8))))
        val spans = AppHistoryCore.align(emptyList(), old, at(0, 9))
        val row = AppHistoryCore.count(day(0), spans, at(0, 10), ::start, null, { it }) { a, b -> mapOf("yt" to (b - a) / m, "insta" to 999L) }!!
        assertEquals(listOf("yt"), row.apps.map { it.pkg })
        assertEquals(120, row.total)
    }

    // ---------------- keeping ----------------

    @Test fun daysStayAfterAndroidForgetsThem() {
        val p = Phone(setOf("a"))
        p.set(at(0, 0), true)
        for (d in 0..99) p.record(d, at(d, 23, 50))
        p.record(100, at(100, 1))
        assertEquals(101, p.store.mine.size)
        assertEquals(24 * 60, p.store.mine("L1", day(5).toString())!!.total)
        // Final days aren't worked out again.
        p.asked.clear()
        p.record(100, at(100, 2))
        assertTrue(p.asked.all { it.first >= start(day(100)) })
        // A count never goes down, whatever Android still has.
        p.apps = emptySet()
        p.record(100, at(100, 3))
        assertEquals(120, p.store.mine("L1", day(100).toString())!!.total)
    }

    @Test fun offForDaysCatchesUpWithinAndroidsWeekAndSaysTheRestIsMissing() {
        val p = Phone(setOf("a"))
        p.set(at(0, 0), true)
        p.record(0, at(0, 12))
        p.record(12, at(12, 12)) // the phone was off for days
        assertNull(p.store.mine("L1", day(3).toString()))
        assertNotNull(p.store.mine("L1", day(6).toString()))
        val v = HistView.of(day(3), day(12), emptyList(), p.page(null, 12, at(12, 12), 0)!!.copy(left = 0), null, ::start)
        assertEquals(HistView.State.MISSING, v.state)
    }

    @Test fun noUsageIsZeroAndNoAccessIsMissing() {
        val p = Phone(emptySet())
        p.set(at(0, 0), true)
        p.record(0, at(0, 12))
        val zero = p.store.mine("L1", day(0).toString())!!
        assertEquals(0, zero.total)
        assertEquals(HistView.State.ZERO, HistView.of(day(0), day(0), listOf(zero), null, null, ::start).state)
        val q = Phone().apply { access = false; set(at(0, 0), true); record(0, at(0, 12)) }
        assertNull(q.store.mine("L1", day(0).toString()))
    }

    @Test fun theTotalHasEveryAppEvenThoseNotListed() {
        val p = Phone((1..200).map { "com.vendor$it.app" }.toSet())
        p.set(at(0, 0), true)
        p.record(0, at(0, 1))
        val sent = p.page(null, 0, at(0, 1))!!.days.single()
        assertEquals(AppHistoryCore.MAX_ROW_APPS, sent.apps.size)
        assertEquals(140, sent.more)
        assertEquals(200 * 60, sent.total)
    }

    // ---------------- sync ----------------

    /** Sends until nothing is left; [lose]: which sends never arrive, [twice]: which arrive twice. */
    private fun exchange(from: Phone, to: Mem, today: Int, now: Long, max: Int, lose: Set<Int> = emptySet(), twice: Set<Int> = emptySet()): Int {
        var ack: HistAck? = null
        for (i in 0 until 500) {
            val pg = from.page(ack, today, now, max)!!
            if (i in lose) continue
            repeat(if (i in twice) 2 else 1) { AppHistoryCore.receive(to, "L1", pg) }
            ack = HistAck(pg.src, to.ack("L1", pg.src))
            if (pg.left == 0) return i + 1
        }
        error("never finished")
    }

    private fun aYear(): Phone = Phone().apply {
        set(at(0, 0), true)
        for (d in 0..364) record(d, at(d, 23))
        record(365, at(365, 9))
    }

    @Test fun aYearArrivesInPagesWithLossAndRepeats() {
        val p = aYear()
        val you = Mem()
        val pages = exchange(p, you, 365, at(365, 9), 4_000, lose = setOf(1, 4, 5), twice = setOf(2, 3))
        assertTrue(pages > 5)
        assertEquals(p.store.mine.values.map { it.day to it.total }.toMap(), you.got("L1").mapValues { it.value.total })
        // Afterwards only what changes travels.
        p.record(365, at(365, 10))
        val pg = p.page(HistAck("me", you.ack("L1", "me")), 365, at(365, 10))!!
        assertEquals(listOf(day(365).toString()), pg.days.map { it.day })
    }

    @Test fun pagesFitAndTodayComesFirst() {
        val p = aYear()
        val pg = p.page(null, 365, at(365, 9), 4_000)!!
        assertTrue(JsonCfg.encodeToString(HistPage.serializer(), pg).length < 6_000)
        assertTrue(pg.left > 300)
        assertEquals(day(365).toString(), pg.now!!.day)
        val you = Mem()
        assertTrue("more is waiting: answer soon", AppHistoryCore.receive(you, "L1", pg))
        assertNotNull(you.got("L1")[day(365).toString()])
        assertFalse("the same page again: no answer, no ping-pong", AppHistoryCore.receive(you, "L1", pg))
        assertEquals(HistView.State.SYNCING, HistView.of(day(200), day(365), emptyList(), pg, null, ::start).state)
    }

    @Test fun aPageAfterAGapIsKeptButNotAnswered() {
        val p = aYear()
        val a = p.page(null, 365, at(365, 9), 4_000)!!
        val b = p.page(HistAck("me", a.upTo), 365, at(365, 9), 4_000)!!
        val you = Mem()
        AppHistoryCore.receive(you, "L1", b) // a never came
        assertEquals(0, you.ack("L1", "me"))
        AppHistoryCore.receive(you, "L1", a)
        assertEquals(a.upTo, you.ack("L1", "me"))
    }

    @Test fun anOlderCopyOfADayNeverReplacesANewerOne() {
        val you = Mem()
        val row = HistDay(day(0).toString(), total = 100, rev = 5)
        AppHistoryCore.receive(you, "L1", HistPage("me", after = 0, upTo = 5, days = listOf(row)))
        AppHistoryCore.receive(you, "L1", HistPage("me", after = 0, upTo = 3, days = listOf(row.copy(total = 40, rev = 3))))
        assertEquals(100, you.got("L1")[row.day]!!.total)
        assertEquals(5, you.ack("L1", "me"))
    }

    @Test fun aNewPhoneOnEitherSideStartsFromTheBeginning() {
        val p = aYear()
        // The viewer reinstalled: it answers with nothing, or about a copy it no longer has.
        assertEquals(0, p.page(HistAck("someone else", 300), 365, at(365, 9))!!.after)
        assertEquals(0, p.page(HistAck("me", 1_000_000), 365, at(365, 9))!!.after)
        // The sharer reinstalled on day 0: its earlier part of the day stays, and both count.
        val you = Mem()
        AppHistoryCore.receive(you, "L1", HistPage("old", upTo = 9, days = listOf(HistDay(day(0).toString(), 600, listOf(HistApp("a", "A", 600)), rev = 9))))
        AppHistoryCore.receive(you, "L1", HistPage("new", upTo = 1, days = listOf(HistDay(day(0).toString(), 60, listOf(HistApp("a", "A", 60)), from = at(0, 15), rev = 1))))
        val v = HistView.of(day(0), day(0), you.theirs("L1", day(0).toString()).values, null, null, ::start)
        assertEquals(660L, v.total)
        assertEquals(660, v.apps.single().secs)
        assertEquals(1, you.ack("L1", "new"))
    }

    @Test fun anOlderPartnerGetsNoRowsAndSharingStillReadsAsOn() {
        val pg = aYear().page(null, 365, at(365, 9), 0)!!
        assertTrue(pg.days.isEmpty() && pg.now == null)
        assertEquals(366, pg.left)
        // An older phone reads the state without knowing the new fields, and a state without them still reads.
        val w = Wire(from = Profile("x", "P"), ts = 1, histV = 1, hist = pg, histAck = HistAck("s", 3))
        assertEquals(w, JsonCfg.decodeFromString(Wire.serializer(), JsonCfg.encodeToString(Wire.serializer(), w)))
        val old = JsonCfg.decodeFromString(Wire.serializer(), """{"v":2,"from":{"id":"x","name":"P"},"ts":1}""")
        assertEquals(0, old.histV)
        assertNull(old.hist)
    }

    @Test fun theNextPageGoesSoonOnlyWhileAnswersMoveOn() {
        val p = aYear()
        assertTrue(AppHistoryCore.sendNext(p.store, "L1", null, HistAck("me", 10)))
        assertFalse(AppHistoryCore.sendNext(p.store, "L1", HistAck("me", 10), HistAck("me", 10)))
        assertFalse(AppHistoryCore.sendNext(p.store, "L1", null, HistAck("other", 10)))
        assertFalse(AppHistoryCore.sendNext(p.store, "L1", null, HistAck("me", p.store.mineRev("L1") - 1)))
    }

    // ---------------- whose it is ----------------

    @Test fun anotherPartnerNeverGetsOrSeesTheEarlierOnes() {
        val p = Phone(setOf("a"))
        p.set(at(0, 9), true)
        p.record(0, at(0, 12))
        // Unlinked at noon, someone else linked and sharing at 3 pm.
        p.set(at(0, 12), false)
        p.set(at(0, 15), true, "L2")
        p.record(0, at(0, 16)); p.record(0, at(0, 16), "L2")
        val forNew = p.page(null, 0, at(0, 16), l = "L2")!!
        assertEquals(60, forNew.days.single().total)
        assertEquals(at(0, 15), forNew.since)
        assertEquals("the earlier partner's day stays as it was", 180, p.store.mine("L1", day(0).toString())!!.total)
        // On the viewer's side rows are kept by link too.
        val you = Mem()
        AppHistoryCore.receive(you, "L2", forNew)
        assertTrue(you.theirs("L1", day(0).toString()).isEmpty())
        // The earlier partner again: their days come back, and the time in between was never counted.
        p.set(at(0, 17), false, "L2")
        p.set(at(0, 18), true)
        p.record(0, at(0, 19))
        assertEquals(240, p.page(null, 0, at(0, 19))!!.days.single().total)
    }

    // ---------------- the viewer ----------------

    @Test fun aDayReadsAsWhatIsKnownAboutIt() {
        val page = HistPage("s", since = at(2, 15), left = 0)
        assertEquals(HistView.State.BEFORE, HistView.of(day(1), day(5), emptyList(), page, null, ::start).state)
        assertEquals(HistView.State.MISSING, HistView.of(day(2), day(5), emptyList(), page, null, ::start).state)
        // A past day whose end never came says how far it was counted; today doesn't.
        val part = HistDay(day(3).toString(), 60, listOf(HistApp("a", "A", 60)), upTo = at(3, 21), rev = 1)
        assertEquals(at(3, 21), HistView.of(day(3), day(5), listOf(part), page, null, ::start).upTo)
        assertEquals(0L, HistView.of(day(3), day(3), listOf(part), page, null, ::start).upTo)
        // Until the first page: the day an older-style update carries.
        val older = AppTimeShare(listOf(SharedApp("a", "A", 1)), listOf(AppTimeDay(day(5).toString(), mapOf("a" to 90))), 9, 1, whole = true)
        assertEquals(90L, HistView.of(day(5), day(5), emptyList(), page, older, ::start).total)
    }

    @Test fun todayWithoutAnUpdateIsNotMissing() {
        val page = HistPage(src = "s", since = at(1, 12))
        assertEquals(HistView.State.NOT_YET, HistView.of(day(5), day(5), emptyList(), page, null, ::start).state)
        assertEquals(HistView.State.NOT_YET, HistView.of(day(5), day(5), emptyList(), page.copy(left = 3), null, ::start).state)
        assertEquals(HistView.State.FUTURE, HistView.of(day(6), day(5), emptyList(), page, null, ::start).state)
        assertEquals(HistView.State.MISSING, HistView.of(day(4), day(5), emptyList(), page, null, ::start).state)
    }
}
