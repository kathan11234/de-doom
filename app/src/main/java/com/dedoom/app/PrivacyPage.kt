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
        TideNote("Your partner sees goals, breaks, requests, penalties and streak. College shows only arrived or missed, never location. The server stores only encrypted data.")

        // Export my data: the system's save dialog, then one JSON file with everything kept here.
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) Thread {
                val ok = runCatching { DataExport.write(c, uri) }.isSuccess
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    toast(c, if (ok) "Exported. The file has everything de-doom keeps on this phone." else "Couldn't save the file. Try another place.")
                }
            }.start()
        }
        TideGroup("Your data") {
            TideRow(
                "Export my data",
                subtitle = "Settings, routines, logs, requests and app time, as one file. Never your PIN or link code.",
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
