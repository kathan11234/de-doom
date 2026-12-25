package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Partner app locks on this phone (rules in LockShareCore.kt). As the owner: the grant sent to the partner,
 * and applying the partner's edits (Activity lists each one). As the manager: the edits sent to the partner,
 * Pending until their phone answers. Nothing here is backed up ([BackupCore] keeps no partner keys).
 */
object PartnerLocks {
    /** Bumped when an edit is sent or answered, so open screens redraw. */
    val version = mutableIntStateOf(0)

    private const val K_REV = "lock_rev"
    private const val K_ACKS = "lock_acks"
    private const val K_SENT = "lock_sent"
    private val revSer = MapSerializer(String.serializer(), Int.serializer())
    private val main = Handler(Looper.getMainLooper())

    private fun bump() = main.post { version.intValue++ }

    // ---------------- owner: this phone's rules ----------------

    /** The owner's own changes to [pkg]'s rule (never the partner's): see [LockShareCore.Why.CHANGED]. */
    fun ownRev(c: Context, pkg: String): Int = revs(c)[pkg] ?: 0

    private fun revs(c: Context): Map<String, Int> = Db.getObj(c, K_REV, revSer).orEmpty()

    /** Called by [Store.setAppMode] when the owner changes an app's rule themself. */
    fun ownChange(c: Context, pkg: String) {
        Controls.ownChange(c, CtlCore.Own.app(pkg))
        val m = revs(c).toMutableMap()
        m[pkg] = (m[pkg] ?: 0) + 1
        Db.setObj(c, K_REV, revSer, m)
        // The partner's list shows each app's rule: send it soon.
        if (grantId(c) != null) Sync.changed(c)
    }

    /** The grant in force for the current link, or null: app locks are off. */
    fun grantId(c: Context): String? = AppLockShare.active(c)?.id

    private fun launchable(c: Context, pkg: String): Boolean =
        pkg != c.packageName && runCatching { c.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

    /** Allowed right now: one of the selected apps, or (All apps) any app on this phone that can be opened. */
    fun inScope(c: Context, consent: AppLockConsent, pkg: String): Boolean =
        if (consent.all) launchable(c, pkg) else pkg in consent.apps

    @Volatile private var launcherCache: Pair<Long, List<String>>? = null

    /** An app was installed, updated or removed ([InstalledApps]). */
    fun appsChanged() { launcherCache = null }

    /** Apps with a launcher icon, except de-doom (kept 10 minutes: this runs with every state sent). */
    private fun launcherApps(c: Context): List<String> {
        val now = android.os.SystemClock.elapsedRealtime()
        launcherCache?.takeIf { now - it.first < 10 * 60_000L }?.let { return it.second }
        val list = runCatching {
            c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != c.packageName }
        }.getOrDefault(emptyList())
        launcherCache = now to list
        return list
    }

    /** What goes in [Wire.locks]: null unless app locks are allowed for this link. */
    fun grant(c: Context): LockGrant? {
        val consent = AppLockShare.active(c) ?: return null
        val pkgs = if (consent.all) launcherApps(c) else consent.apps.keys.toList()
        val labels = consent.apps
        val revs = revs(c)
        val apps = pkgs.map { p ->
            LockApp(p, labels[p] ?: Limits.appLabel(c, p), Locks.chosenMode(c, p).name, revs[p] ?: 0, fixed = Locks.never(c, p))
        }
        return LockShareCore.grant(consent.id, consent.all, apps, size = { JsonCfg.encodeToString(LockGrant.serializer(), it).length })
    }

    private fun acks(c: Context) = Db.getList(c, K_ACKS, LockAckRec.serializer())

    /** What goes in [Wire.lockAcks]: answers for this link, recent ones and any the partner still waits for. */
    fun acksToSend(c: Context): List<LockAck> {
        val open = Sync.partner(c)?.lockEdits?.map { it.id }?.toSet().orEmpty()
        return LockShareCore.acksToSend(acks(c), AppShare.linkId(c), open, Clock.ms(), size = { JsonCfg.encodeToString(LockAck.serializer(), it).length })
    }

    /**
     * The partner's edits to this phone's app locks, from their newest state [w] (only this link's). Applied
     * without asking, each listed in Activity; refused ones are answered too. Main thread.
     */
    private fun applyEdits(c: Context, w: Wire): Boolean {
        val link = AppShare.linkId(c) ?: return false
        if (w.lockEdits.isEmpty()) return false
        val records = acks(c)
        val done = records.filter { it.link == link }.map { it.ack.id }.toSet()
        val consent = AppLockShare.active(c)
        val owner = LockShareCore.Owner(
            grant = consent?.id,
            shared = { p -> consent != null && inScope(c, consent, p) },
            fixed = { p -> Locks.never(c, p) },
            rev = { p -> ownRev(c, p) },
        )
        val results = LockShareCore.judge(w.lockEdits, done, owner, Clock.ms())
        if (results.isEmpty()) return false
        val who = Roles.PARTNER
        var changed = 0
        for (r in results) {
            for ((pkg, mode) in r.set) {
                if (Locks.chosenMode(c, pkg) != mode) changed++
                Store.setAppMode(c, pkg, mode, own = false)
            }
            Store.log(c, if (r.ack.applied.isEmpty()) "PARTNER_LOCKS_NO" else "PARTNER_LOCKS", LockShareCore.activityLine(who, r.ack) { Limits.appLabel(c, it) })
        }
        Db.setList(c, K_ACKS, LockAckRec.serializer(), LockShareCore.keepAcks(records, results.map { LockAckRec(link, it.ack) }, Clock.ms()))
        val applied = results.filter { it.ack.applied.isNotEmpty() }
        if (applied.isNotEmpty()) {
            val n = applied.sumOf { it.ack.applied.size }
            val rules = applied.map { LockShareCore.title(it.ack.mode) }.distinct()
            Notif.partner(
                c, "🔒 App locks changed",
                if (rules.size == 1) "$who set $n app${if (n == 1) "" else "s"} to ${rules[0]}. See Activity."
                else "$who changed the rules of $n apps. See Activity.",
                to = LiveNow.Go.ACTIVITY,
            )
        }
        if (changed > 0) appRulesVersion.intValue++
        return true
    }

    // ---------------- manager: edits to the partner's app locks ----------------

    fun sent(c: Context): List<SentLockEdit> = Db.getList(c, K_SENT, SentLockEdit.serializer())

    /** This link's edits, newest first. */
    fun sentHere(c: Context): List<SentLockEdit> {
        val link = AppShare.linkId(c) ?: return emptyList()
        return sent(c).filter { it.link == link }.sortedByDescending { it.edit.at }
    }

    /** What goes in [Wire.lockEdits]. */
    fun toSend(c: Context): List<LockEdit> =
        LockShareCore.toSend(sent(c), AppShare.linkId(c), Clock.ms(), size = { JsonCfg.encodeToString(LockEdit.serializer(), it).length })

    /**
     * Sends [pkgs] (from the partner's [grant]) with [mode]: kept here and sent with every state until their
     * phone answers. Null when none of them may be changed.
     */
    fun send(c: Context, grant: LockGrant, pkgs: List<String>, mode: LockMode): SentLockEdit? {
        val link = AppShare.linkId(c) ?: return null
        val e = LockShareCore.edit(Db.newId(12), grant, pkgs, mode, Clock.ms()) ?: return null
        val labels = grant.apps.filter { a -> e.apps.any { it.pkg == a.pkg } }.associate { it.pkg to it.label }
        val s = SentLockEdit(e, link, labels)
        Db.update(c, K_SENT, SentLockEdit.serializer()) { (it + s).takeLast(60) }
        bump()
        Sync.changed(c)
        return s
    }

    /** The partner's newest state [w] arrived (this link's part only): answer their edits, take their answers. */
    fun onPartner(c: Context, w: Wire) {
        var dirty = applyEdits(c, w)
        val link = AppShare.linkId(c)
        val before = sent(c)
        if (before.any { it.open }) {
            val after = LockShareCore.resolve(before, link, w.lockAcks, w.locks?.id, Clock.ms())
            if (after != before) {
                Db.setList(c, K_SENT, SentLockEdit.serializer(), after)
                dirty = true
            }
        }
        if (dirty) {
            bump()
            // Answers and ended edits go out (or stop going out) with the next state.
            Sync.changed(c)
        }
    }

    /** Unlink: edits and answers belonged to that link. Rules already set stay as they are. */
    fun forget(c: Context) {
        Db.setList(c, K_SENT, SentLockEdit.serializer(), emptyList())
        Db.setList(c, K_ACKS, LockAckRec.serializer(), emptyList())
        bump()
    }
}
