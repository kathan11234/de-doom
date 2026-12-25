package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockShareCoreTest {
    private val now = 1_800_000_000_000L
    private val h = 3600_000L
    private val W = LockShareCore.Why

    private fun owner(
        grant: String? = "grant1",
        shared: Set<String> = setOf("com.a.app", "com.b.app", "com.whatsapp"),
        fixed: Set<String> = setOf("com.whatsapp"),
        revs: Map<String, Int> = emptyMap(),
    ) = LockShareCore.Owner(grant, { it in shared }, { it in fixed }, { revs[it] ?: 0 })

    private fun edit(id: String = "edit000001", grant: String = "grant1", at: Long = now - h, mode: String = "HARD", vararg apps: Pair<String, Int>) =
        LockEdit(id, grant, at, mode, apps.map { LockTarget(it.first, it.second) })

    // ---------------- owner's phone: what is applied ----------------

    @Test fun appliesSharedAppsAndAnswers() {
        val r = LockShareCore.judge(listOf(edit(apps = arrayOf("com.a.app" to 0, "com.b.app" to 0))), emptySet(), owner(), now).single()
        assertEquals(listOf("com.a.app" to LockMode.HARD, "com.b.app" to LockMode.HARD), r.set)
        assertEquals(listOf("com.a.app", "com.b.app"), r.ack.applied)
        assertTrue(r.ack.skipped.isEmpty())
        assertEquals("", r.ack.rejected)
    }

    @Test fun appLocksOffRefusesEverything() {
        val r = LockShareCore.judge(listOf(edit(apps = arrayOf("com.a.app" to 0))), emptySet(), owner(grant = null), now).single()
        assertEquals(W.OFF, r.ack.rejected)
        assertTrue(r.set.isEmpty())
    }

    @Test fun editQueuedBeforeRevokeIsStaleEvenAfterReGrant() {
        // Sharing turned off and on again: a new grant id. The edit made under the old one never applies.
        val r = LockShareCore.judge(listOf(edit(grant = "grant1", apps = arrayOf("com.a.app" to 0))), emptySet(), owner(grant = "grant2"), now).single()
        assertEquals(W.STALE, r.ack.rejected)
        assertTrue(r.set.isEmpty())
    }

    @Test fun duplicatesAreNeverAppliedTwice() {
        val e = edit(apps = arrayOf("com.a.app" to 0))
        // Already answered in an earlier update.
        assertTrue(LockShareCore.judge(listOf(e), setOf(e.id), owner(), now).isEmpty())
        // Twice in one update.
        assertEquals(1, LockShareCore.judge(listOf(e, e.copy(mode = "OFF")), emptySet(), owner(), now).size)
    }

    @Test fun outOfScopeAppsAreSkippedWithoutSayingMore() {
        val r = LockShareCore.judge(listOf(edit(apps = arrayOf("com.a.app" to 0, "com.secret.app" to 0, "com.whatsapp" to 0))), emptySet(), owner(), now).single()
        assertEquals(listOf("com.a.app"), r.ack.applied)
        assertEquals(listOf(LockSkip("com.secret.app", W.NOT_SHARED), LockSkip("com.whatsapp", W.FIXED)), r.ack.skipped)
        assertEquals(listOf("com.a.app" to LockMode.HARD), r.set)
    }

    @Test fun removedFromSharingMeansNoAccess() {
        val r = LockShareCore.judge(listOf(edit(apps = arrayOf("com.b.app" to 0))), emptySet(), owner(shared = setOf("com.a.app")), now).single()
        assertTrue(r.set.isEmpty())
        assertEquals(listOf(LockSkip("com.b.app", W.NOT_SHARED)), r.ack.skipped)
    }

    @Test fun ownersLaterChangeWins() {
        // The manager saw rev 0; the owner has changed com.a.app since (rev 1).
        val r = LockShareCore.judge(listOf(edit(apps = arrayOf("com.a.app" to 0, "com.b.app" to 0))), emptySet(), owner(revs = mapOf("com.a.app" to 1)), now).single()
        assertEquals(listOf("com.b.app"), r.ack.applied)
        assertEquals(listOf(LockSkip("com.a.app", W.CHANGED)), r.ack.skipped)
    }

    @Test fun twoEditsFromThePartnerInARowBothApply() {
        // The partner's own applied edits don't change the rev, so a second edit before an update still applies.
        val rs = LockShareCore.judge(
            listOf(edit(id = "edit000002", at = now - 1000, mode = "OFF", apps = arrayOf("com.a.app" to 0)), edit(id = "edit000001", at = now - 2000, apps = arrayOf("com.a.app" to 0))),
            emptySet(), owner(), now,
        )
        // Oldest first: HARD then OFF, so the newest choice is the one left.
        assertEquals(listOf("edit000001", "edit000002"), rs.map { it.edit.id })
        assertEquals(LockMode.OFF, rs.last().set.single().second)
    }

    @Test fun tooOldOrUnreadableIsRefused() {
        assertEquals(W.EXPIRED, LockShareCore.judge(listOf(edit(at = now - LockShareCore.MAX_AGE_MS - 1, apps = arrayOf("com.a.app" to 0))), emptySet(), owner(), now).single().ack.rejected)
        assertEquals(W.INVALID, LockShareCore.judge(listOf(edit(mode = "MELT", apps = arrayOf("com.a.app" to 0))), emptySet(), owner(), now).single().ack.rejected)
        assertEquals(W.INVALID, LockShareCore.judge(listOf(edit(apps = arrayOf("com.a.app" to 0, "com.a.app" to 0))), emptySet(), owner(), now).single().ack.rejected)
        assertEquals(W.INVALID, LockShareCore.judge(listOf(edit(apps = arrayOf("not a package" to 0))), emptySet(), owner(), now).single().ack.rejected)
        assertEquals(W.INVALID, LockShareCore.judge(listOf(edit()), emptySet(), owner(), now).single().ack.rejected)
        val many = (1..LockShareCore.MAX_APPS_PER_EDIT + 1).map { "com.a$it.app" to 0 }.toTypedArray()
        assertEquals(W.INVALID, LockShareCore.judge(listOf(edit(apps = many)), emptySet(), owner(), now).single().ack.rejected)
        // A bad id can't even be answered: ignored.
        assertTrue(LockShareCore.judge(listOf(edit(id = "x", apps = arrayOf("com.a.app" to 0))), emptySet(), owner(), now).isEmpty())
    }

    // ---------------- manager's phone ----------------

    private val grant = LockGrant("grant1", listOf(LockApp("com.a.app", "A", "OFF", 3), LockApp("com.b.app", "B", "SOFT"), LockApp("com.whatsapp", "WhatsApp", fixed = true)))

    @Test fun editCarriesSeenRevsAndOnlyListedChangeableApps() {
        val e = LockShareCore.edit("edit000001", grant, listOf("com.a.app", "com.whatsapp", "com.other.app", "com.a.app"), LockMode.HARD, now)!!
        assertEquals(listOf(LockTarget("com.a.app", 3)), e.apps)
        assertEquals("grant1", e.grant)
        assertNull(LockShareCore.edit("edit000002", grant, listOf("com.whatsapp"), LockMode.HARD, now))
    }

    private fun sent(e: LockEdit, link: String = "L1") = SentLockEdit(e, link)

    @Test fun pendingUntilAnsweredThenNotSentAgain() {
        val e = edit(apps = arrayOf("com.a.app" to 3))
        val s = listOf(sent(e))
        assertEquals(LockShareCore.State.PENDING, LockShareCore.state(s[0]))
        assertEquals(listOf(e), LockShareCore.toSend(s, "L1", now, { 10 }))
        // Another link's edits never go out.
        assertTrue(LockShareCore.toSend(s, "L2", now, { 10 }).isEmpty())
        val ack = LockAck(e.id, now, "HARD", listOf("com.a.app"))
        val after = LockShareCore.resolve(s, "L1", listOf(ack), "grant1", now)
        assertEquals(LockShareCore.State.APPLIED, LockShareCore.state(after[0]))
        assertTrue(LockShareCore.toSend(after, "L1", now, { 10 }).isEmpty())
    }

    @Test fun partlyAndNotApplied() {
        val e = edit(apps = arrayOf("com.a.app" to 3, "com.b.app" to 0))
        val partly = LockShareCore.resolve(listOf(sent(e)), "L1", listOf(LockAck(e.id, now, "HARD", listOf("com.a.app"), listOf(LockSkip("com.b.app", W.CHANGED)))), "grant1", now)
        assertEquals(LockShareCore.State.PARTLY, LockShareCore.state(partly[0]))
        val none = LockShareCore.resolve(listOf(sent(e)), "L1", listOf(LockAck(e.id, now, "HARD", rejected = W.OFF)), null, now)
        assertEquals(LockShareCore.State.NOT_APPLIED, LockShareCore.state(none[0]))
    }

    @Test fun grantGoneEndsPendingEdits() {
        val e = edit(apps = arrayOf("com.a.app" to 3))
        // Turned off, or off and on again (new grant): it can never apply, so it stops going out.
        for (g in listOf(null, "grant2")) {
            val after = LockShareCore.resolve(listOf(sent(e)), "L1", emptyList(), g, now)
            assertEquals(W.OFF, after[0].gone)
            assertEquals(LockShareCore.State.NOT_APPLIED, LockShareCore.state(after[0]))
            assertTrue(LockShareCore.toSend(after, "L1", now, { 10 }).isEmpty())
        }
        // Same grant, no answer yet: still pending.
        assertEquals(LockShareCore.State.PENDING, LockShareCore.state(LockShareCore.resolve(listOf(sent(e)), "L1", emptyList(), "grant1", now)[0]))
    }

    @Test fun offlineEditsWaitAndExpire() {
        val old = edit(at = now - LockShareCore.MAX_AGE_MS - 1, apps = arrayOf("com.a.app" to 3))
        assertTrue(LockShareCore.toSend(listOf(sent(old)), "L1", now, { 10 }).isEmpty())
        assertEquals(W.EXPIRED, LockShareCore.resolve(listOf(sent(old)), "L1", emptyList(), "grant1", now)[0].gone)
        // Oldest first, within the byte limit; the rest wait for a later state.
        val a = edit(id = "edit00000a", at = now - 3 * h, apps = arrayOf("com.a.app" to 3))
        val b = edit(id = "edit00000b", at = now - 2 * h, apps = arrayOf("com.a.app" to 3))
        assertEquals(listOf(a), LockShareCore.toSend(listOf(sent(b), sent(a)), "L1", now, { 10 }, maxBytes = 15))
    }

    // ---------------- owner's answers ----------------

    @Test fun answersSentWhileRecentOrStillAskedFor() {
        val recent = LockAckRec("L1", LockAck("edit00000r", now - h))
        val old = LockAckRec("L1", LockAck("edit00000o", now - 10 * 24 * h))
        val other = LockAckRec("L0", LockAck("edit00000x", now - h))
        val all = listOf(recent, old, other)
        assertEquals(listOf("edit00000r"), LockShareCore.acksToSend(all, "L1", emptySet(), now, { 10 }).map { it.id })
        assertEquals(listOf("edit00000o", "edit00000r"), LockShareCore.acksToSend(all, "L1", setOf("edit00000o"), now, { 10 }).map { it.id })
        assertTrue(LockShareCore.acksToSend(all, null, emptySet(), now, { 10 }).isEmpty())
        val later = now + 31 * 24 * h
        val kept = LockShareCore.keepAcks(all, listOf(LockAckRec("L1", LockAck("edit00000n", later))), later)
        assertEquals(listOf("edit00000n"), kept.map { it.ack.id })
    }

    // ---------------- grant ----------------

    @Test fun allAppsGrantListsRuledAppsFirstAndCountsWhatDoesNotFit() {
        val apps = listOf(LockApp("com.z.app", "Zed"), LockApp("com.y.app", "Yak", "HARD"), LockApp("com.whatsapp", "WhatsApp", fixed = true), LockApp("com.a.app", "Ant"))
        val g = LockShareCore.grant("g", all = true, apps, size = { it.apps.size * 100 })
        assertEquals(listOf("com.y.app", "com.a.app", "com.z.app", "com.whatsapp"), g.apps.map { it.pkg })
        val small = LockShareCore.grant("g", all = true, apps, size = { it.apps.size * 100 }, maxBytes = 250)
        assertEquals(2, small.apps.size)
        assertEquals(2, small.more)
        // Selected apps keep their order.
        assertEquals(apps.map { it.pkg }, LockShareCore.grant("g", all = false, apps, size = { 0 }).apps.map { it.pkg })
    }

    // ---------------- consent ----------------

    @Test fun sharingAppTimeNeverAllowsLocks() {
        // A consent saved before app locks existed: no "locks" field.
        val old = JsonCfg.decodeFromString(AppShareConsent.serializer(), """{"link":"L1","to":"P","apps":[{"pkg":"com.a.app","label":"A","since":1}]}""")
        assertNull(AppLockCore.split(old).second)
        // Turning on every app shares time only: there is still nothing to split off.
        val all = AppShareCore.toAll(old, "L1", "P", 5)
        assertEquals(all to null, AppLockCore.split(all))
    }

    @Test fun aJointConsentSplitsIntoTwoWithTheSameAppsAndGrant() {
        val joint = AppShareConsent("L1", "P", listOf(SharedApp("com.a.app", "A", 1), SharedApp("com.b.app", "B", 2)), locks = "g1")
        val (time, locks) = AppLockCore.split(joint)
        assertEquals(joint.copy(locks = ""), time)
        assertEquals(AppLockConsent("L1", "P", "g1", apps = mapOf("com.a.app" to "A", "com.b.app" to "B")), locks)
        // Sharing every app's time afterwards leaves the lock scope at the two apps.
        assertEquals("", AppShareCore.toAll(time, "L1", "P", 9).locks)
        // All apps stays all apps.
        assertTrue(AppLockCore.split(AppShareConsent("L1", "P", emptyList(), allSince = 5, locks = "g")).second!!.all)
    }

    @Test fun lockConsentKeepsItsGrantAndBelongsToOneLink() {
        val c1 = AppLockCore.allow(null, "L1", "P", mapOf("com.a.app" to "A"), "g1")
        assertEquals("g1", AppLockCore.allow(c1, "L1", "P", null, "g2").id) // already allowed: waiting changes stay valid
        assertEquals("g3", AppLockCore.allow(c1, "L2", "Q", null, "g3").id) // another link never inherits a grant
        assertEquals("g4", AppLockCore.allow(null, "L1", "P", null, "g4").id) // off and on again: a new one
        assertEquals(c1, AppLockCore.active(c1, "L1"))
        assertNull(AppLockCore.active(c1, "L2"))
        assertNull(AppLockCore.active(c1, null))
        assertNull(AppLockCore.active(c1.copy(apps = emptyMap()), "L1"))
    }

    @Test fun activityLineSaysWhoAndWhat() {
        val label = { p: String -> mapOf("com.a.app" to "Instagram", "com.b.app" to "YouTube")[p] ?: p }
        assertEquals("Your partner set Instagram and YouTube to Locked at night",
            LockShareCore.activityLine("Your partner", LockAck("e", 0, "HARD", listOf("com.a.app", "com.b.app")), label))
        assertEquals("Your partner set Instagram to Always open. Not changed: YouTube (you changed it after they last saw it)",
            LockShareCore.activityLine("Your partner", LockAck("e", 0, "OFF", listOf("com.a.app"), listOf(LockSkip("com.b.app", W.CHANGED))), label))
        assertEquals("Your partner's change to Locked at night wasn't applied: app locks are off",
            LockShareCore.activityLine("Your partner", LockAck("e", 0, "HARD", rejected = W.OFF), label))
    }

    @Test fun oldWireWithoutLockFieldsStillReads() {
        val w = JsonCfg.decodeFromString(Wire.serializer(), """{"v":2,"from":{"id":"x","name":"P"},"ts":1}""")
        assertNull(w.locks)
        assertTrue(w.lockEdits.isEmpty() && w.lockAcks.isEmpty())
    }
}
