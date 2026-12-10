package com.dedoom.app

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What a lock screen says. Shared by the real lock screen (BlockOverlay) and the test-build preview. */
object LockCopy {
    const val SOS_LINE = "Needs a reason. Opens every lock now; your partner reviews it later."
    const val SOS_INFO = "Every app and call opens now, penalties included. Your partner reviews it later: " +
        "if it wasn't an emergency, your streak is lost and they may pick one penalty from your own list."
    const val NOT_LINKED = "Asking for more time needs the partner link (Settings › Partner link)."

    fun why(c: Context, v: Verdict): Pair<String, String> = when (v.why) {
        Why.PENALTY -> "⚖️" to "Penalty: ${v.note}"
        Why.LIMIT -> "⏳" to "Daily limit used up: ${v.note}"
        Why.STUDY -> "📚" to "You're studying until ${Night.fmtTime(Study.until(c))}. " +
            "Trying a locked app added ${Study.ADD_MIN} minutes."
        Why.NIGHT -> "🔒" to "It's after your cutoff."
    }

    /** When this lock lifts by itself, or null when the reason already says it. */
    fun reset(c: Context, v: Verdict): String? = when (v.why) {
        Why.NIGHT -> {
            val end = Night.autoEnd(c, Night.morningOf(Night.now()))
            "Opens again after your morning check, or by itself at ${Night.fmtTime(Night.millis(end))}."
        }
        Why.LIMIT -> "Your daily time resets at ${Limits.resetText()}."
        else -> null
    }

    /** Quick pass line for a soft night lock: (can start, text). */
    fun pass(c: Context): Pair<Boolean, String> {
        val info = Night.passInfo(c)
        return if (info.allowed) true to "Quick pass: ${Night.PASS_MS / 60_000} min (${Night.MAX_PASSES - info.used} left tonight)"
        else false to info.reason + if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
    }

    /** Peek line for a used-up daily limit: (can start, text). Every 20 minutes, no approval. */
    fun peek(c: Context): Pair<Boolean, String> {
        val s = Limits.peek(c)
        return if (s.available) true to "Peek for ${Plan.PEEK_MS / 60_000} min"
        else false to Limits.peekLine(c)
    }

    fun askInfo(label: String, target: String): String =
        (if (target == Request.MORE_NIGHT) "Your partner gets a request for more time on the night lock."
        else "Your partner gets a request for more time on $label.") +
            " It stays locked until they approve; then the minutes start."

    fun waitingLine(r: Request): String =
        "Waiting for approval: ${r.minutes} more min, asked at ${Night.fmtTime(r.at)}. Stays locked until then."

    /** Why an app that is normally locked at night is open right now (preview only). */
    fun openBecause(c: Context): String {
        val now = Clock.ms()
        return when {
            Rules.sosActive(c) -> "Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - now)} left"
            Night.passActive(c) -> "Quick pass · ${Night.fmtWait(Store.passUntil(c) - now)} left"
            Rules.extraActive(c) -> "Extra time from ${Roles.PARTNER_MID} · ${Night.fmtWait(Rules.extraUntil(c) - now)} left"
            Rules.unlockActive(c) -> "Bonus hour · ${Night.fmtWait(Rules.unlockUntil(c) - now)} left"
            !Night.isNight(c) -> "Day: no night lock"
            else -> "Not locked"
        }
    }
}

/**
 * Test builds only: the lock screens, drawn inside the app with the same text and the same actions
 * (quick pass, peek, asking for more time, emergency unlock with a reason). The real one is an
 * overlay from the lock guard, which stays off in tests, so nothing is actually locked or opened.
 * Shows a Quick Peek app at night, and every app whose daily limit is on.
 */
@Composable
fun LockPreviewPage(bottom: Dp) {
    val c = LocalContext.current
    rememberTicker()
    Sync.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    val changed: () -> Unit = { v++ }

    PageColumn(bottom) {
        Note("Test build: lock screens shown inside de-doom. On a real phone they cover the app; here the lock guard is off, so nothing is locked or opened.")
        TideHeader("Night lock · Quick Peek app")
        LockPanel("com.instagram.android", "Instagram", Request.MORE_NIGHT, changed)
        TideHeader("Daily limits")
        val limits = Limits.rows(c)
        if (limits.isEmpty()) {
            TideGroup(null) { TideNote("No daily limit is on right now. (Test builds: launch with --es seed limit for a synthetic one.)") }
        }
        limits.forEach { r -> LockPanel(r.pkg, r.label, r.pkg, changed) }
    }
}

@Composable
private fun LockPanel(pkg: String, label: String, moreTarget: String, changed: () -> Unit) {
    val c = LocalContext.current
    // Its own ticker and counter: the panel's inputs rarely change, so Compose would otherwise skip
    // it and freeze the peek and pass countdowns (and not show a peek that just started).
    rememberTicker()
    var local by remember { mutableIntStateOf(0) }
    local.hashCode()
    val bump: () -> Unit = { local++; changed() }
    var mode by remember(pkg) { mutableStateOf("lock") }
    val verdict = Locks.appBlocked(c, pkg)
    TideGroup(null) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                verdict == null -> {
                    Text("$label is open", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TideDone)
                    val why = when {
                        Limits.peekOpenFor(c, pkg) -> Limits.peekLine(c)
                        else -> Limits.rows(c).firstOrNull { it.pkg == pkg }?.let { "${Plan.inText(it.leftSec * 1000L)} left today" } ?: LockCopy.openBecause(c)
                    }
                    Text(why, style = MaterialTheme.typography.bodyLarge, color = TideText)
                }
                mode == "sos" -> SosForm(onDone = { mode = "lock"; bump() })
                mode == "ask" -> AskForm(moreTarget, if (verdict.why == Why.LIMIT) label else "the night lock", onDone = { mode = "lock"; bump() })
                else -> {
                    val (icon, why) = LockCopy.why(c, verdict)
                    Text(icon, style = MaterialTheme.typography.displaySmall)
                    Text("$label is locked", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TideText)
                    Text(why, style = MaterialTheme.typography.bodyLarge, color = TideDim)
                    LockCopy.reset(c, verdict)?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = TideText) }
                    when (verdict.why) {
                        Why.LIMIT -> {
                            val (can, line) = LockCopy.peek(c)
                            if (can) TideButton(line, Modifier.fillMaxWidth()) { Limits.startPeek(c, verdict.target.ifEmpty { pkg }); bump() }
                            else Text(line, style = MaterialTheme.typography.bodyLarge, color = TideAccent)
                            Text("No approval needed.", style = MaterialTheme.typography.bodyMedium, color = TideDim)
                            AskLine(verdict.target.ifEmpty { pkg }) { mode = "ask" }
                        }
                        Why.NIGHT -> {
                            if (verdict.mode == LockMode.SOFT) {
                                val (can, line) = LockCopy.pass(c)
                                if (can) TideButton(line, Modifier.fillMaxWidth()) { if (Night.startPass(c)) Sync.changed(c); bump() }
                                else Text(line, style = MaterialTheme.typography.bodyLarge, color = TideAccent)
                            } else {
                                Text("Quick passes never open this one at night.", style = MaterialTheme.typography.bodyMedium, color = TideDim)
                            }
                            AskLine(Request.MORE_NIGHT) { mode = "ask" }
                        }
                        else -> {}
                    }
                    TideButton("Emergency unlock", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY) { mode = "sos" }
                    Text(LockCopy.SOS_LINE, style = MaterialTheme.typography.bodyMedium, color = TideDim)
                }
            }
        }
    }
}

@Composable
private fun AskLine(target: String, onAsk: () -> Unit) {
    val c = LocalContext.current
    val pending = Limits.pendingMore(c, target)
    when {
        pending != null -> Text(LockCopy.waitingLine(pending), style = MaterialTheme.typography.bodyLarge, color = TideAccent)
        !Link.paired(c) -> Text(LockCopy.NOT_LINKED, style = MaterialTheme.typography.bodyMedium, color = TideDim)
        else -> TideButton("Ask for approval", Modifier.fillMaxWidth(), style = TideButtonStyle.SECONDARY, onClick = onAsk)
    }
}

@Composable
private fun AskForm(target: String, label: String, onDone: () -> Unit) {
    val c = LocalContext.current
    var minutes by remember { mutableIntStateOf(15) }
    Text("Ask for more time", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TideText)
    Text(LockCopy.askInfo(label, target), style = MaterialTheme.typography.bodyMedium, color = TideDim)
    TideButtons { listOf(15, 30).forEach { m -> TideSelect("$m min", minutes == m, { minutes = m }) } }
    TideButton("Send request", Modifier.fillMaxWidth()) {
        Rules.requestMoreTime(c, target, if (target == Request.MORE_NIGHT) "Night lock" else label, minutes)
        Toast.makeText(c, "Asked. It stays locked until it's approved.", Toast.LENGTH_SHORT).show()
        onDone()
    }
    TideButton("Back", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { onDone() }
}

@Composable
private fun SosForm(onDone: () -> Unit) {
    val c = LocalContext.current
    var minutes by remember { mutableIntStateOf(15) }
    var reason by remember { mutableStateOf("") }
    Text("Emergency unlock", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TideText)
    Text(LockCopy.SOS_INFO, style = MaterialTheme.typography.bodyMedium, color = TideDim)
    TideButtons { listOf(15, 30, 60).forEach { m -> TideSelect("$m min", m == minutes, { minutes = m }) } }
    OutlinedTextField(
        value = reason,
        onValueChange = { reason = it.take(300) },
        label = { Text("Reason (needed)") },
        minLines = 2,
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TideText, unfocusedTextColor = TideText,
            focusedBorderColor = TideMint, unfocusedBorderColor = TideDim,
            focusedLabelColor = TideMint, unfocusedLabelColor = TideDim, cursorColor = TideMint,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    TideButton("Unlock now", Modifier.fillMaxWidth(), enabled = reason.trim().length >= 3) {
        if (reason.trim().length < 3) {
            Toast.makeText(c, "Write a short reason first.", Toast.LENGTH_SHORT).show()
        } else {
            Rules.requestUnlock(c, reason, minutes)
            onDone()
        }
    }
    TideButton("Back", Modifier.fillMaxWidth(), style = TideButtonStyle.QUIET) { onDone() }
}
