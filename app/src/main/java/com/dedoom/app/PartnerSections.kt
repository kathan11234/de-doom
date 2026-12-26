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
            if (list.isEmpty()) TideNote("Nothing is waiting for you.")
            list.forEachIndexed { i, n ->
                key(n.id) {
                    if (i > 0) HubDivider()
                    HubRow(n.icon, n.title, sub = n.text, onClickLabel = "Answer") { review = n.review }
                }
            }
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

        SectionTitle("Your requests")
        HubCard {
            val mine = myRequests(c)
            if (mine.isEmpty()) TideNote("None in the last two weeks.")
            mine.forEachIndexed { i, r ->
                key(r.id) {
                    if (i > 0) HubDivider()
                    val st = RequestCore.state(r, Sync.deliveredUpTo(c), Rules.activityDay())
                    HubRow(glyphOf(r), titleOf(r), sub = detailOf(r), value = st.title, valueColor = stateColor(st), onClickLabel = "Open request") { openRequest(r) }
                }
            }
        }

        SectionTitle("Penalties and appeals")
        if (w != null) PartnerPenalties(w, changed)
        HubCard {
            HubRow(Glyph.SCALE, "My penalties and appeals", sub = "Broken rules, penalties and my emergency unlock", onClickLabel = "Open my rules, passes and penalties") { open(Page.ME) }
        }

        if (w != null) PartnerReport(w, changed, "On $who's phone, for things the app can't see. They can appeal.")
    }
    review?.let { NeedSheet(it) { review = null; Needs.version.intValue++ } }
    AskSheets(asking, { asking = null }, openRequest)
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
            HubRow(Glyph.UNLOCK, "Phone unlocks", sub = if (w.unlock == null) PartnerDash.NOT_SHARED else "The last one", onClickLabel = "Open phone unlocks") { open(Page.PARTNER_UNLOCKS) }
            HubDivider()
            HubRow(Glyph.MOON, "Night Lock history", sub = "Starts, ends, Quick Peeks and emergency unlocks", onClickLabel = "Open Night Lock history") { open(Page.PARTNER_NIGHTS) }
            HubDivider()
            HubRow(Glyph.CHECK, "Daily progress", sub = "Wake check, college, workout and study", onClickLabel = "Open daily progress") { open(Page.PARTNER_DAYS) }
            HubDivider()
            HubRow(Glyph.CALENDAR, "Shared routines", sub = if (w.sharing.isEmpty()) PartnerDash.NOT_SHARED else "${w.sharing.size} shared", onClickLabel = "Open shared routines") { open(Page.PARTNER_ROUTINES) }
            HubDivider()
            HubRow(Glyph.HISTORY, "Activity and logs", sub = "The last week", onClickLabel = "Open activity and logs") { open(Page.PARTNER_ACTIVITY) }
            HubDivider()
            HubRow(Glyph.BARBELL, "Fitness tests and penalties", onClickLabel = "Open fitness tests and penalties") { open(Page.PARTNER_FITNESS) }
        }
        LastUpdate(Sync.partnerName(c))
    }
}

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
                    LinkState.LINKED -> "Last sync ${ago(Sync.lastSync(c))}"
                },
                onClickLabel = "Open link details",
            ) { open(Page.LINK) }
        }

        SectionTitle(if (linked) "What I share with $who" else "What I share")
        HubCard {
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
                    subColor = if (uncounted) Pal.attention else Pal.dim,
                    onClickLabel = "Open share my app time",
                ) { open(Page.SHARE_APP_TIME) }
                HubDivider()
                HubRow(Glyph.UNLOCK, "Share my phone unlocks", sub = on(UnlockShare.payload(c) != null), onClickLabel = "Open share my phone unlocks") { asking = true }
                HubDivider()
            }
            val routines = Schedule.shared(c).size
            HubRow(Glyph.CALENDAR, "Share my routines", sub = if (routines == 0) "None" else "$routines shared", onClickLabel = "Open Schedule to choose routines to share") { open(Page.SCHEDULE) }
            HubDivider()
            HubRow(Glyph.CHART, "My app usage", sub = if (AppUsage.hasAccess(c)) "Only on this phone" else "Usage access off", onClickLabel = "View my app usage") { open(Page.MY_APP_USAGE) }
        }
        if (linked) TideNote("Activity and Logs of the last week are always shared with a linked partner. Privacy lists everything that is sent.")

        if (linked) {
            SectionTitle("What $who can change on my phone")
            HubCard {
                val mine = Area.entries.count { Controls.levelNow(c, it) != Level.OFF }
                HubRow(
                    Glyph.KEY, "Permissions",
                    sub = when (mine) {
                        0 -> "$cap can't change anything"
                        Area.entries.size -> "$cap can change your settings"
                        else -> "$mine of ${Area.entries.size} areas"
                    },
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
            }

            SectionTitle("What I can change on $who's phone")
            HubCard { TheirPermissions(open) }
        }

        SectionTitle("My rules and penalty list")
        HubCard {
            val streak = remember(Sync.version.intValue) { Rules.streak(c) }
            HubRow(Glyph.SHIELD_OK, "My rules", sub = "$streak-day streak", onClickLabel = "Open my rules, passes and penalties") { open(Page.ME) }
            HubDivider()
            val n = Penalties.options(c).size
            HubRow(Glyph.SCALE, "My penalty list", sub = "$n ${if (n == 1) "penalty" else "penalties"}", onClickLabel = "Open my penalty list") { open(Page.PENALTIES) }
        }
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
