package app.skiin.core.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pack catalogue bundled in the APK (spec 11, "איפה אתה גולש בעיקר": without reception the country list shows
 * from the catalogue in the installation, with the sizes saved in it). Made-up countries.
 */
class PackCatalogTest {
    @Test
    fun readsCountriesWithTheirSitesAndBytes() {
        val c = PackCatalog.parse(SAMPLE)
        assertEquals(listOf("AT", "FR"), c.map { it.cc })
        assertEquals(113, c[0].sites)
        assertEquals(9_886_340L, c[0].bytes)
        assertEquals(10L, PackPlan.mb(c[0].bytes))
    }

    @Test
    fun leavesOutWhatTheQueueCouldNotKeep() {
        val text = """{"catalog":"skiin-pack-catalog/1","countries":[
            {"country":"","sites":4,"bytes":9},{"country":"at","sites":4,"bytes":9},
            {"country":"IT","sites":0,"bytes":0},{"country":"FR","sites":2,"bytes":-5,"new_field":1}]}"""
        val c = PackCatalog.parse(text)
        assertEquals(listOf("FR"), c.map { it.cc })
        assertEquals(0L, c[0].bytes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesAnotherFormat() {
        PackCatalog.parse("""{"catalog":"skiin-pack-catalog/2","countries":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesTheServersIndex() {
        // the two files share a name on purpose (packs/index.json); one must never be read as the other
        PackCatalog.parse(INDEX)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesABrokenBody() {
        PackCatalog.parse("{")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesCountriesOfAnotherShape() {
        PackCatalog.parse("""{"catalog":"skiin-pack-catalog/1","countries":["AT"]}""")
    }

    @Test
    fun theBundledCatalogueShowsUntilTheServersIndexCame() {
        val bundled = PackCatalog.parse(SAMPLE)
        assertEquals(listOf("AT", "FR"), PackCatalog.rows(null, bundled, SHIPPED).map { it.cc })
        // the server's list replaces it whole: its numbers, and only its countries
        val rows = PackCatalog.rows(PackIndex.parse(INDEX), bundled, SHIPPED)
        assertEquals(listOf("AT"), rows.map { it.cc })
        assertEquals(2, rows[0].sites)
        // the map the app ships counts as a site of the country and not as bytes to download
        assertEquals(1_000_000L, rows[0].bytes)
        // an index without countries is still the server's answer: the APK's list does not come back
        assertTrue(PackCatalog.rows(PackIndex.EMPTY, bundled, SHIPPED).isEmpty())
    }

    @Test
    fun theCountryThePhoneIsInComesFirstThenTheBiggest() {
        val rows = listOf(CatalogCountry("CH", 5, 1), CatalogCountry("AT", 9, 1), CatalogCountry("FR", 9, 1), CatalogCountry("IT", 2, 1))
        assertEquals(listOf("AT", "FR", "CH", "IT"), PackCatalog.firstRunOrder(rows, null).map { it.cc })
        assertEquals(listOf("IT", "AT", "FR", "CH"), PackCatalog.firstRunOrder(rows, "IT").map { it.cc })
        // the same order the list has with the server's index
        val index = PackIndex.parse(INDEX)
        assertEquals(
            PackPlan.firstRunOrder(index.countries, "AT").map { it.cc },
            PackCatalog.firstRunOrder(PackCatalog.of(index, SHIPPED), "AT").map { it.cc },
        )
    }

    @Test
    fun theSizeOfADownloadIsThePlansAndTheCataloguesOnlyWithoutOne() {
        val rows = PackCatalog.parse(SAMPLE)
        assertEquals(9_886_340L, PackCatalog.fetchBytes("AT", null, rows))
        // with a plan: what is left to fetch, also when that is nothing
        assertEquals(0L, PackCatalog.fetchBytes("AT", 0L, rows))
        assertEquals(123L, PackCatalog.fetchBytes("AT", 123L, rows))
        assertEquals(0L, PackCatalog.fetchBytes("ZZ", null, rows))
    }

    private companion object {
        const val SHIPPED = "aaaaaaaaaaa2"
        const val SAMPLE = """{"catalog":"skiin-pack-catalog/1","countries":[
            {"bytes":9886340,"country":"AT","sites":113},{"bytes":8271068,"country":"FR","sites":96}]}"""
        const val INDEX = """{"maps":"skiin-maps/1","countries":[{"country":"AT","sites":2,"bytes":3000000,
            "maps":[{"id":"aaaaaaaaaaa1","version":"1","bytes":1000000},{"id":"aaaaaaaaaaa2","version":"2","bytes":2000000}]}]}"""
    }
}
