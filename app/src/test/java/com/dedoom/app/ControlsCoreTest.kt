package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class ControlsCoreTest {
    private val now = 1_800_000_000_000L
    private val hour = 3600_000L
    private val noCheck: (CtlEdit) -> String? = { null }

    private fun edit(id: String, op: String, at: Long = now - 60_000, epoch: String = "ep01", d: CtlData = CtlData(), reason: String = "because") =
        CtlEdit(id, CtlCore.areaOf(op)!!.key, epoch, at, op, d, reason)

    private fun perms(vararg p: Pair<Area, Level>, epoch: String = "ep01") =
        CtlCore.perms(p.map { CtlPerm(it.first.key, it.second.key, epoch) })

    // ---------------- permissions ----------------

    @Test fun linkingIsEnoughToChangeDirectly() {
        // Nothing set by the owner: every area is Change directly.
        val none = CtlCore.perms(emptyList())
        assertEquals(Area.entries.size, none.size)
        Area.entries.forEach { assertEquals(Level.DIRECT, CtlCore.level(none, it)) }
        val r = CtlCore.judge(listOf(edit("aaaaaa1", CtlCore.Op.NIGHT_PLAN, epoch = CtlCore.DEFAULT_EPOCH)), emptySet(), none, now, check = noCheck).single()
        assertEquals(CtlCore.Action.APPLY, r.action)
        // The owner turned it off: refused.
        val off = CtlCore.perms(CtlCore.setLevel(emptyList(), Area.NIGHT, Level.OFF, "ep09", now))
        val no = CtlCore.judge(listOf(edit("aaaaaa2", CtlCore.Op.NIGHT_PLAN, epoch = CtlCore.DEFAULT_EPOCH)), emptySet(), off, now, check = noCheck).single()
        assertEquals(CtlCore.Why.NO_ACCESS, no.why)
    }

    @Test fun askFirstHoldsAndDirectApplies() {
        val ask = CtlCore.judge(listOf(edit("aaaaaa1", CtlCore.Op.BED_GROUPS)), emptySet(), perms(Area.BEDTIME to Level.ASK), now, check = noCheck).single()
        assertEquals(CtlCore.Action.HOLD, ask.action)
        val direct = CtlCore.judge(listOf(edit("aaaaaa2", CtlCore.Op.BED_GROUPS)), emptySet(), perms(Area.BEDTIME to Level.DIRECT), now, check = noCheck).single()
        assertEquals(CtlCore.Action.APPLY, direct.action)
    }

    @Test fun eachAreaIsSeparate() {
        // Night Lock allowed does not allow alarms once the owner turned alarms off (a separate permission).
        val r = CtlCore.judge(listOf(edit("aaaaaa1", CtlCore.Op.ALARM_PUT)), emptySet(), perms(Area.NIGHT to Level.DIRECT, Area.ALARMS to Level.OFF), now, check = noCheck).single()
        assertEquals(CtlCore.Why.NO_ACCESS, r.why)
    }

    @Test fun anOpMustBelongToItsArea() {
        val e = edit("aaaaaa1", CtlCore.Op.UNLOCK).copy(area = Area.NIGHT.key)
        val r = CtlCore.judge(listOf(e), emptySet(), perms(Area.NIGHT to Level.DIRECT), now, check = noCheck).single()
        assertEquals(CtlCore.Why.INVALID, r.why)
    }

    @Test fun queuedEditAfterRevokeAndRegrantIsRefused() {
        // Access was turned off and on again: the new epoch refuses the old queued change.
        val r = CtlCore.judge(listOf(edit("aaaaaa1", CtlCore.Op.STUDY_GOAL, epoch = "old1")), emptySet(), perms(Area.STUDY to Level.DIRECT, epoch = "new1"), now, check = noCheck).single()
        assertEquals(CtlCore.Why.REVOKED, r.why)
    }

    @Test fun setLevelKeepsEpochBetweenAskAndDirectButNotAfterOff() {
        // From the default (Change directly) to Ask me first: same access, so the same epoch.
        var l = CtlCore.setLevel(emptyList(), Area.NIGHT, Level.ASK, "ep01", now)
        assertEquals(CtlCore.DEFAULT_EPOCH, l.single().epoch)
        l = CtlCore.setLevel(l, Area.NIGHT, Level.DIRECT, "ep02", now)
        assertEquals(CtlCore.DEFAULT_EPOCH, l.single().epoch)
        assertEquals(Level.DIRECT.key, l.single().level)
        l = CtlCore.setLevel(l, Area.NIGHT, Level.OFF, "ep03", now)
        assertEquals(Level.OFF.key, l.single().level)
        assertEquals(Level.OFF, CtlCore.level(CtlCore.perms(l), Area.NIGHT))
        l = CtlCore.setLevel(l, Area.NIGHT, Level.ASK, "ep04", now)
        assertEquals("ep04", l.single().epoch)
    }

    @Test fun approvalIsJudgedAgain() {
        val e = edit("aaaaaa1", CtlCore.Op.STUDY_GOAL)
        assertEquals(CtlCore.Action.APPLY, CtlCore.approve(e, perms(Area.STUDY to Level.ASK), now, noCheck).action)
        // Revoked before the owner approved: refused.
        assertEquals(CtlCore.Why.NO_ACCESS, CtlCore.approve(e, perms(Area.STUDY to Level.OFF), now, noCheck).why)
        // An area check failing now refuses it too.
        assertEquals(CtlCore.Why.CUTOFF, CtlCore.approve(e, perms(Area.STUDY to Level.ASK), now) { CtlCore.Why.CUTOFF }.why)
    }

    @Test fun approvingAnOldUnlockStillWorksButTurnOnNowExpires() {
        val unlock = edit("aaaaaa1", CtlCore.Op.UNLOCK, at = now - 5 * hour)
        assertEquals(CtlCore.Action.APPLY, CtlCore.approve(unlock, perms(Area.UNLOCK to Level.ASK), now, noCheck).action)
        val on = edit("aaaaaa2", CtlCore.Op.NIGHT_ON, at = now - 5 * hour)
        assertEquals(CtlCore.Why.EXPIRED, CtlCore.approve(on, perms(Area.NIGHT to Level.ASK), now, noCheck).why)
    }

    @Test fun lateDeliveryExpires() {
        val on = edit("aaaaaa1", CtlCore.Op.NIGHT_ON, at = now - 4 * hour)
        assertEquals(CtlCore.Why.EXPIRED, CtlCore.judge(listOf(on), emptySet(), perms(Area.NIGHT to Level.DIRECT), now, check = noCheck).single().why)
        val plan = edit("aaaaaa2", CtlCore.Op.NIGHT_PLAN, at = now - 4 * 24 * hour)
        assertEquals(CtlCore.Why.EXPIRED, CtlCore.judge(listOf(plan), emptySet(), perms(Area.NIGHT to Level.DIRECT), now, check = noCheck).single().why)
        // An offline phone sending a day later is still fine for a weekly change.
        val late = edit("aaaaaa3", CtlCore.Op.NIGHT_PLAN, at = now - 30 * hour)
        assertEquals(CtlCore.Action.APPLY, CtlCore.judge(listOf(late), emptySet(), perms(Area.NIGHT to Level.DIRECT), now, check = noCheck).single().action)
    }

    @Test fun eachEditIsJudgedOnceAndInOrder() {
        val a = edit("aaaaaa1", CtlCore.Op.STUDY_GOAL, at = now - 2000)
        val b = edit("aaaaaa2", CtlCore.Op.STUDY_GOAL, at = now - 3000)
        val out = CtlCore.judge(listOf(a, b, a), setOf("zzzzzz9"), perms(Area.STUDY to Level.DIRECT), now, check = noCheck)
        assertEquals(listOf("aaaaaa2", "aaaaaa1"), out.map { it.edit.id })
        // Resent in the next state (offline retry): nothing new.
        assertTrue(CtlCore.judge(listOf(a, b), setOf("aaaaaa1", "aaaaaa2"), perms(Area.STUDY to Level.DIRECT), now, check = noCheck).isEmpty())
    }

    @Test fun revokeRefusesWaitingChangesInThatAreaOnly() {
        val p = listOf(
            PendingCtl("L", edit("aaaaaa1", CtlCore.Op.NIGHT_PLAN), now),
            PendingCtl("L", edit("aaaaaa2", CtlCore.Op.STUDY_GOAL), now),
        )
        val (keep, acks) = CtlCore.revoke(p, Area.NIGHT, now)
        assertEquals(listOf("aaaaaa2"), keep.map { it.edit.id })
        assertEquals(CtlCore.St.REJ, acks.single().ack.st)
        assertEquals(CtlCore.Why.REVOKED, acks.single().ack.why)
        // Revoke all.
        assertEquals(2, CtlCore.revoke(p, null, now).second.size)
    }

    @Test fun waitingChangesExpire() {
        val p = listOf(PendingCtl("L", edit("aaaaaa1", CtlCore.Op.NIGHT_PLAN, at = now - 4 * 24 * hour), now))
        val (keep, acks) = CtlCore.expirePending(p, now)
        assertTrue(keep.isEmpty())
        assertEquals(CtlCore.Why.EXPIRED, acks.single().ack.why)
    }

    // ---------------- manager ----------------

    private fun sent(id: String, op: String, epoch: String = "ep01", at: Long = now - 60_000) = SentCtl(edit(id, op, at = at, epoch = epoch), "L", "x")

    @Test fun resolveFollowsAnswers() {
        val s = listOf(sent("aaaaaa1", CtlCore.Op.STUDY_GOAL), sent("aaaaaa2", CtlCore.Op.STUDY_GOAL))
        val wait = CtlCore.resolve(s, "L", listOf(CtlAck("aaaaaa1", now, CtlCore.St.WAIT)), perms(Area.STUDY to Level.ASK), now)
        assertTrue(wait[0].open)
        assertEquals(CtlCore.St.WAIT, wait[0].ack!!.st)
        assertEquals(CtlCore.State.WAITING, CtlCore.state(wait[0], now))
        val ok = CtlCore.resolve(wait, "L", listOf(CtlAck("aaaaaa1", now, CtlCore.St.OK, applies = "From tomorrow")), perms(Area.STUDY to Level.ASK), now)
        assertFalse(ok[0].open)
        assertEquals(CtlCore.State.APPLIED, CtlCore.state(ok[0], now))
        assertEquals(CtlCore.State.DELIVERING, CtlCore.state(ok[1], now))
        assertEquals(CtlCore.State.SENDING, CtlCore.state(ok[1], now - 120_000))
    }

    @Test fun resolveEndsEditsWhoseAccessIsGone() {
        val s = listOf(sent("aaaaaa1", CtlCore.Op.STUDY_GOAL))
        val gone = CtlCore.resolve(s, "L", emptyList(), perms(), now)
        assertEquals(CtlCore.Why.REVOKED, gone[0].gone)
        assertFalse(gone[0].open)
        // An older phone (no partner controls at all): only expiry ends it.
        assertTrue(CtlCore.resolve(s, "L", emptyList(), null, now)[0].open)
        assertEquals(CtlCore.Why.EXPIRED, CtlCore.resolve(listOf(sent("aaaaaa2", CtlCore.Op.STUDY_GOAL, at = now - 4 * 24 * hour)), "L", emptyList(), null, now)[0].gone)
    }

    @Test fun toSendOnlyOpenEditsForThisLink() {
        val s = listOf(
            sent("aaaaaa1", CtlCore.Op.STUDY_GOAL),
            sent("aaaaaa2", CtlCore.Op.STUDY_GOAL).copy(ack = CtlAck("aaaaaa2", now, CtlCore.St.OK)),
            sent("aaaaaa3", CtlCore.Op.STUDY_GOAL).copy(link = "OTHER"),
            sent("aaaaaa4", CtlCore.Op.STUDY_GOAL).copy(ack = CtlAck("aaaaaa4", now, CtlCore.St.WAIT)),
        )
        assertEquals(listOf("aaaaaa1", "aaaaaa4"), CtlCore.toSend(s, "L", now).map { it.id })
        assertTrue(CtlCore.toSend(s, null, now).isEmpty())
    }

    @Test fun acksToSendKeepsNewestPerEdit() {
        val acks = listOf(
            CtlAckRec("L", CtlAck("aaaaaa1", now - 1000, CtlCore.St.WAIT)),
            CtlAckRec("L", CtlAck("aaaaaa1", now - 10, CtlCore.St.OK)),
            CtlAckRec("L", CtlAck("aaaaaa2", now - 5 * 24 * hour, CtlCore.St.NO)),
            CtlAckRec("M", CtlAck("aaaaaa3", now, CtlCore.St.OK)),
        )
        val out = CtlCore.acksToSend(acks, "L", emptySet(), now)
        assertEquals(listOf(CtlCore.St.OK), out.map { it.st })
        // An old answer still goes while the manager keeps sending its edit.
        assertEquals(2, CtlCore.acksToSend(acks, "L", setOf("aaaaaa2"), now).size)
    }

    // ---------------- cutoffs ----------------

    @Test fun cutoffWindowAroundMidnight() {
        assertTrue(CutoffWindow.allowed(21 * 60))
        assertFalse(CutoffWindow.allowed(21 * 60 - 1))
        assertTrue(CutoffWindow.allowed(23 * 60 + 59))
        assertTrue(CutoffWindow.allowed(0))
        assertTrue(CutoffWindow.allowed(30))
        assertTrue(CutoffWindow.allowed(9 * 60))
        assertFalse(CutoffWindow.allowed(9 * 60 + 1))
        assertFalse(CutoffWindow.allowed(15 * 60))
        assertFalse(CutoffWindow.allowed(-1))
        assertFalse(CutoffWindow.allowed(24 * 60))
    }

    @Test fun planKeepsSavedTimesButChecksNewOnes() {
        // A week saved at 8:30 pm before the rule stays; changing another week is allowed.
        val old = listOf(20 * 60 + 30, 0, 1410, 1380)
        assertTrue(CutoffWindow.planOk(old, listOf(20 * 60 + 30, 30, 1410, 1380)))
        // Setting a new 8:30 pm is refused.
        assertFalse(CutoffWindow.planOk(old, listOf(20 * 60 + 30, 20 * 60 + 30, 1410, 1380)))
        assertFalse(CutoffWindow.planOk(old, emptyList()))
    }

    @Test fun wordsSayWhatAndWhen() {
        val today = LocalDate.parse("2026-12-19")
        val d = CtlData(morning = "2026-12-20", min = 60)
        fun once(day: String, kind: String) = CtlCore.what(CtlCore.Op.EXC_ONCE, CtlData(day = day, routine = "workout", kind = kind, min = 18 * 60), today) { LocalDateTime.MIN }
        assertEquals("Move today's workout to 6:00 pm", once(today.toString(), CtlCore.Once.MOVE))
        assertEquals("Skip the workout on " + CtlCore.dayShort(today.plusDays(5)), once(today.plusDays(5).toString(), CtlCore.Once.SKIP))
        assertEquals("Exam night, tonight: study until 1:00 am", CtlCore.what(CtlCore.Op.EXC_EXAM, d, today) { LocalDateTime.ofEpochSecond(it / 1000, 0, ZoneOffset.UTC) })
        assertEquals("Tonight only; ends Sun 20 Dec in the morning", CtlCore.applies(CtlCore.Op.EXC_EXAM, d, today, today.atTime(18, 0)))
        assertEquals("Today only; ends at 5:00 am", CtlCore.applies(CtlCore.Op.EXC_OUT, CtlData(day = "2026-12-19"), today, today.atTime(18, 0)))
        assertNull(Area.of("nope"))
        assertEquals(Level.OFF, Level.of("nope"))
    }

    // ---------------- sending twice (0.6.1) ----------------

    private fun sentOf(id: String, op: String, d: CtlData, at: Long, ack: String? = null) =
        SentCtl(edit(id, op, at, d = d), "L", "x", ack = ack?.let { CtlAck(id, at, it) })

    @Test fun aSecondTapFindsTheUnansweredCopy() {
        val d = CtlData(pkg = "a.b", minutes = 15)
        val op = CtlCore.Op.EXC_EXTRA
        assertNull(CtlCore.sameOpen(emptyList(), op, d, now))
        val one = sentOf("aaaaaa1", op, d, now - 1000)
        assertEquals(one, CtlCore.sameOpen(listOf(one), op, d, now))
        assertEquals("aaaaaa1", CtlCore.sameOpen(listOf(sentOf("aaaaaa1", op, d, now - 1000, CtlCore.St.WAIT)), op, d, now)?.edit?.id)
        // Answered, another amount, or another app: a change of its own.
        assertNull(CtlCore.sameOpen(listOf(sentOf("aaaaaa1", op, d, now - 1000, CtlCore.St.OK)), op, d, now))
        assertNull(CtlCore.sameOpen(listOf(one), op, d.copy(minutes = 30), now))
        assertNull(CtlCore.sameOpen(listOf(one), op, d.copy(pkg = "c.d"), now))
    }

    @Test fun goingBackToAnEarlierChoiceIsSentAgain() {
        val op = CtlCore.Op.STUDY_GOAL
        val a = CtlData(minutes = 60)
        val list = listOf(sentOf("aaaaaa1", op, a, now - 3000), sentOf("aaaaaa2", op, CtlData(minutes = 90), now - 2000))
        assertNull(CtlCore.sameOpen(list, op, a, now))
        // On, then off: on again is a new change.
        val m = CtlData(morning = "2026-12-20")
        val night = listOf(sentOf("aaaaaa1", CtlCore.Op.NIGHT_ON, m, now - 3000), sentOf("aaaaaa2", CtlCore.Op.NIGHT_OFF, m, now - 2000))
        assertNull(CtlCore.sameOpen(night, CtlCore.Op.NIGHT_ON, m, now))
        // Too old to be applied: sending it again is right.
        assertNull(CtlCore.sameOpen(listOf(sentOf("aaaaaa1", CtlCore.Op.NIGHT_ON, m, now - 4 * hour)), CtlCore.Op.NIGHT_ON, m, now))
    }

    @Test fun anOpenAppIsPickedToBeLocked() {
        assertEquals("HARD", CtlCore.startMode("OFF"))
        assertEquals("HARD", CtlCore.startMode(""))
        assertEquals("SOFT", CtlCore.startMode("SOFT"))
    }

    @Test fun aGoneThingIsNamed() {
        assertEquals("that alarm no longer exists", CtlCore.reason(CtlCore.Why.STALE, Area.ALARMS.key))
        assertEquals("its day had already passed", CtlCore.ownerReason(CtlCore.Why.STALE, Area.EXCEPTIONS.key))
        assertEquals("it was for another night", CtlCore.reason(CtlCore.Why.STALE, Area.NIGHT.key))
    }

    // ---------------- "Allow app locks" above every route to an app rule ----------------

    private fun rule(op: String, at: Long = 1000, pkg: String = "com.a.app") = CtlEdit(
        "edit1234", CtlCore.areaOf(op)!!.key, CtlCore.DEFAULT_EPOCH, at, op,
        when (op) {
            CtlCore.Op.NIGHT_APPS -> CtlData(apps = listOf(AppMode(pkg, "OFF")))
            CtlCore.Op.WINDOW_PUT -> CtlData(window = LockWindow("w1", listOf(AppMode(pkg)), listOf(1), 60, 120))
            CtlCore.Op.WINDOW_DEL -> CtlData(id = "w1")
            else -> CtlData(pkg = pkg)
        },
    )

    @Test fun appLocksOffRefusesEveryWayToChangeAnAppRule() {
        val on = AppLockConsent("L", "P", "g1", all = true, at = 500)
        for (op in CtlCore.APP_RULES) {
            assertEquals(op, CtlCore.Why.NO_ACCESS, CtlCore.appRulesWhy(rule(op), null))
            assertNull(op, CtlCore.appRulesWhy(rule(op), on))
            // Queued before they were off and on again.
            assertEquals(op, CtlCore.Why.REVOKED, CtlCore.appRulesWhy(rule(op, at = 499), on))
            // Asked first and approved after they were turned off.
            val perms = CtlCore.perms(emptyList())
            assertEquals(CtlCore.Action.REFUSE, CtlCore.approve(rule(op), perms, 2000) { CtlCore.appRulesWhy(it, null) }.action)
            assertEquals(CtlCore.Action.APPLY, CtlCore.approve(rule(op), perms, 2000) { CtlCore.appRulesWhy(it, on) }.action)
        }
        assertNull("other changes don't ask it", CtlCore.appRulesWhy(CtlEdit("edit1234", Area.NIGHT.key, "link", 1000, CtlCore.Op.NIGHT_PLAN), null))
    }

    @Test fun selectedAppsOnlyMeansThoseApps() {
        val some = AppLockConsent("L", "P", "g1", apps = mapOf("com.a.app" to "A"))
        for (op in CtlCore.APP_RULES) {
            assertNull(op, CtlCore.appRulesWhy(rule(op), some, old = listOf("com.a.app")))
            assertEquals(op, CtlCore.Why.NO_ACCESS, CtlCore.appRulesWhy(rule(op, pkg = "com.b.app"), some, old = listOf("com.b.app")))
        }
    }

    @Test fun anAreaThatIsOffIsSentAsOff() {
        val list = CtlCore.setLevel(emptyList(), Area.UNLOCK, Level.OFF, "aaaa1111", 5)
        val rows = CtlCore.rows(list, appRules = false)
        assertEquals(Area.entries.map { it.key }, rows.map { it.area })
        val read = CtlCore.perms(rows)
        assertEquals(setOf(Area.UNLOCK, Area.LIMITS), Area.entries.filter { CtlCore.level(read, it) == Level.OFF }.toSet())
        assertEquals("allowed again with app locks on", CtlCore.perms(list), CtlCore.perms(CtlCore.rows(list, appRules = true)))
    }

    // ---------------- the owner's own newer change ----------------

    @Test fun aLateChangeNeverReplacesMyNewerOne() {
        val plan = CtlEdit("edit1234", Area.NIGHT.key, "link", 1000, CtlCore.Op.NIGHT_PLAN, CtlData(ramp = listOf(30)))
        val own = CtlCore.noteOwn(emptyMap(), CtlCore.Own.NIGHT_PLAN, 1500)
        assertEquals(CtlCore.Why.OLDER, CtlCore.olderWhy(plan, own))
        assertNull(CtlCore.olderWhy(plan.copy(at = 1600), own))
        assertNull("something else was changed", CtlCore.olderWhy(plan, mapOf(CtlCore.Own.NIGHT_END to 1500L)))
        assertEquals(CtlCore.Why.OLDER, CtlCore.olderWhy(rule(CtlCore.Op.LIMIT_DEL), mapOf(CtlCore.Own.limit("com.a.app") to 1500L)))
        assertEquals("kept only as long as a change may be late", mapOf("b" to 9 * CtlCore.MAX_AGE_MS), CtlCore.noteOwn(mapOf("a" to 1L), "b", 9 * CtlCore.MAX_AGE_MS))
        // Every change that replaces a saved setting has a name.
        val once = setOf(CtlCore.Op.NIGHT_TONIGHT, CtlCore.Op.NIGHT_ON, CtlCore.Op.NIGHT_OFF, CtlCore.Op.WORKOUT_ONCE, CtlCore.Op.STUDY_PAUSE, CtlCore.Op.EXC_EXAM, CtlCore.Op.EXC_OUT, CtlCore.Op.EXC_ONCE, CtlCore.Op.EXC_EXTRA, CtlCore.Op.UNLOCK)
        val alarm = UserAlarm("a1", 60)
        for (op in CtlCore.Op.AREA.keys - once) assertTrue(op, CtlCore.touches(op, CtlData(apps = listOf(AppMode("x.y")), alarm = alarm, window = LockWindow("w", emptyList(), listOf(1), 1, 2))).isNotEmpty())
    }
}
