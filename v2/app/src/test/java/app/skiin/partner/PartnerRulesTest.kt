package app.skiin.partner

import app.skiin.ui.Dest
import app.skiin.ui.ShellState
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

    @Test
    fun theRowShowsForAnAccountThatCameToThisPhone() {
        // no mark of a sending on this phone, but the copy kept for the account has items
        assertTrue(PartnerRules.showMine(everSent = false, queued = false, keptItems = 3))
        assertFalse(PartnerRules.showMine(everSent = false, queued = false, keptItems = 0))
    }

    @Test
    fun addOverAFormOfTheSiteGoesBackToItAndOpensNoSecondOne() {
        // "הוספת מידע" of a -> "הצטרף לתוכנית השותפים" -> "הוסף" on the card of a
        val s = ShellState()
        s.start(Dest.Tabs, Dest.SitePage("a"), Dest.AddInfo("a", "tip"), Dest.Partner)
        assertTrue(s.backWhere(match = { it is Dest.AddInfo && it.site == "a" }))
        assertEquals(Dest.AddInfo("a", "tip"), s.top)
        assertEquals(3, s.depth)
        // no form of that site under the screen: nothing is closed, and the caller opens one
        s.go(Dest.Partner)
        assertFalse(s.backWhere(match = { it is Dest.AddInfo && it.site == "b" }))
        assertEquals(4, s.depth)
        // the screen on top is never the one gone back to
        s.start(Dest.Tabs, Dest.AddInfo("a"))
        assertFalse(s.backWhere(match = { it is Dest.AddInfo }))
        // the nearest of two
        s.start(Dest.AddInfo("a"), Dest.Partner, Dest.AddInfo("b"), Dest.Partner)
        assertTrue(s.backWhere(match = { it is Dest.AddInfo }))
        assertEquals(Dest.AddInfo("b"), s.top)
    }
}
