package com.dedoom.app

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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

/** Walk 60 steps to prove you're up. Night Lock ends when it's done. */
class WakeCheckActivity : ComponentActivity(), SensorEventListener {
    companion object {
        /** The check that is running, kept while its screen is closed ([WakeRun]). */
        private var run: WakeRun? = null
    }

    private val steps = mutableIntStateOf(0)
    private val done = mutableStateOf(false)
    private val noSensor = mutableStateOf(false)
    /** Step access was refused: say so instead of "Keep walking" forever. */
    private val denied = mutableStateOf(false)
    /** Finished outside the morning window: nothing was recorded. */
    private val outside = mutableStateOf(false)
    /** Finishing it ended the Night Lock (another lock, or none, may have been on). */
    private val lockEnded = mutableStateOf(false)
    private var sensors: SensorManager? = null
    private var test = false

    private val askPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startSensor() else denied.value = true }

    // On screen: auto-update waits (Updater.autoTick).
    override fun onStart() {
        super.onStart()
        Foreground.started()
        // Back from Settings with step access now allowed.
        if (denied.value && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            denied.value = false
            startSensor()
        }
    }

    override fun onStop() {
        super.onStop()
        Foreground.stopped()
    }

    // singleTask: reopened later, start a new check instead of showing the old one's result. This morning's running
    // check only comes back, wherever it was opened from.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val r = run
        if (!done.value && r != null && fresh(intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)) === r) return
        setIntent(intent)
        recreate()
    }

    private fun fresh(test: Boolean) = WakeRun.of(run, Clock.today(), test, Night.wakeCheckOpen(this))

    private var lastLive = 0L

    /**
     * The check's live alert (LiveNow): steps of 60 with a bar and "23/60" in the status bar chip, counting
     * down to the on-time deadline on alarm days. Gone once the check is done or the screen closes.
     */
    private fun postLive(force: Boolean = false) {
        if (done.value || !NotifStatus.liveOn(this)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastLive < 1000) return
        lastLive = now
        val today = Clock.today()
        val deadline = Night.wakeDeadline(this, today).takeIf { Night.isAlarmDay(this, today) && !test && it > Clock.ms() }
        val got = steps.intValue.coerceAtMost(Night.STEPS_NEEDED)
        val tap = android.app.PendingIntent.getActivity(
            this, 14,
            Intent(this, WakeCheckActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Scheduler.EXTRA_TEST, test),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = LiveNow.build(
            this, "🚶 Wake check",
            "$got of ${Night.STEPS_NEEDED} steps. " + (deadline?.let { "On time if done by ${Night.fmtTime(it)}." } ?: "Keep walking."),
            discreet = "Morning check: $got of ${Night.STEPS_NEEDED}.",
            whenMs = deadline, countDown = true,
            progress = got / Night.STEPS_NEEDED.toFloat(),
            chip = "$got/${Night.STEPS_NEEDED}",
        ).setContentIntent(tap).build()
        LiveNow.notify(this, LiveNow.ID_WAKE, n)
    }

    private fun endLive() {
        if (!LiveNow.wakeCheckOn) return
        LiveNow.wakeCheckOn = false
        runCatching { Notif.cancel(this, LiveNow.ID_WAKE) }
        runCatching { LiveNow.refresh(this) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        test = intent.getBooleanExtra(Scheduler.EXTRA_TEST, false)
        run = fresh(test).also { it.pause(); steps.intValue = it.steps }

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
        if (!noSensor.value) {
            // The check takes one of the two live alert places: the timed ones make room.
            LiveNow.wakeCheckOn = true
            runCatching { LiveNow.refresh(this) }
            postLive(force = true)
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (done.value) return
        // Steps from before the morning's window (or another day) never count for it.
        val r = fresh(test).also { run = it }
        when (e.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> r.step()
            Sensor.TYPE_STEP_COUNTER -> r.counter(e.values[0])
        }
        steps.intValue = r.steps
        if (steps.intValue >= Night.STEPS_NEEDED) finishCheck() else postLive()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun finishCheck() {
        done.value = true
        run = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensors?.unregisterListener(this)
        endLive()
        if (!test) {
            if (Night.wakeCheckOpen(this)) {
                val locked = Night.isNight(this)
                Night.completeWakeCheck(this)
                Store.setTestNightUntil(this, 0)
                lockEnded.value = locked && !Night.isNight(this)
            } else outside.value = true
        }
        Enforcer.apply(this)
        Scheduler.scheduleAll(this)
    }

    override fun onDestroy() {
        sensors?.unregisterListener(this)
        endLive()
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
                if (done.value && outside.value) {
                    Text(
                        "Not morning yet",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text("Wake checks count from 4 am (or your alarm) until noon. Nothing was recorded.", textAlign = TextAlign.Center, color = Pal.dim)
                    Spacer(Modifier.height(32.dp))
                    TideButton("Close", Modifier.fillMaxWidth()) { finish() }
                } else if (done.value) {
                    Text("☀️", fontSize = 72.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (lockEnded.value) "You're up. Night Lock is off." else "You're up.",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    if (!test) Night.skippedAlarm(this@WakeCheckActivity)?.let {
                        Text("Your ${Night.fmtTime(Night.millis(it))} alarm won't ring today.", textAlign = TextAlign.Center, color = Pal.dim)
                    }
                    Spacer(Modifier.height(32.dp))
                    TideButton(if (Discreet.on(this@WakeCheckActivity)) "Open the app" else "Open de-doom", Modifier.fillMaxWidth()) {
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
                    Text("Walk ${Night.STEPS_NEEDED} steps. Keep this screen open.", textAlign = TextAlign.Center, color = Pal.dim)
                    Spacer(Modifier.height(24.dp))
                    val got = steps.intValue.coerceAtMost(Night.STEPS_NEEDED)
                    FrostRing(
                        (got / Night.STEPS_NEEDED.toFloat()).coerceIn(0f, 1f),
                        Modifier.semantics(mergeDescendants = true) { contentDescription = "$got of ${Night.STEPS_NEEDED} steps" },
                        size = 232.dp,
                    ) {
                        Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("$got / ${Night.STEPS_NEEDED}", fontSize = 44.sp, fontWeight = FontWeight.Bold)
                            Text("steps", style = MaterialTheme.typography.titleMedium, color = Pal.dim)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    // Status, not a button: the step sensor counts by itself.
                    if (!noSensor.value && !denied.value) {
                        Text(
                            "Keep walking",
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    when {
                        denied.value -> {
                            Text("Step counting is off. Allow Physical activity for de-doom to count your steps.", textAlign = TextAlign.Center, color = Pal.bad)
                            Spacer(Modifier.height(16.dp))
                            TideButton("Open settings", Modifier.fillMaxWidth()) {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                            }
                        }
                        noSensor.value -> Text("This phone has no step sensor.", color = Pal.bad)
                        alarmDay && left > 0 -> Text("On time until ${Night.fmtTime(Night.wakeDeadline(this@WakeCheckActivity, today))}", color = Pal.dim)
                        alarmDay -> Text(if (Night.isNight(this@WakeCheckActivity)) "Late, but finish it to end Night Lock." else "Late.", color = Pal.bad)
                    }
                }
            }
        }
    }
}
