package com.dedoom.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * Runs something that needs an Android permission: `ask(permissions, "Physical activity") { … }`. Allowed: it
 * runs at once, also right after a yes. Refused and Android won't ask again: it says what is off and opens the
 * phone's settings, instead of a button that does nothing. The first permission is the one that counts.
 * [onAnswer] after every answer.
 */
@Composable
internal fun rememberPermission(onAnswer: () -> Unit = {}): (Array<String>, String, () -> Unit) -> Unit {
    val c = LocalContext.current
    var off by remember { mutableStateOf<String?>(null) }
    val waiting = remember { arrayOfNulls<Triple<Array<String>, String, () -> Unit>>(1) }
    fun has(p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val w = waiting[0]
        waiting[0] = null
        onAnswer()
        if (w != null) {
            if (has(w.first[0])) w.third()
            else if (c.activity()?.shouldShowRequestPermissionRationale(w.first[0]) != true) off = w.second
        }
    }
    off?.let { what ->
        GlassAlertDialog(
            onDismissRequest = { off = null },
            title = { Text("$what is off for de-doom") },
            text = { Text("Allow it under Permissions in the phone's settings.") },
            confirmButton = {
                GlassTextButton(onClick = {
                    off = null
                    runCatching { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null))) }
                }) { Text("Open settings") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { off = null }) { Text("Not now") } },
        )
    }
    return { perms, what, then ->
        if (has(perms[0])) then()
        else {
            waiting[0] = Triple(perms, what, then)
            launcher.launch(perms)
        }
    }
}
