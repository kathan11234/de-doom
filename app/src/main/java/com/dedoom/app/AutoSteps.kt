package com.dedoom.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import java.time.LocalDate

/**
 * Steps and jog minutes counted all day by the lock guard, with no session (build 67; rules in [StepCore]).
 * Only counts are kept: steps and jog minutes per day, never where or when exactly. Needs Physical activity.
 * Android may hold the readings back while the phone sleeps; the step total still comes out right, and jog
 * minutes are then judged by the average pace (StepCore).
 */
object AutoSteps : SensorEventListener {
    private const val K_STATE = "step_state"
    /** Readings may wait this long in the sensor's own memory, so the phone isn't woken for every step. */
    private const val BATCH_US = 5 * 60 * 1_000_000
    private const val FLUSH_MS = 30_000L

    fun stepsKey(d: LocalDate) = "auto_steps_$d"
    fun jogKey(d: LocalDate) = "auto_jog_$d"
    private fun doneKey(d: LocalDate) = "auto_done_$d"

    private var app: Context? = null
    private var state: StepState? = null
    private var day: LocalDate? = null
    private var steps = 0L
    private var jog = 0
    private var lastFlush = 0L

    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    /** Called when the lock guard starts. False when there's no step sensor or no Physical activity permission. */
    fun start(c: Context): Boolean {
        if (app != null) return true
        if (!allowed(c)) return false
        val sm = c.getSystemService(SensorManager::class.java) ?: return false
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return false
        app = c.applicationContext
        state = Db.getObj(c, K_STATE, StepState.serializer()) ?: StepState()
        val ok = runCatching { sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, BATCH_US) }.getOrDefault(false)
        if (!ok) app = null
        return ok
    }

    fun stop(c: Context) {
        flush()
        runCatching { c.getSystemService(SensorManager::class.java)?.unregisterListener(this) }
        app = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        val c = app ?: return
        // The reading's own time (it may have waited in the sensor), as a wall-clock time.
        val at = Clock.ms() - (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000L
        val d = Rules.activityDay(Night.fromMillis(at))
        if (day != null && d != day) flush()
        day = d
        // A running workout session counts its own jog minutes.
        val r = StepCore.add(state ?: StepState(), e.values[0].toLong(), at, jog = WorkoutService.type == null)
        state = r.state
        steps += r.steps
        jog += r.jogMin
        if (r.jogMin > 0 || Clock.ms() - lastFlush >= FLUSH_MS) {
            flush()
            runCatching { checkDone(c, d) }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun flush() {
        val c = app ?: return
        lastFlush = Clock.ms()
        state?.let { Db.setObj(c, K_STATE, StepState.serializer(), it) }
        val d = day ?: return
        if (steps > 0) Db.setInt(c, stepsKey(d), (Db.int(c, stepsKey(d)) + steps).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (jog > 0) Db.setInt(c, jogKey(d), Db.int(c, jogKey(d)) + jog)
        steps = 0
        jog = 0
    }

    /** The day's workout done by what was counted all day: noted once, like a finished session. */
    private fun checkDone(c: Context, d: LocalDate) {
        if (Db.bool(c, doneKey(d)) || !Workout.done(c, d)) return
        Db.setBool(c, doneKey(d), true)
        // Already done by a session: that session logged it.
        if (Schedule.doneAt(c, RoutineId.WORKOUT, d) > 0) return
        Schedule.noteDone(c, RoutineId.WORKOUT, d)
        val plan = Workout.dayPlan(c, d)
        val what = plan.items.filter { it.type == WType.STEPS || it.type == WType.JOG }
            .joinToString(" · ") { Workout.fmt(it.type, Workout.progress(c, d, it.type)) }
        Store.log(c, "WORKOUT", (what.ifEmpty { "Workout" }) + ", counted all day")
        Sync.changed(c)
    }
}
