package app.skiin.core.handover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCodeTest {
    @Test
    fun aCodeIsEightAsciiDigitsWithSpacesAndHyphensBetweenThem() {
        assertEquals("12345678", MoveCode.clean("12345678"))
        assertEquals("12345678", MoveCode.clean(" 1234 5678 "))
        assertEquals("12345678", MoveCode.clean("1234-5678"))
        assertEquals("12345678", MoveCode.clean("\u200e1234\u00a05678\u200f"))
        assertEquals("00000000", MoveCode.clean("0000 0000"))
        assertNull(MoveCode.clean("1234567"))
        assertNull(MoveCode.clean("123456789"))
        assertNull(MoveCode.clean("1234567a"))
        assertNull(MoveCode.clean(""))
        assertNull(MoveCode.clean(null))
        // digits of another script are not the server's digits
        assertNull(MoveCode.clean("١٢٣٤٥٦٧٨"))
    }

    @Test
    fun theAddressOfTheQrGivesItsCode() {
        assertEquals("skiin://move?code=12345678", MoveCode.uri("12345678"))
        assertEquals("12345678", MoveCode.fromUri("skiin://move?code=12345678"))
        assertEquals("12345678", MoveCode.fromUri(" SKIIN://move?code=12345678\n"))
        assertEquals("12345678", MoveCode.fromUri("skiin://move?code=12345678&x=1"))
        assertNull(MoveCode.fromUri("skiin://move?code=1234567"))
        assertNull(MoveCode.fromUri("skiin://join?code=12345678"))
        assertNull(MoveCode.fromUri("https://example.com/?code=12345678"))
        assertNull(MoveCode.fromUri("12345678"))
        assertNull(MoveCode.fromUri(null))
    }

    @Test
    fun theFieldKeepsDigitsOnlyAndTakesAPastedAddress() {
        assertEquals("1234", MoveCode.typed("12a3 4"))
        assertEquals("12345678", MoveCode.typed("1234 5678 9"))
        assertEquals("12345678", MoveCode.typed("skiin://move?code=12345678"))
        assertEquals("", MoveCode.typed("abc"))
    }

    @Test
    fun shownInTwoFours() {
        assertEquals("1234 5678", MoveCode.grouped("12345678"))
        assertEquals("1234", MoveCode.grouped("1234"))
        assertEquals("1234 5", MoveCode.grouped("12345"))
        assertEquals("", MoveCode.grouped(""))
    }

    @Test
    fun theClockRunsDownFromTenMinutes() {
        assertEquals("10:00", MoveCode.clock(MoveCode.VALID_MS))
        assertEquals("9:59", MoveCode.clock(MoveCode.VALID_MS - 1000))
        assertEquals("10:00", MoveCode.clock(MoveCode.VALID_MS - 1))
        assertEquals("1:05", MoveCode.clock(65_000))
        assertEquals("0:01", MoveCode.clock(1))
        assertEquals("0:00", MoveCode.clock(0))
        assertEquals("0:00", MoveCode.clock(-5000))
        assertEquals(10, MoveCode.minutesLeft(MoveCode.VALID_MS))
        assertEquals(10, MoveCode.minutesLeft(MoveCode.VALID_MS - 1000))
        assertEquals(9, MoveCode.minutesLeft(9 * 60_000L))
        assertEquals(1, MoveCode.minutesLeft(1))
        assertEquals(0, MoveCode.minutesLeft(0))
        assertEquals(0, MoveCode.minutesLeft(-1))
    }

    @Test
    fun theServersRefusalsBecomeTheProblemsOfTheScreens() {
        assertEquals(MoveProblem.OFFLINE, MoveProblem.of(0, "offline"))
        assertEquals(MoveProblem.BAD_CODE, MoveProblem.of(400, "bad_code"))
        assertEquals(MoveProblem.NOT_FOUND, MoveProblem.of(404, "not_found"))
        assertEquals(MoveProblem.EXPIRED, MoveProblem.of(410, "expired"))
        assertEquals(MoveProblem.BLOCKED, MoveProblem.of(429, "blocked"))
        assertEquals(MoveProblem.TOO_MANY, MoveProblem.of(429, "too_many"))
        assertEquals(MoveProblem.OTHER, MoveProblem.of(500, "http_500"))
        assertEquals(MoveProblem.OTHER, MoveProblem.of(404, "http_404"))
        assertEquals(MoveProblem.OTHER, MoveProblem.of(401, "no_account"))
    }

    @Test
    fun theOldPhoneKeepsAskingWhileItsCodeCanStillBeTaken() {
        assertEquals(MovedStep.MOVED, MovedRules.step(true, 5, 100))
        assertEquals(MovedStep.MOVED, MovedRules.step(true, 500, 100))
        assertEquals(MovedStep.KEEP_ASKING, MovedRules.step(false, 5, 100))
        assertEquals(MovedStep.KEEP_ASKING, MovedRules.step(false, 100, 100))
        assertEquals(MovedStep.FORGET, MovedRules.step(false, 101, 100))
        // no answer: the phone was without signal when the account was taken, and asks again later
        assertEquals(MovedStep.KEEP_ASKING, MovedRules.step(null, 5, 100))
        assertEquals(MovedStep.KEEP_ASKING, MovedRules.step(null, 500, 100))
    }
}
