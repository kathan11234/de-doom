package com.dedoom.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * Accounts: username + password, one encrypted backup each. Plain Kotlin (no Android), so the whole
 * flow is tested on the JVM against the real server (AccountCoreTest). Account.kt does the Android part.
 *
 * The password never leaves the phone. PBKDF2-HMAC-SHA256 (600 000 rounds, salted with the
 * username) turns it into a master key; HMAC splits that into
 *   auth: sent to the server, which keeps only a scrypt hash of it (proves the password), and
 *   wrap: never sent; it encrypts (AES-256-GCM) the account's random 256-bit data key.
 * The data key encrypts the backup. A printable recovery code (100 bits) does the same as the
 * password with its own auth and its own wrapped copy of the data key; it is the only way back in
 * without the password (there is no email). The server can't read a backup or reset a password.
 */

object AccountRules {
    const val USER_MIN = 3
    const val USER_MAX = 32
    const val PASSWORD_MIN = 10
    const val PASSWORD_MAX = 128
    private val USER = Regex("[a-z0-9][a-z0-9_.-]{2,31}")

    /** Recovery codes use the pairing-code alphabet: no 0/O or 1/I to misread. 20 symbols = 100 bits. */
    private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val RECOVERY_LEN = 20

    fun normalizeUser(s: String) = s.trim().lowercase()

    fun userProblem(u: String): String? = when {
        u.length < USER_MIN -> "At least $USER_MIN characters."
        u.length > USER_MAX -> "At most $USER_MAX characters."
        !USER.matches(u) -> "Use a to z, 0 to 9, dot, dash or underscore, starting with a letter or digit."
        else -> null
    }

    fun passwordProblem(p: String, user: String): String? = when {
        p.length < PASSWORD_MIN -> "At least $PASSWORD_MIN characters."
        p.length > PASSWORD_MAX -> "At most $PASSWORD_MAX characters."
        p.isBlank() -> "Not only spaces."
        normalizeUser(p) == user -> "Don't use your username as the password."
        else -> null
    }

    fun newRecoveryCode(rnd: SecureRandom = SecureRandom()): String =
        (1..RECOVERY_LEN).map { CODE_CHARS[rnd.nextInt(CODE_CHARS.length)] }.joinToString("")

    /** Any spacing, dashes or case. Null if it can't be a recovery code. */
    fun normalizeRecovery(input: String): String? {
        val s = input.uppercase().filter { it.isLetterOrDigit() }
        return s.takeIf { it.length == RECOVERY_LEN && it.all { ch -> ch in CODE_CHARS } }
    }

    fun prettyRecovery(code: String) = code.chunked(5).joinToString("-")
}

class AccountKeys(val auth: ByteArray, val wrap: ByteArray)

object AccountCrypto {
    const val PASSWORD_ROUNDS = 600_000 // OWASP 2023 for PBKDF2-HMAC-SHA256
    const val RECOVERY_ROUNDS = 100_000 // the code is already 100 random bits
    private val rnd = SecureRandom()

    fun passwordKeys(user: String, password: String, rounds: Int = PASSWORD_ROUNDS): AccountKeys =
        split(pbkdf2(Normalizer.normalize(password, Normalizer.Form.NFC), "de-doom/v1/salt/password:$user", rounds))

    fun recoveryKeys(user: String, code: String, rounds: Int = RECOVERY_ROUNDS): AccountKeys =
        split(pbkdf2(code, "de-doom/v1/salt/recovery:$user", rounds))

    private fun split(master: ByteArray) = try {
        AccountKeys(hmac(master, "de-doom/v1/auth"), hmac(master, "de-doom/v1/wrap"))
    } finally {
        master.fill(0)
    }

    fun pbkdf2(secret: String, salt: String, rounds: Int, bits: Int = 256): ByteArray {
        val chars = secret.toCharArray()
        val spec = PBEKeySpec(chars, salt.toByteArray(), rounds, bits)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    fun hmac(key: ByteArray, label: String): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(label.toByteArray()) }

    fun newDataKey(): ByteArray = ByteArray(32).also { rnd.nextBytes(it) }

    fun dkAad(user: String) = "de-doom/v1/data-key:$user"
    fun backupAad(user: String) = "de-doom/v1/backup:$user"

    /** AES-256-GCM, random 96-bit nonce; base64url(nonce + ciphertext + tag). */
    fun seal(key: ByteArray, plain: ByteArray, aad: String): String {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad.toByteArray())
        return b64(iv + c.doFinal(plain))
    }

    /** Null when the key, the account (aad) or the bytes don't match. */
    fun open(key: ByteArray, sealed: String, aad: String): ByteArray? = runCatching {
        val all = unb64(sealed)
        require(all.size > 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, all, 0, 12))
        c.updateAAD(aad.toByteArray())
        c.doFinal(all, 12, all.size - 12)
    }.getOrNull()

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
}

// ---------------------------------------------------------------- client

data class HttpReply(val code: Int, val body: String)

/** One HTTP call to the account server: method, path (/a/...), optional user+token, optional JSON body. */
fun interface AccountHttp {
    fun call(method: String, path: String, user: String?, token: String?, body: String?): HttpReply
}

/** java.net on both the JVM and Android. On the phone, Android blocks plain http for this app and Account.kt asks for https. */
class UrlAccountHttp(private val base: String) : AccountHttp {
    override fun call(method: String, path: String, user: String?, token: String?, body: String?): HttpReply {
        val con = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            con.requestMethod = method
            con.connectTimeout = 15_000
            con.readTimeout = 30_000
            con.instanceFollowRedirects = false
            con.setRequestProperty("Accept", "application/json")
            if (token != null && user != null) {
                con.setRequestProperty("Authorization", "Bearer $token")
                con.setRequestProperty("X-User", user)
            }
            if (body != null) {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json")
                con.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = con.responseCode
            val stream = if (code in 200..299) con.inputStream else con.errorStream
            val text = stream?.use { readAtMost(it, 1 shl 20) }.orEmpty()
            return HttpReply(code, text)
        } finally {
            con.disconnect()
        }
    }

    /** InputStream.readNBytes needs Android 13; this works on every supported version. */
    private fun readAtMost(input: java.io.InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}

/** The server's own database backups, as the owner's account sees them. */
data class ServerBackups(val ok: Boolean, val problem: String?, val lastSuccessAt: Long?)

enum class AccountFail { OFFLINE, WRONG_LOGIN, WAIT, TAKEN, SIGNED_OUT, CONFLICT, BAD_DATA, SERVER }

class AccountError(val kind: AccountFail, message: String, val retryAfterS: Long = 0) : RuntimeException(message)

data class BackupMeta(val rev: Long, val ts: Long, val size: Long)

/** A phone signed in to the account ([device] is the model name it sent, if any). */
data class SessionInfo(val device: String?, val kind: String, val created: Long, val lastUsed: Long, val current: Boolean)

/** A signed-in phone: what it needs to back up and restore without asking for the password again. */
class AccountSession(val user: String, val token: String, val dataKey: ByteArray, val backup: BackupMeta?)

/** A checked recovery code, between "Continue" and "Reset password": kept in memory only, never saved. */
class RecoveryTicket(val user: String, val token: String, val dataKey: ByteArray, val backup: BackupMeta?)

sealed interface UploadResult {
    data class Saved(val rev: Long, val ts: Long) : UploadResult
    /** Another phone saved a newer backup since this one last looked. Nothing was overwritten. */
    data class Newer(val server: BackupMeta?) : UploadResult
}

class AccountClient(
    private val http: AccountHttp,
    private val passwordRounds: Int = AccountCrypto.PASSWORD_ROUNDS,
    private val recoveryRounds: Int = AccountCrypto.RECOVERY_ROUNDS,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun send(method: String, path: String, body: JsonObject? = null, user: String? = null, token: String? = null): JsonObject {
        val r = try {
            http.call(method, path, user, token, body?.toString())
        } catch (e: java.io.IOException) {
            throw AccountError(AccountFail.OFFLINE, "Couldn't connect. Check your internet and try again.")
        }
        val o = runCatching { json.parseToJsonElement(r.body).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val wait = (o["retry_after"] as? JsonPrimitive)?.longOrNull ?: 0L
        return when (r.code) {
            200 -> o
            401 -> if ((o["error"] as? JsonPrimitive)?.content == "signed out") {
                throw AccountError(AccountFail.SIGNED_OUT, "You were signed out. Sign in again.")
            } else {
                throw AccountError(AccountFail.WRONG_LOGIN, "Wrong username or password.")
            }
            409 -> if (path == "/a/signup") {
                throw AccountError(AccountFail.TAKEN, "That username is taken. Try another.")
            } else {
                throw AccountError(AccountFail.CONFLICT, "A newer backup exists.")
            }
            429 -> throw AccountError(AccountFail.WAIT, "Too many tries. Wait ${waitText(wait)} and try again.", wait)
            503 -> throw AccountError(AccountFail.SERVER, "Busy right now. Try again in a minute.", wait)
            413 -> throw AccountError(AccountFail.BAD_DATA, "Your backup is too large for the server, so it wasn't saved. Everything is still on this phone.")
            400, 404 -> throw AccountError(AccountFail.BAD_DATA, "Something went wrong. Try again later.")
            else -> throw AccountError(AccountFail.SERVER, "Something went wrong. Try again later.")
        }
    }

    private fun meta(e: JsonElement?): BackupMeta? = (e as? JsonObject)?.let {
        BackupMeta(it.long("rev"), it.long("ts"), it.long("size"))
    }

    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw AccountError(AccountFail.BAD_DATA, "Something went wrong. Try again later.")
    private fun JsonObject.strOrNull(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Creates the account. [recoveryCode] must already be shown to the person to write down. */
    fun signUp(user: String, password: String, recoveryCode: String, device: String? = null): AccountSession {
        val pk = AccountCrypto.passwordKeys(user, password, passwordRounds)
        val rk = AccountCrypto.recoveryKeys(user, recoveryCode, recoveryRounds)
        val dk = AccountCrypto.newDataKey()
        val out = send("POST", "/a/signup", buildJsonObject {
            put("user", user)
            put("auth", AccountCrypto.b64(pk.auth))
            put("rec_auth", AccountCrypto.b64(rk.auth))
            put("wrapped_pw", AccountCrypto.seal(pk.wrap, dk, AccountCrypto.dkAad(user)))
            put("wrapped_rec", AccountCrypto.seal(rk.wrap, dk, AccountCrypto.dkAad(user)))
            if (device != null) put("device", device)
        })
        return AccountSession(user, out.str("token"), dk, null)
    }

    fun signIn(user: String, password: String, device: String? = null): AccountSession {
        val pk = AccountCrypto.passwordKeys(user, password, passwordRounds)
        val out = send("POST", "/a/login", buildJsonObject {
            put("user", user); put("auth", AccountCrypto.b64(pk.auth)); if (device != null) put("device", device)
        })
        val dk = AccountCrypto.open(pk.wrap, out.str("wrapped"), AccountCrypto.dkAad(user))
            ?: throw AccountError(AccountFail.BAD_DATA, "Couldn't open your account. Try again.")
        return AccountSession(user, out.str("token"), dk, meta(out["backup"]))
    }

    /**
     * Forgot the password: the recovery code opens the data key, then the account gets
     * [newPassword] and a fresh [newRecoveryCode] (the used one stops working). Other phones are signed out.
     */
    fun recover(user: String, code: String, newPassword: String, newRecoveryCode: String, device: String? = null): AccountSession =
        recoverFinish(recoverStart(user, code, device), newPassword, newRecoveryCode, device)

    /**
     * Step 1 of recovery (0.3.9): the server checks [code] (wrong codes count like wrong passwords) and
     * hands back a recovery-only session; the code also opens the data key here. Nothing changes yet.
     */
    fun recoverStart(user: String, code: String, device: String? = null): RecoveryTicket {
        val rk = AccountCrypto.recoveryKeys(user, code, recoveryRounds)
        val out = send("POST", "/a/recover", buildJsonObject {
            put("user", user); put("rec_auth", AccountCrypto.b64(rk.auth)); if (device != null) put("device", device)
        })
        val dk = AccountCrypto.open(rk.wrap, out.str("wrapped"), AccountCrypto.dkAad(user))
            ?: throw AccountError(AccountFail.BAD_DATA, "Couldn't open your account. Try again.")
        return RecoveryTicket(user, out.str("token"), dk, meta(out["backup"]))
    }

    /**
     * Step 2: the new recovery code first, then the new password, both wrapping the same data key (so
     * the backup stays readable and stays encrypted). Returns the new password session.
     *
     * When the answer to the last step gets lost, the password is already changed and the recovery session
     * is gone: a second try is refused. If the new password and the new code both work, it is done.
     */
    fun recoverFinish(t: RecoveryTicket, newPassword: String, newRecoveryCode: String, device: String? = null): AccountSession = try {
        recoverSteps(t, newPassword, newRecoveryCode, device)
    } catch (e: AccountError) {
        if (e.kind != AccountFail.SIGNED_OUT) throw e
        alreadyRecovered(t.user, newPassword, newRecoveryCode, device) ?: throw e
    }

    private fun alreadyRecovered(user: String, password: String, code: String, device: String?): AccountSession? {
        val s = try {
            signIn(user, password, device)
        } catch (e: AccountError) {
            if (e.kind != AccountFail.WRONG_LOGIN) throw e // no answer to this yet: a wait or a fault, not a "no"
            return null
        }
        return try {
            recoverAbandon(recoverStart(user, code, device))
            s
        } catch (e: AccountError) {
            signOut(s)
            if (e.kind != AccountFail.WRONG_LOGIN) throw e // no answer to this yet: a wait or a fault, not a "no"
            null
        }
    }

    private fun recoverSteps(t: RecoveryTicket, newPassword: String, newRecoveryCode: String, device: String?): AccountSession {
        val pk = AccountCrypto.passwordKeys(t.user, newPassword, passwordRounds)
        val nrk = AccountCrypto.recoveryKeys(t.user, newRecoveryCode, recoveryRounds)
        // A recovery session lasts 15 minutes from entering the code (server, build 64). Ending before the
        // new code was saved: the old code still works. After: the new one (already shown and saved) does.
        expired(RECOVERY_EXPIRED_OLD) {
            send("POST", "/a/recovery-code", buildJsonObject {
                put("new_rec_auth", AccountCrypto.b64(nrk.auth))
                put("new_wrapped_rec", AccountCrypto.seal(nrk.wrap, t.dataKey, AccountCrypto.dkAad(t.user)))
            }, t.user, t.token)
        }
        val pw = expired(RECOVERY_EXPIRED_NEW) {
            send("POST", "/a/password", buildJsonObject {
                if (device != null) put("device", device)
                put("new_auth", AccountCrypto.b64(pk.auth))
                put("new_wrapped_pw", AccountCrypto.seal(pk.wrap, t.dataKey, AccountCrypto.dkAad(t.user)))
            }, t.user, t.token)
        }
        return AccountSession(t.user, pw.str("token"), t.dataKey, t.backup)
    }

    private fun <T> expired(text: String, f: () -> T): T = try {
        f()
    } catch (e: AccountError) {
        throw if (e.kind == AccountFail.SIGNED_OUT) AccountError(AccountFail.SIGNED_OUT, text) else e
    }

    /** Ends a recovery session that won't be used (the person went back before setting a password). */
    fun recoverAbandon(t: RecoveryTicket) {
        runCatching { send("POST", "/a/logout", JsonObject(emptyMap()), t.user, t.token) }
    }

    /**
     * The server's own backups (build 64), for the owner's account only. Null: not the owner (the server
     * answers 404, as for an unknown address) or an older server. [problem] is set when they need a look.
     */
    fun serverBackups(s: AccountSession): ServerBackups? = try {
        val o = send("GET", "/a/backup-status", null, s.user, s.token)
        val ok = (o["ok"] as? JsonPrimitive)?.booleanOrNull ?: true
        val problem = (o["problem"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ServerBackups(ok, if (ok) null else problem ?: "the last backup failed", (o["last_success_at"] as? JsonPrimitive)?.longOrNull)
    } catch (e: AccountError) {
        if (e.kind == AccountFail.BAD_DATA) null else throw e
    }

    fun backupMeta(s: AccountSession): BackupMeta? = meta(send("GET", "/a/backup/meta", null, s.user, s.token)["backup"])

    /** Saves [plain] only if the server's backup is still revision [ifRev] (0 = none yet). */
    fun upload(s: AccountSession, plain: String, ifRev: Long): UploadResult {
        val blob = AccountCrypto.seal(s.dataKey, plain.toByteArray(), AccountCrypto.backupAad(s.user))
        return try {
            val out = send("PUT", "/a/backup", buildJsonObject { put("if_rev", ifRev); put("blob", blob) }, s.user, s.token)
            UploadResult.Saved(out.long("rev"), out.long("ts"))
        } catch (e: AccountError) {
            if (e.kind != AccountFail.CONFLICT) throw e
            UploadResult.Newer(runCatching { backupMeta(s) }.getOrNull())
        }
    }

    /** The latest backup and the older ones the server keeps, newest first. */
    fun versions(s: AccountSession): List<BackupMeta> =
        (send("GET", "/a/backup/versions", null, s.user, s.token)["versions"] as? JsonArray).orEmpty().mapNotNull { meta(it) }

    /** Phones signed in to this account. */
    fun sessions(s: AccountSession): List<SessionInfo> =
        (send("GET", "/a/sessions", null, s.user, s.token)["sessions"] as? JsonArray).orEmpty().mapNotNull { e ->
            (e as? JsonObject)?.let {
                SessionInfo(it.strOrNull("device"), it.strOrNull("kind") ?: "password", it.long("created"), it.long("last_used"),
                    (it["current"] as? JsonPrimitive)?.booleanOrNull == true)
            }
        }

    /** Signs out every other phone on this account. Returns how many. */
    fun signOutOthers(s: AccountSession): Int =
        send("POST", "/a/sessions/sign-out-others", JsonObject(emptyMap()), s.user, s.token).long("signed_out").toInt()

    /** The latest backup ([rev] = null) or an older kept one, decrypted; null if there is none. */
    fun download(s: AccountSession, rev: Long? = null): Pair<BackupMeta, String>? {
        val out = try {
            send("GET", if (rev == null) "/a/backup" else "/a/backup?rev=$rev", null, s.user, s.token)
        } catch (e: AccountError) {
            if (e.kind == AccountFail.BAD_DATA) return null // 404: no backup yet
            throw e
        }
        val plain = AccountCrypto.open(s.dataKey, out.str("blob"), AccountCrypto.backupAad(s.user))
            ?: throw AccountError(AccountFail.BAD_DATA, "This backup couldn't be opened.")
        return BackupMeta(out.long("rev"), out.long("ts"), out.str("blob").length.toLong()) to plain.toString(Charsets.UTF_8)
    }

    /** Deletes the account, its recovery code, sessions and backup on the server. Needs the password. */
    fun deleteAccount(s: AccountSession, password: String) {
        val pk = AccountCrypto.passwordKeys(s.user, password, passwordRounds)
        send("POST", "/a/delete", buildJsonObject { put("auth", AccountCrypto.b64(pk.auth)) }, s.user, s.token)
    }

    fun signOut(s: AccountSession) {
        runCatching { send("POST", "/a/logout", JsonObject(emptyMap()), s.user, s.token) }
    }

    companion object {
        const val RECOVERY_EXPIRED_OLD = "That took longer than 15 minutes. Enter your recovery code again."
        const val RECOVERY_EXPIRED_NEW = "That took longer than 15 minutes. Your new recovery code now works: enter it to set your password."
        fun waitText(s: Long) = when {
            s <= 0 -> "a moment"
            s < 90 -> "$s seconds"
            else -> "${(s + 59) / 60} minutes"
        }
    }
}
