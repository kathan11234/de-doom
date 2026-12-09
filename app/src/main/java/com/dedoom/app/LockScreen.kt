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
    fun why(c: Context, v: Verdict): Pair<String, String> = when (v.why) {
        Why.PENALTY -> "⚖️" to "Penalty: ${v.note}"
        Why.LIMIT -> "⏳" to "Daily limit reached: ${v.note}"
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
        Why.LIMIT -> "The daily count resets at 5:00 am."
        else -> null
    }

    /** Quick pass line for a soft night lock: (can start, text). */
    fun pass(c: Context): Pair<Boolean, String> {
        val info = Night.passInfo(c)
        return if (info.allowed) true to "Quick pass: ${Night.PASS_MS / 60_000} min (${Night.MAX_PASSES - info.used} left tonight)"
        else false to info.reason + if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
    }

    /** Why an app that is normally locked at night is open right now (preview only). */
    fun openBecause(c: Context): String {
        val now = Clock.ms()
        return when {
            Rules.sosActive(c) -> "Emergency unlock · ${Night.fmtWait(Rules.sosUntil(c) - now)} left"
            Night.passActive(c) -> "Quick pass · ${Night.fmtWait(Store.passUntil(c) - now)} left"
            Rules.extraActive(c) -> "Extra time from ${Sync.partnerName(c)} · ${Night.fmtWait(Rules.extraUntil(c) - now)} left"
            Rules.unlockActive(c) -> "Bonus hour · ${Night.fmtWait(Rules.unlockUntil(c) - now)} left"
            !Night.isNight(c) -> "Day: no night lock"
            else -> "Not locked"
        }
    }
}

/**
 * Test builds only: the lock screen for a Quick Peek app, drawn inside the app with the same text and
 * the same actions (quick pass, emergency unlock with a reason). The real one is an overlay from the
 * lock guard, which stays off in tests, so nothing is actually locked or opened here.
 */
@Composable
fun LockPreviewPage(bottom: Dp) {
    val c = LocalContext.current
    rememberTicker()
    Sync.version.intValue
    var v by remember { mutableIntStateOf(0) }
    v.hashCode()
    var sos by remember { mutableStateOf(false) }
    val pkg = "com.instagram.android"
    val label = "Instagram"

    PageColumn(bottom) {
        Note("Test build: the lock screen for $label (a Quick Peek app), shown inside de-doom. On a real phone it covers the app; here the lock guard is off, so nothing is locked or opened.")
        val verdict = Locks.appBlocked(c, pkg)
        GroupCard(null) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (verdict == null) {
                    Text("$label is open", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = Good)
                    Text(LockCopy.openBecause(c), style = MaterialTheme.typography.bodyLarge, color = TextMain)
                } else if (!sos) {
                    val (icon, why) = LockCopy.why(c, verdict)
                    Text(icon, style = MaterialTheme.typography.displaySmall)
                    Text("$label is locked", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
                    Text(why, style = MaterialTheme.typography.bodyLarge, color = TextSecondary)
                    LockCopy.reset(c, verdict)?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = TextMain) }
                    if (verdict.why == Why.NIGHT && verdict.mode == LockMode.SOFT) {
                        val (can, line) = LockCopy.pass(c)
                        if (can) Btn(line, Modifier.fillMaxWidth()) {
                            if (Night.startPass(c)) Sync.changed(c)
                            v++
                        } else Text(line, style = MaterialTheme.typography.bodyLarge, color = Accent)
                    } else if (verdict.why == Why.NIGHT) {
                        Text("Quick passes never open this one at night.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                    Btn("Emergency unlock", Modifier.fillMaxWidth(), filled = false) { sos = true }
                    Text("Opens every lock now. Your partner judges it later.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                } else {
                    SosForm(onDone = { sos = false; v++ })
                }
            }
        }
    }
}

@Composable
private fun SosForm(onDone: () -> Unit) {
    val c = LocalContext.current
    var minutes by remember { mutableIntStateOf(15) }
    var reason by remember { mutableStateOf("") }
    Text("Emergency unlock", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = TextMain)
    Text(
        "Every app and call opens now, penalties included. Your partner judges it later: if it wasn't an emergency, that's 3 penalties.",
        style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
    )
    Buttons {
        listOf(15, 30, 60).forEach { m -> Btn("$m min", filled = m == minutes) { minutes = m } }
    }
    OutlinedTextField(
        value = reason,
        onValueChange = { reason = it.take(300) },
        label = { Text("Reason (needed)") },
        minLines = 2,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Buttons {
        Btn("Unlock now") {
            if (reason.trim().length < 3) {
                Toast.makeText(c, "Write a short reason first.", Toast.LENGTH_SHORT).show()
            } else {
                Rules.requestUnlock(c, reason, minutes)
                onDone()
            }
        }
        Btn("Back", filled = false) { onDone() }
    }
}
