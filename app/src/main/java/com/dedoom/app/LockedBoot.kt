package com.dedoom.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback

/**
 * The morning alarm after a restart in the night (build 64). Until the phone is unlocked once after a
 * restart, Android keeps the app's own storage closed, so the normal alarm can't be set. Each time alarms
 * are planned, the next morning alarm's time is also kept in the small storage Android opens at once
 * ("device protected"). When the phone starts locked, [LockedBootReceiver] sets that alarm, and
 * [LockedAlarmActivity] rings it with nothing but that time. After the first unlock the normal alarm
 * takes over ([Scheduler.scheduleAll] cancels this one) and a Stop pressed while locked is carried over.
 * Nothing else is stored there.
 */
object LockedBoot {
    private const val FILE = "dedoom_boot"
    private const val K_WAKE = "wake_at"
    private const val K_STOPPED = "stopped_at"
    private const val REQUEST = 77
    const val ACTION = "com.dedoom.app.LOCKED_WAKE"

    private fun prefs(c: Context) =
        c.createDeviceProtectedStorageContext().getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun unlocked(c: Context) = c.getSystemService(UserManager::class.java)?.isUserUnlocked != false

    /** The next morning alarm, or 0 when none will ring (Alarms off). Called whenever alarms are planned. */
    fun save(c: Context, wakeAt: Long) {
        val p = prefs(c)
        if (p.getLong(K_WAKE, -1) != wakeAt) p.edit().putLong(K_WAKE, wakeAt).apply()
    }

    private fun pending(c: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        c, REQUEST, Intent(c, LockedAlarmReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or flags,
    )

    /** The locked-start alarm is no longer needed (the normal one is set). */
    fun cancel(c: Context) {
        val pi = pending(c, PendingIntent.FLAG_NO_CREATE) ?: return
        c.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    /** Phone started and is still locked: set the saved morning alarm, if it is still ahead. */
    fun arm(c: Context) {
        if (unlocked(c)) return
        val at = prefs(c).getLong(K_WAKE, 0)
        if (at <= System.currentTimeMillis()) return
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = pending(c, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, null), pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** The alarm time came while the phone is still locked since its restart. */
    fun ring(c: Context) {
        if (unlocked(c)) return // unlocked meanwhile: the normal alarm rings
        val act = Intent(c, LockedAlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(c, REQUEST, act, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        Notif.ensureChannels(c)
        // Plain words only: the phone is locked, and discreet mode can't be read before the first unlock.
        val n = Notification.Builder(c, Notif.CH_ALARM)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Alarm")
            .setContentText("Good morning. Tap to stop.")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        runCatching { c.getSystemService(NotificationManager::class.java).notify(Notif.ID_ALARM, n) }
        runCatching { c.startActivity(act) }
    }

    fun stopped(c: Context, at: Long) = prefs(c).edit().putLong(K_STOPPED, at).apply()

    /**
     * After the first unlock: a Stop pressed while locked counts for this morning, as on the normal screen, and while
     * the wake check waits its quiet note leads to it (a phone may not let the check open by itself then).
     */
    fun afterUnlock(c: Context) {
        val p = prefs(c)
        val at = p.getLong(K_STOPPED, 0)
        val today = Clock.today()
        if (at > 0) {
            p.edit().remove(K_STOPPED).apply()
            if (Night.fromMillis(at).toLocalDate() == today && Night.wakeCheckOpen(c)) Store.setAlarmStop(c, today, at)
        }
        if (Night.canDoWakeCheck(c) && Night.wakeStatus(c, today) == Night.Wake.WAITING) WakeNote.show(c)
    }

    /** Stop on the locked alarm screen: carried over at once if the phone was unlocked while it rang. */
    fun stopPressed(c: Context) {
        stopped(c, System.currentTimeMillis())
        if (unlocked(c)) runCatching { afterUnlock(c) }
    }
}

/** Runs before the first unlock after a restart (directBootAware). */
class LockedBootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED) runCatching { LockedBoot.arm(c) }
    }
}

class LockedAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == LockedBoot.ACTION) runCatching { LockedBoot.ring(c) }
    }
}

/**
 * The alarm screen before the first unlock: plain views (the app's theme and settings can't be read yet),
 * the same quiet sound and vibration as [AlarmActivity], one Stop button. After unlock a note
 * leads to the wake check ([LockedBoot.afterUnlock]).
 */
class LockedAlarmActivity : ComponentActivity() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(0x1C, 0x19, 0x16))
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        root.addView(TextView(this).apply {
            text = "Good morning"
            setTextColor(Color.rgb(0xF4, 0xEE, 0xE7))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            gravity = Gravity.CENTER
        })
        val line = TextView(this)
        root.addView(line.apply {
            text = "Unlock your phone after stopping, then do the wake check."
            setTextColor(Color.rgb(0xBD, 0xB2, 0xA6))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(40))
        })
        root.addView(Button(this).apply {
            text = "Stop alarm"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            minHeight = dp(64)
            setOnClickListener { stop() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        // Back does nothing: the only way out is the button.
        onBackPressedDispatcher.addCallback(this) { }
        startRinging()
        handler.postDelayed({
            stopRinging()
            cancelNotification()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            line.text = "The alarm ended at ${Night.fmtTime(System.currentTimeMillis())}. Unlock your phone, then do the wake check."
        }, Night.RING_MAX_MS)
    }

    private fun startRinging() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        player = runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@LockedAlarmActivity, uri)
                isLooping = true
                setVolume(0.25f, 0.25f)
                prepare()
                start()
            }
        }.getOrNull()
        vibrator = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
        @Suppress("DEPRECATION")
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 800), 0), attrs)
    }

    private fun stopRinging() {
        player?.runCatching { stop(); release() }
        player = null
        vibrator?.cancel()
    }

    private fun cancelNotification() = runCatching { getSystemService(NotificationManager::class.java).cancel(Notif.ID_ALARM) }

    private fun stop() {
        stopRinging()
        LockedBoot.stopPressed(this)
        cancelNotification()
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        super.onDestroy()
    }
}
