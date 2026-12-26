package com.dedoom.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import java.time.LocalDate

/*
 * The Partner page's four sections (Dec 2026): Manage their phone ([PartnerControlsPage]), Requests, their
 * activity (read only) and Partner link. They only gather rows: every action is the same page, sheet and rule it
 * was before, so its state is the same wherever it is opened from.
 */

/** "Meera" in "Manage Meera's phone", "partner" while no name is known. */
@Composable
internal fun ownerName(): String {
    Sync.version.intValue
    return PartnerDash.owner(Sync.partnerName(LocalContext.current), Roles.PARTNER)
}

/** A page's title: whose phone or day it is about, by name. */
@Composable
internal fun titleOf(p: Page): String = when (p) {
    Page.CONTROLS -> "Manage ${ownerName()}'s phone"
    Page.PARTNER_RECORD -> "${ownerName().replaceFirstChar { it.uppercase() }}'s activity"
    else -> p.title
}

/** What waits for my answer: requests, changes to my phone, emergency unlocks to judge, appeals and penalties to pick. */
internal fun answers(c: Context): List<Need> = Needs.list(c, emptyList()).filter { it.review != null }

private fun on(b: Boolean) = if (b) "On" else "Off"
private fun apps(n: Int) = "$n app${if (n == 1) "" else "s"}"

/** For a page that needs the partner's update: null with the reason shown when there is none. */
@Composable
internal fun ColumnScope.linkedWire(): Wire? {
    val c = LocalContext.current
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    if (w == null) CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", if (state == LinkState.WAITING) "Their phone hasn't connected yet." else "Link your partner first, on Partner.")
    return w
}

// ============================== Requests ==============================

@Composable
fun RequestsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    Needs.version.intValue
    rememberTicker(15_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val who = ownerName()
    val openRequest: (Request) -> Unit = { RequestNav.id.value = it.id; open(Page.REQUEST) }
    var asking by rememberSaveable { mutableStateOf<Ask?>(null) }
    var review by remember { mutableStateOf<Need.Review?>(null) }
    PageColumn(bottom) {
        SectionTitle("Needs your answer")
        val list = answers(c)
        HubCard {
            if (list.isEmpty()) TideNote("Nothing waiting for you")
            NeedRows(list) { review = it }
        }

        SectionTitle("New request")
        HubCard {
            if (state != LinkState.NONE) {
                HubRow(Glyph.SCHOOL, "Exam night", onClickLabel = "Ask for an exam night") { asking = Ask.EXAM }
                HubDivider()
                HubRow(Glyph.HOURGLASS, "More app time", onClickLabel = "Ask for more app time") { asking = Ask.MORE }
                HubDivider()
            }
            HubRow(Glyph.THERMO, "Sick day", onClickLabel = "Ask for a sick day") { asking = Ask.SICK }
        }

        HubCard {
            val mine = myRequests(c)
            val last = mine.firstOrNull()
            HubRow(
                Glyph.HISTORY, "Your requests",
                sub = last?.let { "${titleOf(it)} · ${RequestCore.state(it, Sync.deliveredUpTo(c), Rules.activityDay()).title}" } ?: "None in the last two weeks",
                onClickLabel = "Open your requests",
            ) { open(Page.MY_REQUESTS) }
            HubDivider()
            HubRow(Glyph.SCALE, "Penalties & appeals", onClickLabel = "Open penalties and appeals") { open(Page.PARTNER_PENALTIES) }
            if (w != null) {
                HubDivider()
                PartnerReport(w, changed, "On $who's phone, for things the app can't see")
            }
        }
    }
    review?.let { NeedSheet(it) { review = null; Needs.version.intValue++ } }
    AskSheets(asking, { asking = null }, openRequest)
}

/** What waits for my answer, each opening its own form. */
@Composable
private fun NeedRows(list: List<Need>, answer: (Need.Review) -> Unit) = list.forEachIndexed { i, n ->
    // By name here; the notifications' list says "Your partner".
    val name = Sync.partnerName(LocalContext.current)
    key(n.id) {
        if (i > 0) HubDivider()
        HubRow(n.icon, n.title.replace(Roles.PARTNER, name), sub = n.text.replace(Roles.PARTNER, name), onClickLabel = "Answer") { n.review?.let(answer) }
    }
}

/** My requests of the last two weeks, and what became of each. */
@Composable
fun MyRequestsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(15_000)
    PageColumn(bottom) {
        val mine = myRequests(c)
        if (mine.isEmpty()) CenterMessage(Glyph.HISTORY, "No requests", "What you ask for in Requests shows here for two weeks.")
        else HubCard {
            mine.forEachIndexed { i, r ->
                key(r.id) {
                    if (i > 0) HubDivider()
                    val st = RequestCore.state(r, Sync.deliveredUpTo(c), Rules.activityDay())
                    HubRow(glyphOf(r), titleOf(r), sub = detailOf(r), value = st.title, valueColor = stateColor(st), onClickLabel = "Open request") { RequestNav.id.value = r.id; open(Page.REQUEST) }
                }
            }
        }
    }
}

/** Penalties I pick, appeals I answer, the penalties that run on their phone, and the way to my own. */
@Composable
fun PenaltiesAppealsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Needs.version.intValue
    rememberTicker(15_000)
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var review by remember { mutableStateOf<Need.Review?>(null) }
    PageColumn(bottom) {
        val w = if (linkState(c) == LinkState.LINKED) Sync.partner(c) else null
        if (w != null) {
            val list = answers(c)
            val part = @Composable { title: String, kind: Need.Kind, none: String ->
                SectionTitle(title)
                HubCard { list.filter { it.review?.kind == kind }.let { if (it.isEmpty()) TideNote(none) else NeedRows(it) { r -> review = r } } }
            }
            part("Pick a penalty", Need.Kind.PICK, "Nothing to pick.")
            part("Review an appeal", Need.Kind.APPEAL, "No open appeals.")
            SectionTitle("Active penalties")
            PartnerPenalties(w) { v++ }
        }
        HubCard {
            HubRow(Glyph.SCALE, "My penalties and appeals", sub = "Broken rules, penalties and my emergency unlock", onClickLabel = "Open my rules, passes and penalties") { open(Page.ME) }
        }
    }
    review?.let { NeedSheet(it) { review = null; Needs.version.intValue++ } }
}

// ============================== Their activity (read only) ==============================

@Composable
fun PartnerRecordPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(30_000)
    PageColumn(bottom) {
        val w = linkedWire() ?: return@PageColumn
        HubCard {
            val n = w.appTime?.apps?.size ?: 0
            HubRow(
                Glyph.CHART, "Phone usage",
                sub = when {
                    w.hist != null || (w.appTime?.allSince ?: 0L) > 0 -> "Daily totals and time per app"
                    n > 0 -> "${apps(n)} shared"
                    else -> PartnerDash.NOT_SHARED
                },
                onClickLabel = "Open phone usage",
            ) { open(Page.PARTNER_APP_TIME) }
            HubDivider()
            HubRow(
                Glyph.UNLOCK, "Last unlock",
                sub = w.unlock.let { if (it == null) PartnerDash.NOT_SHARED else if (it.at <= 0) "None yet" else "${atText(it.at).replaceFirstChar { a -> a.uppercase() }} · ${ago(it.at)}" },
                onClickLabel = "Open last unlock",
            ) { open(Page.PARTNER_UNLOCKS) }
            HubDivider()
            HubRow(Glyph.MOON, "Night Lock history", sub = "Starts, ends, Quick Peeks and emergency unlocks", onClickLabel = "Open Night Lock history") { open(Page.PARTNER_NIGHTS) }
            HubDivider()
            HubRow(Glyph.CHECK, "Daily progress", sub = "Wake check, college, workout and study", onClickLabel = "Open daily progress") { open(Page.PARTNER_DAYS) }
            HubDivider()
            HubRow(Glyph.CALENDAR, "Shared routines", sub = if (w.sharing.isEmpty()) PartnerDash.NOT_SHARED else routineNames(w.sharing), onClickLabel = "Open shared routines") { open(Page.PARTNER_ROUTINES) }
            HubDivider()
            HubRow(Glyph.HISTORY, "Activity & logs", sub = "The last week, Lock Guard and last sync", onClickLabel = "Open activity and logs") { open(Page.PARTNER_ACTIVITY) }
            HubDivider()
            HubRow(Glyph.BARBELL, "Fitness tests & penalties", onClickLabel = "Open fitness tests and penalties") { open(Page.PARTNER_FITNESS) }
        }
        LastUpdate(Sync.partnerName(c))
    }
}

/** "Workout, Study": in the app's own order. */
private fun routineNames(keys: Collection<String>) = RoutineId.entries.filter { it.key in keys }.joinToString(", ") { it.title }

/** Only the newest unlock is ever sent, so there is no list here. */
@Composable
fun PartnerUnlocksPage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(15_000)
    val name = Sync.partnerName(c)
    PageColumn(bottom) {
        val w = linkedWire() ?: return@PageColumn
        val u = w.unlock
        when {
            u == null -> CenterMessage(Glyph.UNLOCK, PartnerDash.NOT_SHARED, "$name can turn on Share my phone unlocks on their own phone, under Partner › Partner link.")
            u.at <= 0 -> CenterMessage(Glyph.UNLOCK, "None yet", "No unlock has arrived since $name turned sharing on ${updatedAt(u.since)}.")
            else -> HubCard { TideInfoRow("Last unlock", Night.fmtDayTime(Night.fromMillis(u.at)), note = ago(u.at).replaceFirstChar { it.uppercase() }) }
        }
        if (u != null && !w.guardOn) TideNote("Lock Guard is off on $name's phone, so unlocks aren't noted now.", Pal.attention)
        LastUpdate(name)
        if (u != null) TideNote("Only the time of the newest unlock is shared, never which app was used. It can arrive a few minutes late.")
    }
}

/** Night Lock's part of what they already share under Activity: nothing more is sent for it. */
private val NIGHT_TYPES = setOf(
    "NIGHT_START", "WAKE_ON_TIME", "WAKE_LATE", "WAKE_MISSED", "WAKE_DONE", "QUICK_PASS", "UNLOCK", "UNLOCK_GIVEN",
    "NIGHT_TONIGHT", "NIGHT_PLAN", "PARTNER_NIGHT",
)

@Composable
fun PartnerNightsPage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    rememberTicker(30_000)
    val name = Sync.partnerName(c)
    PageColumn(bottom) {
        val w = linkedWire() ?: return@PageColumn
        val days = remember(w.logs) {
            w.logs.filter { it.type in NIGHT_TYPES }.map { Event(it.at, it.type, Sides.swap(it.type, it.detail)) }
                .sortedByDescending { it.at }.groupBy { EventKinds.dayOf(it, Night.fromMillis(it.at)) }
        }
        if (days.isEmpty()) CenterMessage(Glyph.MOON, "Nothing received yet", "Night Lock entries of the last week show here once $name's phone sends them.")
        days.forEach { (day, events) ->
            SectionTitle(dayText(day.toString()))
            HubCard { events.forEachIndexed { i, e -> TimelineRow(e, true, first = i == 0, last = i == events.lastIndex) } }
        }
        LastUpdate(name)
        TideNote("Night Lock ends with the wake check, or by itself at its latest end; an end by itself isn't logged. $name's phone sends the last week.")
    }
}

@Composable
fun PartnerDaysPage(bottom: Dp) {
    Sync.version.intValue
    rememberTicker(15_000)
    PageColumn(bottom) {
        val w = linkedWire() ?: return@PageColumn
        PartnerNow(w)
        PartnerRecentDays(w)
    }
}

@Composable
fun PartnerRoutinesPage(bottom: Dp, open: (Page) -> Unit) {
    val today = Rules.activityDay()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        DayChip(day, today) { picking = true }
        PartnerActivity(day, open)
    }
    if (picking) DatePickerSheet(day, today, onDone = { d -> dayEpoch = if (d == today) null else d.toEpochDay() }, onClose = { picking = false })
}

@Composable
fun PartnerFitnessPage(bottom: Dp) {
    Sync.version.intValue
    rememberTicker(15_000)
    PageColumn(bottom) {
        val w = linkedWire() ?: return@PageColumn
        if (w.fitness.isEmpty()) CenterMessage(Glyph.BARBELL, "No fitness test yet", null) else PartnerFitness(w)
        SectionTitle("Penalties")
        PartnerPenalties(w, null)
        val now = Clock.ms()
        fun end(p: ActivePenalty) = if (p.endedEarlyAt > 0) p.endedEarlyAt else p.until
        w.penalties.filter { it.accepted && end(it) in 1..now }.maxByOrNull(::end)?.let { p ->
            HubCard { TideInfoRow("Last penalty", p.option.label, note = (if (p.endedEarlyAt > 0) "Ended early " else "Completed ") + updatedAt(end(p))) }
        }
    }
}

// ============================== Partner link ==============================

@Composable
fun PartnerLinkPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    AppShare.version.intValue
    rememberTicker(15_000)
    val state = linkState(c)
    val linked = state == LinkState.LINKED
    val who = ownerName()
    val cap = who.replaceFirstChar { it.uppercase() }
    var asking by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        HubCard {
            HubRow(
                Glyph.LINK, if (state == LinkState.NONE) "Link partner" else "Link details",
                sub = when (state) {
                    LinkState.NONE -> "Not linked yet"
                    LinkState.WAITING -> "Waiting for partner"
                    LinkState.LINKED -> "Connected · Synced ${ago(Sync.lastSync(c))}"
                },
                onClickLabel = "Open link details",
            ) { open(Page.LINK) }
        }

        val sharing = Group(if (linked) "What I share with $who" else "What I share") {
            if (linked) {
                val share = AppShare.active(c)
                val uncounted = share != null && !AppUsage.hasAccess(c)
                HubRow(
                    Glyph.SYNC, "Share my app time",
                    sub = when {
                        share == null -> "Off"
                        uncounted -> "On, but nothing is counted"
                        share.all -> "On · All apps"
                        else -> "On · ${apps(share.apps.size)} picked earlier"
                    },
                    subColor = if (uncounted) waitingInk() else subInk(),
                    onClickLabel = "Open share my app time",
                ) { open(Page.SHARE_APP_TIME) }
                HubDivider()
                HubRow(Glyph.UNLOCK, "Share my phone unlocks", sub = on(UnlockShare.payload(c) != null), onClickLabel = "Open share my phone unlocks") { asking = true }
                HubDivider()
            }
            val routines = Schedule.shared(c)
            HubRow(Glyph.CALENDAR, "Share my routines", sub = if (routines.isEmpty()) "None" else routineNames(routines), onClickLabel = "Open Schedule to choose routines to share") { open(Page.SCHEDULE) }
            HubDivider()
            HubRow(Glyph.CHART, "My app usage", sub = if (AppUsage.hasAccess(c)) "Only on this phone" else "Only on this phone · Usage access off", onClickLabel = "View my app usage") { open(Page.MY_APP_USAGE) }
            if (linked) TideNote("Activity & logs of the last week are always shared with a linked partner. Privacy lists everything that is sent.")
        }
        val rules = Group("My rules and penalty list") {
            val streak = remember(Sync.version.intValue) { Rules.streak(c) }
            HubRow(Glyph.SHIELD_OK, "My rules", sub = "$streak-day streak", onClickLabel = "Open my rules, passes and penalties") { open(Page.ME) }
            HubDivider()
            val n = Penalties.options(c).size
            HubRow(Glyph.SCALE, "My penalty list", sub = "$n ${if (n == 1) "penalty" else "penalties"}", onClickLabel = "Open my penalty list") { open(Page.PENALTIES) }
        }
        SectionList(
            if (!linked) listOf(sharing, rules) else listOf(
                sharing,
                Group("$cap's access to my phone") {
                    val levels = Area.entries.map { Controls.levelNow(c, it) }
                    HubRow(
                        Glyph.KEY, "Permissions",
                        sub = listOf(Level.DIRECT, Level.ASK, Level.OFF).mapNotNull { l -> levels.count { it == l }.takeIf { it > 0 }?.let { "$it ${l.title}" } }.joinToString(" · "),
                        onClickLabel = "Open permissions",
                    ) { open(Page.CTL_PERMISSIONS) }
                    HubDivider()
                    val locks = AppLockShare.active(c)
                    HubRow(
                        Glyph.LOCK, "Allow app locks",
                        sub = when {
                            locks == null -> "Off"
                            locks.all -> "On · All apps"
                            else -> "On · ${apps(locks.apps.size)}"
                        },
                        onClickLabel = "Open allow app locks",
                    ) { open(Page.SHARE_APP_LOCKS) }
                },
                Group("My access to $who's phone") { TheirPermissions(open) },
                rules,
            ),
            bottom,
        )
    }
    if (asking) ShareUnlocksDialog { asking = false }
}

/** On and off are both confirmed, by the person whose phone it is. */
@Composable
private fun ShareUnlocksDialog(close: () -> Unit) {
    val c = LocalContext.current
    val name = Sync.partnerName(c)
    val on = remember { UnlockShare.payload(c) != null }
    GlassAlertDialog(
        onDismissRequest = close,
        title = { Text(if (on) "Stop sharing your phone unlocks?" else "Share your phone unlocks with ${mid(partnerWho(name))}?") },
        text = {
            Text(
                if (on) "$name stops seeing when you last unlocked this phone, as soon as their phone syncs."
                else "$name will see the time of your last phone unlock, from now on: only the newest one, never which app you used and nothing from before.\n\n" +
                    "Lock Guard must be on to note it. You can turn this off here, and it ends if you unlink.",
            )
        },
        confirmButton = {
            if (on) GlassTextButton(style = TideButtonStyle.DANGER, onClick = { UnlockShare.stop(c); close() }) { Text("Stop sharing") }
            else GlassTextButton(onClick = { UnlockShare.start(c); close() }) { Text("Share") }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = close) { Text("Cancel") } },
    )
}

// ============================== Changes I sent ==============================

/** Every change I sent to their phone on this link, by where it stands. */
@Composable
fun ChangesSentPage(bottom: Dp) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    PartnerLocks.version.intValue
    rememberTicker(15_000)
    val name = Sync.partnerName(c)
    PageColumn(bottom) {
        val upTo = Sync.deliveredUpTo(c)
        val groups = Controls.sentHere(c).groupBy {
            when (CtlCore.state(it, upTo)) {
                CtlCore.State.APPLIED -> "Applied"
                CtlCore.State.DECLINED -> "Declined"
                CtlCore.State.NOT_APPLIED -> "Failed"
                else -> "Pending"
            }
        }
        val locks = PartnerLocks.sentHere(c)
        if (groups.isEmpty() && locks.isEmpty()) CenterMessage(Glyph.HISTORY, "No changes sent", "What you change on ${mid(name)}'s phone shows here, with where it stands.")
        for (g in listOf("Pending", "Applied", "Declined", "Failed")) groups[g]?.let { l ->
            SectionTitle(g)
            HubCard {
                l.forEachIndexed { i, s ->
                    if (i > 0) HubDivider()
                    SentLine(s, name)
                }
            }
        }
        RecentChanges(locks, name, "App locks")
    }
}
