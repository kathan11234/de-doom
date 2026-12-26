@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sub-pages opened from the tabs or the header (the bottom bar stays at four tabs). */
enum class Page(val title: String) {
    SETUP("Permissions & setup"),
    NIGHT("Night Lock"),
    ROUTINES("Routines"),
    SITES("Blocked websites"),
    TESTS("Test tools"),
    PARTNER("Partner"),
    PARTNER_ACTIVITY("Activity & logs"),
    ME("My rules"),
    LINK("Link details"),
    LINK_JOIN("Join your partner"),
    PENALTIES("My penalty list"),
    WORKOUT("Workout"),
    STUDY("Study"),
    FITNESS("Fitness test"),
    PRIVACY("Privacy"),
    NOTIFICATIONS("Notifications"),
    ACCOUNT("Account & backup"),
    GAMES("Games"),
    ALWAYS_OPEN("Always open"),
    SCHEDULE("Schedule"),
    SCHEDULE_WORKOUT("Workout schedule"),
    SCHEDULE_SLEEP("Sleep schedule"),
    SCHEDULE_SCHOOL("School schedule"),
    SCHEDULE_STUDY("Study schedule"),
    WEEK_PREVIEW("Week preview"),
    REQUEST("Request details"),
    MY_APP_USAGE("My app usage"),
    SHARE_APP_TIME("Share my app time"),
    PARTNER_APP_TIME("Phone usage"),
    SHARE_APP_LOCKS("Allow app locks"),
    MANAGE_APP_LOCKS("App locks"),
    BEDTIME("Bedtime"),
    CONTROLS("Manage partner's phone"),
    REQUESTS("Requests"),
    PARTNER_RECORD("Partner's activity"),
    PARTNER_UNLOCKS("Last unlock"),
    PARTNER_NIGHTS("Night Lock history"),
    PARTNER_DAYS("Daily progress"),
    PARTNER_ROUTINES("Shared routines"),
    PARTNER_FITNESS("Fitness tests & penalties"),
    MY_REQUESTS("Your requests"),
    PARTNER_PENALTIES("Penalties & appeals"),
    PARTNER_LINK("Partner link"),
    CTL_SENT("Changes you sent"),
    CTL_PERMISSIONS("Permissions"),
    CTL_NIGHT("Night Lock"),
    CTL_BEDTIME("Bedtime & wake"),
    CTL_ALARMS("Alarms"),
    CTL_WORKOUT("Workout plans"),
    CTL_STUDY("Study & school"),
    CTL_LIMITS("App limits & lock windows"),
    MY_ALARMS("My alarms"),
    MY_LIMITS("App limits & lock windows"),
    NEXT("Now and next"),
    MY_TASKS("My Tasks"),
}

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
internal fun dayLabel(s: String): String {
    val d = runCatching { LocalDate.parse(s) }.getOrNull() ?: return s
    val today = Clock.today()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(dayFmt)
    }
}

/**
 * Counts changes to settings that another screen shows in a row ("Study: 90 min a day"). The tabs stay
 * built, so without this the row keeps the old value until the app is opened again.
 */
internal object SettingRows {
    val version = mutableIntStateOf(0)
    /** From any thread. */
    fun changed() = androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { version.intValue++ }
}

/**
 * Makes room for the keyboard under a page's own field. The window is edge to edge, so nothing else does. Only
 * while a field of the page has the focus and the page's window is in front: a sheet or dialog is its own
 * window and rises with the keyboard by itself (GlassSheet), so the page behind it must stay still.
 */
@Composable
internal fun Modifier.keyboardRoom(): Modifier {
    var typing by remember { mutableStateOf(false) }
    val front = LocalWindowInfo.current.isWindowFocused
    return onFocusChanged { typing = it.hasFocus }.then(if (typing && front) Modifier.imePadding() else Modifier)
}

internal fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

// ============================== small building blocks ==============================

@Composable
fun PageColumn(bottom: Dp, parts: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        // [parts]: they come in one after the other as the page opens.
        content = { if (parts) PartsColumn(16.dp) { content() } else content() },
    )
}

/**
 * A status line that comes and goes (working, done, an error) without the page jumping: it fades in
 * and out and the space eases open or closed. Empty [text] shows nothing.
 */
@Composable
fun NoteSlot(text: String, color: Color = Pal.dim) {
    // Kept while folding away, so the words don't vanish before the space closes.
    val last = remember { arrayOf(text to color) }
    if (text.isNotEmpty()) last[0] = text to color
    androidx.compose.animation.AnimatedVisibility(
        visible = text.isNotEmpty(),
        enter = androidx.compose.animation.fadeIn(tween(Motion.SWAP)) +
            androidx.compose.animation.expandVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
        exit = androidx.compose.animation.fadeOut(tween(Motion.SWAP * 2 / 3)) +
            androidx.compose.animation.shrinkVertically(tween(Motion.SWAP + 40, easing = Motion.Settle)),
    ) {
        Swap(last[0], Modifier.fillMaxWidth(), key = { it.first }) { (t, col) -> TideNote(t, col) }
    }
}

/** Asks for a typed reason (appeals, sick days, unlocks…). */
@Composable
fun ReasonDialog(
    title: String,
    info: String,
    confirm: String,
    onDismiss: () -> Unit,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
    onSend: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(info, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                extra?.invoke(this)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(300) },
                    label = { Text("Reason") },
                    minLines = 2,
                    shape = Corners.field,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            GlassTextButton(onClick = { onSend(text) }, enabled = text.trim().length >= 3) { Text(confirm) }
        },
        dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun pickTime(c: Context, initial: Int, onPick: (Int) -> Unit) = showTimePicker(c, initial, onPick)

// ============================== Today ==============================
// Today lives in Today.kt (commitments first, then app time left).

@Composable
internal fun Chevron() = TideChevron()

fun ago(t: Long): String {
    val m = (Clock.ms() - t) / 60_000
    return when {
        t == 0L -> "never"
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}
