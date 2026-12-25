package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings

/**
 * Notices the phone's clock being set by hand (build 64). The guard notes, each minute, how far the clock is
 * from time since start; when Android says the time was set, the difference is the jump. A jump of 2 minutes
 * or more with automatic time off goes in the log the partner sees, with its size. Automatic network time
 * fixes are left out. Time zone changes by hand are logged too (they move the night).
 */
object ClockWatch {
    private const val K_OFF = "clock_off"
    private const val K_BOOT = "clock_boot"

    fun anchor(c: Context) {
        Db.setLongSoon(c, K_OFF, Clock.ms() - SystemClock.elapsedRealtime())
        Db.setIntSoon(c, K_BOOT, Deadline.bootCount(c))
    }

    fun onSystem(c: Context, action: String?) {
        when (action) {
            Intent.ACTION_TIME_CHANGED -> {
                val auto = setting(c, Settings.Global.AUTO_TIME)
                val sameBoot = Db.int(c, K_BOOT) == Deadline.bootCount(c) && Db.long(c, K_OFF) != 0L
                val jump = Clock.ms() - SystemClock.elapsedRealtime() - Db.long(c, K_OFF)
                if (sameBoot && !auto) ClockWatchCore.text(jump)?.let { Store.log(c, "CLOCK_CHANGED", it) }
                anchor(c)
            }
            Intent.ACTION_TIMEZONE_CHANGED ->
                if (!setting(c, Settings.Global.AUTO_TIME_ZONE)) Store.log(c, "CLOCK_CHANGED", "Time zone set by hand")
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED -> anchor(c)
        }
    }

    private fun setting(c: Context, name: String) =
        runCatching { Settings.Global.getInt(c.contentResolver, name, 1) == 1 }.getOrDefault(true)
}

object ClockWatchCore {
    const val MIN_JUMP_MS = 2 * 60_000L

    /** The log line for a jump of [ms], or null when it is too small to matter. */
    fun text(ms: Long): String? {
        val a = kotlin.math.abs(ms)
        if (a < MIN_JUMP_MS) return null
        val min = (a + 30_000) / 60_000
        val size = when {
            min < 60 -> "$min min"
            min % 60 == 0L -> "${min / 60} h"
            else -> "${min / 60} h ${min % 60} min"
        }
        return "Phone clock set ${if (ms > 0) "forward" else "back"} by $size by hand"
    }
}
