package com.dedoom.app

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/*
 * Partner link › Share my app time, View partner's app usage and Allow app locks. App time and app locks are two
 * separate choices (0.6.0): neither page changes the other's.
 */

/**
 * The partner's name for a consent text: their own name is added when a nickname (kept from an earlier
 * link, perhaps) differs, so it is always clear who receives it.
 */
@Composable
internal fun partnerWho(name: String): String {
    val own = Sync.partner(LocalContext.current)?.from?.name?.trim().orEmpty()
    return if (own.isNotEmpty() && own != "Me" && !own.equals(name, ignoreCase = true)) "$name ($own)" else name
}

/** Share my app time: one switch for every app, those installed later included. On and off are both confirmed. */
@Composable
fun ShareAppTimePage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    Sync.version.intValue
    AppShare.version.intValue
    val state = linkState(c)
    val name = Sync.partnerName(c)
    val who = partnerWho(name)
    val consent = AppShare.active(c)
    val access = remember(resume) { AppUsage.hasAccess(c) }
    val before = remember(consent) { consent != null && consent.all && AppHistory.sharedBefore(c, consent.allSince) }
    var confirmOn by rememberSaveable { mutableStateOf(false) }
    var confirmOff by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        if (state != LinkState.LINKED) {
            CenterMessage(
                Glyph.PEOPLE,
                if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet",
                "App time can only be shared with a partner whose phone has confirmed the link.",
            )
            return@PageColumn
        }
        if (!access) CenterMessage(
            Glyph.CHART, "Usage access is off",
            if (consent == null) "Sharing needs Android's Usage access to count time in your apps."
            else "Nothing can be counted until Android's Usage access is on again.",
        ) { TideButton("Open Usage access") { AppUsage.openSettings(c) } }
        if (access || consent != null) {
            HubCard {
                SwitchRow(
                    "Share my app time",
                    when {
                        consent == null -> "Off. $name sees none of your app time"
                        consent.all -> "All apps, since ${Night.fmtDayTime(Night.fromMillis(consent.allSince))}" + if (before) ", and the days you shared before" else ""
                        else -> "Only the ${consent.apps.size} app${if (consent.apps.size == 1) "" else "s"} you picked earlier"
                    },
                    consent != null,
                ) { on -> if (on) confirmOn = true else confirmOff = true }
            }
            if (consent != null && !consent.all) {
                HubCard {
                    consent.apps.forEachIndexed { i, a ->
                        if (i > 0) HubDivider()
                        AppLineRow(a.pkg, a.label, "", sub = "Shared since ${Night.fmtDayTime(Night.fromMillis(a.since))}")
                    }
                }
                TideNote("Sharing now covers every app or none. These apps stay shared as you chose them until you change it here.")
                TideButton("Share all apps instead", Modifier.fillMaxWidth(), enabled = access) { confirmOn = true }
            }
            HubCard {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (consent?.all == true) "$name sees" else "$name would see", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Pal.text)
                    Text(
                        "Each day's total and the time in each app, for every app on this phone, apps you install later too. " +
                            (if (consent?.all == true) "Counted since ${Night.fmtDayTime(Night.fromMillis(consent.allSince))}." else "Counting starts when you confirm.") +
                            " Days are kept from then on.",
                        style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
                    )
                    Text("Never shared", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Pal.text)
                    Text(
                        "Anything from before you turn it on, when you opened an app, websites, messages or private tasks.",
                        style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
                    )
                }
            }
            TideNote("Letting $name change your app locks is a separate choice: Partner › Partner link › Allow app locks.")
        }
    }
    if (confirmOn) GlassAlertDialog(
        onDismissRequest = { confirmOn = false },
        title = { Text("Share all apps with ${mid(who)}?") },
        text = {
            val back = consent == null && remember { AppHistory.hasHistory(c) }
            Text(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                text = "$who will receive each day's total and your time in every app on this phone, apps you install later included, counted from now.\n\n" +
                    (if (consent != null) "The apps you already share keep their start.\n\n" else "") +
                    (if (back) "Days you shared with them before come back too.\n\n" else "") +
                    "Nothing from before now is counted, and app locks stay as they are.\n\n" +
                    "You can turn this off here, and it ends if you unlink.",
            )
        },
        confirmButton = { GlassTextButton(onClick = { AppShare.shareAll(c, who); confirmOn = false }) { Text("Share all apps") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmOn = false }) { Text("Cancel") } },
    )
    if (confirmOff) GlassAlertDialog(
        onDismissRequest = { confirmOff = false },
        title = { Text("Stop sharing app time?") },
        text = {
            Text(
                "$name stops seeing your app time, past days included, when their phone next syncs. Nothing is counted while it's off.\n\n" +
                    "If you turn it on again with $name, the days shared before come back.",
            )
        },
        confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { AppShare.stop(c); confirmOff = false }) { Text("Stop sharing") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmOff = false }) { Text("Cancel") } },
    )
}

/** View partner's app usage: a day's total, then each app, from the history their phone sent (AppHistoryCore.kt). */
@Composable
fun PartnerAppTimePage(bottom: Dp) {
    val c = LocalContext.current
    val synced = Sync.version.intValue
    val rowsV = AppHistory.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    val page = w?.hist
    val share = w?.appTime?.takeIf { it.apps.isNotEmpty() || it.allSince > 0 }
    // Phones before 0.4.1 send days that start at 5 am.
    val fiveAm = page == null && share != null && !share.whole
    val dayStartOf: (LocalDate) -> Long = if (fiveAm) AppUsage::dayStart else AppUsage::usageDayStart
    val today = if (fiveAm) Rules.activityDay() else Clock.today()
    var dayEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = dayEpoch?.let { LocalDate.ofEpochDay(it) } ?: today
    var picking by rememberSaveable { mutableStateOf(false) }
    // The day the rows belong to comes with them: another day's numbers never show under this date.
    val kept by produceState<Pair<LocalDate, List<HistDay>>?>(null, day, synced, rowsV) {
        value = day to withContext(Dispatchers.IO) { runCatching { AppHistory.theirs(c, day) }.getOrDefault(emptyList()) }
    }
    PageColumn(bottom) {
        when {
            state != LinkState.LINKED -> CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", null)
            page == null && share == null -> CenterMessage(Glyph.LOCK, "No app time shared", "$name can turn it on under Partner › Partner link › Share my app time.")
            else -> {
                DayChip(day, today) { picking = true }
                UsageUpdated(maxOf(page?.asOf ?: 0, share?.asOf ?: 0))
                if (page?.noAccess == true) TideNote("Usage access is off on $name's phone, so nothing new is counted.", Pal.attention)
                val rows = kept?.takeIf { it.first == day }?.second
                if (page == null) OlderUsage(share!!, name, day, today, dayStartOf)
                else if (rows == null) TideNote("Loading…")
                else HistoryDay(HistView.of(day, today, rows, page, share, dayStartOf), name, page.since, page.asOf)
                TideNote(
                    if (!fiveAm) "Days run midnight to midnight, as in Digital Wellbeing. $name's phone sends new totals every ${AppTimeView.FRESH_MS / 60_000} minutes while it's online."
                    else "$name's phone is on an older version: days start at ${Night.fmtMin(Limits.RESET_MIN)} and count from when sharing began."
                )
            }
        }
    }
    if (picking) DatePickerSheet(day, today, onDone = { d -> dayEpoch = if (d == today) null else d.toEpochDay() }, onClose = { picking = false })
}

/** When their phone worked the numbers out: at the top, so their age is clear. */
@Composable
private fun UsageUpdated(asOf: Long) {
    val stale = AppTimeView.usageStale(asOf, Clock.ms())
    Text(
        when {
            asOf <= 0 -> "Not updated yet"
            stale -> "Updated ${updatedAt(asOf)} · not current"
            else -> "Updated ${updatedAt(asOf)}"
        },
        Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = if (stale) Pal.attention else Pal.dim,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun TotalCard(total: Long, sub: String?) = HubCard {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("Total app time", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = Pal.dim, textAlign = TextAlign.Center)
        Text(fmtSecs(total), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Pal.text, textAlign = TextAlign.Center)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, textAlign = TextAlign.Center)
    }
}

@Composable
private fun NotYetToday(asOf: Long) =
    CenterMessage(Glyph.CALENDAR, "Nothing yet today", if (asOf > 0) "Last update ${updatedAt(asOf)}." else null)

@Composable
private fun NotHappened() = CenterMessage(Glyph.CALENDAR, "This day hasn't happened yet", null)

@Composable
private fun HistoryDay(d: HistView.Day, name: String, since: Long, asOf: Long) {
    when (d.state) {
        HistView.State.BEFORE -> CenterMessage(Glyph.CALENDAR, "Before sharing began", "$name turned sharing on ${Night.fmtDayTime(Night.fromMillis(since))}. Earlier days are never sent.")
        HistView.State.SYNCING -> CenterMessage(Glyph.SYNC, "Not here yet", "Older days are still arriving from $name's phone.")
        HistView.State.NOT_YET -> NotYetToday(asOf)
        HistView.State.FUTURE -> NotHappened()
        HistView.State.MISSING -> CenterMessage(Glyph.CALENDAR, "No data for this date", "Sharing was off, or $name's phone couldn't count or send this day. It doesn't mean no use.")
        HistView.State.ZERO, HistView.State.USED -> {
            val sub = listOfNotNull(
                if (d.from > 0) "Counted since ${Night.fmtTime(d.from)}" else null,
                if (d.upTo > 0) "Counted up to ${Night.fmtTime(d.upTo)}" else null,
                if (d.gaps && d.upTo == 0L) "Part of the day wasn't counted" else null,
            ).joinToString("\n").ifEmpty { null }
            TotalCard(d.total, sub)
            if (d.state == HistView.State.ZERO) TideNote("No apps were used in the time counted.")
            else {
                SectionTitle("By app")
                HubCard {
                    d.apps.forEachIndexed { i, a ->
                        if (i > 0) HubDivider()
                        AppLineRow(a.pkg, a.label, fmtSecs(a.secs.toLong()))
                    }
                }
                if (d.more > 0) TideNote("${d.more} more app${if (d.more == 1) "" else "s"} with the least time ${if (d.more == 1) "isn't" else "aren't"} listed. The total includes ${if (d.more == 1) "it" else "them"}.")
            }
        }
    }
}

/** A partner's phone before 0.6.0: the last week only, as it sends it. */
@Composable
private fun OlderUsage(share: AppTimeShare, name: String, day: LocalDate, today: LocalDate, dayStartOf: (LocalDate) -> Long) {
    if (day > today) {
        NotHappened()
        return
    }
    if (day == today && share.days.none { it.day == day.toString() }) {
        NotYetToday(share.asOf)
        return
    }
    val lines = AppTimeView.lines(share, day, dayStartOf)
    when (AppTimeView.dayState(share, day, dayStartOf)) {
        AppTimeView.DayState.BEFORE -> CenterMessage(Glyph.CALENDAR, "Nothing shared for this date", "Sharing started after this day.")
        AppTimeView.DayState.NO_DATA -> CenterMessage(Glyph.CALENDAR, "No data for this date", "$name's phone hasn't sent app time for this day. Older days arrive once their de-doom is up to date.")
        AppTimeView.DayState.NONE_USED -> CenterMessage(Glyph.CHART, "No app time this day", null)
        AppTimeView.DayState.LINES -> {
            if (lines.all { it.secs == null }) {
                CenterMessage(Glyph.CALENDAR, "No data for this date", "$name's phone hasn't sent app time for this day.")
                return
            }
            // Their list may leave out the least used apps, so this total is of what was sent.
            TotalCard(lines.sumOf { (it.secs ?: 0).toLong() }, if (share.allSince > 0) null else "In the apps shared with you")
            SectionTitle("By app")
            HubCard {
                lines.forEachIndexed { i, l ->
                    if (i > 0) HubDivider()
                    val since = share.apps.firstOrNull { it.pkg == l.pkg }?.since ?: 0L
                    AppLineRow(l.pkg, l.label, l.secs?.let { fmtSecs(it.toLong()) } ?: "No data", sub = if (l.partial) "Since ${Night.fmtTime(since)}" else null)
                }
            }
        }
    }
    if (share.allSince > 0 && share.more > 0) {
        TideNote("${share.more} more app${if (share.more == 1) "" else "s"} with the least time ${if (share.more == 1) "isn't" else "aren't"} listed or in the total: too many to send in one update.")
    }
}

// ---------------- Allow app locks ----------------

private enum class LockScope(val title: String, val sub: String) {
    OFF("Off", "Only you change your app locks"),
    SELECTED("Selected apps", "Only the apps you pick"),
    ALL("All apps", "Every app, apps you install later too"),
}

/**
 * Allow app locks (LockShareCore.kt): the partner may set the Night Lock rule of selected apps or of every
 * app. Every change that allows more is confirmed first; Off asks before stopping. App time stays as it is.
 */
@Composable
fun AllowAppLocksPage(bottom: Dp, resume: Int) {
    val c = LocalContext.current
    Sync.version.intValue
    AppShare.version.intValue
    val state = linkState(c)
    val name = Sync.partnerName(c)
    val who = partnerWho(name)
    val consent = AppLockShare.active(c)
    val current = when {
        consent == null -> LockScope.OFF
        consent.all -> LockScope.ALL
        else -> LockScope.SELECTED
    }
    // The option shown; it becomes the saved one only once confirmed (and follows the saved one when that changes).
    var mode by rememberSaveable(current, consent?.link) { mutableStateOf(current) }
    val listed = consent?.apps?.keys.orEmpty()
    var chosen by rememberSaveable(consent?.id, listed.size, current) { mutableStateOf(listed.toList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    var confirmPick by rememberSaveable { mutableStateOf(false) }
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    val apps = rememberLauncherApps(resume)
    val labels = apps.orEmpty().toMap()
    val picked = chosen.map { it to (consent?.apps?.get(it) ?: labels[it] ?: labelOf(c, it)) }
    val changed = chosen.toSet() != listed || current != LockScope.SELECTED
    val showBar = state == LinkState.LINKED && when (mode) {
        LockScope.OFF -> false
        LockScope.SELECTED -> true
        LockScope.ALL -> current != LockScope.ALL
    }
    val density = LocalDensity.current
    var barPx by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        // A phone has many apps: the list scrolls under a pinned action, so it is always one tap away.
        PageColumn(if (showBar) bottom + with(density) { barPx.toDp() } + 12.dp else bottom) {
            if (state != LinkState.LINKED) {
                CenterMessage(
                    Glyph.PEOPLE,
                    if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet",
                    "App locks can only be allowed for a partner whose phone has confirmed the link.",
                )
                return@PageColumn
            }
            Text(
                when (current) {
                    LockScope.OFF -> "Off. $name can't change any app rule: Night Lock rules, daily limits or lock windows, also not in Partner controls."
                    LockScope.SELECTED -> "On for ${consent!!.apps.size} app${if (consent.apps.size == 1) "" else "s"}. $name can set their Night Lock rules, limits and lock windows."
                    LockScope.ALL -> "On for all apps. $name can set the Night Lock rule, limit and lock windows of any app, apps you install later too."
                },
                Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyLarge, color = Pal.text,
            )
            HubCard {
                Column(Modifier.selectableGroup()) {
                    LockScope.entries.forEachIndexed { i, m ->
                        if (i > 0) HubDivider()
                        ScopeRow(m, selected = mode == m) {
                            mode = m
                            // Off asks first; cancelling keeps what is allowed.
                            if (m == LockScope.OFF && current != LockScope.OFF) confirmStop = true
                        }
                    }
                }
            }
            when (mode) {
                LockScope.OFF -> TideNote("Each of you decides from your own phone. Sharing app time is a separate choice and doesn't allow this.")
                LockScope.ALL -> LocksCard(name, all = true, on = current == LockScope.ALL)
                LockScope.SELECTED -> {
                    LocksCard(name, all = false, on = current == LockScope.SELECTED)
                    FrostSearchField(query, { query = it }, "Search apps")
                    val full = chosen.size >= AppShareCore.MAX_APPS
                    TideNote(
                        if (full) "${chosen.size} of ${AppShareCore.MAX_APPS} picked. Untick one, or choose All apps." else "Up to ${AppShareCore.MAX_APPS} apps",
                        if (full) Pal.attention else Pal.dim,
                    )
                    val q = query.trim()
                    // Allowed apps first; a row never jumps while it is being ticked.
                    val list = apps.orEmpty().filter { q.isEmpty() || it.second.contains(q, true) }.sortedBy { if (it.first in listed) 0 else 1 }
                    HubCard {
                        if (apps == null) TideNote("Loading apps…")
                        else if (list.isEmpty()) TideNote("No apps match.")
                        list.forEachIndexed { i, (pkg, label) ->
                            key(pkg) {
                                if (i > 0) HubDivider()
                                val on = pkg in chosen
                                val can = on || !full
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 60.dp)
                                        .toggleable(on, role = Role.Checkbox) { v ->
                                            // Far down the list the note above is out of sight: say why nothing is ticked.
                                            if (!can) toast(c, "${AppShareCore.MAX_APPS} of ${AppShareCore.MAX_APPS} picked. Untick one, or choose All apps.")
                                            else chosen = if (v) chosen + pkg else chosen - pkg
                                        }
                                        .padding(horizontal = 18.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    AppIcon(pkg, 36.dp)
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (can) Pal.text else Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    FrostCheck(on, enabled = can)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showBar) Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottom)
                .fillMaxWidth()
                .onSizeChanged { barPx = it.height }
                // Solid like a sheet: list rows scrolling underneath must not show through the button.
                .clip(RoundedCornerShape(32.dp))
                .background(Pal.dialog)
                .padding(8.dp),
        ) {
            val n = chosen.size
            if (mode == LockScope.ALL) TideButton("Allow for all apps", Modifier.fillMaxWidth()) { confirmAll = true }
            else TideButton(if (n == 0) "Pick apps" else "Allow for $n app${if (n == 1) "" else "s"}", Modifier.fillMaxWidth(), enabled = n > 0 && changed) { confirmPick = true }
        }
    }
    val rules = "(Always open, Quick Peek allowed or Locked at night; never calls, messages, maps, payments or the other always-open apps), and in Partner controls the daily limits and lock windows, as far as your Permissions allow. " +
        "Your phone applies their changes without asking you unless Permissions says so; you see each one in Activity and can still change your own rules.\n\n"
    val end = "Your app time isn't shared by this. You can turn it off here at any time, and it ends if you unlink."
    if (confirmAll) GlassAlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Allow app locks for all apps?") },
        text = {
            Text(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                text = "$who will see the list of apps on this phone with each one's Night Lock rule, and can set the rule of any of them, apps you install later too $rules$end",
            )
        },
        confirmButton = { GlassTextButton(onClick = { AppLockShare.allow(c, who, null); confirmAll = false }) { Text("Allow for all apps") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmAll = false }) { Text("Cancel") } },
    )
    if (confirmPick) GlassAlertDialog(
        onDismissRequest = { confirmPick = false },
        title = { Text("Allow app locks for ${picked.size} app${if (picked.size == 1) "" else "s"}?") },
        text = {
            Text(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                text = "$who can set the Night Lock rule of ${LockShareCore.names(picked.map { it.second }, 12)} $rules" +
                    (if (current != LockScope.OFF) "They can no longer change any other app's rule.\n\n" else "") + end,
            )
        },
        confirmButton = { GlassTextButton(onClick = { AppLockShare.allow(c, who, picked); confirmPick = false }) { Text("Allow") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmPick = false }) { Text("Cancel") } },
    )
    if (confirmStop) {
        val cancel = { confirmStop = false; mode = current }
        GlassAlertDialog(
            onDismissRequest = cancel,
            title = { Text("Stop app locks?") },
            text = {
                Text(
                    "$name can no longer change your apps' Night Lock rules, limits or lock windows, and changes of theirs not applied yet are refused. " +
                        "Rules already set stay; you can change them in Protect. App time sharing stays as it is.",
                )
            },
            confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { AppLockShare.stop(c); confirmStop = false }) { Text("Stop app locks") } },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = cancel) { Text("Cancel") } },
        )
    }
}

/** What the partner could do with app locks, and what stays the person's own. */
@Composable
private fun LocksCard(name: String, all: Boolean, on: Boolean) {
    HubCard {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (on) "$name can" else "$name would be able to", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(
                "See and set the Night Lock rule of " + (if (all) "any of your apps" else "the apps you pick") +
                    ": Always open, Quick Peek allowed or Locked at night. Partner controls can also set their daily limits and lock windows, as you choose in Permissions. " +
                    "Your phone sends them these apps' names. It applies changes without asking you unless Permissions says so, and Activity shows who changed what.",
                style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
            )
            Text("You stay in charge", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(
                "You can still change any rule in Protect; a change of yours wins over one of theirs made before it. " +
                    "Removing an app, choosing Off or unlinking ends their access at once. Rules already set stay, and you can change them.",
                style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
            )
        }
    }
}

/** One choice of [LockScope]: a radio row (the whole row is the target). */
@Composable
private fun ScopeRow(m: LockScope, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .selectable(selected = selected, interactionSource = source, indication = GlassFocusIndication, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = Pal.text)
            Text(m.sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        FrostRadio(selected)
    }
}
