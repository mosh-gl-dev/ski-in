package app.skiin.settings

import app.skiin.R
import app.skiin.nav.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The newer terms document from the server and the question "עדכנו את התנאים" (spec 11). */
class TermsDocRulesTest {
    private val hour = 3600_000L
    private val t0 = 1_800_000_000_000L

    private fun doc(version: Int, material: Int = version, updated: String = "2027-02-01", n: Int = 2) =
        TermsDocument(version, material, updated, (1..n).map { TermsSection("כותרת $it", "פסקה $it") })

    @Test
    fun theServerIsAskedAtMostOnceADay() {
        assertTrue(TermsDocRules.due(t0, acceptedMs = 1, okMs = 0, tryMs = 0))
        assertFalse(TermsDocRules.due(t0 + 23 * hour, acceptedMs = 1, okMs = t0, tryMs = t0))
        assertTrue(TermsDocRules.due(t0 + 24 * hour, acceptedMs = 1, okMs = t0, tryMs = t0))
    }

    @Test
    fun nothingIsAskedBeforeThePrivacyScreenWasConfirmed() {
        assertFalse(TermsDocRules.due(t0, acceptedMs = 0, okMs = 0, tryMs = 0))
    }

    @Test
    fun aQuestionWithoutAnAnswerWaitsAnHour() {
        assertFalse(TermsDocRules.due(t0 + hour - 1, acceptedMs = 1, okMs = 0, tryMs = t0))
        assertTrue(TermsDocRules.due(t0 + hour, acceptedMs = 1, okMs = 0, tryMs = t0))
        // a day after the last answer, and the try of a moment ago failed
        assertFalse(TermsDocRules.due(t0 + 25 * hour, acceptedMs = 1, okMs = t0, tryMs = t0 + 25 * hour - 5))
    }

    @Test
    fun aClockSetBackAsksAgain() {
        assertTrue(TermsDocRules.due(t0 - 5 * hour, acceptedMs = 1, okMs = t0, tryMs = t0))
    }

    @Test
    fun onlyADocumentInsideTheLimitsIsKept() {
        assertNotNull(TermsDocRules.valid(doc(2)))
        assertNotNull(TermsDocRules.valid(doc(5, material = 2)))
        assertNull(TermsDocRules.valid(doc(0)))
        assertNull(TermsDocRules.valid(doc(2, material = 3)))
        assertNull(TermsDocRules.valid(doc(2, material = 0)))
        assertNull(TermsDocRules.valid(doc(2, updated = "1.2.2027")))
        assertNull(TermsDocRules.valid(doc(2, updated = "")))
        assertNull(TermsDocRules.valid(doc(2, n = 0)))
        assertNull(TermsDocRules.valid(doc(2, n = TermsDocRules.MAX_SECTIONS + 1)))
        assertNull(TermsDocRules.valid(doc(2).copy(sections = listOf(TermsSection(" ", "p")))))
        assertNull(TermsDocRules.valid(doc(2).copy(sections = listOf(TermsSection("h", "")))))
        assertNull(TermsDocRules.valid(doc(2).copy(sections = listOf(TermsSection("h", "x".repeat(TermsDocRules.MAX_PARAGRAPH + 1))))))
    }

    @Test
    fun onlyANewerDocumentReplacesWhatThePhoneHolds() {
        assertTrue(TermsDocRules.replaces(packed = 1, kept = null, sent = doc(2)))
        assertTrue(TermsDocRules.replaces(packed = 1, kept = doc(2), sent = doc(3)))
        assertFalse(TermsDocRules.replaces(packed = 1, kept = doc(2), sent = doc(2)))
        assertFalse(TermsDocRules.replaces(packed = 3, kept = null, sent = doc(2)))     // the app was updated past it
        assertFalse(TermsDocRules.replaces(packed = 1, kept = null, sent = null))       // the answer had no text
        assertFalse(TermsDocRules.replaces(packed = 1, kept = null, sent = doc(2, n = 0)))
    }

    @Test
    fun thePackedDocumentShowsUntilANewerOneIsKept() {
        assertNull(TermsDocRules.shown(packed = 1, kept = null))
        assertEquals(doc(2), TermsDocRules.shown(packed = 1, kept = doc(2)))
        assertNull(TermsDocRules.shown(packed = 2, kept = doc(2)))                       // the update of the app caught up
        assertEquals(1, TermsDocRules.inForce(1, null))
        assertEquals(3, TermsDocRules.inForce(1, doc(3)))
        assertEquals(4, TermsDocRules.inForce(4, doc(3)))
    }

    private fun asks(accepted: Int, packed: Int = 1, packedMaterial: Int = 1, kept: TermsDocument? = null, server: Int = 0, at: Long = 5) =
        TermsDocRules.asks(at, accepted, packed, packedMaterial, kept, server)

    @Test
    fun aMaterialChangeAsksOnce() {
        assertFalse(asks(accepted = 1))
        assertTrue(asks(accepted = 1, kept = doc(2)))
        assertFalse(asks(accepted = 2, kept = doc(2)))                                   // after "הבנתי"
    }

    @Test
    fun aChangeOfWordingAloneDoesNotAsk() {
        assertFalse(asks(accepted = 1, kept = doc(3, material = 1)))
        assertTrue(asks(accepted = 1, kept = doc(3, material = 2)))
        assertFalse(asks(accepted = 2, kept = doc(3, material = 2)))
    }

    @Test
    fun nobodyIsAskedBeforeTheFirstConsent() {
        assertFalse(asks(accepted = 0, kept = doc(2), at = 0))
    }

    @Test
    fun anUpdateOfTheAppWithAMaterialChangeAsksToo() {
        assertTrue(asks(accepted = 1, packed = 2, packedMaterial = 2))
        assertFalse(asks(accepted = 1, packed = 2, packedMaterial = 1))
        // the server says which packed version was material when the app itself does not
        assertTrue(asks(accepted = 1, packed = 2, packedMaterial = 1, server = 2))
    }

    @Test
    fun aChangeThePhoneCannotShowIsNotAskedAbout() {
        // the server named version 3 as material but its text was not kept: there is nothing to read yet
        assertFalse(asks(accepted = 1, packed = 1, server = 3))
    }

    @Test
    fun theRangeIsWrittenInThePhonesUnits() {
        assertEquals("עד 100 ק״מ מאתר", TermsDocRules.text("עד {km} מאתר", "100 ק״מ"))
        assertEquals("עד 62 מייל (100 ק״מ) מאתר", TermsDocRules.text("עד {km} מאתר", "62 מייל (100 ק״מ)"))
        assertEquals("בלי טווח", TermsDocRules.text("בלי טווח", "100 ק״מ"))
    }

    @Test
    fun theQuestionHasTheSpecsWords() {
        assertEquals("עדכנו את התנאים", TestStrings.text(R.string.w9_terms_new_title, emptyArray()))
        assertEquals("קרא", TestStrings.text(R.string.w9_terms_new_read, emptyArray()))
        assertEquals("הבנתי", TestStrings.text(R.string.w9_terms_new_ok, emptyArray()))
    }
}
