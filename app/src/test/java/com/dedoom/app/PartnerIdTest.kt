package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class PartnerIdTest {
    private fun account(n: Int) = PartnerId.Mine(ByteArray(32) { (it * 7 + n).toByte() })
    private val ann = account(1)
    private val bob = account(2)
    private val eve = account(3)
    private fun PartnerId.Mine.to(o: PartnerId.Mine, ch: String) = PartnerId.who(this, ch, o.pub)

    @Test fun theGroupIsASafePrime() {
        assertEquals(2048, PartnerId.P.bitLength())
        assertTrue(PartnerId.P.isProbablePrime(40))
        assertTrue(((PartnerId.P - BigInteger.ONE) / BigInteger.valueOf(2)).isProbablePrime(40))
    }

    @Test fun theSameAccountHasTheSameIdOnEveryLinkAndPhone() {
        val a = PartnerId.verify(ann, "dd_1", bob.to(ann, "dd_1"))
        assertNotNull(a)
        // A new code, and another phone signed in to the same account.
        assertEquals(a, PartnerId.verify(ann, "dd_2", account(2).to(ann, "dd_2")))
        assertNotEquals(a, PartnerId.verify(ann, "dd_1", eve.to(ann, "dd_1")))
        // Another account on this phone isn't given the earlier one's partner.
        assertNotEquals(a, PartnerId.verify(eve, "dd_1", bob.to(eve, "dd_1")))
    }

    @Test fun nobodyElseCanProveIt() {
        val real = bob.to(ann, "dd_1")
        // Eve knows Bob's public key and his proofs from her own link with him, and from another link of Ann's.
        assertNull(PartnerId.verify(ann, "dd_2", real))
        assertNull(PartnerId.verify(ann, "dd_1", bob.to(eve, "dd_1")))
        assertNull(PartnerId.verify(ann, "dd_1", LinkWho(bob.pub, eve.to(ann, "dd_1").proof)))
        // Ann's own proof sent back to her.
        assertNull(PartnerId.verify(ann, "dd_1", LinkWho(bob.pub, ann.to(bob, "dd_1").proof)))
    }

    @Test fun missingOrBrokenIsNotKnown() {
        assertNull(PartnerId.verify(null, "dd_1", bob.to(ann, "dd_1")))
        assertNull(PartnerId.verify(ann, "dd_1", null))
        assertNull(PartnerId.verify(ann, "dd_1", PartnerId.who(bob, "dd_1", null)))
        assertNull(PartnerId.verify(ann, "dd_1", LinkWho("x!", "y")))
        assertNull("the same account on both phones", PartnerId.verify(ann, "dd_1", account(1).to(ann, "dd_1")))
        // Keys that would give a secret anyone knows.
        for (v in listOf(BigInteger.ZERO, BigInteger.ONE, PartnerId.P - BigInteger.ONE, PartnerId.P)) {
            val b = v.toByteArray().let { if (it.size > 256) it.copyOfRange(it.size - 256, it.size) else it }
            assertEquals("", PartnerId.who(ann, "dd_1", AccountCrypto.b64(ByteArray(256 - b.size) + b)).proof)
        }
    }
}
