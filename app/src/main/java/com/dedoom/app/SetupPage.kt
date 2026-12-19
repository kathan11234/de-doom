package com.dedoom.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// ============================== Setup ==============================

enum class SetupId { GUARD, NOTIFS, ACTIVITY, OVERLAY, FULL_SCREEN, EXACT, BATTERY, CALLS, GRAY }

data class SetupCheck(
    val id: SetupId,
    val title: String,
    val short: String,
    val done: Boolean,
    val optional: Boolean = false,
    val skipped: Boolean = false,
)

/** The same checks as v0.1.2 Setup. Black & white counts as done when granted or skipped. */
fun setupChecks(c: Context): List<SetupCheck> {
    val nm = c.getSystemService(NotificationManager::class.java)
    val am = c.getSystemService(AlarmManager::class.java)
    val pm = c.getSystemService(PowerManager::class.java)
    val grayOk = Grayscale.canControl(c)
    val skipGray = Store.flag(c, "skip_gray")
    return buildList {
        add(SetupCheck(SetupId.GUARD, "Lock guard (Accessibility)", "Lock guard", guardEnabled(c)))
        add(SetupCheck(SetupId.NOTIFS, "Notifications", "Notifications", nm.areNotificationsEnabled()))
        add(
            SetupCheck(
                SetupId.ACTIVITY, "Physical activity", "Physical activity",
                c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED,
            )
        )
        add(SetupCheck(SetupId.OVERLAY, "Show on top of other apps", "Show on top", Settings.canDrawOverlays(c)))
        if (Build.VERSION.SDK_INT >= 34) {
            add(SetupCheck(SetupId.FULL_SCREEN, "Full-screen alarm", "Full-screen alarm", nm.canUseFullScreenIntent()))
        }
        add(SetupCheck(SetupId.EXACT, "Exact alarms", "Exact alarms", Scheduler.canExact(am)))
        add(
            SetupCheck(
                SetupId.BATTERY, "Battery: unrestricted", "Battery",
                pm.isIgnoringBatteryOptimizations(c.packageName),
            )
        )
        add(
            SetupCheck(
                SetupId.CALLS, "Call penalties", "Call penalties",
                Calls.rolesHeld(c) && c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED,
                optional = true,
            )
        )
        add(
            SetupCheck(
                SetupId.GRAY, "Black & white", "Black & white",
                done = grayOk || skipGray, optional = true, skipped = !grayOk && skipGray,
            )
        )
    }
}

@Composable
internal fun SetupTab(resume: Int, bottom: Dp) {
    var v by remember { mutableIntStateOf(0) }
    rememberTicker(2000)
    resume.hashCode(); v.hashCode()
    val askPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { v++ }
    var showDone by rememberSaveable { mutableStateOf(false) }

    val checks = setupChecks(LocalContext.current)
    val required = checks.filter { !it.optional }
    val todo = required.filter { !it.done }
    val optionalTodo = checks.filter { it.optional && !it.done }
    val done = checks.filter { it.done }
    val launch: (String) -> Unit = { askPerm.launch(it) }
    val changed: () -> Unit = { v++ }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (todo.isEmpty()) "All required steps are done."
            else "${todo.size} of ${required.size} required steps left.",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = if (todo.isEmpty()) Good else TextMain,
        )
        if (todo.isNotEmpty()) {
            GroupHeader("To do")
            todo.forEach { SetupStepCard(it, launch, changed) }
        }
        if (optionalTodo.isNotEmpty()) {
            GroupHeader("Optional")
            optionalTodo.forEach { SetupStepCard(it, launch, changed) }
        }
        if (done.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClickLabel = if (showDone) "Hide finished steps" else "Show finished steps", role = Role.Button) {
                        showDone = !showDone
                    }
                    .semantics { stateDescription = if (showDone) "Expanded" else "Collapsed" }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Done (${done.size})",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = TextSecondary,
                )
                // Show / Hide on a small glass pill, so it reads as a control (the whole row is the target).
                Row(
                    Modifier
                        .glassFace(CircleShape, LocalGlassBed.current, depth = 0.6f)
                        .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (showDone) "Hide" else "Show",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextMain,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(6.dp))
                    FrostArrow(if (showDone) FrostArrowDir.UP else FrostArrowDir.DOWN, size = 16.dp)
                }
            }
            AnimatedVisibility(
                visible = showDone,
                enter = fadeIn(tween(Motion.SWAP)) + expandVertically(tween(Motion.PAGE_SLIDE, easing = Motion.Settle)),
                exit = fadeOut(tween(Motion.SWAP * 2 / 3)) + shrinkVertically(tween(Motion.PAGE_SLIDE, easing = Motion.Settle)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { done.forEach { SetupStepCard(it, launch, changed) } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStepCard(check: SetupCheck, askPerm: (String) -> Unit, onChanged: () -> Unit) {
    val c = LocalContext.current
    val pkgUri = Uri.parse("package:${c.packageName}")
    val (body, help, actions) = setupContent(c, check.id, pkgUri, askPerm)
    // Device-specific paths and the USB command stay folded away until Setup help is tapped.
    var showHelp by rememberSaveable(check.id) { mutableStateOf(false) }
    val (tag, tagColor) = when {
        check.skipped -> "Skipped" to TextSecondary
        check.done -> "Done" to Good
        check.optional -> "Optional" to TextSecondary
        else -> "Needs action" to TideAttention
    }
    Surface(Modifier.fillMaxWidth().tideCard(RoundedCornerShape(24.dp)), shape = RoundedCornerShape(24.dp), color = Color.Transparent, contentColor = TextMain) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                FrostStepMark(check.done, skipped = check.skipped)
                Spacer(Modifier.width(14.dp))
                Text(
                    buildAnnotatedString {
                        append(check.title)
                        withStyle(SpanStyle(color = tagColor, fontWeight = FontWeight.Medium)) { append(" · $tag") }
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (!check.done) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            if (!check.done && help != null && showHelp) {
                Text(help, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                if (check.id == SetupId.GRAY) GrayCommand()
            }
            if (check.id == SetupId.GRAY) GraySkip(onChanged)
            if (!check.done) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { i, (label, act) ->
                        TideButton(label, style = if (i == 0 && !check.optional) TideButtonStyle.PRIMARY else TideButtonStyle.SECONDARY) { runCatching { act() } }
                    }
                    if (help != null) {
                        TideButton(if (showHelp) "Hide help" else "Setup help", style = TideButtonStyle.QUIET) { showHelp = !showHelp }
                    }
                }
            } else if (check.id == SetupId.GRAY && Grayscale.canControl(c) && actions.isNotEmpty()) {
                TideButton(actions.first().first, style = TideButtonStyle.SECONDARY) { runCatching { actions.first().second() } }
            }
        }
    }
}

/** The one-time USB command for black & white, shown only under Setup help. */
@Composable
private fun GrayCommand() {
    val c = LocalContext.current
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Charcoal)
            .padding(12.dp)
    ) {
        SelectionContainer {
            Text(Grayscale.adbCommand(c), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Accent)
        }
    }
}

@Composable
private fun GraySkip(onChanged: () -> Unit) {
    val c = LocalContext.current
    if (!Grayscale.canControl(c)) {
        val skipped = Store.flag(c, "skip_gray")
        val source = remember { MutableInteractionSource() }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = skipped, interactionSource = source, indication = LocalIndication.current, role = Role.Switch) {
                    if (it) Store.setFlag(c, "skip_gray") else Store.clearFlag(c, "skip_gray")
                    onChanged()
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Skip black & white on this phone", Modifier.weight(1f))
            FrostSwitch(skipped, press = source)
        }
    }
}

/** What a setup step says (its purpose), its optional Setup help, and its buttons. */
private data class SetupContent(val body: String, val help: String?, val actions: List<Pair<String, () -> Unit>>)

/**
 * Body text and buttons for each step (the buttons are unchanged from v0.1.2). Long device-specific
 * paths and the USB command are [SetupContent.help], shown only after Setup help is tapped.
 */
private fun setupContent(
    c: Context,
    id: SetupId,
    pkgUri: Uri,
    askPerm: (String) -> Unit,
): SetupContent = when (id) {
    SetupId.GUARD -> SetupContent(
        "Closes locked apps. Turn on de-doom guard in Accessibility.",
        "Settings → Accessibility → Installed apps → de-doom guard → On. Greyed out? " +
            "App info → ⋮ (top right) → Allow restricted settings, then retry.",
        listOf(
            "Open Accessibility" to { c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            "App info" to { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)) },
        ),
    )
    SetupId.NOTIFS -> SetupContent(
        "For the alarm, night mode and reminders.", null,
        listOf(
            "Allow" to {
                if (Build.VERSION.SDK_INT >= 33) askPerm(Manifest.permission.POST_NOTIFICATIONS)
                else c.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
                )
            },
        ),
    )
    SetupId.ACTIVITY -> SetupContent(
        "To count your morning steps.", null,
        listOf("Allow" to { askPerm(Manifest.permission.ACTIVITY_RECOGNITION) }),
    )
    SetupId.OVERLAY -> SetupContent(
        "So the lock screen can appear over a locked app.", null,
        listOf("Open" to { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)) }),
    )
    SetupId.FULL_SCREEN -> SetupContent(
        "So the alarm shows even when the phone is locked.", null,
        listOf(
            "Open" to {
                if (Build.VERSION.SDK_INT >= 34) {
                    c.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri))
                }
            },
        ),
    )
    SetupId.EXACT -> SetupContent(
        "So the alarm and cutoff happen on the minute.", null,
        listOf(
            "Open" to {
                if (Build.VERSION.SDK_INT >= 31) c.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
            },
        ),
    )
    SetupId.BATTERY -> SetupContent(
        "Keeps the phone from putting de-doom to sleep.",
        "Samsung: Settings → Battery → Background usage limits → remove de-doom from Sleeping and Deep " +
            "sleeping apps. OnePlus: Settings → Apps → de-doom → Battery usage → turn on Allow background " +
            "activity and Allow auto launch.",
        listOf(
            "Allow" to {
                @Suppress("BatteryLife")
                c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
            },
        ),
    )
    SetupId.CALLS -> SetupContent(
        "Only for call penalties. Blocks normal calls with one number while the penalty runs. " +
            "WhatsApp is never touched.",
        null,
        listOf(
            "Allow call blocking" to {
                val rm = c.getSystemService(android.app.role.RoleManager::class.java)
                val act = c as? android.app.Activity
                if (act != null) {
                    if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)) {
                        act.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_SCREENING), 41)
                    } else if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_REDIRECTION)) {
                        act.startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_REDIRECTION), 42)
                    }
                }
            },
            "Allow contacts" to { askPerm(Manifest.permission.READ_CONTACTS) },
        ),
    )
    SetupId.GRAY -> SetupContent(
        "Turns the screen black & white during the Night Lock. Needs a one-time step on a computer.",
        "Connect to a laptop and run this command once. OnePlus / Oppo / Realme: first turn on " +
            "Developer options → Disable permission monitoring.",
        listOf(
            "Test 5 seconds" to {
                if (Grayscale.set(c, true)) {
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ Grayscale.set(c, false) }, 5000)
                } else {
                    Toast.makeText(c, "Not set up yet. See Setup help.", Toast.LENGTH_LONG).show()
                }
            },
        ),
    )
}

fun guardEnabled(c: Context): Boolean {
    val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val me = ComponentName(c, GuardService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}
