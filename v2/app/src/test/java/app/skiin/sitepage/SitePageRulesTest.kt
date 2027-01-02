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

    /** Spec 10, rule 15, and spec 11 "יחידות": the page's length and altitudes in the chosen units. */
    @Test
    fun numbersInTheChosenUnits() {
        val metric = app.skiin.core.units.UnitSystem.Metric
        val imperial = app.skiin.core.units.UnitSystem.Imperial
        // metric: exactly what the page wrote before
        assertEquals("239", SitePageRules.pisteLength(239.4, metric))
        assertEquals("1,377–2,872", SitePageRules.altitudes(1377, 2872, metric))
        // miles, whole as the km figure, never 0
        assertEquals("149", SitePageRules.pisteLength(239.4, imperial))
        assertEquals("1", SitePageRules.pisteLength(0.4, imperial))
        // feet rounded to 10, with the thousands separator
        assertEquals("4,520–9,420", SitePageRules.altitudes(1377, 2872, imperial))
        assertEquals("9,420", SitePageRules.altitudes(0, 2872, imperial))
        assertNull(SitePageRules.altitudes(1377, 0, imperial))
    }

    /** Spec 11: the price the admin enters in "מחירי סקי-פס" shows on the page; spec 12: none entered, none shown. */
    @Test
    fun theDayPassOfTheSite() {
        val price: (Int) -> String = { "$it EUR" }
        val p = SitePass.of(app.skiin.core.planner.PassPrice(75, 45, " 2026/27 "), price)!!
        assertEquals("75 EUR", p.adult)
        assertEquals("45 EUR", p.child)
        assertEquals("2026/27", p.season)
        // only one of the two entered: the other has no row
        val adultOnly = SitePass.of(app.skiin.core.planner.PassPrice(80, null, ""), price)!!
        assertEquals("80 EUR", adultOnly.adult)
        assertNull(adultOnly.child)
        // nothing entered: no card at all
        assertNull(SitePass.of(null, price))
        assertNull(SitePass.of(app.skiin.core.planner.PassPrice(null, null, "2026/27"), price))
        assertNull(SitePass.of(app.skiin.core.planner.PassPrice(0, null, ""), price))
        // the page reads it from the server's answer
        val page = app.skiin.core.planner.CommunityJson.page(
            """{"site":"3e67d6a45d39","currency":"EUR","items":[],"rev":"x","points":20,"pass":{"adult":79,"child":47,"season":"2026/27","currency":"EUR"}}""",
        )
        assertEquals("79 EUR", SitePass.of(page.pass, price)!!.adult)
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

/** "מידע על אתר" (spec 07): the bar of piste colours, its label, and which items may be reported as wrong. */
class SitePageW8Test {
    private fun item(id: String, pending: Boolean = false) = SiteItem("שם", null, "", "דנה", female = true, pending = pending, id = id)

    @Test
    fun theBarAndItsLabel() {
        val measured = app.skiin.core.sites.PisteSplit.of(0.0, 30.0, 50.0, 20.0, verified = false)
        assertEquals(listOf(30, 50, 20), SitePageRules.bar(measured).map { it.second })
        // "כשחלוקת הצבעים לא אומתה, מוצגת התווית 'החלוקה עוד לא אומתה' ליד הפס"
        assertTrue(SitePageRules.unverified(measured))
        assertFalse(SitePageRules.unverified(app.skiin.core.sites.PisteSplit.of(0.0, 30.0, 50.0, 20.0, verified = true)))
        // "אם אין חלוקה כלל, הפס והמקרא לא מוצגים", and no label without a bar
        assertTrue(SitePageRules.bar(null).isEmpty())
        assertFalse(SitePageRules.unverified(null))
    }

    @Test
    fun onlyAnApprovedItemOfTheServerIsReported() {
        assertTrue(SitePageRules.canReport(item("0123456789abcdef"), open = true))
        assertFalse(SitePageRules.canReport(item("0123456789abcdef", pending = true), open = true))
        assertFalse(SitePageRules.canReport(item(""), open = true))
        assertFalse(SitePageRules.canReport(item("q:17"), open = true))
    }

    @Test
    fun aReportIsOfferedOnlyWhileTheSwitchIsOpen() {
        assertTrue(SitePageRules.REPORTS_OPEN)
        assertTrue(SitePageRules.canReport(item("0123456789abcdef")))
        assertFalse(SitePageRules.canReport(item("0123456789abcdef"), open = false))
    }

    @Test
    fun aSecondReportOfAnItemIsNotSentWhileTheFirstIsOnItsWay() {
        val g = ReportGuard()
        assertNull(g.begin("a"))
        // the same item again before the answer: dropped; another item goes
        assertEquals(ReportResult.BUSY, g.begin("a"))
        assertNull(g.begin("b"))
        assertFalse(g.reported("a"))
        g.end("a", ReportResult.DONE)
        assertTrue(g.reported("a"))
        assertEquals(ReportResult.AGAIN, g.begin("a"))
        // a report that failed may be tried again
        g.end("b", ReportResult.OFFLINE)
        assertFalse(g.reported("b"))
        assertNull(g.begin("b"))
        g.end("b", ReportResult.AGAIN)
        assertEquals(ReportResult.AGAIN, g.begin("b"))
    }

    @Test
    fun theReportCallAndWhatItsFailureMeans() {
        assertEquals("/v1/sites/3e67d6a45d39/items/0123456789abcdef/report", ItemReports.path("3e67d6a45d39", "0123456789abcdef"))
        assertEquals(listOf("wrong", "old", "closed", "offensive"), ReportReason.entries.map { it.key })
        assertEquals(ReportResult.OFFLINE, ItemReports.result(0))
        assertEquals(ReportResult.AGAIN, ItemReports.result(409))
        assertEquals(ReportResult.FAILED, ItemReports.result(404))
        assertEquals(ReportResult.FAILED, ItemReports.result(500))
    }
}
