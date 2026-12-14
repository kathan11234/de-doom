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
    private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val CODE_LEN = 16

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
        Db.setStr(c, "pair_code", code)
        Db.setLong(c, "since", 0)
        if (Db.long(c, "paired_at") == 0L) Db.setLong(c, "paired_at", Clock.ms())
        changes.intValue++
    }

    fun unpair(c: Context) {
        Db.setStr(c, "pair_code", "")
        Db.setLong(c, "since", 0)
        Db.setStr(c, Db.K_PARTNER, "")
        // Times belong to the old link: a new code must not show "Heard from partner 24 min ago".
        Db.setLong(c, "last_heard", 0)
        Db.setLong(c, "last_pub", 0)
        changes.intValue++
    }

    fun newCode(): String {
        val r = SecureRandom()
        return (1..CODE_LEN).map { CODE_CHARS[r.nextInt(CODE_CHARS.length)] }.joinToString("")
    }

    /** Accepts any spacing, dashes or case. Returns null if it can't be a code. */
    fun normalize(input: String): String? {
        // The alphabet has no 0/O or 1/I, so a code can't be misread; anything else is a typo.
        val s = input.uppercase().filter { it.isLetterOrDigit() }
        if (s.length != CODE_LEN || s.any { it !in CODE_CHARS }) return null
        return s
    }

    fun pretty(code: String) = code.chunked(4).joinToString("-")

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    fun channel(code: String) =
        "dd_" + sha("dedoom-topic:$code").joinToString("") { "%02x".format(it) }.take(40)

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

    /** Sends my whole (encrypted) state. Returns the server time, or null on failure. */
    fun put(c: Context, code: String, body: String): Long? = runCatching {
        val url = URL("${server(c)}/c/${channel(code)}/${Db.deviceId(c)}")
        val con = url.openConnection() as HttpURLConnection
        try {
            con.requestMethod = "PUT"
            con.connectTimeout = 15_000
            con.readTimeout = 20_000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "text/plain")
            con.outputStream.use { it.write(body.toByteArray()) }
            if (con.responseCode != 200) return@runCatching null
            JSONObject(con.inputStream.bufferedReader().readText()).optLong("ts")
        } finally {
            con.disconnect()
        }
    }.getOrNull()

    data class Item(val from: String, val ts: Long, val body: String)

    /** Waits up to [waitS] seconds for the other phone's newer state. Null on network failure. */
    fun poll(c: Context, code: String, since: Long, waitS: Int): List<Item>? = runCatching {
        val url = URL("${server(c)}/c/${channel(code)}?me=${Db.deviceId(c)}&since=$since&wait=$waitS")
        val con = url.openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 15_000
            con.readTimeout = (waitS + 20) * 1000
            if (con.responseCode != 200) return@runCatching null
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
