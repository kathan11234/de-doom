package com.dedoom.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The screen you see instead of a locked app. */
class BlockActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PKG = "pkg"
        const val EXTRA_LABEL = "label"
        const val EXTRA_MODE = "mode"

        private val INSTEAD = listOf(
            "Do 10 push-ups right now 💪",
            "Drink some water and lie down 😴",
            "Write tomorrow's 3 tasks on paper 📝",
            "Read 5 ACCA flashcards 📚",
            "Say goodnight to your partner and put the phone away 💬",
            "Plug the phone in across the room 🔌",
        )
    }

    private val pkg = mutableStateOf("")
    private val label = mutableStateOf("")
    private val mode = mutableStateOf(LockMode.HARD)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        read(intent)
        onBackPressedDispatcher.addCallback(this) { goHome() }
        setContent { DeDoomTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent)
    }

    private fun read(i: Intent) {
        pkg.value = i.getStringExtra(EXTRA_PKG) ?: ""
        label.value = i.getStringExtra(EXTRA_LABEL) ?: "This app"
        mode.value = runCatching { LockMode.valueOf(i.getStringExtra(EXTRA_MODE) ?: "") }.getOrDefault(LockMode.HARD)
    }

    private fun goHome() {
        startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    private fun usePass() {
        if (Night.startPass(this)) {
            packageManager.getLaunchIntentForPackage(pkg.value)?.let { startActivity(it) }
            finish()
        }
    }

    @Composable
    private fun Screen() {
        rememberTicker()
        val tip = remember { INSTEAD.random() }
        val night = Night.isNight(this)
        val info = Night.passInfo(this)

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("🔒", fontSize = 64.sp)
                Spacer(Modifier.height(12.dp))
                Text(
                    "${label.value} is locked",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (night) "It's after your cutoff. It opens again after your morning check."
                    else "Your night lock just ended. You can open it now.",
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(28.dp))

                Text("Instead:", color = Accent, fontWeight = FontWeight.Bold)
                Text(tip, textAlign = TextAlign.Center)
                Spacer(Modifier.height(28.dp))

                if (night && mode.value == LockMode.SOFT) {
                    if (info.allowed) {
                        Button(onClick = { usePass() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Quick pass: 5 min (${Night.MAX_PASSES - info.used} left tonight)")
                        }
                    } else {
                        val wait = if (info.waitMs > 0) " " + Night.fmtWait(info.waitMs) else ""
                        Text(info.reason + wait, textAlign = TextAlign.Center)
                    }
                    Spacer(Modifier.height(8.dp))
                } else if (night) {
                    Text(
                        "Quick passes never open this one at night.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedButton(onClick = { goHome() }, modifier = Modifier.fillMaxWidth()) {
                    Text("OK, go to home screen")
                }
            }
        }
    }
}
