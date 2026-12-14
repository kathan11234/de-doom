package com.dedoom.app

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

/** Walk 60 steps to prove you're up. Colour and apps come back when it's done. */
class WakeCheckActivity : ComponentActivity(), SensorEventListener {
    private val steps = mutableIntStateOf(0)
    private val done = mutableStateOf(false)
    private val noSensor = mutableStateOf(false)
    private var counterBase = -1f
    private var sensors: SensorManager? = null
    private var test = false

    private val askPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startSensor() }

    // On screen: auto-update waits (Updater.autoTick).
    override fun onStart() {
        super.onStart()
        Foreground.started()
    }

    override fun onStop() {
        super.onStop()
        Foreground.stopped()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        test = intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)

        setContent { DeDoomTheme { Screen() } }

        if (checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            startSensor()
        } else {
            askPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    private fun startSensor() {
        val sm = getSystemService(SensorManager::class.java)
        sensors = sm
        val detector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val counter = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        when {
            detector != null -> sm.registerListener(this, detector, SensorManager.SENSOR_DELAY_FASTEST)
            counter != null -> sm.registerListener(this, counter, SensorManager.SENSOR_DELAY_FASTEST)
            else -> noSensor.value = true
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (done.value) return
        when (e.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> steps.intValue += 1
            Sensor.TYPE_STEP_COUNTER -> {
                if (counterBase < 0) counterBase = e.values[0]
                steps.intValue = (e.values[0] - counterBase).toInt()
            }
        }
        if (steps.intValue >= Night.STEPS_NEEDED) finishCheck()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun finishCheck() {
        done.value = true
        sensors?.unregisterListener(this)
        if (!test) {
            Night.completeWakeCheck(this)
            Store.setTestNightUntil(this, 0)
        }
        Enforcer.apply(this)
        Scheduler.scheduleAll(this)
    }

    override fun onDestroy() {
        sensors?.unregisterListener(this)
        super.onDestroy()
    }

    @androidx.compose.runtime.Composable
    private fun Screen() {
        rememberTicker()
        val today = Clock.today()
        val alarmDay = Night.isAlarmDay(this, today) && !test
        val left = Night.wakeDeadline(this, today) - Clock.ms()

        Surface(Modifier.fillMaxSize().spaceWallpaper(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
            Column(
                Modifier.spaceHeroScreen(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (done.value) {
                    Text("🌈", fontSize = 72.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "You're up. Colour is back.",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(32.dp))
                    TideButton("Open de-doom", Modifier.fillMaxWidth()) {
                        startActivity(Intent(this@WakeCheckActivity, MainActivity::class.java))
                        finish()
                    }
                } else {
                    Text(
                        "Wake check",
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("Walk ${Night.STEPS_NEEDED} steps. Keep this screen open.", textAlign = TextAlign.Center, color = TideDim)
                    Spacer(Modifier.height(24.dp))
                    val got = steps.intValue.coerceAtMost(Night.STEPS_NEEDED)
                    FrostRing(
                        (got / Night.STEPS_NEEDED.toFloat()).coerceIn(0f, 1f),
                        Modifier.semantics(mergeDescendants = true) { contentDescription = "$got of ${Night.STEPS_NEEDED} steps" },
                        size = 232.dp,
                    ) {
                        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("$got / ${Night.STEPS_NEEDED}", fontSize = 44.sp, fontWeight = FontWeight.Bold)
                            Text("steps", style = MaterialTheme.typography.titleMedium, color = TideDim)
                            if (alarmDay && left > 0) Text("${Night.fmtWait(left)} left", style = MaterialTheme.typography.bodyLarge, color = TideDim)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    // Status, not a button: the step sensor counts by itself.
                    if (!noSensor.value) {
                        Text(
                            "Keep walking",
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    when {
                        noSensor.value -> Text("This phone has no step sensor.", color = Bad)
                        alarmDay && left > 0 -> Text("On time if done in ${Night.fmtWait(left)}", color = TideDim)
                        alarmDay -> Text("Late, but finish it to get your colour back.", color = Bad)
                    }
                }
            }
        }
    }
}
