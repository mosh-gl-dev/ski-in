package app.skiin.core.sites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale

/** "רשימת אתרים" (spec 07): the first chip, the order of a country, the search over every country. Synthetic sites. */
class SiteListTest {
    private fun site(id: String, en: String, he: String = "", vararg cc: String, km: Double = 0.0) =
        Site(id, en, he, cc.toList(), 46.0, 10.0, emptyList(), km = km)

    private val sites = listOf(
        site("soel", "Sölden", "זלדן", "AT", km = 144.0),
        site("isch", "Ischgl", "אישגל", "AT", km = 239.0),
        site("val", "Val d'Isère", "ואל דיזר", "FR", km = 150.0),
        site("pds", "Portes du Soleil", "פורט דו סולי", "FR", "CH", km = 600.0),
        site("zerm", "Zermatt", "צרמט", "CH", km = 200.0),
        site("cerv", "Cervinia", "", "IT", km = 150.0),
        site("arl", "Arlberg Small", "", "AT", km = 0.0),
    )
    private val names = mapOf(
        "AT" to listOf("אוסטריה", "Austria"), "FR" to listOf("צרפת", "France"),
        "IT" to listOf("איטליה", "Italy"), "CH" to listOf("שווייץ", "Switzerland"),
    )

    private fun ids(list: List<Int>) = list.map { sites[it].id }

    @Test
    fun theFirstChipIsTheLastHolidayThenAMapThenAustria() {
        // "בכניסה ראשונה בלי חופשות ובלי מפות, השבב 'אוסטריה' מסומן"
        assertEquals("AT", SiteList.defaultCountry(null, emptyList()))
        // "אחרי חופשה שהוקלטה בצרפת, המסך נפתח עם השבב 'צרפת' מסומן"
        assertEquals("FR", SiteList.defaultCountry("FR", listOf("AT")))
        assertEquals("IT", SiteList.defaultCountry(null, listOf("IT", "AT")))
        assertEquals("IT", SiteList.defaultCountry("", listOf("", "IT")))
    }

    @Test
    fun aCountryHoldsItsSitesAndThoseAcrossItsBorder() {
        assertEquals(listOf("soel", "isch", "arl"), ids(SiteList.inCountry(sites, "AT")))
        assertEquals(listOf("pds", "zerm"), ids(SiteList.inCountry(sites, "CH")))
        assertTrue(SiteList.inCountry(sites, "NO").isEmpty())
    }

    @Test
    fun theCountriesComeWithTheMostSitesFirst() {
        assertEquals(listOf("AT", "CH", "FR", "IT"), SiteList.countries(sites))
    }

    @Test
    fun mySitesFirstThenTheAlphabet() {
        val he = Collator.getInstance(Locale("he"))
        val at = SiteList.inCountry(sites, "AT")
        val plain = SiteList.order(sites, at, { false }, { it.name(hebrew = true) }, he)
        // Latin before Hebrew in the Hebrew collation; inside each, the alphabet
        assertEquals(listOf("arl", "isch", "soel"), ids(plain))
        val mine = setOf(sites.indexOfFirst { it.id == "soel" })
        assertEquals(listOf("soel", "arl", "isch"), ids(SiteList.order(sites, at, { it in mine }, { it.name(hebrew = true) }, he)))
    }

    @Test
    fun theSearchCrossesCountries() {
        // "הקלדת 'זל' מציגה את זלדן גם כשהשבב המסומן הוא 'צרפת'": the search ignores the chip
        assertEquals(listOf("soel"), ids(SiteList.search(sites, "זל", names)))
        // "הקלדת 'Ischgl' והקלדת 'אישגל' מחזירות את אותו אתר"
        assertEquals(ids(SiteList.search(sites, "Ischgl", names)), ids(SiteList.search(sites, "אישגל", names)))
        assertEquals(listOf("isch"), ids(SiteList.search(sites, "  ISCHGL ", names)))
    }

    @Test
    fun oneCharacterChangesNothing() {
        // "הקלדת תו אחד לא משנה את הרשימה"
        assertTrue(SiteList.search(sites, "ז", names).isEmpty())
        assertTrue(SiteList.search(sites, " ", names).isEmpty())
    }

    @Test
    fun aCountryNameFindsItsSitesAfterTheNames() {
        // "שווייץ" matches no site name: every site in Switzerland, the bigger first
        assertEquals(listOf("pds", "zerm"), ids(SiteList.search(sites, "שוויי", names)))
        assertEquals(listOf("pds", "zerm"), ids(SiteList.search(sites, "switz", names)))
        // "Ital" is not in a site name; Italy holds Cervinia
        assertEquals(listOf("cerv"), ids(SiteList.search(sites, "ital", names)))
        // a site name hit stays first, the country's sites follow without repeating it
        val fr = ids(SiteList.search(sites, "fra", names))
        assertEquals(listOf("pds", "val"), fr)
    }

    @Test
    fun nothingFoundIsEmpty() {
        assertTrue(SiteList.search(sites, "qqq", names).isEmpty())
    }
}
