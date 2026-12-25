package com.dedoom.app

import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Permissions (what my partner may manage here) ==============================

@Composable
fun CtlPermissionsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    Sync.version.intValue
    Controls.version.intValue
    rememberTicker(30_000)
    val state = linkState(c)
    val name = Sync.partnerName(c)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }
    PageColumn(bottom) {
        if (state != LinkState.LINKED) {
            CenterMessage(Glyph.PEOPLE, if (state == LinkState.WAITING) "Waiting for partner" else "Not linked yet", "Permissions are for a linked partner.")
            return@PageColumn
        }
        SectionTitle("What ${mid(name)} can manage")
        Text(
            "On your phone. Being linked is enough: ${mid(name)} can change these directly, each time with a reason you see in History. You can set any area to Ask me first or Off at any time; while it's Off, changes are refused on this phone. App rules and limits also need Partner › Allow app locks.",
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = Pal.dim,
        )
        HubCard {
            Area.entries.forEachIndexed { i, a ->
                if (i > 0) HubDivider()
                val l = Controls.levelNow(c, a)
                // Off by Allow app locks, not by a choice here: say where to change it.
                CtlRow(areaGlyph(a), a.title, if (l != Controls.myLevel(c, a)) "Off until you turn on Allow app locks" else l.title, value = null, dim = l == Level.OFF, onClickLabel = "Change what ${mid(name)} can do in ${a.title}") { editing = a.key }
            }
        }
        if (Area.entries.any { Controls.levelNow(c, it) != Level.OFF }) {
            TideButton("Turn off all access", Modifier.fillMaxWidth(), style = TideButtonStyle.DANGER) { confirmAll = true }
        }

        SectionTitle("What you can manage")
        AppShare.version.intValue
        val offer = Controls.partnerOffer(c)
        HubCard {
            if (offer == null) {
                TideNote("$name's phone needs the latest de-doom first.")
            } else {
                val p = CtlCore.perms(offer.perms)
                if (p.isEmpty()) TideNote("$name turned off everything.")
                else Area.entries.filter { CtlCore.level(p, it) != Level.OFF }.forEachIndexed { i, a ->
                    if (i > 0) HubDivider()
                    CtlRow(areaGlyph(a), a.title, CtlCore.level(p, a).title, onClickLabel = "Open partner controls") { open(Page.CONTROLS) }
                }
            }
        }

        val hist = Controls.history(c).take(30)
        if (hist.isNotEmpty()) {
            SectionTitle("History")
            HubCard {
                hist.forEachIndexed { i, h ->
                    if (i > 0) HubDivider()
                    HistLine(h, name)
                }
            }
        }
    }
    editing?.let { k ->
        val a = Area.of(k)
        if (a == null) editing = null else LevelSheet(a, name, Controls.myLevel(c, a), onClose = { editing = null }) { l ->
            Controls.setLevel(c, a, l)
            editing = null
        }
    }
    if (confirmAll) GlassAlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Turn off all of ${mid(name)}'s access?") },
        text = { Text("$name can't change anything on your phone, and changes of theirs still waiting are refused. Settings they changed before stay; you can change them yourself.") },
        confirmButton = { GlassTextButton(style = TideButtonStyle.DANGER, onClick = { Controls.revokeAll(c); confirmAll = false }) { Text("Turn off all") } },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmAll = false }) { Text("Cancel") } },
    )
}

/** A change of the partner's that waits for my answer (a sheet over the droplet's list). */
@Composable
internal fun PendingCard(p: PendingCtl, name: String, done: () -> Unit) {
    val c = LocalContext.current
    val e = p.edit
    var busy by remember(e.id) { mutableStateOf(false) }
    HubCard {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(CtlCore.what(e.op, e.d, Rules.activityDay(), Night::fromMillis), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text("$name · ${Area.of(e.area)?.title.orEmpty()} · ${atText(p.at)}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            if (e.reason.isNotBlank()) ReasonBox(e.reason)
            Text("Applies: " + CtlCore.applies(e.op, e.d, Rules.activityDay(), Night.now()), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TideButton("Decline", Modifier.weight(1f), style = TideButtonStyle.SECONDARY, enabled = !busy) { busy = true; Controls.decline(c, e.id); done() }
                TideButton("Approve", Modifier.weight(1f), enabled = !busy) {
                    busy = true
                    // It may no longer fit (its day is over, the alarm is gone): say so instead of closing as if it worked.
                    Controls.approve(c, e.id)?.let { ctlToast(c, "Not applied: ${CtlCore.ownerReason(it, e.area)}.") }
                    done()
                }
            }
        }
    }
}

@Composable
private fun HistLine(h: CtlHist, name: String) {
    val who = when (h.dir) {
        CtlCore.Dir.IN -> name
        CtlCore.Dir.OUT -> "You, on ${mid(name)}'s phone"
        else -> "You"
    }
    val (st, color) = when (h.st) {
        CtlCore.St.WAIT -> "Waiting for approval" to Pal.attention
        CtlCore.St.OK -> "Applied" to Pal.done
        CtlCore.St.NO -> "Declined" to Pal.dim
        CtlCore.St.REJ -> ("Not applied: " + if (h.dir == CtlCore.Dir.IN) CtlCore.ownerReason(h.why, h.area) else CtlCore.reason(h.why, h.area)) to Pal.dim
        else -> (if (h.dir == CtlCore.Dir.OUT) "Sent" else "") to Pal.dim
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(h.what, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Pal.text)
        Text("$who · ${atText(h.at)}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        if (h.reason.isNotBlank()) Text("Why: ${h.reason}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        if (h.applies.isNotBlank() && h.st != CtlCore.St.REJ && h.st != CtlCore.St.NO) Text("When: ${h.applies}", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        if (st.isNotEmpty()) Text(st, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun LevelSheet(a: Area, name: String, current: Level, onClose: () -> Unit, onSave: (Level) -> Unit) {
    var pick by rememberSaveable(a.key) { mutableStateOf(current.key) }
    HubSheet(onClose) { close ->
        SheetTitle(a.title, areaCovers(a))
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.group).selectableGroup()) {
            RadioLine("Off", "$name can't change this. Changes of theirs still waiting are refused.", pick == Level.OFF.key) { pick = Level.OFF.key }
            HubDivider()
            RadioLine("Ask me first", "$name sends changes; you approve or decline each one.", pick == Level.ASK.key) { pick = Level.ASK.key }
            HubDivider()
            RadioLine("Change directly", "$name's changes apply without asking, each with a reason you see in History. The default while you're linked.", pick == Level.DIRECT.key) { pick = Level.DIRECT.key }
        }
        if (a == Area.ALARMS) SheetNote("Alarms still need Android's alarm and notification permissions on this phone.")
        if (a == Area.NIGHT || a == Area.LIMITS) SheetNote("App rules change only while Allow app locks is on, and only then does $name get the names of your apps.")
        if (a == Area.UNLOCK) SheetNote("Your own Unlock now never waits for ${mid(name)}.")
        TideButton("Save", Modifier.fillMaxWidth(), enabled = pick != current.key) { onSave(Level.of(pick)) }
        TideButton("Cancel", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { close() }
    }
}
