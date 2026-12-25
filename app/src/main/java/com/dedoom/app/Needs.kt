package com.dedoom.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Something that waits for the user, at the top of the droplet's list (InboxPanel.kt). Home and the Partner hub
 * don't repeat it (Dec 2026); a page a need belongs to, like Settings, still shows its own state. It stays until it is dealt with.
 * [counts]: part of the red badge. A tap opens [page], or the sheet for [review].
 */
data class Need(
    val id: String,
    val title: String,
    val text: String,
    val icon: Glyph,
    val level: Level,
    val counts: Boolean = true,
    val page: Page? = null,
    val review: Review? = null,
) {
    /** How urgent, most first: rose, amber, green for a partner's review, none for what waits for the partner. */
    enum class Level { BAD, SOON, REVIEW, WAITING }
    enum class Kind { REQUEST, APPEAL, PICK, CHANGE }
    data class Review(val kind: Kind, val id: String)
}

/** Plain Kotlin, unit-tested in InboxCoreTest. */
object NeedsCore {
    fun sort(all: List<Need>): List<Need> = all.sortedBy { it.level }
    fun count(all: List<Need>): Int = all.count { it.counts }

    /** "missed workout 4 times, late for college", with a way out only when there is one ([appeal]). */
    fun broken(rules: List<String>, appeal: Boolean): String =
        rules.groupingBy { it }.eachCount().entries.joinToString(", ") { (r, n) -> if (n == 1) r else "$r $n times" }.replaceFirstChar { it.uppercase() } +
            "." + if (appeal) " You can appeal." else ""

    /** Under the list's heading. */
    fun line(needs: Int, unread: Int, empty: Boolean): String = when {
        needs > 0 && unread > 0 -> "$needs need${if (needs == 1) "s" else ""} you · $unread unread"
        needs > 0 -> "$needs need${if (needs == 1) "s" else ""} you"
        unread > 0 -> "$unread unread"
        empty -> "Nothing yet"
        else -> "All read"
    }
}

object Needs {
    /**
     * The keys of what waits for an answer now, as the notifications about them name it ([Notif.show]): a study
     * break that is over, a picked penalty (by its broken rule), and what the partner asks.
     */
    fun open(c: Context): Set<String> = buildSet {
        if (Study.pause(c) != null && !Study.onBreak(c)) add(STUDY)
        Penalties.waiting(c).forEach { add(penalty(it.breakId)) }
        if (!Link.paired(c)) return@buildSet
        val w = Sync.partner(c)
        Sync.requestsToJudge(c, w).forEach { add("r:${it.id}") }
        Controls.pending(c).forEach { add("c:${it.edit.id}") }
        Sync.appealsToJudge(c, w).forEach { add("a:${it.id}") }
        Sync.breaksToPick(c, w).forEach { add("b:${it.id}") }
    }

    const val STUDY = "study"
    fun penalty(breakId: String) = "p:$breakId"

    /** Bumped after an answer, so its row goes at once. */
    val version = mutableIntStateOf(0)

    fun list(c: Context, setup: List<SetupCheck>): List<Need> = NeedsCore.sort(buildList {
        val left = setup.filter { !it.done && !(it.optional && it.id == SetupId.CALLS) }
        if (left.isNotEmpty()) {
            val guardOff = left.any { it.id == SetupId.GUARD }
            val optional = left.all { it.optional }
            add(
                Need(
                    "setup",
                    if (guardOff) "Lock guard is off" else if (optional) "Optional setup left" else "Setup needs attention",
                    "${left.size} step${if (left.size == 1) "" else "s"} left: " + left.joinToString(", ") { it.short + if (it.optional) " (optional)" else "" },
                    Glyph.SHIELD, if (guardOff) Need.Level.BAD else Need.Level.SOON, counts = !optional, page = Page.SETUP,
                )
            )
        }
        if (Account.hasHeld(c)) add(
            Need("held", "Restored routines are off", "Alarms, cutoff and locks stay off until you turn them on.", Glyph.ALARM, Need.Level.SOON, page = Page.ACCOUNT)
        )
        BackupHealth.need(Account.health(c)) { Account.fmtWhen(it) }?.let { (title, text) ->
            add(Need("backup", title, text, Glyph.KEY, Need.Level.SOON, page = Page.ACCOUNT))
        }
        // A study break that is over: nothing goes on until it is resumed.
        Study.pause(c)?.takeIf { !Study.onBreak(c) }?.let { b ->
            add(Need("study", "Study is paused", "Your break is over. ${Night.fmtWait(b.left)} left, whenever you're ready.", Glyph.BOOK, Need.Level.SOON, page = Page.STUDY))
        }
        val waiting = Penalties.waiting(c)
        // As My rules lists them, so the row never opens a page without them. A refused emergency unlock with an empty list is over.
        val broken = Rules.recent(c).filter {
            it.status == BStatus.OPEN || it.status == BStatus.DENIED && !(EmergencyPenalty.isDenial(it.id) && Penalties.options(c).isEmpty())
        }
        if (waiting.isNotEmpty()) add(
            Need(
                "penalty", "Penalty picked from your list",
                waiting.joinToString(" + ") { it.option.label } + ". Accept it, or it starts by itself at ${Night.fmtTime(waiting.minOf { it.autoAt() })}.",
                Glyph.SCALE, Need.Level.BAD, page = Page.ME,
            )
        )
        if (broken.isNotEmpty()) add(
            // Not counted: each one was a notification, and it can stay open for days.
            Need(
                "broken", "${broken.size} rule${if (broken.size == 1) "" else "s"} broken",
                NeedsCore.broken(broken.map { RulesCore.headline(it).lowercase() }, appeal = broken.any { Rules.canAppeal(c, it) }),
                Glyph.SHIELD, Need.Level.BAD, counts = false, page = Page.ME,
            )
        )
        if (linkState(c) == LinkState.LINKED) {
            if (AppShare.active(c) != null && !AppUsage.hasAccess(c)) add(
                Need("usage", "Your app time isn't counted", "You share it, but Android's Usage access is off.", Glyph.CHART, Need.Level.SOON, page = Page.SHARE_APP_TIME)
            )
            val w = Sync.partner(c)
            Sync.requestsToJudge(c, w).forEach { r ->
                val used = r.kind == RKind.UNLOCK && r.instant
                add(
                    Need(
                        "r:${r.id}", if (used) "${Roles.PARTNER} used an emergency unlock" else "${Roles.PARTNER} asks: ${titleOf(r).lowercase()}",
                        if (used) "${r.minutes} min. Was it an emergency?" else detailOf(r),
                        glyphOf(r), Need.Level.REVIEW, review = Need.Review(Need.Kind.REQUEST, r.id),
                    )
                )
            }
            Controls.pending(c).forEach { p ->
                add(
                    Need(
                        "c:${p.edit.id}", "Approve a change to your phone?",
                        CtlCore.what(p.edit.op, p.edit.d, Rules.activityDay(), Night::fromMillis),
                        areaGlyph(Area.of(p.edit.area) ?: Area.EXCEPTIONS), Need.Level.REVIEW, review = Need.Review(Need.Kind.CHANGE, p.edit.id),
                    )
                )
            }
            Sync.appealsToJudge(c, w).forEach { b ->
                add(Need("a:${b.id}", "${Roles.PARTNER} appealed: ${RulesCore.headline(b).lowercase()}", "“${b.appeal}”", Glyph.SCALE, Need.Level.REVIEW, review = Need.Review(Need.Kind.APPEAL, b.id)))
            }
            val empty = w?.options.isNullOrEmpty()
            Sync.breaksToPick(c, w).filter { !(empty && EmergencyPenalty.isDenial(it.id)) }.forEach { b ->
                val n = EmergencyPenalty.limit(b.id, b.needed)
                add(
                    Need(
                        "b:${b.id}", if (empty) "A rule broken, no penalty to pick" else "Pick ${if (n == 1) "a penalty" else "$n penalties"}",
                        "${Roles.PARTNER}: ${RulesCore.headline(b).lowercase()}, ${dayLabel(b.day).lowercase()}." +
                            if (empty) " Their penalty list is empty." else if (b.repick > 0) " What you picked is no longer on their list." else "",
                        // With nothing to pick from, it isn't something you have to do.
                        Glyph.SCALE, Need.Level.REVIEW, counts = !empty, review = Need.Review(Need.Kind.PICK, b.id),
                    )
                )
            }
        }
        // My own, until the partner answers (the answer is a notification).
        myRequests(c).filter { it.status == RStatus.PENDING && !RequestCore.expired(it, Rules.activityDay()) }.forEach { r ->
            add(Need("m:${r.id}", "You asked: ${titleOf(r).lowercase()}", "Waiting for ${Roles.PARTNER_MID} · ${detailOf(r)}", glyphOf(r), Need.Level.WAITING, counts = false, page = Page.REQUEST))
        }
    })
}

/** [Needs.list], read again after a change, on coming back to the app, and every few seconds. */
@Composable
internal fun rememberNeeds(): List<Need> {
    val c = LocalContext.current
    val slow = rememberTicker(SLOW_TICK_MS)
    var back by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        back++
        onPauseOrDispose { }
    }
    val setup = remember(back) { setupChecks(c) }
    return remember(setup, slow, Needs.version.intValue, Sync.version.intValue, Controls.version.intValue, Account.version.intValue) { Needs.list(c, setup) }
}
