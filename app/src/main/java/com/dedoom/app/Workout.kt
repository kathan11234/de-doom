package com.dedoom.app

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate
import kotlin.math.sqrt

/** The workout plan and what was done each day. No camera: sensors only. */
object Workout {
    /** Mine: any ONE of these a day. Minimum per week, then a no-penalty goal back to the old routine. */
    val PRESET_ANY = WorkoutPlan(
        all = false,
        items = listOf(
            WItem(WType.PUSHUPS, listOf(20, 25, 30, 30), listOf(20, 25, 30, 30, 30, 30, 30, 30)),
            WItem(WType.JOG, listOf(15, 20, 25, 30), listOf(15, 20, 25, 30, 35, 40, 45, 50)),
            WItem(WType.ROPE, listOf(2000, 3000, 4000, 5000), listOf(2000, 3000, 4000, 5000, 6000, 7500, 9000, 10000)),
        ),
    )

    /** All of these a day; squats grow week by week. */
    val PRESET_ALL = WorkoutPlan(
        all = true,
        items = listOf(
            WItem(WType.PUSHUPS, listOf(5)),
            WItem(WType.SQUATS, listOf(5, 8, 10, 12, 15, 18, 20)),
        ),
    )

    private const val K_HIST = "workout_plan_from"

    /** The plan saved on this phone (what a backup holds). */
    private fun basePlan(c: Context): WorkoutPlan = Db.getObj(c, "workout_plan", WorkoutPlan.serializer()) ?: PRESET_ANY

    /** Plans that start on a given day (build 61): the owner's own change starts today, a partner's tomorrow. */
    fun planHist(c: Context): List<PlanFrom> = Db.getList(c, K_HIST, PlanFrom.serializer())

    /** The weekly plan in force on [d] (no one-off swap). */
    fun weeklyPlan(c: Context, d: LocalDate): WorkoutPlan = WorkoutCore.planFor(basePlan(c), planHist(c), d)

    /** The weekly plan in force today: what the Workout page edits. */
    fun plan(c: Context): WorkoutPlan = weeklyPlan(c, Rules.activityDay())

    /** A plan starting later than today, if one is waiting. */
    fun nextPlan(c: Context): PlanFrom? = planHist(c).filter { it.from > Rules.activityDay().toString() }.maxByOrNull { it.from }

    /** What counts on [d]: a one-off swap for that day, or the weekly plan. */
    fun dayPlan(c: Context, d: LocalDate): WorkoutPlan =
        DayPlan.once(c, RoutineId.WORKOUT, d)?.takeIf { it.kind == CtlCore.Once.SWAP }?.item?.let { WorkoutPlan(false, listOf(it)) }
            ?: weeklyPlan(c, d)

    /** The owner's own change: in force from today, with a line in Activity (free, but never hidden). */
    fun setPlan(c: Context, p: WorkoutPlan) {
        WorkoutCore.changeText(plan(c), p, week(c, Rules.activityDay()))?.let { Store.log(c, "GOAL", "Workout plan: $it") }
        Db.setObj(c, "workout_plan", WorkoutPlan.serializer(), p)
        Controls.ownChange(c, CtlCore.Own.WORKOUT_PLAN)
        Db.setList(c, K_HIST, PlanFrom.serializer(), WorkoutCore.addPlan(planHist(c), Rules.activityDay(), p))
        SettingRows.changed()
        Sync.changed(c)
    }

    /** A partner's change (partner controls): from [from] on, so it can never count an earlier day as done. */
    fun setPlanFrom(c: Context, from: LocalDate, p: WorkoutPlan) {
        Db.setList(c, K_HIST, PlanFrom.serializer(), WorkoutCore.addPlan(planHist(c), from, p))
        SettingRows.changed()
        Sync.changed(c)
    }

    /** Once a later plan has started, it becomes the saved plan (so a backup holds it). */
    fun promote(c: Context) {
        val now = plan(c)
        if (now != basePlan(c)) Db.setObj(c, "workout_plan", WorkoutPlan.serializer(), now)
    }

    fun week(c: Context, d: LocalDate) =
        ((d.toEpochDay() - Store.workoutStart(c).toEpochDay()) / 7).toInt().coerceAtLeast(0)

    /** The day's minimum for [item]: all its sets. */
    fun goal(c: Context, item: WItem, d: LocalDate): Int =
        WorkoutCore.total(item, week(c, d), Penalties.workoutFactor(c, d))

    fun stretch(c: Context, item: WItem, d: LocalDate): Int? =
        item.stretch.takeIf { it.isNotEmpty() }?.let { it[week(c, d).coerceAtMost(it.size - 1)] }

    /** What counts for [t] on [d]: workout sessions plus what was counted all day (steps, jog minutes). */
    fun progress(c: Context, d: LocalDate, t: WType) = sessionProgress(c, d, t) + auto(c, d, t)

    /** Workout sessions only (what [setProgress] saves). */
    fun sessionProgress(c: Context, d: LocalDate, t: WType) = Db.int(c, "w_${d}_$t")

    /** Counted all day with no session (build 67): steps, and jog minutes outside a session. */
    fun auto(c: Context, d: LocalDate, t: WType) = when (t) {
        WType.STEPS -> Db.int(c, AutoSteps.stepsKey(d))
        WType.JOG -> Db.int(c, AutoSteps.jogKey(d))
        else -> 0
    }

    fun setProgress(c: Context, d: LocalDate, t: WType, v: Int) {
        Db.setInt(c, "w_${d}_$t", v)
        // The time it first counted as done (shown to a partner the workout is shared with).
        if (done(c, d)) Schedule.noteDone(c, RoutineId.WORKOUT, d)
    }

    fun itemDone(c: Context, item: WItem, d: LocalDate) = progress(c, d, item.type) >= goal(c, item, d)

    fun done(c: Context, d: LocalDate): Boolean {
        val p = dayPlan(c, d)
        if (p.items.isEmpty()) return true
        return if (p.all) p.items.all { itemDone(c, it, d) } else p.items.any { itemDone(c, it, d) }
    }

    /** "3 × 10 push-ups or 20 min jog" for [d], one-off swap and a doubling penalty included. */
    fun todayText(c: Context, d: LocalDate): String {
        val f = Penalties.workoutFactor(c, d)
        return WorkoutCore.planText(dayPlan(c, d), week(c, d), f) + if (f > 1) " · doubled by a penalty" else ""
    }

    fun fmt(t: WType, v: Int) = when (t) {
        WType.JOG -> "$v min jog"
        WType.PLANK -> "$v s plank"
        else -> "$v ${t.title.lowercase()}"
    }

    /** "12 of 20 push-ups", "8 of 15 min jog". */
    fun ofGoal(t: WType, got: Int, goal: Int) = "$got of ${fmt(t, goal)}"

    fun summary(c: Context, d: LocalDate): String {
        val p = dayPlan(c, d)
        val parts = p.items.filter { progress(c, d, it.type) > 0 }.map { fmt(it.type, progress(c, d, it.type)) }
        return parts.joinToString(" · ").ifEmpty { "nothing yet" }
    }
}

/**
 * Counts a workout with the phone's sensors, also with the screen off (phone in a pocket):
 *  push-ups: proximity sensor, phone on the floor under your chest; every time you come down = 1
 *  squats: motion sensor, phone in a pocket
 *  jog: steps; a minute with 140+ steps counts as a jogging minute
 *  rope: steps, each jump = 1 skip
 *  plank: seconds with your face over the phone
 */
class WorkoutService : Service(), SensorEventListener {
    companion object {
        var type by mutableStateOf<WType?>(null)
            private set
        var count by mutableStateOf(0)
            private set
        var cadence by mutableStateOf(0)
            private set
        var startedAt by mutableStateOf(0L)
            private set
        var warning by mutableStateOf("")
            private set

        /** Counting is on hold: whatever the sensors see meanwhile is left out. */
        var paused by mutableStateOf(false)
            private set
        private var running: WorkoutService? = null

        private const val EXTRA = "type"

        fun togglePause() { running?.setPaused(!paused) }

        fun start(c: Context, t: WType) {
            val i = Intent(c, WorkoutService::class.java).putExtra(EXTRA, t.name)
            c.startForegroundService(i)
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, WorkoutService::class.java))
        }
    }

    private lateinit var sm: SensorManager
    private var wake: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private var day: LocalDate = Clock.today()
    private var base = 0

    // push-ups / plank
    private var near = false
    private var lastRep = 0L
    private var nearSince = 0L
    private var plankMs = 0L

    // squats
    private var smooth = SensorManager.GRAVITY_EARTH
    private var wentDown = 0L
    private var lastSquat = 0L

    // steps
    private var stepStart = -1f
    private var lastStepTotal = 0
    private var minuteStartSteps = 0

    // on hold
    /** Steps of this session before the last pause. */
    private var stepBase = 0
    private var minuteDue = 0L
    private var minuteLeft = 0L
    /** Time spent counting before the last pause, and since when it counts (time since start; 0: on hold). */
    private var activeMs = 0L
    private var activeFrom = 0L

    private fun active() = activeMs + if (activeFrom > 0) android.os.SystemClock.elapsedRealtime() - activeFrom else 0L

    /** Listens to the workout's sensor and keeps the phone awake: only while it counts. */
    private fun listen(t: WType) {
        if (wake?.isHeld != true) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dedoom:workout").apply { acquire(2 * 3600_000L) }
        sensorOf(t)?.let { sm.registerListener(this, it, if (t == WType.SQUATS) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI) }
        if (t == WType.PLANK) main.post(plankTick)
    }

    private fun quiet() {
        runCatching { sm.unregisterListener(this) }
        main.removeCallbacks(plankTick)
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    private fun sensorOf(t: WType): Sensor? = when (t) {
        WType.PUSHUPS, WType.PLANK -> sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        WType.SQUATS -> sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        WType.JOG, WType.ROPE -> sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        // Counted all day by the lock guard (AutoSteps), never as a session.
        WType.STEPS -> null
    }

    /** Counting stops and goes on as it was: steps in between and the rest of a jog minute are kept apart. */
    private fun setPaused(on: Boolean) {
        val t = type ?: return
        if (on == paused) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (on) {
            activeMs = active()
            activeFrom = 0
            quiet()
            near = false
            minuteLeft = (minuteDue - now).coerceIn(1_000, 60_000)
            main.removeCallbacks(minuteTick)
        } else {
            activeFrom = now
            // The step counter runs on meanwhile: its first reading now is where counting goes on.
            stepStart = -1f
            stepBase = lastStepTotal
            listen(t)
            // Half a movement from before doesn't finish one now.
            wentDown = 0L
            lastRep = Clock.ms()
            if (t == WType.JOG) nextMinute(minuteLeft)
        }
        paused = on
        LiveNow.beat.intValue++
        updateLive(force = true)
    }

    private fun nextMinute(ms: Long) {
        minuteDue = android.os.SystemClock.elapsedRealtime() + ms
        main.postDelayed(minuteTick, ms)
    }

    private val minuteTick = object : Runnable {
        override fun run() {
            val total = lastStepTotal
            val steps = total - minuteStartSteps
            minuteStartSteps = total
            cadence = steps
            if (type == WType.JOG && steps >= 140) bump(1)
            nextMinute(60_000)
        }
    }

    private val plankTick = object : Runnable {
        override fun run() {
            if (type == WType.PLANK && near && !paused) {
                plankMs += 1000
                bump(1)
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val t = intent?.getStringExtra(EXTRA)?.let { runCatching { WType.valueOf(it) }.getOrNull() }
        if (t == null || type != null) {
            // Android requires startForeground after startForegroundService, even to bail out.
            // A second start while one runs keeps the running one's alert.
            goForeground(type ?: t ?: WType.PUSHUPS)
            if (type == null) stopSelf()
            return START_NOT_STICKY
        }
        goForeground(t)
        sm = getSystemService(SensorManager::class.java)
        day = Rules.activityDay()
        base = Workout.sessionProgress(this, day, t)
        type = t
        count = 0
        cadence = 0
        warning = ""
        startedAt = Clock.ms()
        paused = false
        running = this
        activeFrom = android.os.SystemClock.elapsedRealtime()
        if (sensorOf(t) == null) warning = "This phone has no sensor for ${t.title.lowercase()}."
        listen(t)
        if (t == WType.JOG) nextMinute(60_000)
        Store.log(this, "WORKOUT_START", t.title)
        updateLive(force = true)
        // A workout takes one of the two live alert places: the timed ones make room.
        LiveNow.refresh(this)
        return START_NOT_STICKY
    }

    /** Today's goal for [t] in the day's plan, or null when it isn't in it. */
    private fun goalOf(t: WType): Int? =
        runCatching { Workout.dayPlan(this, day).items.firstOrNull { it.type == t }?.let { Workout.goal(this, it, day) } }.getOrNull()

    /**
     * The workout's live alert (LiveNow): today's count against the goal, with a bar and the count in the
     * status bar chip ("32/50"), and the time since it started. Before counting starts: "Counting".
     */
    private fun live(t: WType): Notification {
        val total = base + count + Workout.auto(this, day, t)
        val goal = goalOf(t)?.takeIf { it > 0 }
        val unit = when (t) {
            WType.JOG -> "min"
            WType.PLANK -> "s"
            else -> t.title.lowercase()
        }
        val text = when {
            type == null -> "Counting. Open the app to stop."
            paused -> "Paused at $total $unit. Open the app to go on."
            goal != null && total >= goal -> "Goal done: $total $unit today. Open the app to stop."
            goal != null -> "$total of $goal $unit today. Open the app to stop."
            else -> "$total $unit today. Open the app to stop."
        }
        return LiveNow.build(
            this, "💪 ${t.title}", text,
            discreet = "Activity in progress.",
            // The time spent so far, pauses left out; no clock while it is on hold.
            whenMs = if (paused) null else Clock.ms() - active(),
            progress = goal?.let { (total.toFloat() / it).coerceIn(0f, 1f) },
            chip = if (goal != null) "$total/$goal" else "$total",
            to = LiveNow.Go.WORKOUT,
        ).build()
    }

    private var lastLive = 0L

    /** Keeps the live alert's count current (at most once a second; the chip needn't follow every step). */
    private fun updateLive(force: Boolean = false) {
        val t = type ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastLive < 1000) return
        lastLive = now
        LiveNow.notify(this, Notif.ID_WORKOUT, live(t))
    }

    private fun goForeground(t: WType) {
        val n = live(t)
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(Notif.ID_WORKOUT, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } else {
            startForeground(Notif.ID_WORKOUT, n)
        }
    }

    private fun bump(n: Int) {
        val t = type ?: return
        if (paused) return
        count += n
        Workout.setProgress(this, day, t, base + count)
        updateLive()
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = Clock.ms()
        when (e.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val isNear = e.values[0] < minOf(e.sensor.maximumRange, 3f) || e.values[0] == 0f
                if (isNear && !near) {
                    nearSince = now
                    if (type == WType.PUSHUPS && now - lastRep > 450) {
                        lastRep = now
                        bump(1)
                    }
                }
                near = isNear
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                smooth = smooth * 0.8f + g * 0.2f
                val dev = smooth - SensorManager.GRAVITY_EARTH
                // Going down: a dip below gravity. Coming up: a push above it soon after.
                if (dev < -1.2f && wentDown == 0L) wentDown = now
                if (wentDown > 0 && now - wentDown > 3500) wentDown = 0
                if (dev > 1.2f && wentDown > 0 && now - wentDown in 250..3500 && now - lastSquat > 900) {
                    lastSquat = now
                    wentDown = 0
                    bump(1)
                }
            }
            Sensor.TYPE_STEP_COUNTER -> {
                if (stepStart < 0) stepStart = e.values[0]
                val total = stepBase + (e.values[0] - stepStart).toInt()
                if (type == WType.ROPE && total > lastStepTotal) bump(total - lastStepTotal)
                lastStepTotal = total
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onDestroy() {
        runCatching { sm.unregisterListener(this) }
        main.removeCallbacksAndMessages(null)
        wake?.let { if (it.isHeld) it.release() }
        type?.let { t ->
            // Complete only when the day's goal is reached (as the rules count it): both phones show this entry.
            Store.log(this, if (count > 0 && Workout.done(this, day)) "WORKOUT" else "WORKOUT_STOPPED", "${Workout.fmt(t, count)} (today ${Workout.fmt(t, Workout.progress(this, day, t))})")
            // Its start and finish, for a partner Workout is shared with (only a session that counted).
            if (count > 0 && startedAt > 0) runCatching { Schedule.noteSession(this, RoutineId.WORKOUT, day, startedAt, Clock.ms(), counted = active()) }
        }
        type = null
        startedAt = 0
        paused = false
        if (running === this) running = null
        runCatching { LiveNow.refresh(this) }
        Sync.changed(this)
        super.onDestroy()
    }
}
