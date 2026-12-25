package com.dedoom.app

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallRedirectionService
import android.telecom.CallScreeningService
import android.telecom.PhoneAccountHandle
import android.widget.Toast
import kotlinx.serialization.builtins.serializer

/**
 * Call penalties. Only normal phone calls: WhatsApp and Snapchat calls and chats are never
 * touched. Calling twice within 3 minutes always gets through (emergency), and the partner is told.
 */
object Calls {
    const val EMERGENCY_WINDOW_MS = 3 * 60_000L

    fun rolesHeld(c: Context): Boolean {
        val rm = c.getSystemService(RoleManager::class.java)
        return rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) && rm.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)
    }

    /** Why a call penalty of [type] can't block anything on this phone yet, or null when it can (or isn't about calls). */
    fun notWorking(c: Context, type: PType): String? = when {
        type != PType.NO_CALLS_TO_PARTNER && type != PType.BLOCK_CONTACT -> null
        !runCatching { rolesHeld(c) && c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false) ->
            "allow Call penalties in Setup"
        type == PType.NO_CALLS_TO_PARTNER && Penalties.digits(Sync.partner(c)?.from?.phone).length < 6 -> "ask your partner to add their number"
        else -> null
    }

    /**
     * Records a blocked try. Returns true if this is the second try within 3 minutes, which then goes through.
     * Incoming and outgoing tries count apart: calling back after a blocked call is a first try.
     */
    fun emergency(c: Context, number: String, incoming: Boolean): Boolean {
        val n = Penalties.digits(number).takeLast(10)
        val key = (if (incoming) "call_try_in_" else "call_try_") + n
        val now = Clock.ms()
        val last = Db.long(c, key)
        Db.setLong(c, key, now)
        if (NightCore.emergencyCall(last, now)) {
            Db.setLong(c, key, 0)
            Db.update(c, Db.K_OVERRIDES, Long.serializer()) { it.takeLast(50) + now }
            Store.log(c, "CALL_EMERGENCY", "A blocked call got through (called twice in 3 min)")
            Sync.changed(c)
            return true
        }
        return false
    }

    fun blockedText(p: ActivePenalty) =
        "Blocked by a penalty until ${Night.fmtDayTime(Night.fromMillis(p.until))}. " +
            "Emergency? Call again within 3 minutes. WhatsApp still works."
}

/** Incoming normal calls. */
class CallGuard : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(details, allow)
            return
        }
        val number = details.handle?.schemeSpecificPart
        val p = Penalties.callBlock(this, number)
        if (p == null || Calls.emergency(this, number.orEmpty(), incoming = true)) {
            BlockOverlay.stepAside() // it rings now, also on a silent phone: the lock screen must not cover it
            respondToCall(details, allow)
            return
        }
        respondToCall(
            details,
            CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(false)
                .build(),
        )
        Store.log(this, "CALL_BLOCKED", "Incoming call blocked (${p.option.label})")
    }
}

/** Outgoing normal calls. */
class CallRedirect : CallRedirectionService() {
    override fun onPlaceCall(handle: Uri, initialPhoneAccount: PhoneAccountHandle, allowInteractiveResponse: Boolean) {
        val number = handle.schemeSpecificPart
        val p = Penalties.callBlock(this, number)
        if (p == null || Calls.emergency(this, number.orEmpty(), incoming = false)) {
            placeCallUnmodified()
            return
        }
        cancelCall()
        val who = p.option.label.ifBlank { "this number" }
        Store.log(this, "CALL_BLOCKED", "Outgoing call blocked ($who)")
        Notif.show(this, Notif.ID_CALL, Notif.CH_REMIND, "📵 You can't call right now", Calls.blockedText(p), tap = Notif.openApp(this, LiveNow.Go.RULES), discreet = "A call wasn't placed. Call again within 3 min if it's an emergency.")
        val toast = if (Discreet.on(this)) "Call not placed. Call again within 3 min if it's an emergency."
        else "📵 Can't call: penalty until ${Night.fmtTime(p.until)}. Call again within 3 min if it's an emergency."
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(this, toast, Toast.LENGTH_LONG).show()
        }
    }
}
