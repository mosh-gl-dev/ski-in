package app.skiin.core.token

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.time.LocalDate
import java.util.Random

/**
 * The phone's blind-signature math against the server's: the vectors are the same as in
 * v2/server/tests/test_token.py (a 512-bit test key, never a real one).
 */
class BlindRsaTest {
    private fun h(s: String) = BigInteger(s, 16)

    private val p = h("ddc40c559ed445f4c269159d2af7c699a8fce28bb9563953484b30357678fbd7")
    private val q = h("dfbf6abdff4d877a22c6dfe29768d63c7edbd41ca2d64682bc85407d3fc88b49")
    private val n = h("c1d3987b8d3e69e7bdab24bc87d773e901a4efc936e4476f8f9698aacb2433d6add6e3be63395a60b3ccddb3df2d918fad6b5ab62c23874f1545d30c22358d4f")
    private val day = "2026-12-27"
    private val e = h("3643c2a34b3034bd")
    private val eNext = h("3cb7a874bda0ea95")
    private val token = ByteArray(32) { it.toByte() }
    private val r = h("1234567890abcdef1234567890abcdef")
    private val m = h("688e658b6f13e63e4977e10a57acd6d84efbacc9287b0ee695de140d09b51e7b2267addbac6f75d5c21360aa9997d896f783654142f2bc6d5ffa8fc2531ce23a")
    private val b = h("a3cc3eff13454b00ef9117b6695699eb1ae114ac8a90ddcc8f90da3bf3d623ad32961c39bcb594d0f66bbd34f3135890cce966d5de03f79cd2c425e757a194d0")
    private val s1 = h("8970a1f030ba070c6f1756b914947da7ed0361d9424eb53a3ca2077fccaf0102e629d82d2d2d8accf1c385ae6a69865c0e605d3bfcedb9f4b8793038815309dc")
    private val sig = h("566eee0c54b2b78b1a720f36d46d1285193f03bfa603ed3f1a83c4d677fb9e21ee619fa84399ade676281c0c9e68abeacf1c2da9ca3fe6e12d6b8f965dd9573a")

    /** The server's signing, for the round trip: d of the day from p and q. */
    private fun sign(x: BigInteger, day: String): BigInteger {
        val p1 = p.subtract(BigInteger.ONE)
        val q1 = q.subtract(BigInteger.ONE)
        val lam = p1.multiply(q1).divide(p1.gcd(q1))
        return x.modPow(BlindRsa.dayExponent(day).modInverse(lam), n)
    }

    @Test fun sameNumbersAsTheServer() {
        assertEquals(n, p.multiply(q))
        assertEquals(e, BlindRsa.dayExponent(day))
        assertEquals(eNext, BlindRsa.dayExponent("2026-12-28"))
        assertEquals(m, BlindRsa.fdh(token, n))
        assertEquals(b, BlindRsa.blind(token, r, n, e))
        assertEquals(s1, sign(b, day))
        assertEquals(sig, BlindRsa.unblind(s1, r, n))
        assertTrue(BlindRsa.verify(token, sig, n, e))
        assertFalse(BlindRsa.verify(token, sig, n, eNext))
        assertFalse(BlindRsa.verify(ByteArray(32), sig, n, e))
        assertEquals(sig, Blinding(day, token, r, n, e).finish(s1))
    }

    @Test fun primes() {
        assertTrue(BlindRsa.isPrime64(e))
        assertFalse(BlindRsa.isPrime64(e.add(BigInteger.valueOf(6))))
        assertFalse(BlindRsa.isPrime64(BigInteger.valueOf(3215031751L)))   // a strong pseudoprime to 2, 3, 5 and 7
        assertTrue(BlindRsa.isPrime64(BigInteger.ONE.shiftLeft(61).subtract(BigInteger.ONE)))
    }

    @Test fun aRoundTripWithRandomValues() {
        val rnd = Random(5)
        repeat(5) {
            val bl = Blinding.start(day, n, rnd)
            assertEquals(32, bl.token.size)
            val got = bl.finish(sign(bl.blinded, day))
            assertNotNull(got)
            assertTrue(BlindRsa.verify(bl.token, got!!, n, e))
            // a server that signs with another day's key, or answers garbage, is caught
            assertNull(bl.finish(sign(bl.blinded, "2026-12-28")))
            assertNull(bl.finish(BigInteger.ONE))
            assertNull(bl.finish(n))
        }
    }

    @Test fun noBlindingFactorForANonsenseModulus() {
        // a server answering n = 2 (or an even n) must not leave the token thread in an endless loop
        for (bad in listOf(BigInteger.valueOf(2), BigInteger.ONE, n.shiftLeft(1))) {
            assertTrue(runCatching { BlindRsa.randomR(bad, Random(1)) }.isFailure)
        }
    }

    @Test fun theBlindedValueSaysNothingOfTheToken() {
        val rnd = Random(9)
        val a = Blinding(day, token, BlindRsa.randomR(n, rnd), n, e)
        val c = Blinding(day, token, BlindRsa.randomR(n, rnd), n, e)
        assertFalse(a.blinded == c.blinded)          // the same token blinded twice: two unrelated numbers
    }
}

class DayTokenTest {
    private val t0 = 1_798_275_600_000L          // 26.12.2026 09:00 UTC
    private val tok = DayToken("2026-12-26", "ab".repeat(32), "c0ffee", t0, t0 + 5 * 60_000L)
    private val d26 = LocalDate.parse("2026-12-26")

    @Test fun usableWindow() {
        assertFalse(tok.usable(t0, d26, TokenUse.SEGMENT))                         // not before its first-use time
        assertTrue(tok.usable(t0 + 5 * 60_000L, d26, TokenUse.SEGMENT))
        assertTrue(tok.usable(t0 + 22 * 3_600_000L, d26.plusDays(1), TokenUse.PING))
        assertFalse(tok.usable(t0 + TokenRules.USE_MS, d26.plusDays(1), TokenUse.PING))
        assertFalse(tok.usable(t0 + 3_600_000L, d26.plusDays(2), TokenUse.ANSWER))  // not the server's day window
        assertFalse(tok.refreshDue(t0 + TokenRules.REFRESH_MS - 1))
        assertTrue(tok.refreshDue(t0 + TokenRules.REFRESH_MS))
    }

    @Test fun aFullQuotaStopsOnlyItsUse() {
        val full = tok.full(TokenUse.SEGMENT)
        val now = t0 + 3_600_000L
        assertFalse(full.usable(now, d26, TokenUse.SEGMENT))
        assertTrue(full.usable(now, d26, TokenUse.PING))
        assertTrue(full.usable(now, d26, TokenUse.ANSWER))
        assertFalse(full.full(TokenUse.PING).usable(now, d26, TokenUse.PING))
    }

    @Test fun encodeDecode() {
        val x = tok.full(TokenUse.PING)
        assertEquals(x, DayToken.decode(x.encode()))
        assertEquals("2026-12-26.${"ab".repeat(32)}.c0ffee", tok.header())
        assertNull(DayToken.decode(null))
        assertNull(DayToken.decode("2 a b"))
        assertNull(DayToken.decode("1 d t s x 0 0 0"))
    }
}
