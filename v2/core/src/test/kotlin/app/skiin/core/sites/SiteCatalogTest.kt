package app.skiin.core.sites

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The places the tests stand on. All of them are public places, none comes from a recording. */
object Places {
    const val ISCHGL = "3e67d6a45d39"
    val catalog: SiteCatalog by lazy { File("../app/src/main/assets/sites/sites.bin").inputStream().use { SiteCatalog.read(it) } }
    val ischgl: Site get() = catalog.site(ISCHGL)!!

    /** The village of Ischgl, at the valley station. */
    val village = 47.0128 to 10.2925
    /** Landeck: 25 km down the valley, outside the area and inside the range. */
    val landeck = 47.1400 to 10.5660
    /** The middle of the Atlantic: far from every ski site. */
    val ocean = 0.0 to -30.0

    /** A place [km] east of the centre of [site]. */
    fun eastOf(site: Site, km: Double): Pair<Double, Double> =
        site.lat to site.lon + km * 1000.0 / (Geo.M_PER_DEG * Math.cos(Math.toRadians(site.lat)))
}

class SiteCatalogTest {
    private val cat = Places.catalog

    @Test
    fun theAssetHoldsEverySiteWithItsNamesCentreAndOutline() {
        assertTrue(cat.sites.size > 3000)
        val s = Places.ischgl
        assertEquals("אישגל – סמנאון", s.he)
        assertTrue(s.en.startsWith("Ischgl"))
        assertEquals(listOf("AT", "CH"), s.countries)
        assertEquals(46.97417, s.lat, 1e-5)
        assertEquals(10.3266, s.lon, 1e-5)
        assertTrue(s.outline.isNotEmpty() && s.outline.all { it.size >= 6 })
        assertEquals(s.he, s.name(hebrew = true))
        assertEquals(s.en, s.name(hebrew = false))
        // a site without a Hebrew name is shown by the name it has
        val plain = cat.sites.first { it.he.isEmpty() }
        assertEquals(plain.en, plain.name(hebrew = true))
        for (x in cat.sites) {
            assertTrue(x.id, x.id.length == 12 && x.en.isNotEmpty() && x.outline.isNotEmpty())
            assertTrue(x.en, x.reachM < 60_000)
        }
    }

    @Test
    fun aPlaceInsideTheOutlineOrWithinTheMarginIsAtTheSite() {
        val s = Places.ischgl
        assertEquals(0.0, s.borderDistM(s.lat, s.lon), 0.0)
        assertEquals(Places.ISCHGL, cat.siteAt(s.lat, s.lon)?.id)
        assertEquals(Places.ISCHGL, cat.siteAt(Places.village.first, Places.village.second)?.id)
        assertNull(cat.siteAt(Places.landeck.first, Places.landeck.second))
        assertNull(cat.siteAt(Places.ocean.first, Places.ocean.second))
    }

    @Test
    fun theMarginIsTwoKilometresAroundTheOutline() {
        val s = Places.ischgl
        // walk north from the centre: at the site up to 2 km beyond the outline, then not
        var edge = 0.0
        while (s.borderDistM(s.lat + edge / Geo.M_PER_DEG, s.lon) == 0.0) edge += 50.0
        fun north(m: Double) = s.lat + (edge + m) / Geo.M_PER_DEG
        assertTrue(s.inArea(north(Rules.SITE_MARGIN_KM * 1000.0 - 150), s.lon))
        assertFalse(s.inArea(north(Rules.SITE_MARGIN_KM * 1000.0 + 150), s.lon))
        assertEquals(1500.0, s.borderDistM(north(1500.0), s.lon), 120.0)
    }

    @Test
    fun theRangeIsAHundredKilometresFromTheCentre() {
        val s = Places.ischgl
        val (la, lo) = Places.eastOf(s, 99.0)
        val (la2, lo2) = Places.eastOf(s, 101.0)
        assertTrue(s.inRange(la, lo))
        assertFalse(s.inRange(la2, lo2))
        assertEquals(101_000.0, s.centreDistM(la2, lo2), 200.0)
        assertNotNull(cat.inRange(Places.landeck.first, Places.landeck.second))
        assertNull(cat.inRange(Places.ocean.first, Places.ocean.second))
    }

    @Test
    fun theNearestSitesComeNearestFirstAndNeverMoreThanAsked() {
        val s = Places.ischgl
        val near = cat.nearest(s.lat, s.lon)
        assertEquals(Rules.GEOFENCE_MAX, near.size)
        assertEquals(Places.ISCHGL, near[0].id)
        val d = near.map { it.centreDistM(s.lat, s.lon) }
        assertEquals(d.sorted(), d)
        assertEquals(3, cat.nearest(s.lat, s.lon, 3).size)
    }

    @Test
    fun insideTwoAreasTheSiteWithTheNearerOutlineWins() {
        val square = { x: Double -> doubleArrayOf(x - 1000, -1000.0, x + 1000, -1000.0, x + 1000, 1000.0, x - 1000, 1000.0) }
        val a = Site("a", "A", "", listOf("AT"), 47.0, 10.0, listOf(square(0.0)))
        val b = Site("b", "B", "", listOf("AT"), 47.0, 10.0, listOf(square(3000.0)))
        val two = SiteCatalog(listOf(a, b))
        fun at(eastM: Double) = two.siteAt(47.0, 10.0 + eastM / (Geo.M_PER_DEG * Math.cos(Math.toRadians(47.0))))?.id
        assertEquals("a", at(0.0))
        assertEquals("a", at(1400.0)) // 400 m from A, 600 m from B
        assertEquals("b", at(1600.0))
        assertEquals("b", at(3000.0))
        assertEquals("b", at(5900.0))
        assertNull(at(6100.0))
    }

    @Test
    fun aVaguePositionNearASiteIsWorthASharperOne() {
        val (la, lo) = Places.landeck
        assertFalse(cat.mayBeAtSite(Places.ocean.first, Places.ocean.second, 20_000f))
        assertTrue(cat.mayBeAtSite(Places.village.first, Places.village.second, 1_500f))
        // Landeck has a small site of its own close by; a point 60 km out on the plain north of Munich has none
        assertTrue(cat.mayBeAtSite(la, lo, 20_000f))
        assertFalse(cat.mayBeAtSite(48.60, 11.60, 1_500f))
    }

    @Test
    fun aDamagedFileIsRefused() {
        try {
            SiteCatalog.read("nope".toByteArray().inputStream())
            throw AssertionError("read a file that is not a catalogue")
        } catch (_: IllegalArgumentException) {
        }
    }
}
