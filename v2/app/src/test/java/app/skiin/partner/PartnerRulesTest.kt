package app.skiin.partner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The partner tab (spec 08): what to add now, the points as written, and when the way to "התרומות שלי" shows. */
class PartnerRulesTest {
    private fun day(site: String, date: String) = site to LocalDate.parse(date)

    @Test
    fun theLatestSkiedSiteFirstAndEachOnce() {
        val days = listOf(
            day("a", "2026-12-15"), day("a", "2026-12-16"), day("b", "2026-12-20"), day("c", "2026-01-03"),
            day("a", "2026-12-24"),
        )
        assertEquals(listOf("a", "b", "c"), PartnerRules.suggested(days, known = { true }))
    }

    @Test
    fun atMostThreeAndOnlySitesOfTheCatalogue() {
        val days = listOf(
            day("a", "2026-12-01"), day("b", "2026-12-02"), day("c", "2026-12-03"), day("d", "2026-12-04"),
            day("gone", "2026-12-05"), day("", "2026-12-06"),
        )
        assertEquals(listOf("d", "c", "b"), PartnerRules.suggested(days, known = { it != "gone" }))
        assertEquals(emptyList<String>(), PartnerRules.suggested(emptyList(), known = { true }))
    }

    @Test
    fun pointsWithAThousandsSeparator() {
        assertEquals("0", PartnerRules.points(0))
        assertEquals("20", PartnerRules.points(20))
        assertEquals("1,240", PartnerRules.points(1240))
        assertEquals("0", PartnerRules.points(-5))
    }

    @Test
    fun theRowOfMyItemsShowsToWhoSentOne() {
        assertFalse(PartnerRules.showMine(everSent = false, queued = false))
        assertTrue(PartnerRules.showMine(everSent = true, queued = false))
        assertTrue(PartnerRules.showMine(everSent = false, queued = true))
    }
}
