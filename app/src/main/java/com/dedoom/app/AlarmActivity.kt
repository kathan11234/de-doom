package com.dedoom.app

import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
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
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

/** Quiet alarm: soft sound + vibration, one tap to stop, then the wake check. */
class AlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var test = false
    /** An alarm of one's own (build 61): its label, and no wake check after Stop. Null: the morning alarm. */
    private var own: String? = null
    private var ownId: String? = null
    /** When the ringing gave up by itself (0: it still rings). */
    private val endedAt = mutableLongStateOf(0L)

    companion object {
        const val EXTRA_LABEL = "alarm_label"
    }

    // On screen: auto-update waits (Updater.autoTick).
    override fun onStart() {
        super.onStart()
        Foreground.started()
    }

    override fun onStop() {
        super.onStop()
        Foreground.stopped()
    }

    // singleTask: a later alarm comes back to this screen. Start over, so it rings again and an old
    // screen is never reused. The alarm that rings now, opened again from its notification, just rings on.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val same = intent.getStringExtra(UserAlarms.EXTRA_ID) == ownId && intent.getBooleanExtra(Scheduler.EXTRA_TEST, false) == test
        if (same && endedAt.longValue == 0L && !isFinishing) return
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        test = intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)
        ownId = intent.getStringExtra(UserAlarms.EXTRA_ID)
        own = ownId?.let { intent.getStringExtra(EXTRA_LABEL) ?: "Alarm" }
        // Opened with the Alarms switch off (a stale notification, or the switch turned off meanwhile): no sound.
        if (!AlarmPlan.mayRing(Alarms.on(this))) {
            Notif.cancel(this, Notif.ID_ALARM)
            finish()
            return
        }

        Alarms.ringingStarted(this)
        startRinging()
        // Gave up ringing: its notification goes too (the wake check is still on Today), and the display may go dark.
        handler.postDelayed({
            stopRinging()
            Notif.cancel(this, Notif.ID_ALARM)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            endedAt.longValue = Clock.ms()
        }, Night.RING_MAX_MS)
        // Back does nothing: the only way out is the button.
        onBackPressedDispatcher.addCallback(this) { }

        setContent {
            DeDoomTheme {
                Surface(Modifier.fillMaxSize().spaceWallpaper(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
                    Column(
                        Modifier.spaceHeroScreen(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(if (own != null) "⏰" else "☀️", fontSize = 72.sp)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            own ?: "Good morning",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        val ended = endedAt.longValue
                        Text(
                            when {
                                ended > 0 -> "The alarm ended at ${Night.fmtTime(ended)}." + if (own == null) " Then walk ${Night.STEPS_NEEDED} steps." else ""
                                own != null -> Night.fmtTime(androidx.compose.runtime.remember { Clock.ms() })
                                else -> "Then walk ${Night.STEPS_NEEDED} steps within 3 minutes."
                            },
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(40.dp))
                        // Big glass target in the Start finish with a green wash, same 64 dp height as before.
                        val source = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        androidx.compose.foundation.layout.Box(
                            Modifier
                                .fillMaxWidth()
                                .pressBounce(source)
                                .height(64.dp)
                                .glassFace(androidx.compose.foundation.shape.CircleShape, tint = Pal.green.copy(alpha = 0.18f))
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .clickable(source, GlassFocusIndication, role = androidx.compose.ui.semantics.Role.Button) { stop() },
                            contentAlignment = Alignment.Center,
                        ) { Text("Stop alarm", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Pal.greenInk) }
                    }
                }
            }
        }
    }

    private fun startRinging() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@AlarmActivity, uri)
                isLooping = true
                setVolume(0.25f, 0.25f) // quiet: don't wake the house
                prepare()
                start()
            }
        } catch (e: Exception) {
            player = null
        }
        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        @Suppress("DEPRECATION")
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 800), 0), attrs)
    }

    private fun stopRinging() {
        player?.runCatching { stop(); release() }
        player = null
        vibrator?.cancel()
    }

    private fun stop() {
        stopRinging()
        if (own != null) {
            Notif.cancel(this, Notif.ID_ALARM)
            // An alarm of one's own: no wake check, unless it covered a wake alarm still waiting for its Stop.
            if (Night.ownAlarmStopped(this)) openCheck()
            finish()
            return
        }
        // Only this morning's alarm: an old screen stopped at night must not move today's wake deadline.
        if (!test && Night.wakeCheckOpen(this)) Store.setAlarmStop(this, Clock.today(), Clock.ms())
        Notif.cancel(this, Notif.ID_ALARM)
        openCheck()
        finish()
    }

    private fun openCheck() = startActivity(
        Intent(this, WakeCheckActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Scheduler.EXTRA_TEST, test)
    )

    /** The Alarms switch was turned off while this rings: stop now and close, without starting the wake check. */
    internal fun silence() {
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        Notif.cancel(this, Notif.ID_ALARM)
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        Alarms.ringingEnded(this)
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        super.onDestroy()
    }
}
