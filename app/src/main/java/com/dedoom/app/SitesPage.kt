package com.dedoom.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Protect › Blocked websites: sites locked in the browser at night and during study, like apps. Locked at
 * night: a Quick Peek doesn't open them. Quick Peek allowed: a Quick Peek opens them for a few minutes.
 * A site is in one list at most; adding it to one takes it out of the other.
 */
@Composable
internal fun SitesPage(bottom: Dp) {
    val c = LocalContext.current
    var hard by remember { mutableStateOf(Store.hardSites(c).distinct()) }
    var soft by remember { mutableStateOf(Store.softSites(c).distinct()) }
    /** The site just removed, and both lists before that: Undo puts it back. */
    var undo by remember { mutableStateOf<Triple<String, List<String>, List<String>>?>(null) }
    LaunchedEffect(undo) { if (undo != null) { delay(5_000); undo = null } }
    fun mode(site: String) = if (site in hard) LockMode.HARD else if (site in soft) LockMode.SOFT else LockMode.OFF
    fun save(site: String, h: List<String>, s: List<String>) {
        val before = mode(site)
        hard = h; soft = s
        Store.setHardSites(c, h); Store.setSoftSites(c, s)
        noteLooser(c, LoosenCore.siteLine(site, before, mode(site)))
        appRulesVersion.intValue++ // the number on Protect
    }
    fun remove(site: String, h: List<String>, s: List<String>) {
        val was = Triple(site, hard, soft)
        save(site, h, s)
        undo = was
    }
    PageColumn(bottom) {
        undo?.let { (site, h, s) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$site removed.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                TideButton("Undo", style = TideButtonStyle.QUIET, onClickLabel = "Undo: $site removed") {
                    save(site, h, s)
                    undo = null
                }
            }
        }
        SiteGroup(
            "Locked at night",
            "Closed all night and during study. Quick Peek doesn't open them.",
            hard,
            onAdd = { undo = null; save(it, SiteMatch.plus(hard, it), soft - it) },
            onRemove = { remove(it, hard - it, soft) },
        )
        SiteGroup(
            "Quick Peek allowed",
            "Closed at night and during study. A ${Night.PASS_MS / 60_000}-min Quick Peek opens them.",
            soft,
            onAdd = { undo = null; save(it, hard - it, SiteMatch.plus(soft, it)) },
            onRemove = { remove(it, hard, soft - it) },
        )
        TideNote("Subdomains count too: youtube.com also locks m.youtube.com. Works in Chrome, Samsung Internet, Firefox, Edge, Brave, Opera and other common browsers.")
    }
}

@Composable
private fun SiteGroup(title: String, help: String, sites: List<String>, onAdd: (String) -> Unit, onRemove: (String) -> Unit) {
    var text by rememberSaveable(title) { mutableStateOf("") }
    val site = SiteMatch.site(text)
    val listed = site != null && site in sites
    val add = { site?.takeIf { !listed }?.let { onAdd(it); text = "" } }
    TideGroup(title) {
        TideNote(help)
        sites.forEachIndexed { i, s ->
            if (i > 0) TideDivider()
            TideRow(s) {
                TideButton("Remove", style = TideButtonStyle.QUIET, onClickLabel = "Remove $s") { onRemove(s) }
            }
        }
        if (sites.isNotEmpty()) TideDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.inset, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Add a website") },
                placeholder = { Text("example.com") },
                singleLine = true,
                isError = text.isNotBlank() && site == null,
                supportingText = when {
                    text.isNotBlank() && site == null -> ({ Text("Type a web address, like reddit.com") })
                    listed -> ({ Text("Already in this list.") })
                    else -> null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                shape = Corners.field,
                modifier = Modifier.weight(1f),
            )
            // In the middle of the 56 dp box, which starts 8 dp down (its label), with or without a line under it.
            TideButton("Add", Modifier.padding(top = 12.dp), enabled = site != null && !listed, onClickLabel = "Add to $title") { add() }
        }
    }
}
