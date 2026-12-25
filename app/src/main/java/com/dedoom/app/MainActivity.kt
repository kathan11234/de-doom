package com.dedoom.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)
    /** Where a tapped notification leads, until [App] has gone there: after the PIN or the sign-in, and only once. */
    private val goTo = mutableStateOf<LiveNow.Go?>(null)
    private val locked = mutableStateOf(false)
    private var orientation = 0
    private var stoppedAt = 0L // since the phone started, see PinLock

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        orientation = resources.configuration.orientation
        InstalledApps.watch(this)
        Store.installDay(this)
        Store.rampStart(this)
        runCatching { Account.finishRestore(this) } // a restore the app didn't get to finish
        Account.migrateGate(this) // signed in before 0.3.9: opens straight to Home, never asked again
        // Drawn again without having been away (or only just): not asked twice.
        stoppedAt = savedInstanceState?.getLong(K_STOPPED) ?: 0L
        locked.value = PinLock.ask(Discreet.hasPin(this), savedInstanceState?.getBoolean(K_OPEN) == true, stoppedAt, SystemClock.elapsedRealtime())
        UpdateDebug.read(this, intent) // debug builds only; release builds ignore it
        // Built again (turned, or brought back): the intent is the old one, so only what wasn't done yet counts.
        goTo.value = if (savedInstanceState == null) Notif.target(intent)
        else savedInstanceState.getString(K_GO)?.let { n -> LiveNow.Go.entries.firstOrNull { it.name == n } }
        setContent {
            DeDoomTheme {
                // Keeps the open page, sheet and typed text while the PIN (or the update screen) takes its place.
                val kept = rememberSaveableStateHolder()
                // A higher build is on the server: the update screen replaces the whole app until it's installed.
                val update = Updater.required.value
                if (update != null) {
                    UpdateGate(update)
                } else if (locked.value) {
                    Surface(Modifier.fillMaxSize().spaceWallpaper(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
                        PinGate { locked.value = false }
                    }
                } else {
                    // Light / dark crossfades as one picture (no white flash, nothing moves).
                    ThemeCrossfadeHost {
                        // The one-time sign-in comes before Home; once passed, the app opens straight to Home.
                        Account.version.intValue
                        if (Account.gatePassed(this@MainActivity)) kept.SaveableStateProvider("app") {
                            App(resumeTick.intValue, goTo.value) { goTo.value = null }
                        } else kept.SaveableStateProvider("signin") { SignInGate() }
                    }
                }
            }
        }
    }

    /** de-doom was already open (singleTask): the same copy comes to the front with the new intent. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        UpdateDebug.read(this, intent)
        Notif.target(intent)?.let { goTo.value = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        goTo.value?.let { outState.putString(K_GO, it.name) }
        outState.putBoolean(K_OPEN, !locked.value)
        outState.putLong(K_STOPPED, stoppedAt)
    }

    /** "Allow call blocking" in Setup needs two roles: once the first is given, the second is asked right after. */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val rm = getSystemService(android.app.role.RoleManager::class.java)
        if (requestCode == 41 && resultCode == RESULT_OK && !rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_REDIRECTION)) {
            @Suppress("DEPRECATION")
            startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_CALL_REDIRECTION), 42)
        }
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
        Foreground.stopped()
        Updater.onAppHidden(this)
    }

    override fun onStart() {
        super.onStart()
        Foreground.started()
        if (PinLock.ask(Discreet.hasPin(this), !locked.value, stoppedAt, SystemClock.elapsedRealtime())) {
            locked.value = true
            closeTimePicker()
            currentFocus?.clearFocus() // the PIN takes the keyboard over, not the field left behind
        }
        stoppedAt = 0L
        Updater.checkOnOpen(this) // every open and every return to the front; quiet if it fails
    }

    /** Turned, folded or resized: the screen is laid out again in place, so open sheets and typed text stay. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        val turned = newConfig.orientation != orientation
        super.onConfigurationChanged(newConfig)
        orientation = newConfig.orientation
        if (turned) turnTimePicker()
    }

    override fun onPause() {
        super.onPause()
        Discreet.hideInRecents(this, leaving = true)
    }

    override fun onResume() {
        super.onResume()
        Discreet.hideInRecents(this)
        Scheduler.scheduleAll(this)
        Enforcer.apply(this)
        val on = guardEnabled(this)
        if (on != Store.flag(this, "guard_was_on") || !Store.flag(this, "guard_seen")) {
            Store.setFlag(this, "guard_seen")
            if (on) Store.setFlag(this, "guard_was_on") else Store.clearFlag(this, "guard_was_on")
            val wasSeen = Store.flag(this, "guard_seen_once")
            Store.setFlag(this, "guard_seen_once")
            Store.log(this, if (on) "GUARD_ON" else "GUARD_OFF", if (on) "Lock guard is on" else "Lock guard was switched off")
            // Rule 6: switching the guard off counts (not the very first time the app is opened).
            if (!on && wasSeen) runCatching { Rules.guardWasOff(this) }
        }
        runCatching { Rules.evaluate(this) }
        Sync.start(this)
        Sync.changed(this)
        Account.maybeAutoBackup(this)
        resumeTick.intValue++
    }

    private companion object {
        const val K_GO = "go_to"
        const val K_OPEN = "pin_open"
        const val K_STOPPED = "pin_stopped"
    }
}
