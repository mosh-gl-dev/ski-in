package app.skiin.core.token

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Random

/**
 * The phone's half of the anonymous daily token (spec 12, "כללים כלליים"; v2/server/skiin/token.py has the server's
 * half and the same numbers, checked by shared test vectors).
 *
 * An RSA blind signature: the phone makes 32 random bytes t, hashes them to m < n ([fdh]), and sends
 * b = m * r^e mod n for a random r. The server signs b without seeing m; dividing by r gives sig = m^d mod n, a
 * signature on t that the server never saw, so no call that carries it can be linked to the account that asked.
 * The exponent e belongs to a UTC day ([dayExponent]), which binds the token to its day; the phone derives it
 * itself, so the server cannot vary the exponent to tag one phone (a modulus per phone is not ruled out: n is not
 * pinned yet).
 */
object BlindRsa {
    private val FDH_DOMAIN = "skiin-day-token-v1".toByteArray(Charsets.US_ASCII)
    private val E_DOMAIN = "skiin-day-token-e-v1".toByteArray(Charsets.US_ASCII)
    /** Exact Miller-Rabin bases below 3.3e24: the 62-bit exponents are decided the same on both sides. */
    private val BASES = longArrayOf(2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37)
    private val TWO = BigInteger.valueOf(2)

    /** The public exponent of a UTC day "YYYY-MM-DD": the first prime from a 62-bit odd number hashed from it. */
    fun dayExponent(day: String): BigInteger {
        val h = sha256(E_DOMAIN + day.toByteArray(Charsets.US_ASCII))
        var x = BigInteger(1, h.copyOfRange(0, 8)).shiftRight(2).setBit(61).setBit(0)
        while (!isPrime64(x)) x = x.add(TWO)
        return x
    }

    fun isPrime64(n: BigInteger): Boolean {
        if (n < TWO) return false
        for (p in BASES) {
            val bp = BigInteger.valueOf(p)
            if (n.mod(bp).signum() == 0) return n == bp
        }
        val m = n.subtract(BigInteger.ONE)
        val s = m.lowestSetBit
        val d = m.shiftRight(s)
        for (a in BASES) {
            var x = BigInteger.valueOf(a).modPow(d, n)
            if (x == BigInteger.ONE || x == m) continue
            var witness = true
            for (i in 1 until s) {
                x = x.multiply(x).mod(n)
                if (x == m) { witness = false; break }
            }
            if (witness) return false
        }
        return true
    }

    /** Full-domain hash of the token to a number below n: SHA-256 blocks with a counter, 16 bytes more than n. */
    fun fdh(token: ByteArray, n: BigInteger): BigInteger {
        val nlen = (n.bitLength() + 7) / 8
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (out.size() < nlen + 16) {
            val ctr = byteArrayOf((i ushr 24).toByte(), (i ushr 16).toByte(), (i ushr 8).toByte(), i.toByte())
            out.write(sha256(FDH_DOMAIN + ctr + token))
            i++
        }
        return BigInteger(1, out.toByteArray().copyOfRange(0, nlen + 16)).mod(n)
    }

    fun blind(token: ByteArray, r: BigInteger, n: BigInteger, e: BigInteger): BigInteger =
        fdh(token, n).multiply(r.modPow(e, n)).mod(n)

    fun unblind(signed: BigInteger, r: BigInteger, n: BigInteger): BigInteger = signed.multiply(r.modInverse(n)).mod(n)

    fun verify(token: ByteArray, sig: BigInteger, n: BigInteger, e: BigInteger): Boolean =
        sig.signum() > 0 && sig < n && sig.modPow(e, n) == fdh(token, n)

    /** A blinding factor: random, below n and invertible mod n. */
    fun randomR(n: BigInteger, rnd: Random): BigInteger {
        require(n.bitLength() > 8 && n.testBit(0)) { "not a modulus" }   // else the loop below may never end
        while (true) {
            val r = BigInteger(n.bitLength() + 64, rnd).mod(n)
            if (r > BigInteger.ONE && r.gcd(n) == BigInteger.ONE) return r
        }
    }

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
}

/** A token on its way: what the phone keeps between asking and the server's answer. Never sent but [blinded]. */
class Blinding(val day: String, val token: ByteArray, val r: BigInteger, val n: BigInteger, val e: BigInteger) {
    val blinded: BigInteger = BlindRsa.blind(token, r, n, e)

    /** The signature on [token] from the server's answer to [blinded], or null when it does not verify. */
    fun finish(signed: BigInteger): BigInteger? {
        if (signed.signum() <= 0 || signed >= n) return null
        val sig = BlindRsa.unblind(signed, r, n)
        return if (BlindRsa.verify(token, sig, n, e)) sig else null
    }

    companion object {
        /** Starts a token for [day] with the server's modulus [n]; e is derived here, not taken from the server. */
        fun start(day: String, n: BigInteger, rnd: Random): Blinding {
            val t = ByteArray(TokenRules.TOKEN_BYTES).also { rnd.nextBytes(it) }
            return Blinding(day, t, BlindRsa.randomR(n, rnd), n, BlindRsa.dayExponent(day))
        }
    }
}
