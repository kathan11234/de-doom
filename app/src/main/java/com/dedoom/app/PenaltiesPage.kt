@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Penalty list ==============================

/** An earlier bedtime is never more than this ([NightCore] stops there). */
private const val MAX_EARLIER_MIN = 180

@Composable
fun PenaltiesPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var adding by rememberSaveable { mutableStateOf(false) }
    val mine = Penalties.options(c)

    PageColumn(bottom) {
        TideNote("Write your own list. Break a rule and your partner picks up to 2 (3 if your appeal is denied, 1 for a fake emergency). Each lasts 24 hours. Never add real family.")
        TideGroup("My list") {
            if (mine.isEmpty()) TideNote("No penalties")
            mine.forEachIndexed { i, o ->
                if (i > 0) TideDivider()
                // A call penalty that can't block anything yet says so, before your partner picks it.
                TideRow(o.label, subtitle = Calls.notWorking(c, o.type)?.let { "Not working yet: $it" } ?: o.type.title.takeIf { it != o.label }) {
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { Penalties.setOptions(c, mine.filter { it.id != o.id }); v++ }) { Text("Remove") }
                }
            }
        }
        val missing = Penalties.suggestions().filter { s -> mine.none { it.type == s.type && it.pkg == s.pkg } }
        if (missing.isNotEmpty()) {
            TideGroup("Suggestions") {
                missing.forEachIndexed { i, s ->
                    if (i > 0) TideDivider()
                    TideRow(s.label, subtitle = s.type.title.takeIf { it != s.label }) {
                        GlassTextButton(style = TideButtonStyle.QUIET, onClick = { Penalties.setOptions(c, mine + s.copy(id = Db.newId())); v++ }) { Text("Add") }
                    }
                }
            }
        }
        TideButtons { TideButton("Write my own") { adding = true } }
        TideNote("Call penalties block normal calls only. WhatsApp and Snapchat always work. Calling twice within 3 minutes always gets through.")
    }

    if (adding) CustomPenaltyDialog(onDismiss = { adding = false }) {
        Penalties.setOptions(c, Penalties.options(c) + it)
        adding = false
        v++
    }
}

@Composable
private fun CustomPenaltyDialog(onDismiss: () -> Unit, onAdd: (PenaltyOption) -> Unit) {
    val c = LocalContext.current
    var type by rememberSaveable { mutableStateOf(PType.APP_LOCK) }
    var label by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    var minutes by rememberSaveable { mutableStateOf("15") }
    var query by rememberSaveable { mutableStateOf("") }
    // Package and name of the picked app.
    var app by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    // Read off the main thread, as in the other app pickers: reading every app's name held the dialog back.
    val all = rememberLauncherApps(0)
    val apps = remember(all) { all?.filter { !Locks.never(c, it.first) } }
    val needsApp = type == PType.APP_LOCK || type == PType.APP_LIMIT
    val needsNumber = type == PType.BLOCK_CONTACT
    val needsMin = type == PType.APP_LIMIT || type == PType.EARLIER_CUTOFF
    val mins = minutes.toIntOrNull() ?: 0
    val auto = when (type) {
        PType.APP_LOCK -> app?.let { "${it.second} locked" }
        PType.APP_LIMIT -> app?.let { "${it.second}: $mins min a day" }
        PType.EARLIER_CUTOFF -> "Bedtime $mins min earlier"
        PType.BLOCK_CONTACT -> if (label.isNotBlank()) "No normal calls with ${label.trim()}" else null
        else -> type.title
    }
    val minsOk = mins in 5..(if (type == PType.EARLIER_CUTOFF) MAX_EARLIER_MIN else 240)
    val ok = (!needsApp || app != null) && (!needsNumber || Penalties.digits(number).length >= 6) && (!needsMin || minsOk) && auto != null

    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New penalty") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PType.entries.forEach { t -> TideSelect(t.title, type == t, { type = t }, compact = true) }
                }
                if (needsApp) {
                    FrostSearchField(query, { query = it }, "Find app")
                    if (apps == null) Text("Loading apps…", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                    apps?.filter { query.isBlank() || it.second.contains(query, true) }?.take(6)?.forEach { a ->
                        TideSelect(a.second, app == a, { app = a }, compact = true)
                    }
                }
                if (needsNumber) {
                    OutlinedTextField(label, { label = it.take(30) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        number, { number = it.take(20) }, label = { Text("Their number") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (needsMin) {
                    OutlinedTextField(
                        minutes, { minutes = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text(if (type == PType.APP_LIMIT) "Minutes a day" else "Minutes earlier") }, singleLine = true,
                        supportingText = if (minsOk) null else ({ Text("From 5 to ${if (type == PType.EARLIER_CUTOFF) MAX_EARLIER_MIN else 240}") }),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (auto != null) Text("Shows as: $auto", color = Pal.dim, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            GlassTextButton(enabled = ok, onClick = {
                onAdd(PenaltyOption(Db.newId(), type, auto ?: type.title, pkg = app?.first.orEmpty(), number = number.trim(), minutes = if (needsMin) mins else 0))
            }) { Text("Add") }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = onDismiss) { Text("Cancel") } },
    )
}
