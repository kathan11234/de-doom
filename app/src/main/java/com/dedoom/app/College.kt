package com.dedoom.app

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import java.time.LocalDate

/**
 * College check-in. The college spot is saved once on this phone. Checking in compares where
 * the phone is with that spot, once, when the user taps it (no tracking); only "arrived", "late" or
 * "unverified" is shared, never a location. The check-in stays open 10 minutes after the start
 * time (Plan.CHECK_IN_WINDOW_MS); with no check-in, arrival is unverified, which is not a broken rule.
 */
object College {
    const val RADIUS_M = 300f

    enum class Status { ON_TIME, LATE, NONE, HOLIDAY, NOT_TODAY }

    fun configured(c: Context) = Db.str(c, "college_lat").isNotEmpty()
    fun startMin(c: Context) = Db.int(c, "college_min", 8 * 60) // set your own in Settings → College
    fun setStartMin(c: Context, v: Int) = Db.setInt(c, "college_min", v)

    /** Days before the spot was saved aren't judged. */
    private fun since(c: Context) = Db.str(c, "college_since")

    fun judgedOn(c: Context, d: LocalDate): Boolean =
        configured(c) && since(c).isNotEmpty() && d.toString() > since(c) &&
            Night.isAlarmDay(c, d) && !holiday(c, d) && !Rules.pausedOn(c, RoutineId.SCHOOL, d)

    fun holiday(c: Context, d: LocalDate) = Db.bool(c, "college_off_$d")

    /** Nothing about college on [d]: marked "No college", or a sick day. */
    fun off(c: Context, d: LocalDate) = holiday(c, d) || Rules.sickOn(c, d)

    /**
     * No college on [d]: its leave reminder is cancelled (and cleared if it is already showing), its live alerts
     * and Home entries go. The wake alarm and the wake check stay as they are.
     */
    fun markHoliday(c: Context, d: LocalDate = Clock.today()) {
        if (holiday(c, d)) return
        Db.setBool(c, "college_off_$d", true)
        Store.log(c, "COLLEGE_OFF", "No college today")
        Notif.cancel(c, Notif.ID_LEAVE)
        dayChanged(c)
    }

    /** There is college after all: what is still ahead that day comes back. */
    fun clearHoliday(c: Context, d: LocalDate = Clock.today()) {
        if (!holiday(c, d)) return
        Db.setBool(c, "college_off_$d", false)
        Store.log(c, "COLLEGE_BACK", "College is on today after all")
        dayChanged(c)
    }

    /** Whether there is college on a day may have changed (also an excuse, a skip or a pause): its reminder follows. */
    fun dayChanged(c: Context) {
        Scheduler.scheduleAll(c)
        if (!ComingUp.collegeDay(c, Clock.today())) Notif.cancel(c, Notif.ID_LEAVE)
        LiveNow.refresh(c)
        Sync.changed(c)
    }

    fun checkInAt(c: Context, d: LocalDate) = Db.long(c, "college_in_$d")
    fun checkInText(c: Context, d: LocalDate) = checkInAt(c, d).takeIf { it > 0 }?.let { Night.fmtTime(it) } ?: ""

    fun status(c: Context, d: LocalDate = Clock.today()): Status {
        if (!configured(c) || !Night.isAlarmDay(c, d)) return Status.NOT_TODAY
        if (holiday(c, d)) return Status.HOLIDAY
        return when (arrival(c, d)) {
            Plan.Arrival.ON_TIME -> Status.ON_TIME
            Plan.Arrival.LATE -> Status.LATE
            else -> Status.NONE
        }
    }

    fun dueMs(c: Context, d: LocalDate) = Night.millis(d.atStartOfDay().plusMinutes(startMin(c).toLong()))

    /** Where the check-in stands right now (see [Plan.arrival]). */
    fun arrival(c: Context, d: LocalDate = Clock.today()): Plan.Arrival =
        Plan.arrival(dueMs(c, d), checkInAt(c, d), Clock.ms(), onTime = when (Db.int(c, "college_ok_$d")) { 1 -> true; 2 -> false; else -> null })

    /** Short text the partner sees. */
    fun shareText(c: Context, d: LocalDate): String = when (status(c, d)) {
        Status.ON_TIME -> "arrived"
        Status.LATE -> "late"
        Status.HOLIDAY -> "no college"
        // Paused: not a college day.
        Status.NONE -> if (!Rules.pausedOn(c, RoutineId.SCHOOL, d) && arrival(c, d) == Plan.Arrival.UNVERIFIED) "unverified" else ""
        Status.NOT_TODAY -> ""
    }

    fun save(c: Context, loc: Location) {
        Db.setStr(c, "college_lat", loc.latitude.toString())
        Db.setStr(c, "college_lng", loc.longitude.toString())
        Db.setStr(c, "college_since", Clock.today().toString())
        Store.log(c, "COLLEGE_SET", "College spot saved")
    }

    fun distanceTo(c: Context, loc: Location): Float {
        val out = FloatArray(1)
        Location.distanceBetween(
            loc.latitude, loc.longitude,
            Db.str(c, "college_lat").toDouble(), Db.str(c, "college_lng").toDouble(), out,
        )
        return out[0]
    }

    /** [at]: when "Check in" was tapped; the location can take 20 seconds more. Returns a message for the user. */
    fun checkIn(c: Context, loc: Location, at: Long = Clock.ms()): String {
        val d = Night.fromMillis(at).toLocalDate()
        if (checkInAt(c, d) > 0) return "Already checked in at ${checkInText(c, d)}."
        val dist = distanceTo(c, loc)
        if (dist > RADIUS_M + loc.accuracy.coerceAtMost(150f)) {
            return "You're about ${dist.toInt()} m from college. Check in when you get there."
        }
        Db.setLong(c, "college_in_$d", at)
        Db.setInt(c, "college_ok_$d", if (Plan.arrival(dueMs(c, d), at, at) == Plan.Arrival.LATE) 2 else 1)
        val st = status(c, d)
        Store.log(c, "COLLEGE_IN", "Checked in at ${Night.fmtTime(at)}" + if (st == Status.LATE) " (late)" else "")
        LiveNow.refresh(c)
        Sync.changed(c)
        return if (st == Status.ON_TIME) "✅ Checked in on time." else "Checked in, but after ${Night.fmtMin(startMin(c) + (Plan.CHECK_IN_WINDOW_MS / 60_000).toInt())}."
    }

    /** What to say when [locate] found nothing: Location is off, or it is on and no position came. */
    fun noFixText(c: Context): String =
        if (c.getSystemService(LocationManager::class.java)?.isLocationEnabled == false) "Turn on Location and try again."
        else "Couldn't find where you are. Try again near a window."

    /** One fresh location fix, from the first source that has one. Calls [done] on the main thread (null if none within 20 s). */
    @SuppressLint("MissingPermission")
    fun locate(c: Context, done: (Location?) -> Unit) {
        val lm = c.getSystemService(LocationManager::class.java)
        val main = Handler(Looper.getMainLooper())
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= 31 && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) add(LocationManager.FUSED_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) return done(null)
        var finished = false
        val cancel = CancellationSignal()
        val finish = { l: Location? ->
            if (!finished) {
                finished = true
                cancel.cancel()
                done(l)
            }
        }
        main.postDelayed({ finish(null) }, 20_000)
        fun ask(i: Int) {
            val p = providers.getOrNull(i) ?: return finish(null)
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    lm.getCurrentLocation(p, cancel, c.mainExecutor) { if (!finished) { if (it != null) finish(it) else ask(i + 1) } }
                } else {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(p, { l: Location -> finish(l) }, Looper.getMainLooper())
                }
            } catch (e: Exception) {
                ask(i + 1)
            }
        }
        ask(0)
    }
}
