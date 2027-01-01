package app.skiin.sitepage

import app.skiin.core.sites.Site
import app.skiin.sites.SiteMaps
import app.skiin.sites.SiteText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "מידע על אתר" (spec 07): the figures and their tag, the parts' items, the numbers as written. */
class SitePageRulesTest {
    @Test
    fun eightFiguresAndTheRestInTheTag() {
        // "כשהמונה 14, מוצג '14 גולשי סקי-אין באתר עכשיו', 8 דמויות, התג '+6'"
        assertEquals(8 to 6, SitePageRules.faces(14))
        assertEquals(8 to 0, SitePageRules.faces(8))
        assertEquals(3 to 0, SitePageRules.faces(3))
        assertEquals(0 to 0, SitePageRules.faces(-2))
    }

    @Test
    fun threeItemsAPartUntilShowAll() {
        assertEquals(3, SitePageRules.shownItems(5, expanded = false))
        assertEquals(5, SitePageRules.shownItems(5, expanded = true))
        assertEquals(2, SitePageRules.shownItems(2, expanded = false))
        assertTrue(SitePageRules.showAll(4, expanded = false))
        assertFalse(SitePageRules.showAll(3, expanded = false))
        assertFalse(SitePageRules.showAll(9, expanded = true))
    }

    @Test
    fun parkingAddsItsOwnKind() {
        // spec 07 recommends a sixth kind "חניה והגעה", and the server has it: the part opens it, not "טיפ"
        assertEquals(app.skiin.core.planner.ItemKind.PARKING, SiteSectionKind.Parking.item)
        assertEquals(app.skiin.core.planner.ItemKind.RENT, SiteSectionKind.Rent.item)
        assertEquals(app.skiin.core.planner.ItemKind.TIP, SiteSectionKind.Tips.item)
        assertEquals(listOf("Food", "Rent", "Tips", "Parking"), SiteSectionKind.entries.map { it.name })
    }

    @Test
    fun theNameAfterLamed() {
        assertTrue(SitePageRules.hebrew("אישגל"))
        assertFalse(SitePageRules.hebrew("Ischgl"))
        assertFalse(SitePageRules.hebrew(""))
    }

    @Test
    fun numbersAsTheSpecWritesThem() {
        // "טווח גובה 1,377–2,872"; "אורך מסלולים בק״מ שלמים"
        assertEquals("1,377–2,872", SiteText.altitudes(1377, 2872))
        assertEquals("2,872", SiteText.altitudes(0, 2872))
        assertNull(SiteText.altitudes(1377, 0))
        assertEquals("239", SiteText.km(239.4))
        assertEquals("1", SiteText.km(0.4))
    }

    @Test
    fun namesAndTheMapOnThePhone() {
        val ischgl = Site("3e67d6a45d39", "Ischgl", "אישגל", listOf("AT"), 47.0, 10.3, emptyList())
        assertEquals("אישגל", SiteText.title(ischgl))
        assertEquals("Ischgl", SiteText.latin(ischgl))
        assertNull(SiteText.latin(Site("x", "Kühtai", "", listOf("AT"), 47.2, 11.0, emptyList())))
        // today only the shipped map is on the phone
        assertTrue(SiteMaps.mapOnDevice("3e67d6a45d39"))
        assertFalse(SiteMaps.mapOnDevice("aaaaaaaaaaaa"))
        assertFalse(SiteMaps.mapOnDevice(""))
    }
}
