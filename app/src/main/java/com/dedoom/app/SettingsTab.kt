package com.dedoom.app

import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

// ============================== Settings ==============================

/**
 * Permissions & setup and Account & backup, then App preferences (every other settings page, in
 * related groups), then Updates.
 */
@Composable
internal fun SettingsTab(resume: Int, bottom: Dp, onOpenSetup: () -> Unit, open: (Page) -> Unit) {
    val c = LocalContext.current
    resume.hashCode()
    Account.version.intValue // sign in, sign out and restore refresh this tab
    Sync.version.intValue // partner link changes refresh the Partner link line
    val checks = remember(resume) { setupChecks(c) }
    val left = checks.count { !it.done && !it.optional }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 6.dp)) {
            SettingsLink(
                Glyph.SHIELD_PLAIN,
                "Permissions & setup",
                if (left == 0) "All set" else "$left step${if (left == 1) "" else "s"} left",
                if (left == 0) Pal.greenInk else Pal.attention,
                onClickLabel = "Open permissions and setup",
                onClick = onOpenSetup,
            )
            HorizontalDivider(Modifier.padding(start = 76.dp, end = 20.dp), thickness = Dp.Hairline, color = Pal.hairline)
            // Only the server owner's account ever has a server backup problem to show.
            val serverProblem = if (Account.signedIn(c)) Account.serverBackupProblem(c) else null
            val backup = BackupHealth.line(Account.health(c)) { Account.fmtWhen(it) }
            SettingsLink(
                Glyph.KEY,
                "Account & backup",
                if (serverProblem != null && backup.tone != BackupHealth.Tone.ATTENTION) "Server backups: $serverProblem" else backup.text,
                if (serverProblem != null) Pal.attention else when (backup.tone) {
                    BackupHealth.Tone.GOOD -> Pal.greenInk
                    BackupHealth.Tone.PLAIN -> Pal.dim
                    BackupHealth.Tone.ATTENTION -> Pal.attention
                },
                onClickLabel = "Open account and backup",
            ) { open(Page.ACCOUNT) }
        }

        AppPreferences(resume, open)

        AppUpdates()
    }
}

/**
 * App preferences: every other settings page, one tap away, in the upper cards' glass. Related rows
 * share a card: your day (routines, schedule), then privacy and the test tools. The night (Night Lock,
 * bedtime, alarms) and Blocked websites live in Protect; the partner link, penalty list and My rules live
 * behind the Partner pill.
 */
@Composable
private fun AppPreferences(resume: Int, open: (Page) -> Unit) {
    val c = LocalContext.current
    // Notifications: read again on every return (Android's settings are changed outside the app).
    var notifTick by remember { mutableIntStateOf(0) }
    SettingRows.version.intValue // changed on their own pages
    val notifReady = remember(resume, notifTick, SettingRows.version.intValue) { NotifStatus.ready(c) }
    val notifSummary = remember(resume, notifTick, SettingRows.version.intValue) { NotifStatus.summary(c) }
    val notifSetup = rememberNotifSetup { notifTick++ }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "App preferences",
            Modifier.padding(horizontal = 22.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = Pal.text,
        )
        PrefCard {
            PrefRow(Glyph.BELL, "Notifications", notifSummary, if (notifReady) Pal.dim else Pal.attention) { open(Page.NOTIFICATIONS) }
            // Something isn't on: the one step that sets it up, right here.
            if (!notifReady) {
                Row(Modifier.padding(start = 62.dp, end = 20.dp, bottom = 12.dp)) {
                    TideButton(NotifStatus.setupLabel(), style = TideButtonStyle.PRIMARY) { notifSetup() }
                }
            }
        }
        PrefCard {
            PrefRow(Glyph.CALENDAR, "Routines", null) { open(Page.ROUTINES) }
            PrefDivider()
            PrefRow(Glyph.CLOCK, "Schedule", null) { open(Page.SCHEDULE) }
        }
        PrefCard {
            PrefRow(Glyph.EYE, "Privacy & discreet mode", if (Discreet.on(c)) "On: shows as Daily Planner" else "Off") { open(Page.PRIVACY) }
            PrefDivider()
            PrefRow(Glyph.BOLT, "Test tools", null) { open(Page.TESTS) }
        }
    }
}

@Composable
private fun PrefCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(Corners.hero).padding(vertical = 4.dp), content = content)
}

@Composable
private fun PrefDivider() {
    HorizontalDivider(Modifier.padding(start = 62.dp, end = 20.dp), thickness = Dp.Hairline, color = Pal.hairline)
}

/**
 * A compact App preferences row: a 24 dp line icon, the title (18 sp, as in the upper cards' style
 * scale, never smaller than body text), an optional status line, and a chevron. At least 56 dp tall;
 * it grows with larger text. Plain at rest, like Account & backup; while a finger is on it, the same
 * glass slab as Account & backup ([touchGlassPress], 0.3.8), shown at once and cleared on lift,
 * scroll or cancel.
 */
@Composable
private fun PrefRow(g: Glyph, title: String, status: String?, statusColor: Color = Pal.dim, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .touchGlassPress(source)
            .clickable(
                interactionSource = source,
                indication = null, // touchGlassPress draws the press and the focus ring
                onClickLabel = "Open ${title.replace("&", "and")}",
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 22.dp, end = 18.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FrostIcon(g, size = 24.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
            if (status != null) Text(status, style = MaterialTheme.typography.bodyMedium, color = statusColor)
        }
        TideChevron()
    }
}

/** A Settings row with a line icon, a title and a coloured status line. */
@Composable
private fun SettingsLink(g: Glyph, title: String, status: String, statusColor: Color, onClickLabel: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(start = 22.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        FrostIcon(g, size = 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(status, style = MaterialTheme.typography.bodyLarge, color = statusColor)
        }
        TideChevron()
    }
}

/** Updates: from the de-doom server, same signing key only, installed through Android's own installer. */
@Composable
private fun AppUpdates() {
    val c = LocalContext.current
    remember { Updater.load(c) }
    BrowserFallback { Toast.makeText(c, "The update opened in your browser. When the download finishes, open the file to install it.", Toast.LENGTH_LONG).show() }
    val state = Updater.ui.value
    // While Android's install screen is open the button stays: some phones don't report a cancel there.
    val offer = when (state) {
        is UpdateUi.Available -> state.offer
        is UpdateUi.Installing -> state.offer
        is UpdateUi.Failed -> state.offer
        else -> null
    }
    val status = when (state) {
        UpdateUi.Idle -> null
        UpdateUi.Checking -> "Checking…"
        is UpdateUi.UpToDate -> "Up to date · checked ${ago(state.at)}"
        is UpdateUi.Available -> "Version ${state.offer.versionName} is ready (${mb(state.offer.size)})"
        is UpdateUi.Downloading -> "Downloading ${mb(state.done)} of ${mb(state.offer.size)}…"
        is UpdateUi.Installing -> "Confirm on Android's install screen to finish. Closed it? Tap install again."
        is UpdateUi.Failed -> state.message
    }
    // The last offer, kept while its button folds away.
    val shownOffer = remember { arrayOfNulls<UpdateOffer>(1) }
    if (offer != null) shownOffer[0] = offer
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        FrostIcon(Glyph.SYNC, size = 32.dp, modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text("Updates", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Pal.text)
                Text("Installed version ${Updater.installedName(c)}", style = MaterialTheme.typography.bodyLarge, color = Pal.dim)
                // Checking, up to date, ready and failed share one line that is always there, so the
                // button below never jumps; the words crossfade.
                val accent = when (state) {
                    is UpdateUi.Available -> Pal.greenInk
                    is UpdateUi.Failed -> Pal.attention
                    else -> Pal.dim
                }
                Swap(status.orEmpty() to accent, key = { it.first }) { (s, color) ->
                    Text(
                        s.ifEmpty { " " },
                        style = MaterialTheme.typography.bodyMedium,
                        color = color,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            AnimatedVisibility(
                visible = offer != null,
                enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
                exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
            ) {
                shownOffer[0]?.let { o ->
                    TideButton("Download and install ${o.versionName}", style = TideButtonStyle.PRIMARY) { Updater.install(c, o) }
                }
            }
            TideButton(
                "Check for updates",
                style = TideButtonStyle.PRIMARY,
                enabled = state !is UpdateUi.Checking && state !is UpdateUi.Downloading,
            ) { Updater.checkNow(c)?.let { Toast.makeText(c, it, Toast.LENGTH_SHORT).show() } }
        }
    }
    AutoUpdateRow()
}

/**
 * Settings › Updates › Auto-update (0.3.11; on by default since 0.4.1). On: a new version is checked,
 * downloaded and verified like Update, then installed in place by Android when de-doom isn't in use,
 * without a tap or a notification where Android allows it. Where Android asks first, the update screen
 * asks when de-doom is next opened. Check for updates stays as the fallback.
 */
@Composable
private fun AutoUpdateRow() {
    val c = LocalContext.current
    Updater.autoVersion.value
    val tick = rememberTicker(5_000)
    val on = Updater.autoOn(c)
    val canInstall = remember(tick, on) { Updater.canInstall(c) }
    val st = remember(tick, on, Updater.autoVersion.value) { Updater.autoState(c) }
    val status = when {
        !on -> "Off. When a new version is out, you have to install it before you can go on."
        !canInstall -> "Android needs your OK once: allow de-doom to install updates."
        st.prompted -> "Android asks you to confirm. Tap Install update."
        st.readyVc > 0 -> "Update downloaded and checked. Installs when de-doom isn't in use" + (st.blocker?.let { " (now: $it)" } ?: ".")
        st.stoppedVc > 0 && st.stopWhy.isNotEmpty() -> st.stopWhy
        st.doneAt > 0 -> "Updated to ${st.doneName} automatically · ${ago(st.doneAt)}"
        else -> "On. Installs new versions by itself when de-doom isn't in use."
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val source = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .toggleable(
                    value = on, interactionSource = source, indication = LocalIndication.current, role = Role.Switch,
                    onValueChange = { v ->
                        Updater.setAuto(c, v)
                        // The one-time system setup, Android's own screen.
                        if (v && !Updater.canInstall(c)) Updater.openInstallSettings(c)
                    },
                )
                .padding(start = 72.dp, end = 22.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Auto-update", style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.SemiBold, color = Pal.text)
                Swap(status, key = { it }) { s ->
                    Text(s, style = MaterialTheme.typography.bodyMedium, color = if (on && (!canInstall || st.prompted)) Pal.attention else Pal.dim)
                }
            }
            Spacer(Modifier.width(12.dp))
            FrostSwitch(on, press = source)
        }
        if (on && !canInstall) {
            Row(Modifier.padding(start = 72.dp, end = 22.dp)) {
                TideButton("Allow in Android settings", style = TideButtonStyle.SECONDARY) { Updater.openInstallSettings(c) }
            }
        } else if (on && st.prompted) {
            Row(Modifier.padding(start = 72.dp, end = 22.dp)) {
                TideButton("Install update", style = TideButtonStyle.PRIMARY) { Updater.installWaiting(c) }
            }
        }
    }
}

private fun mb(bytes: Long) = "%.1f MB".format(Locale.ENGLISH, bytes / 1_048_576.0)

/**
 * Test tools: non-alarm checks only (a short Night Lock test). There is no alarm test here: the
 * alarm is never triggered from Settings.
 */
@Composable
internal fun TestsPage(bottom: Dp, open: (Page) -> Unit) {
    val c = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed = {
        v++
        Scheduler.scheduleAll(c)
        Enforcer.apply(c)
    }
    PageColumn(bottom) {
        TideGroup(null) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TideButton("Test night lock for 3 minutes", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) {
                    Store.setTestNightUntil(c, Clock.ms() + 3 * 60_000)
                    Enforcer.apply(c)
                    changed()
                    Toast.makeText(c, "Night lock on for 3 minutes. Try a locked app.", Toast.LENGTH_LONG).show()
                }
                TideButton("Stop test", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) {
                    Store.setTestNightUntil(c, 0)
                    Enforcer.apply(c)
                    changed()
                }
            }
        }
    }
}
