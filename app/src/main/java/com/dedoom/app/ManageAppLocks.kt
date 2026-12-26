package com.dedoom.app

import android.widget.Toast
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
import androidx.compose.ui.graphics.Color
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

/*
 * Partner › Manage their phone › App locks: the apps the partner's phone shares for app locks (LockShareCore.kt), with each
 * one's Night Lock rule and today's time. Pick several apps and one rule, confirm once: the change goes with
 * this phone's next state and shows as Pending until their phone answers with what it applied.
 */

@Composable
fun ManageAppLocksPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    PartnerLocks.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val w = if (state == LinkState.LINKED) Sync.partner(c) else null
    val name = Sync.partnerName(c)
    val own = w?.from?.name?.trim().orEmpty()
    val who = if (own.isNotEmpty() && own != "Me" && !own.equals(name, ignoreCase = true)) "$name ($own)" else name
    val g = w?.locks
    var rule by rememberSaveable { mutableStateOf(LockMode.HARD.name) }
    val mode = LockShareCore.mode(rule) ?: LockMode.HARD
    // A new grant (sharing turned off and on again) starts a new pick.
    var chosen by rememberSaveable(g?.id) { mutableStateOf(listOf<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val sent = PartnerLocks.sentHere(c)
    // The newest open edit per app: shown on the app's row until their phone answers it.
    val pendingFor = sent.filter { it.open }.sortedBy { it.edit.at }.flatMap { s -> s.edit.apps.map { it.pkg to s.edit.mode } }.toMap()
    val apps = g?.apps.orEmpty()
    val byPkg = apps.associateBy { it.pkg }
    // Only apps still listed (an app the partner stopped sharing drops out of the pick).
    val pick = chosen.filter { byPkg[it]?.fixed == false }
    // Their totals run midnight to midnight; there are none unless they also share app time.
    val today = (if (w?.appTime?.whole == true) Clock.today() else Rules.activityDay()).toString()
    val sentDay = w?.appTime?.days?.firstOrNull { it.day == today }
    fun usage(pkg: String): String? = AppTimeView.sentSecs(sentDay, pkg)?.let { fmtSecs(it.toLong()) + " today" }
    val showBar = g != null && apps.any { !it.fixed }
    val density = LocalDensity.current
    var barPx by remember { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize()) {
        PageColumn(if (showBar) bottom + with(density) { barPx.toDp() } + 12.dp else bottom) {
            if (w != null) HubCard { HubRow(Glyph.GRID, "App limits & lock windows", sub = "Daily limits and schedules", onClickLabel = "Open app limits and lock windows") { open(Page.CTL_LIMITS) } }
            when {
                state != LinkState.LINKED -> CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", null)
                g == null -> {
                    CenterMessage(
                        Glyph.LOCK, "App locks aren't shared",
                        "$name decides on their own phone, under Partner › Partner link › Allow app locks, whether you can set their Night Lock rules.",
                    )
                    RecentChanges(sent, name)
                }
                else -> {
                    Text(
                        "Pick apps on ${mid(name)}'s phone and one Night Lock rule, then confirm. Their phone applies it the next time it syncs, " +
                            "without asking them. It shows as Pending here until their phone confirms what it applied.",
                        Modifier.padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.bodyLarge, color = Pal.text,
                    )
                    SectionTitle("Rule")
                    HubCard {
                        Column(Modifier.selectableGroup()) {
                            LockMode.entries.forEachIndexed { i, m ->
                                if (i > 0) HubDivider()
                                RuleRow(m, selected = m == mode) { rule = m.name }
                            }
                        }
                    }
                    SectionTitle(if (g.all) "All apps" else "Shared apps")
                    if (apps.size > 8) FrostSearchField(query, { query = it }, "Search apps")
                    val q = query.trim()
                    val list = apps.filter { q.isEmpty() || it.label.contains(q, true) }
                    HubCard {
                        if (apps.isEmpty()) TideNote("$name shares no apps right now.")
                        list.forEachIndexed { i, a ->
                            key(a.pkg) {
                                if (i > 0) HubDivider()
                                val on = a.pkg in pick
                                val can = !a.fixed && (on || pick.size < LockShareCore.MAX_APPS_PER_EDIT)
                                val sub = listOfNotNull(
                                    if (a.fixed) "Always open · can't be locked" else LockShareCore.title(a.mode),
                                    usage(a.pkg),
                                ).joinToString(" · ")
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 64.dp)
                                        .toggleable(on, enabled = !a.fixed, role = Role.Checkbox) { v ->
                                            if (!can) toast(c, "${LockShareCore.MAX_APPS_PER_EDIT} of ${LockShareCore.MAX_APPS_PER_EDIT} picked. Untick one first.")
                                            else chosen = if (v) pick + a.pkg else pick - a.pkg
                                        }
                                        .padding(horizontal = 18.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    AppIcon(a.pkg, 36.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(a.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (a.fixed) Pal.dim else Pal.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(sub, style = MaterialTheme.typography.bodyMedium, color = Pal.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        pendingFor[a.pkg]?.let { pm ->
                                            Text("Pending: ${LockShareCore.title(pm)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Pal.attention)
                                        }
                                    }
                                    if (!a.fixed) FrostCheck(on, enabled = can)
                                }
                            }
                        }
                    }
                    if (g.more > 0) TideNote("${g.more} more app${if (g.more == 1) "" else "s"} aren't listed: too many to send in one update.")
                    RecentChanges(sent, name)
                    val last = Sync.lastSync(c)
                    val stale = AppTimeView.stale(last, Clock.ms())
                    Text(
                        if (stale) "Not current · last update from ${mid(name)} ${ago(last)}" else "Last synced ${ago(last)}",
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (stale) Pal.attention else Pal.dim,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        if (showBar) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottom)
                    .fillMaxWidth()
                    .onSizeChanged { barPx = it.height }
                    .clip(RoundedCornerShape(32.dp))
                    .background(Pal.dialog)
                    .padding(8.dp),
            ) {
                val n = pick.size
                TideButton(
                    if (n == 0) "Pick apps" else "Set $n app${if (n == 1) "" else "s"} to ${LockShareCore.title(mode)}",
                    Modifier.fillMaxWidth(), enabled = n > 0,
                ) { confirm = true }
            }
        }
    }

    if (confirm && g != null && pick.isNotEmpty()) {
        val labels = pick.map { byPkg[it]?.label ?: it }
        GlassAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Change ${pick.size} app${if (pick.size == 1) "" else "s"} on ${mid(who)}'s phone?") },
            text = {
                Text(
                    "${LockShareCore.title(mode)}: ${LockShareCore.names(labels, 8)}.\n\n" +
                        "Their phone applies this without asking them, the next time it syncs, and lists it in their Activity. " +
                        "It shows as Pending here until their phone confirms. If they changed one of these apps themselves after your last update from them, their choice stays.",
                    Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    val s = PartnerLocks.send(c, g, pick, mode)
                    confirm = false
                    if (s == null) {
                        Toast.makeText(c, "Couldn't send: none of these apps can be changed.", Toast.LENGTH_LONG).show()
                    } else {
                        chosen = emptyList()
                        Toast.makeText(c, "Sent. Pending until ${mid(name)}'s phone confirms.", Toast.LENGTH_LONG).show()
                    }
                }) { Text("Set ${pick.size} app${if (pick.size == 1) "" else "s"}") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

/** My last changes to the partner's app locks and where each stands (kept after access ends). */
@Composable
internal fun RecentChanges(sent: List<SentLockEdit>, name: String, title: String = "Recent changes") {
    if (sent.isEmpty()) return
    SectionTitle(title)
    HubCard {
        sent.take(10).forEachIndexed { i, s ->
            if (i > 0) HubDivider()
            SentRow(s, name)
        }
    }
}

/** One Night Lock rule to pick: a radio row with what it does. */
@Composable
private fun RuleRow(m: LockMode, selected: Boolean, onClick: () -> Unit) {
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
            Text(LockShareCore.title(m), style = MaterialTheme.typography.bodyLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = Pal.text)
            Text(
                when (m) {
                    LockMode.OFF -> "Never locked by its own rule."
                    LockMode.SOFT -> "Locked at night. A ${Night.PASS_MS / 60_000}-min Quick Peek opens it."
                    LockMode.HARD -> "Closed all night. Quick Peek doesn't open it."
                },
                style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
            )
        }
        FrostRadio(selected)
    }
}

/** One of my changes to the partner's app locks, and where it stands. */
@Composable
private fun SentRow(s: SentLockEdit, name: String) {
    val st = LockShareCore.state(s)
    val label = { p: String -> s.labels[p] ?: p.substringAfterLast('.') }
    val n = s.edit.apps.size
    val a = s.ack
    val detail = when (st) {
        LockShareCore.State.PENDING -> "Sent ${Night.fmtTime(s.edit.at)} · waiting for ${mid(name)}'s phone"
        LockShareCore.State.APPLIED -> "Applied · confirmed ${ago(s.doneAt)}"
        LockShareCore.State.PARTLY -> "Applied: ${LockShareCore.names(a!!.applied.map(label))}. Not changed: " +
            a.skipped.joinToString("; ") { "${label(it.pkg)} (${LockShareCore.reason(it.why)})" }
        LockShareCore.State.NOT_APPLIED -> when {
            a == null -> "Not applied: " + LockShareCore.reason(s.gone)
            a.rejected.isNotEmpty() -> "Not applied: " + LockShareCore.reason(a.rejected)
            else -> "Not applied: " + a.skipped.joinToString("; ") { "${label(it.pkg)} (${LockShareCore.reason(it.why)})" }
        }
    }
    val color: Color = when (st) {
        LockShareCore.State.PENDING -> Pal.attention
        LockShareCore.State.APPLIED -> Pal.done
        LockShareCore.State.PARTLY -> Pal.attention
        LockShareCore.State.NOT_APPLIED -> Pal.dim
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "${LockShareCore.title(s.edit.mode)} · $n app${if (n == 1) "" else "s"}",
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = Pal.text,
            )
            Text(LockShareCore.names(s.edit.apps.map { label(it.pkg) }, 4), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
        Text(st.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}
