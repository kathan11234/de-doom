package com.dedoom.app

import android.content.Context
import android.content.Intent

/**
 * Throwaway test builds only (BuildConfig.FIXTURES: -Pdedoom.testId=NAME -Pdedoom.fixtures=true): synthetic data for trying Today, the lock screens and
 * partner reviews on a test device. Overwrites that package's own data; release builds and other test builds
 * never read the extras. Use with --el clock_shift_ms 0 (fixture mode: no alarms, no notifications).
 *   am start -n <pkg>/com.dedoom.app.MainActivity --el clock_shift_ms 0 --es seed limit,college,review
 * limit      an active "15 min a day" limit on a made-up app, used up
 * college    a college spot (made-up place) whose check-in window is open now
 * unverified the same, with the window already over
 * review     a linked made-up partner with requests to review (more time, emergency) and a break to pick for
 * approve_more  the made-up partner approves my open more-time requests (through Rules.applyPartner,
 *               the same path a real partner's answer takes)
 * deny_sos   the made-up partner says my open emergency unlocks weren't emergencies (twice), then, for every
 *            denied emergency unlock still waiting, picks every option on my list with repeats, sent twice:
 *            at most one penalty may start for each
 */
object Fixtures {
    const val LIMITED_PKG = "com.dedoom.fixture.limited"

    fun read(c: Context, intent: Intent?) {
        if (!BuildConfig.TEST_HOOKS || !BuildConfig.FIXTURES) return
        val seeds = intent?.getStringExtra("seed")?.split(',')?.map { it.trim() } ?: return
        for (s in seeds) when (s) {
            "limit" -> seedLimit(c)
            "college" -> college(c, minutesAgo = 2)
            "unverified" -> college(c, minutesAgo = 15)
            "review" -> review(c)
            "approve_more" -> approveMore(c)
            "deny_sos" -> denySos(c)
        }
        Sync.changed(c)
    }

    /** Also used by QA feed builds (QaFeed: --ez qa_limit true). Made-up package: nothing real is locked. */
    fun seedLimit(c: Context) {
        val now = Clock.ms()
        val opt = PenaltyOption("fx_limit", PType.APP_LIMIT, "Limited app: 15 min a day", pkg = LIMITED_PKG, minutes = 15)
        Db.update(c, Db.K_PENALTIES, ActivePenalty.serializer()) { l ->
            l.filter { it.option.pkg != LIMITED_PKG } +
                ActivePenalty("fx_pen", "fx_break", opt, pickedAt = now, from = now, until = now + Penalties.DAY_MS, accepted = true)
        }
        Db.setInt(c, "use_${Rules.activityDay()}_$LIMITED_PKG", 15 * 60)
    }

    private fun college(c: Context, minutesAgo: Int) {
        val now = Clock.now()
        Db.setStr(c, "college_lat", "0.0")
        Db.setStr(c, "college_lng", "0.0")
        Db.setStr(c, "college_since", now.toLocalDate().minusDays(1).toString())
        Db.setBool(c, "college_off_${now.toLocalDate()}", false)
        Db.setLong(c, "college_in_${now.toLocalDate()}", 0L)
        College.setStartMin(c, (now.hour * 60 + now.minute - minutesAgo).coerceAtLeast(0))
        Store.setAlarmDays(c, Store.alarmDays(c) + now.dayOfWeek.value)
    }

    private fun approveMore(c: Context) {
        val now = Clock.ms()
        val open = Rules.requests(c).filter { it.isMoreTime && it.status == RStatus.PENDING }
        if (open.isEmpty()) return
        val base = Sync.partner(c) ?: Wire(from = Profile("fixture-partner", ""), ts = now)
        Rules.applyPartner(c, base.copy(ts = now, decisions = base.decisions + open.map { Decision(it.id, true, now) }))
    }

    private fun denySos(c: Context) {
        val now = Clock.ms()
        val open = Rules.requests(c).filter { it.kind == RKind.UNLOCK && it.instant && it.status == RStatus.PENDING }
        val base = Sync.partner(c) ?: Wire(from = Profile("fixture-partner", ""), ts = now)
        val no = open.flatMap { listOf(Decision(it.id, false, now), Decision(it.id, false, now + 1)) }
        Rules.applyPartner(c, base.copy(ts = now, decisions = base.decisions + no))
        val ids = Penalties.options(c).map { it.id }
        val waiting = Rules.breaks(c).filter { EmergencyPenalty.isDenial(it.id) && it.status == BStatus.DENIED }
        val picks = waiting.flatMap { b -> listOf(Pick(b.id, ids + ids, now + 2), Pick(b.id, ids.reversed(), now + 3)) }
        Rules.applyPartner(c, base.copy(ts = now, decisions = base.decisions + no, picks = base.picks + picks))
        Rules.applyPartner(c, base.copy(ts = now + 4, decisions = base.decisions + no, picks = base.picks + picks))
    }

    private fun review(c: Context) {
        if (!Link.paired(c)) Link.setCode(c, Link.newCode())
        val now = Clock.ms()
        val day = Rules.activityDay().toString()
        val options = listOf(
            PenaltyOption("fx_o1", PType.APP_LOCK, "Video app locked", pkg = "com.dedoom.fixture.video"),
            PenaltyOption("fx_o2", PType.EARLIER_CUTOFF, "Bedtime 1 hour earlier", minutes = 60),
            PenaltyOption("fx_o3", PType.EXTRA_WORKOUT, "Double workout"),
        )
        val wire = Wire(
            from = Profile("fixture-partner", ""),
            ts = now,
            streak = 4,
            live = Live(wake = "on time", college = "unverified", studyMin = 20),
            days = listOf(DayResult(day, wake = "on time", college = "unverified", workout = "done · 20 push-ups")),
            options = options,
            requests = listOf(
                Request("fx_more", RKind.UNLOCK, now - 4 * 60_000L, "", day = day, minutes = 15, more = "com.dedoom.fixture.video", label = "Video app"),
                Request("fx_sos", RKind.UNLOCK, now - 50 * 60_000L, "Had to check a message from college", day = day, minutes = 15, instant = true),
            ),
            breaks = listOf(
                Break("UNLOCK_fx_old", day, Rule.CUTOFF, now - 3600_000L, "Emergency unlock judged not an emergency", BStatus.DENIED, needed = 3),
            ),
        )
        Db.setObj(c, Db.K_PARTNER, Wire.serializer(), wire)
    }
}
