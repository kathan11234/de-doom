package com.dedoom.app

import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The app's one source of "now". Release builds always use the real clock.
 *
 * Test builds only (BuildConfig.TEST_HOOKS): a launch extra can shift the clock by a fixed amount, so
 * nights, quick-pass cooldowns and the next day can be tried without waiting. While a shift is set the
 * app is in fixture mode: it schedules no alarms, posts no notifications (they go to the Log instead)
 * and never touches black & white.
 *   am start -n <pkg>/com.dedoom.app.MainActivity --el clock_shift_ms <ms>   (0 = real time, fixture stays on)
 *   am start -n <pkg>/com.dedoom.app.MainActivity --ez fixture_off true
 */
object Clock {
    @Volatile private var shift = 0L
    @Volatile private var fixture = false
    @Volatile private var loaded = false

    fun ms(): Long = System.currentTimeMillis() + shift
    fun now(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms()), ZoneId.systemDefault())
    fun today(): LocalDate = now().toLocalDate()

    /** True only in a test build that was put in fixture mode. */
    fun fixture(c: Context): Boolean {
        load(c)
        return fixture
    }

    fun load(c: Context) {
        if (loaded || !BuildConfig.TEST_HOOKS) return
        val sp = c.applicationContext.getSharedPreferences("fixture", Context.MODE_PRIVATE)
        shift = sp.getLong("shift", 0L)
        fixture = sp.getBoolean("on", false)
        loaded = true
    }

    /** Reads the test extras (test builds only). */
    fun read(c: Context, intent: Intent?) {
        if (!BuildConfig.TEST_HOOKS || intent == null) return
        load(c)
        val sp = c.applicationContext.getSharedPreferences("fixture", Context.MODE_PRIVATE)
        if (intent.getBooleanExtra("fixture_off", false)) {
            shift = 0L
            fixture = false
            sp.edit().putLong("shift", 0L).putBoolean("on", false).apply()
        } else if (intent.hasExtra("clock_shift_ms")) {
            shift = intent.getLongExtra("clock_shift_ms", 0L)
            fixture = true
            sp.edit().putLong("shift", shift).putBoolean("on", true).apply()
        }
    }
}
