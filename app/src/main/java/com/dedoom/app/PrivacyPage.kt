@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// ============================== Privacy ==============================

@Composable
fun PrivacyPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var pinDialog by rememberSaveable { mutableStateOf(false) }

    PageColumn(bottom) {
        TideGroup("Discreet mode") {
            SwitchRow(
                "Show as “Daily Planner”",
                "Plain name and icon on the home screen. Partner news shows only “1 new update”.",
                Discreet.on(c),
            ) {
                Discreet.set(c, it)
                v++
                toast(c, if (it) "The home screen icon is now “Daily Planner”. It can take a few seconds to change." else "The home screen icon is back to de-doom.")
            }
            TideDivider()
            TideRow(
                if (Discreet.hasPin(c)) "PIN is on" else "Add a PIN",
                onClick = { pinDialog = true },
                onClickLabel = if (Discreet.hasPin(c)) "Change PIN" else "Add a PIN",
            ) { Chevron() }
        }
        TideNote(
            "Your partner gets your name and phone number, your battery level, today's status and the last 14 days, your workout plan and fitness tests, broken rules, requests and penalties, " +
                "whether the lock guard is on, and your Activity and Logs of the last week with the reasons in them. " +
                "Partner controls also send the settings they may change: Night Lock, alarms (your wake alarm too, which they can only see), schedules, goals and the names of apps with a limit. " +
                "Only if you share them: a routine's times, when you slept and woke, app time, the time of your last phone unlock, and your app names, app rules and limits (Allow app locks).\n\n" +
                "College shows whether you arrived, were late or missed it, never your location. Private tasks are never sent.\n\n" +
                "The server stores partner updates and backups encrypted and can't read them. With an account it also keeps your username, phone model, sign-in times and a shortened network address.",
        )

        // Export my data: the system's save dialog, then one JSON file with everything kept here.
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) Thread {
                val ok = runCatching { DataExport.write(c, uri) }.isSuccess
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    toast(c, if (ok) DataExport.DONE else "Couldn't save the file. Try another place.")
                }
            }.start()
        }
        TideGroup("Your data") {
            TideRow(
                "Export my data",
                subtitle = "${DataExport.INCLUDED} ${DataExport.EXCLUDED}",
                onClick = { save.launch(DataExport.fileName(Discreet.on(c))) },
                onClickLabel = "Export my data",
            ) { Chevron() }
        }
    }

    if (pinDialog) PinDialog { saved ->
        pinDialog = false
        if (saved) {
            (c as? android.app.Activity)?.let { Discreet.hideInRecents(it) }
            v++
        }
    }
}

/** A new PIN is typed twice: hidden while typing, one wrong digit would lock the app for good. */
@Composable
private fun PinDialog(onDone: (saved: Boolean) -> Unit) {
    val c = LocalContext.current
    val has = Discreet.hasPin(c)
    var pin by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val different = again.isNotEmpty() && !pin.startsWith(again)
    fun save(p: String) {
        Discreet.setPin(c, p)
        onDone(true)
    }
    GlassAlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text(if (has) "Change or remove PIN" else "Add a PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PinField(pin, { pin = it }, if (has) "New PIN, 4 to 8 digits" else "4 to 8 digits")
                PinField(again, { again = it }, "Type it again", problem = if (different) "The two PINs are different." else null)
            }
        },
        confirmButton = {
            GlassTextButton(enabled = pin.length >= 4 && again == pin, onClick = { save(pin) }) { Text("Save") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (has) GlassTextButton(style = TideButtonStyle.DANGER, onClick = { save("") }) { Text("Remove PIN") }
                GlassTextButton(style = TideButtonStyle.QUIET, onClick = { onDone(false) }) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun PinField(value: String, onChange: (String) -> Unit, label: String, problem: String? = null) {
    OutlinedTextField(
        value, { onChange(it.filter { ch -> ch.isDigit() }.take(8)) }, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        visualTransformation = PasswordVisualTransformation(),
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The app opens after this long even if the keyboard never says it is gone. */
private const val KEYBOARD_GONE_MS = 600L

/** Full-screen PIN gate (discreet mode). */
@Composable
fun PinGate(onUnlock: () -> Unit) {
    val c = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The digits' keyboard goes first: a sheet that comes back while it is still up lands below the screen, out of
    // sight but holding the focus. In its place it opens as it always does, with its own keyboard.
    var opening by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(opening) {
        if (!opening) return@LaunchedEffect
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        withTimeoutOrNull(KEYBOARD_GONE_MS) { snapshotFlow { ime.getBottom(density) }.first { it == 0 } }
        onUnlock()
    }
    fun enter() {
        if (pin.length < 4 || opening) return
        if (Discreet.checkPin(c, pin)) opening = true else { wrong = true; pin = "" }
    }
    Column(
        Modifier.fillMaxSize().imePadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Enter PIN", style = MaterialTheme.typography.headlineSmall, color = Pal.text)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            pin, { pin = it.filter { ch -> ch.isDigit() }.take(8); wrong = false }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { enter() }),
            visualTransformation = PasswordVisualTransformation(),
            isError = wrong,
            supportingText = { if (wrong) Text("Wrong PIN") },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        Spacer(Modifier.height(8.dp))
        TideButton("Open", Modifier.fillMaxWidth(), enabled = pin.length >= 4) { enter() }
    }
}
