package com.dedoom.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * The update screen (app-standard.md, section 4). It replaces the whole app while [Updater.required]
 * is set, that is, while the newest check found a higher build on the server. There is one button:
 * Update downloads the APK in the app and opens Android's installer. If that fails, the APK link opens
 * in the browser. Back leaves the app instead of reaching it.
 *
 * No app name on this screen: in discreet mode the app poses as a planner.
 */
@Composable
fun UpdateGate(offer: UpdateOffer) {
    val c = LocalContext.current
    val state = Updater.ui.value
    var openedBrowser by rememberSaveable { mutableStateOf(false) }

    BrowserFallback { openedBrowser = true }
    BackHandler { (c as? Activity)?.moveTaskToBack(true) }

    val status = when (state) {
        is UpdateUi.Downloading -> "Downloading ${sizeMb(state.done)} of ${sizeMb(state.offer.size)}…"
        is UpdateUi.Installing -> "Confirm on Android's install screen to finish. Closed it? Tap Update again."
        is UpdateUi.Failed -> state.message
        else -> null
    }
    Surface(
        Modifier.fillMaxSize().spaceWallpaper(),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Update required", style = MaterialTheme.typography.headlineSmall, color = Pal.text)
            Spacer(Modifier.height(12.dp))
            Text(
                "Version ${offer.versionName} is ready (${sizeMb(offer.size)}). Update to keep using the app. " +
                    "Your data stays.",
                style = MaterialTheme.typography.bodyLarge,
                color = Pal.dim,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            TideButton(
                "Update",
                Modifier.fillMaxWidth(),
                enabled = state !is UpdateUi.Downloading,
            ) { Updater.install(c, offer) }
            if (status != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state is UpdateUi.Failed) Pal.attention else Pal.dim,
                    textAlign = TextAlign.Center,
                )
            }
            if (openedBrowser) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "The update opened in your browser. When the download finishes, open the file to install it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Pal.dim,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "The first time, Android asks you to allow installs from this app. Allow it, then come back.",
                style = MaterialTheme.typography.bodySmall,
                color = Pal.dim,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Opens the update's link in the browser once, after the download in the app or Android's installer failed. */
@Composable
internal fun BrowserFallback(opened: () -> Unit) {
    val c = LocalContext.current
    val link = Updater.browserFallback.value
    LaunchedEffect(link) {
        if (link == null) return@LaunchedEffect
        Updater.browserFallback.value = null
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            opened()
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(c, "No browser to download the update with.", Toast.LENGTH_LONG).show()
        }
    }
}

private fun sizeMb(bytes: Long) = "%.1f MB".format(Locale.ENGLISH, bytes / 1_048_576.0)
