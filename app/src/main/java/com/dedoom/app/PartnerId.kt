package com.dedoom.app

import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.security.MessageDigest

/*
 * Who the partner is, beyond the link code (0.6.1). Plain Kotlin (no Android), unit-tested in PartnerIdTest.
 *
 * A link code names a mailbox, not a person: a new code is a new mailbox. So that the same partner is known
 * again under a new code, each signed-in phone proves its account inside the encrypted state. The account's
 * data key (random, the same on every phone signed in to the account, never sent) gives a key pair; the
 * state carries the public half and a proof made for exactly this partner, this link and this direction. Only
 * someone with the account's data key can make it: an earlier partner who has seen the public half, or a
 * proof on another link, can't. The server takes no part and sees none of it.
 *
 * What it proves: this phone is (or was) signed in to the same account as before. It says nothing about who
 * holds the phone, and the server doesn't vouch for it. Anything missing or wrong is "not known" (null).
 */

/** In [Wire.who]. [pub]: the sender's public key. [proof]: made for the receiver's key; empty until that is known. */
@Serializable
data class LinkWho(val pub: String, val proof: String = "")

object PartnerId {
    /** The 2048-bit group of RFC 3526 (group 14), generator 2. */
    internal val P = BigInteger(
        "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
            "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
            "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
            "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
            "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
            "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
            "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
            "3995497CEA956AE515D2261898FA051015728E5A8AACAA68FFFFFFFFFFFFFFFF",
        16,
    )
    private val G = BigInteger.valueOf(2)
    private const val BYTES = 256

    /** This phone's side: made from the account's data key ([secret]). */
    class Mine(secret: ByteArray) {
        internal val x = BigInteger(1, AccountCrypto.hmac(secret, "de-doom/v1/partner-link"))
        val pub: String = encode(G.modPow(x, P))
    }

    /** What goes in [Wire.who]; [their]: the partner's public key as last received ("" or null: none yet). */
    fun who(me: Mine, channel: String, their: String?): LinkWho =
        LinkWho(me.pub, if (their.isNullOrEmpty()) "" else proof(me, their, channel, from = me.pub, to = their).orEmpty())

    /**
     * The partner's id when [w] is proven on the link with mailbox [channel], else null. It is bound to both
     * accounts, so another account on this phone doesn't bring an earlier one's partner back either.
     */
    fun verify(me: Mine?, channel: String, w: LinkWho?): String? {
        // The same account on both phones can't be told from this phone's own state: not known.
        if (me == null || w == null || w.proof.isEmpty() || w.pub == me.pub) return null
        val want = proof(me, w.pub, channel, from = w.pub, to = me.pub) ?: return null
        if (!MessageDigest.isEqual(want.toByteArray(), w.proof.toByteArray())) return null
        return sha("de-doom/v1/partner-pair|${me.pub}|${w.pub}".toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
    }

    private fun proof(me: Mine, their: String, channel: String, from: String, to: String): String? {
        val y = decode(their) ?: return null
        val key = sha(bytes(y.modPow(me.x, P)))
        return AccountCrypto.b64(AccountCrypto.hmac(key, "de-doom/v1/partner-proof|$channel|$from|$to"))
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun bytes(v: BigInteger): ByteArray {
        val b = v.toByteArray().let { if (it.size > BYTES) it.copyOfRange(it.size - BYTES, it.size) else it }
        return ByteArray(BYTES - b.size) + b
    }

    private fun encode(v: BigInteger) = AccountCrypto.b64(bytes(v))

    /** Only a proper key in its one spelling: never 0, 1 or p-1, which would give a secret anyone knows. */
    private fun decode(s: String): BigInteger? = runCatching {
        if (s.length > 400) return null
        BigInteger(1, AccountCrypto.unb64(s)).takeIf { it > BigInteger.ONE && it < P - BigInteger.ONE && encode(it) == s }
    }.getOrNull()
}
