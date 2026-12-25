@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ============================== Privacy ==============================

@Composable
fun PrivacyPage(bottom: Dp) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var pinDialog by remember { mutableStateOf(false) }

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
                onClickLabel = "Change PIN",
            ) { Chevron() }
        }
        TideNote(
            "Your partner gets your name and phone number, today's status and the last 14 days, your workout plan and fitness tests, broken rules, requests and penalties, " +
                "whether the lock guard is on, and your Activity and Logs of the last week with the reasons in them. " +
                "Partner controls also send the settings they may change: Night Lock, alarms, schedules, goals and the names of apps with a limit. " +
                "Only if you share them: a routine's times, when you slept and woke, app time, and your app names, app rules and limits (Allow app locks).\n\n" +
                "College shows whether you arrived, were late or missed it, never your location. Private tasks are never sent.\n\n" +
                "The server stores partner updates and backups encrypted. It also knows your username and phone model if you have an account.",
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
                onClick = { save.launch(DataExport.fileName()) },
                onClickLabel = "Export my data",
            ) { Chevron() }
        }
    }

    if (pinDialog) {
        var pin by remember { mutableStateOf("") }
        GlassAlertDialog(
            onDismissRequest = { pinDialog = false },
            title = { Text(if (Discreet.hasPin(c)) "Change or remove PIN" else "Add a PIN") },
            text = {
                OutlinedTextField(
                    pin, { pin = it.filter { ch -> ch.isDigit() }.take(8) }, label = { Text("4 to 8 digits (empty = no PIN)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                GlassTextButton(style = if (pin.isEmpty()) TideButtonStyle.DANGER else TideButtonStyle.PRIMARY, enabled = pin.isEmpty() || pin.length >= 4, onClick = { Discreet.setPin(c, pin); pinDialog = false; v++ }) {
                    Text(if (pin.isEmpty()) "Remove PIN" else "Save")
                }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { pinDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Full-screen PIN gate (discreet mode). */
@Composable
fun PinGate(onUnlock: () -> Unit) {
    val c = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Enter PIN", style = MaterialTheme.typography.headlineSmall, color = Pal.text)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            pin, { pin = it.filter { ch -> ch.isDigit() }.take(8); wrong = false }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
            isError = wrong,
            supportingText = { if (wrong) Text("Wrong PIN") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        TideButton("Open", Modifier.fillMaxWidth(), enabled = pin.length >= 4) {
            if (Discreet.checkPin(c, pin)) onUnlock() else wrong = true
        }
    }
}
