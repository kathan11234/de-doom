package com.dedoom.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Partner app locks. Plain Kotlin (no Android), unit-tested in LockShareCoreTest.
 *
 * "Share usage and allow app locks" is one opt-in on the phone that shares (the owner): the partner sees
 * daily app time for the shared apps, as with Share my app time, and may also set the Night Lock rule
 * (Always open, Quick Peek allowed, Locked at night) of those same apps. It is stored as [AppShareConsent.locks],
 * a grant id made new at every opt-in; usage-only consents (and every consent saved before this) have none,
 * so they never allow lock changes. Each phone opts in on its own, so it works one way or both ways.
 *
 * While allowed, the owner's state carries [LockGrant]: the shared apps and each one's own rule. The other
 * phone (the manager) picks apps and one rule and confirms once: that becomes a [LockEdit] in the manager's
 * state, sent again with every state until the owner's phone answers it with a [LockAck] (shown as Pending
 * until then). The owner's phone applies what [judge] accepts without asking, lists it in Activity, and
 * never applies the same edit twice.
 *
 * Refused: everything when app locks are off on the owner's phone ([Why.OFF]); an edit made under an earlier
 * grant, including one queued before the owner turned sharing off and on again ([Why.STALE]); one older than
 * [MAX_AGE_MS] ([Why.EXPIRED]); one that can't be read ([Why.INVALID]). Per app: an app not shared now
 * ([Why.NOT_SHARED]: removing an app from sharing removes access at once), an app on the never-locked list
 * ([Why.FIXED]), and an app whose rule the owner changed after the manager last saw it ([Why.CHANGED]: the
 * owner's own change wins). Only an app's own Night Lock rule changes: never Guard, emergency access,
 * "Lock all games", penalties, limits, sites or schedules. Rules already set stay when access ends; the owner
 * can change them as any other rule.
 */

/** One app the partner may set a Night Lock rule for, as the owner's phone sends it. */
@Serializable
data class LockApp(
    @SerialName("p") val pkg: String,
    @SerialName("l") val label: String = "",
    /** The app's own rule ([LockMode] name). */
    @SerialName("m") val mode: String = "OFF",
    /** How many times the owner changed this app's rule on their own phone ([LockShareCore.judge]). */
    @SerialName("r") val rev: Int = 0,
    /** On the never-locked list (calls, messages, maps, payments…): listed, never changed. */
    @SerialName("x") val fixed: Boolean = false,
)

/** In the owner's state while app locks are allowed. [id] changes at every opt-in. */
@Serializable
data class LockGrant(
    val id: String,
    val apps: List<LockApp> = emptyList(),
    /** All apps: every app on the owner's phone may be changed, not only [apps]. */
    val all: Boolean = false,
    /** All apps: apps left out of [apps] so the state stays small enough to send. */
    val more: Int = 0,
)

/** One app of an edit, with the owner's [LockApp.rev] the manager saw. */
@Serializable
data class LockTarget(@SerialName("p") val pkg: String, @SerialName("r") val rev: Int = 0)

/** A confirmed change, in the manager's state until answered. [at]: the manager's clock. */
@Serializable
data class LockEdit(val id: String, val grant: String, val at: Long, val mode: String, val apps: List<LockTarget>)

@Serializable
data class LockSkip(@SerialName("p") val pkg: String, @SerialName("w") val why: String)

/** The owner's phone's answer to one edit: what it applied, and why the rest wasn't. [at]: the owner's clock. */
@Serializable
data class LockAck(
    val id: String,
    val at: Long,
    val mode: String = "",
    val applied: List<String> = emptyList(),
    val skipped: List<LockSkip> = emptyList(),
    /** Set when the edit as a whole was refused ([LockShareCore.Why]). */
    val rejected: String = "",
)

/** An edit as the manager's phone keeps it: what was sent, the app names, and how it ended. */
@Serializable
data class SentLockEdit(
    val edit: LockEdit,
    /** The link it was made for ([AppShare.linkId]). */
    val link: String,
    val labels: Map<String, String> = emptyMap(),
    val ack: LockAck? = null,
    /** Ended without an answer ([LockShareCore.Why]): app locks turned off, or too old. */
    val gone: String = "",
    /** The partner's update in which the answer or the end was seen (manager's clock). */
    val doneAt: Long = 0,
) {
    val open get() = ack == null && gone.isEmpty()
}

/** The owner's record of one answered edit, for the link it came from. */
@Serializable
data class LockAckRec(val link: String, val ack: LockAck)

object LockShareCore {
    object Why {
        const val OFF = "off"
        const val STALE = "stale"
        const val EXPIRED = "expired"
        const val INVALID = "invalid"
        const val NOT_SHARED = "not_shared"
        const val FIXED = "fixed"
        const val CHANGED = "changed"
    }

    /** An edit not answered within this time is refused by the owner's phone and no longer sent. */
    const val MAX_AGE_MS = 14 * 24 * 3600_000L
    /** The owner's phone keeps its answers (so an edit is never applied twice) this long. */
    const val KEEP_ACKS_MS = 30 * 24 * 3600_000L
    /** Answers older than this are sent only while the manager's phone still sends their edit. */
    const val SEND_ACKS_MS = 3 * 24 * 3600_000L
    /** Apps in one edit. */
    const val MAX_APPS_PER_EDIT = 60
    /** Edits looked at per partner update; the rest wait for the next one. */
    const val MAX_EDITS_PER_UPDATE = 30
    /** Bytes (JSON) for the grant, the open edits and the answers in one state. */
    const val GRANT_BYTES = 8_000
    const val EDIT_BYTES = 6_000
    const val ACK_BYTES = 4_000

    private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    private val ID = Regex("[A-Za-z0-9]{6,40}")

    fun mode(s: String): LockMode? = LockMode.entries.firstOrNull { it.name == s }

    fun title(m: LockMode): String = when (m) {
        LockMode.OFF -> "Always open"
        LockMode.SOFT -> "Quick Peek allowed"
        LockMode.HARD -> "Locked at night"
    }

    fun title(mode: String): String = mode(mode)?.let { title(it) } ?: "Unknown rule"

    /** How the owner's phone stands, for [judge]. */
    class Owner(
        /** The grant in force now, or null: app locks off. */
        val grant: String?,
        /** Shared right now (and on this phone). */
        val shared: (String) -> Boolean,
        /** On the never-locked list. */
        val fixed: (String) -> Boolean,
        /** The owner's own changes to this app's rule ([LockApp.rev]). */
        val rev: (String) -> Int,
    )

    data class Result(val edit: LockEdit, val ack: LockAck, val set: List<Pair<String, LockMode>>)

    /**
     * The owner's phone's answer to [edits] (from the partner's newest state). [done]: ids already answered;
     * those, and repeats within [edits], are skipped without a new answer, so nothing is applied twice.
     * Edits go oldest first; within one, each app is judged on its own.
     */
    fun judge(edits: List<LockEdit>, done: Set<String>, owner: Owner, now: Long): List<Result> {
        val seen = HashSet(done)
        val out = ArrayList<Result>()
        for (e in edits.withIndex().sortedWith(compareBy({ it.value.at }, { it.index })).map { it.value }) {
            if (!ID.matches(e.id) || !seen.add(e.id)) continue
            if (out.size >= MAX_EDITS_PER_UPDATE) break
            val m = mode(e.mode)
            val pkgs = e.apps.map { it.pkg }
            fun refuse(why: String) = Result(e, LockAck(e.id, now, e.mode, rejected = why), emptyList())
            val r = when {
                owner.grant == null -> refuse(Why.OFF)
                m == null || e.apps.isEmpty() || e.apps.size > MAX_APPS_PER_EDIT || pkgs.any { !PKG.matches(it) || it.length > 200 } ||
                    pkgs.toSet().size != pkgs.size -> refuse(Why.INVALID)
                e.grant != owner.grant -> refuse(Why.STALE)
                now - e.at > MAX_AGE_MS -> refuse(Why.EXPIRED)
                else -> {
                    val applied = ArrayList<String>()
                    val skipped = ArrayList<LockSkip>()
                    for (t in e.apps) {
                        // Out of scope first: nothing about an unshared app (not even whether it is installed) is said.
                        val why = when {
                            !owner.shared(t.pkg) -> Why.NOT_SHARED
                            owner.fixed(t.pkg) -> Why.FIXED
                            owner.rev(t.pkg) != t.rev -> Why.CHANGED
                            else -> null
                        }
                        if (why == null) applied += t.pkg else skipped += LockSkip(t.pkg, why)
                    }
                    Result(e, LockAck(e.id, now, e.mode, applied, skipped), applied.map { it to m })
                }
            }
            out += r
        }
        return out
    }

    /** A new edit of [pkgs] to [mode] against [grant], made at [now] with [id]. Null when nothing may be sent. */
    fun edit(id: String, grant: LockGrant, pkgs: List<String>, mode: LockMode, now: Long): LockEdit? {
        val apps = grant.apps.associateBy { it.pkg }
        // Only apps the owner's phone listed: the manager never names any other app.
        val targets = pkgs.distinct().mapNotNull { p -> apps[p]?.takeIf { !it.fixed }?.let { LockTarget(p, it.rev) } }
        if (targets.isEmpty() || targets.size > MAX_APPS_PER_EDIT) return null
        return LockEdit(id, grant.id, now, mode.name, targets)
    }

    /**
     * The manager's open edits that still go out with each state: answered or ended ones don't, nor one older
     * than [MAX_AGE_MS], nor one for another link. Oldest first, within [maxBytes].
     */
    fun toSend(sent: List<SentLockEdit>, link: String?, now: Long, size: (LockEdit) -> Int, maxBytes: Int = EDIT_BYTES): List<LockEdit> {
        if (link == null) return emptyList()
        var used = 0
        val out = ArrayList<LockEdit>()
        for (s in sent.filter { it.open && it.link == link && now - it.edit.at <= MAX_AGE_MS }.sortedBy { it.edit.at }) {
            val n = size(s.edit)
            if (used + n > maxBytes) break
            used += n
            out += s.edit
        }
        return out
    }

    /**
     * The manager's edits after an update from the owner's phone: an answer ends an edit; an edit whose grant
     * the owner no longer has (app locks off, or turned off and on again) can never be applied, so it ends as
     * [Why.OFF]; one that was never answered in [MAX_AGE_MS] ends as [Why.EXPIRED].
     */
    fun resolve(sent: List<SentLockEdit>, link: String?, acks: List<LockAck>, grant: String?, now: Long): List<SentLockEdit> {
        val byId = acks.associateBy { it.id }
        return sent.map { s ->
            when {
                !s.open || s.link != link -> s
                byId[s.edit.id] != null -> s.copy(ack = byId[s.edit.id], doneAt = now)
                grant != s.edit.grant -> s.copy(gone = Why.OFF, doneAt = now)
                now - s.edit.at > MAX_AGE_MS -> s.copy(gone = Why.EXPIRED, doneAt = now)
                else -> s
            }
        }
    }

    /** The owner's answers that go out with each state: recent ones, and any whose edit the manager still sends. */
    fun acksToSend(acks: List<LockAckRec>, link: String?, partnerOpen: Set<String>, now: Long, size: (LockAck) -> Int, maxBytes: Int = ACK_BYTES): List<LockAck> {
        if (link == null) return emptyList()
        val pick = acks.filter { it.link == link && (now - it.ack.at <= SEND_ACKS_MS || it.ack.id in partnerOpen) }.map { it.ack }
        var used = 0
        val out = ArrayList<LockAck>()
        // Newest first: if the limit is reached, the oldest answers wait (their edits are probably answered already).
        for (a in pick.sortedByDescending { it.at }) {
            val n = size(a)
            if (used + n > maxBytes) break
            used += n
            out += a
        }
        return out.sortedBy { it.at }
    }

    /** The owner's records after adding [new]: within [KEEP_ACKS_MS], at most [max]. */
    fun keepAcks(acks: List<LockAckRec>, new: List<LockAckRec>, now: Long, max: Int = 400): List<LockAckRec> =
        (acks + new).filter { now - it.ack.at <= KEEP_ACKS_MS }.takeLast(max)

    /**
     * The grant as sent. Selected apps: the shared apps in their order. All apps: apps with a rule of their own
     * first, then by name; within [maxBytes], the rest counted in [LockGrant.more].
     */
    fun grant(id: String, all: Boolean, apps: List<LockApp>, size: (LockGrant) -> Int, maxBytes: Int = GRANT_BYTES): LockGrant {
        val list = apps.distinctBy { it.pkg }.let { l ->
            if (!all) l else l.sortedWith(compareBy<LockApp>({ it.fixed }, { it.mode == LockMode.OFF.name }, { it.label.lowercase() }, { it.pkg }))
        }
        var keep = list.size
        var g = LockGrant(id, list, all)
        while (keep > 0 && size(g) > maxBytes) {
            keep = minOf(keep - 1, keep * 9 / 10)
            g = LockGrant(id, list.take(keep), all, more = list.size - keep)
        }
        return g
    }

    /** Where one of the manager's edits stands. */
    enum class State(val title: String) { PENDING("Pending"), APPLIED("Applied"), PARTLY("Partly applied"), NOT_APPLIED("Not applied") }

    fun state(s: SentLockEdit): State {
        val a = s.ack ?: return if (s.gone.isEmpty()) State.PENDING else State.NOT_APPLIED
        return when {
            a.rejected.isNotEmpty() || a.applied.isEmpty() -> State.NOT_APPLIED
            a.skipped.isEmpty() -> State.APPLIED
            else -> State.PARTLY
        }
    }

    /** Why an app wasn't changed (or an edit refused), said to the manager. */
    fun reason(why: String): String = when (why) {
        Why.OFF -> "app locks are off on their phone"
        Why.STALE -> "made before they turned app locks off and on again"
        Why.EXPIRED -> "not delivered within 14 days"
        Why.INVALID -> "their phone couldn't read it"
        Why.NOT_SHARED -> "not shared"
        Why.FIXED -> "can't be locked"
        Why.CHANGED -> "they changed it themselves"
        else -> "not applied"
    }

    /** "Instagram", "Instagram and YouTube", "Instagram, YouTube and 2 more". */
    fun names(labels: List<String>, max: Int = 3): String = when {
        labels.isEmpty() -> ""
        labels.size == 1 -> labels[0]
        labels.size <= max -> labels.dropLast(1).joinToString(", ") + " and " + labels.last()
        else -> labels.take(max).joinToString(", ") + " and ${labels.size - max} more"
    }

    /**
     * The owner's Activity line for one answered edit (who: [who]): what was set, and what wasn't and why.
     * Empty when there is nothing to say (never for an edit that was looked at).
     */
    fun activityLine(who: String, a: LockAck, label: (String) -> String): String {
        val rule = title(a.mode)
        val skipped = a.skipped.groupBy { it.why }.entries.joinToString("; ") { (why, l) ->
            names(l.map { label(it.pkg) }) + " (" + ownerReason(why) + ")"
        }
        return when {
            a.rejected.isNotEmpty() -> "$who's change to $rule wasn't applied: ${ownerReason(a.rejected)}"
            a.applied.isEmpty() -> "$who's change to $rule wasn't applied: $skipped"
            skipped.isEmpty() -> "$who set ${names(a.applied.map(label), 4)} to $rule"
            else -> "$who set ${names(a.applied.map(label), 4)} to $rule. Not changed: $skipped"
        }
    }

    /** Why, said to the owner. */
    fun ownerReason(why: String): String = when (why) {
        Why.OFF -> "app locks are off"
        Why.STALE -> "made before you turned app locks off and on again"
        Why.EXPIRED -> "too old"
        Why.INVALID -> "couldn't be read"
        Why.NOT_SHARED -> "not shared"
        Why.FIXED -> "never locked"
        Why.CHANGED -> "you changed it after they last saw it"
        else -> "not applied"
    }
}
