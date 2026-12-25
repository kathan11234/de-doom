package com.dedoom.app

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The link between the two phones. Both phones share one pairing code. From it each phone works
 * out the same mailbox name and the same key, so the server only ever sees a random-looking
 * mailbox and encrypted bytes. Nothing readable is sent or stored on the server.
 */
object Link {
    /** Set at build time from local.properties (dedoom.server), so it isn't in the public source. */
    val DEFAULT_SERVER: String = BuildConfig.SERVER
    private const val CODE_CHARS = LinkCode.CHARS
    const val CODE_LEN = LinkCode.LEN

    /**
     * The address typed in Partner link, or the one built into the app when none was (or an empty one was saved).
     * Since the Dec 2026 copy cleanup a release build with a built-in address has no editor ([serverEditable]), but an address
     * saved earlier is still used, so no phone is moved to another server by the update.
     */
    fun server(c: Context) = Db.str(c, "server", DEFAULT_SERVER).trim().ifEmpty { DEFAULT_SERVER }.trimEnd('/')
    /** Partner link › Server shows only in debug builds and in builds made without a built-in address. */
    val serverEditable: Boolean get() = BuildConfig.DEBUG || DEFAULT_SERVER.isBlank()
    fun setServer(c: Context, v: String) = Db.setStr(c, "server", v.trim().ifEmpty { DEFAULT_SERVER })

    /**
     * Changes whenever the phone links or unlinks. [paired] reads it, so any screen that shows the link
     * status (Settings › Partner link, Activity › Partner, Home) redraws on its own (Dec 2026; before, the
     * Settings row kept saying "Linked" after Unlink until something else redrew it).
     */
    private val changes = androidx.compose.runtime.mutableIntStateOf(0)

    /** The pairing code without dashes, or "" when not linked. */
    fun code(c: Context) = Db.str(c, "pair_code")
    fun paired(c: Context): Boolean {
        changes.intValue
        return code(c).isNotEmpty()
    }

    fun setCode(c: Context, code: String) {
        ensureScope(c)
        Db.setStr(c, "pair_code", code)
        Db.setLong(c, "since", 0)
        // One moment for both, so cancelling an unanswered code can tell it set paired_at (see unpair).
        val now = Clock.ms()
        if (Db.long(c, "paired_at") == 0L) Db.setLong(c, "paired_at", now)
        Db.setLong(c, K_LINK_AT, now)
        // A nickname belongs to one partner: the same code gets its own back, a new code starts without one.
        Db.setStr(c, "partner_nick", Db.str(c, K_NICK + linkKey(code)))
        changes.intValue++
    }

    /**
     * [unanswered]: cancelling a code the partner never answered (Partner link › Cancel while waiting).
     * Nothing was exchanged under it, so no link stretch is closed (what was made before still goes to the
     * next partner), and a practice week it started is undone. A real unlink passes false, as always.
     */
    fun unpair(c: Context, unanswered: Boolean = false) {
        ensureScope(c)
        val old = code(c)
        // The partner's account, while it is still proven: the nickname comes back with them under a new code too.
        val who = AppHistory.partnerId(c)
        if (old.isNotEmpty() && who != null) Db.setStr(c, K_NICK_WHO + who, Db.partnerNick(c))
        if (old.isNotEmpty() && unanswered) {
            Db.setLong(c, "paired_at", LinkCode.pairedAtAfterCancel(Db.long(c, "paired_at"), Db.long(c, K_LINK_AT)))
            Db.setStr(c, K_NICK + linkKey(old), Db.partnerNick(c))
            Db.setStr(c, "partner_nick", "")
        } else if (old.isNotEmpty()) {
            val now = Clock.ms()
            Db.setList(c, K_SEGS, LinkSeg.serializer(), PairScope.close(segs(c), linkKey(old), Db.long(c, K_OPEN_FROM), now))
            Db.setLong(c, K_OPEN_FROM, now)
            Db.setStr(c, K_NICK + linkKey(old), Db.partnerNick(c))
            Db.setStr(c, "partner_nick", "")
        }
        Db.setStr(c, "pair_code", "")
        Db.setLong(c, "since", 0)
        Db.setObj(c, Db.K_PARTNER, Wire.serializer(), null)
        // Times belong to the old link: a new code must not show "Heard from partner 24 min ago".
        Db.setLong(c, "last_heard", 0)
        Db.setLong(c, "last_pub", 0)
        changes.intValue++
    }

    /** The partner's account was just proven on this link: they get the nickname they had, unless one was typed since. */
    fun knownPartner(c: Context, who: String) {
        val nick = Db.str(c, K_NICK_WHO + who)
        if (nick.isNotEmpty() && Db.partnerNick(c).isEmpty()) Db.setStr(c, "partner_nick", nick)
    }

    // ---------------- link scope (PairScopeCore.kt) ----------------

    private const val K_OPEN_FROM = "link_open_from"
    private const val K_LINK_AT = "link_at"
    private const val K_SEGS = "link_segs"
    private const val K_SCOPE_V = "link_scope_v"
    private const val K_NICK = "partner_nick@"
    private const val K_NICK_WHO = "partner_nick@who:"

    /** The code's mailbox name, never the code itself ("" for no link). */
    private fun linkKey(code: String) = if (code.isEmpty()) "" else channel(code)
    private fun segs(c: Context) = Db.getList(c, K_SEGS, LinkSeg.serializer())

    /** Once, on the first run with link scope: see [PairScope.migrateOpenFrom]. */
    private fun ensureScope(c: Context) {
        if (Db.int(c, K_SCOPE_V) >= 1) return
        val lastUnlink = runCatching { Store.events(c).filter { it.type == "UNLINK" }.maxOfOrNull { it.at } }.getOrNull() ?: 0L
        Db.setLong(c, K_OPEN_FROM, PairScope.migrateOpenFrom(code(c).isNotEmpty(), Db.long(c, "paired_at"), lastUnlink, Clock.ms()))
        // When the current link began isn't known: the partner's state is used whole, as before.
        Db.setLong(c, K_LINK_AT, 0L)
        Db.setInt(c, K_SCOPE_V, 1)
    }

    /**
     * What belongs to the link with [code] (default: the one in use): sent to it, listed in its Partner
     * hub, answerable by it. Unlinked: what will go to the next partner.
     */
    fun scope(c: Context, code: String = code(c)): Scope {
        ensureScope(c)
        return PairScope.of(linkKey(code), linkKey(code(c)), Db.long(c, K_OPEN_FROM), segs(c))
    }

    /** What of the partner's state belongs to this link: from when I linked (earlier stretches of the same code too). */
    fun scopeIn(c: Context): Scope {
        ensureScope(c)
        val at = Db.long(c, K_LINK_AT)
        if (at <= 0L) return Scope.ALL
        val k = linkKey(code(c))
        return Scope(at, segs(c).filter { it.k == k }.map { it.from to it.to })
    }

    /** The activity day (5 am to 5 am) of a moment. */
    fun dayOf(ms: Long) = Rules.activityDay(Night.fromMillis(ms))

    fun newCode(): String {
        val r = SecureRandom()
        return (1..CODE_LEN).map { CODE_CHARS[r.nextInt(CODE_CHARS.length)] }.joinToString("")
    }

    /** Accepts any spacing, dashes or case. Returns null if it can't be a code ([LinkCode.problem] says why). */
    fun normalize(input: String): String? = LinkCode.normalize(input)

    fun pretty(code: String) = LinkCode.pretty(code)

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    /** The last one worked out: it is asked for the link in use many times a second. */
    @Volatile private var lastChannel: Pair<String, String>? = null

    fun channel(code: String): String {
        lastChannel?.let { (k, v) -> if (k == code) return v }
        return ("dd_" + sha("dedoom-topic:$code").joinToString("") { "%02x".format(it) }.take(40)).also { lastChannel = code to it }
    }

    /**
     * This phone on the link with [code], scrambled: the same after de-doom is installed again (Android's id for
     * this app stays), different on every link. "" when Android gives none.
     */
    @android.annotation.SuppressLint("HardwareIds")
    fun phoneId(c: Context, code: String): String {
        val id = runCatching { android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ANDROID_ID) }.getOrNull()
        return if (id.isNullOrBlank()) "" else sha("dedoom-phone:$id:${channel(code)}").joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun key(code: String) = SecretKeySpec(sha("dedoom-key:$code"), "AES")

    fun seal(code: String, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(code), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    fun open(code: String, body: String): String? = runCatching {
        val all = Base64.decode(body, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(code), GCMParameterSpec(128, all, 0, 12))
        String(cipher.doFinal(all, 12, all.size - 12))
    }.getOrNull()

    /** What the server answered last to [put] and [poll]; 0: nothing came back ([SyncFail]). */
    @Volatile var sendCode = 0
        private set
    @Volatile var readCode = 0
        private set

    /** Sends my whole (encrypted) state. Returns the server time, or null on failure. */
    fun put(c: Context, code: String, body: String): Long? = runCatching {
        sendCode = 0
        val url = URL("${server(c)}/c/${channel(code)}/${Db.deviceId(c)}")
        val con = url.openConnection() as HttpURLConnection
        try {
            con.requestMethod = "PUT"
            con.connectTimeout = 15_000
            con.readTimeout = 20_000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "text/plain")
            con.outputStream.use { it.write(body.toByteArray()) }
            sendCode = con.responseCode
            if (sendCode != 200) return@runCatching null
            JSONObject(con.inputStream.bufferedReader().readText()).optLong("ts")
        } finally {
            con.disconnect()
        }
    }.getOrNull()

    data class Item(val from: String, val ts: Long, val body: String)

    /** Waits up to [waitS] seconds for the other phone's newer state. Null on network failure. */
    fun poll(c: Context, code: String, since: Long, waitS: Int): List<Item>? = runCatching {
        readCode = 0
        val url = URL("${server(c)}/c/${channel(code)}?me=${Db.deviceId(c)}&since=$since&wait=$waitS")
        val con = url.openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 15_000
            con.readTimeout = (waitS + 20) * 1000
            readCode = con.responseCode
            if (readCode != 200) return@runCatching null
            val o = JSONObject(con.inputStream.bufferedReader().readText())
            val arr = o.optJSONArray("items") ?: return@runCatching emptyList()
            (0 until arr.length()).map {
                val i = arr.getJSONObject(it)
                Item(i.optString("from"), i.optLong("ts"), i.optString("body"))
            }
        } finally {
            con.disconnect()
        }
    }.getOrNull()
}
