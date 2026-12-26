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
    fun theAssetKnowsHowBigEverySiteIs() {
        val s = Places.ischgl
        assertTrue("${s.km}", s.km > 150.0)
        assertTrue("${s.lifts}", s.lifts > 30)
        assertTrue("${s.top}", s.top in 2800..3100)
        assertTrue("${s.low}", s.low in 1000..1800)
        // every kept site has piste or lifts (tools/build_site_catalog.py, MIN_KM and MIN_LIFTS)
        assertTrue(cat.sites.all { it.km >= 1.0 || it.lifts >= 2 })
    }

    /** A file of one site, written as the tool writes it, with the size fields only from version 2 on. */
    private fun synthetic(version: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).use { d ->
            d.write("SKSC".toByteArray(Charsets.US_ASCII))
            d.writeByte(version)
            d.writeInt(1)
            d.writeShort(50)
            d.write(byteArrayOf(0x3e, 0x67, 0xd6.toByte(), 0xa4.toByte(), 0x5d, 0x39))
            for (t in listOf("Testberg", "הר הבדיקה")) {
                val b = t.toByteArray(Charsets.UTF_8)
                d.writeShort(b.size)
                d.write(b)
            }
            d.writeByte(2)
            d.write("ATCH".toByteArray(Charsets.US_ASCII))
            d.writeInt(4_697_417)
            d.writeInt(1_032_660)
            d.writeByte(1)
            d.writeByte(3)
            for (v in intArrayOf(-20, -20, 20, -20, 0, 30)) d.writeShort(v)
            if (version >= 2) {
                d.writeShort(2395) // 239.5 km
                d.writeShort(45)
                d.writeShort(-5) // below sea level, as two Dutch indoor slopes of the data are
                d.writeShort(2872)
            }
        }
        return out.toByteArray()
    }

    @Test
    fun aVersionTwoFileCarriesTheSizeOfEverySite() {
        val s = SiteCatalog.read(synthetic(2).inputStream()).sites.single()
        assertEquals("3e67d6a45d39", s.id)
        assertEquals("הר הבדיקה", s.he)
        assertEquals(listOf("AT", "CH"), s.countries)
        assertEquals(46.97417, s.lat, 1e-9)
        assertEquals(1500.0, s.outline.single()[5], 0.0)
        assertEquals(239.5, s.km, 1e-9)
        assertEquals(45, s.lifts)
        assertEquals(-5, s.low)
        assertEquals(2872, s.top)
    }

    @Test
    fun aVersionOneFileIsStillReadWithoutSizes() {
        val s = SiteCatalog.read(synthetic(1).inputStream()).sites.single()
        assertEquals("Testberg", s.en)
        assertEquals(10.3266, s.lon, 1e-9)
        assertEquals(-1000.0, s.outline.single()[0], 0.0)
        assertEquals(0.0, s.km, 0.0)
        assertEquals(0, s.lifts)
        assertEquals(0, s.low)
        assertEquals(0, s.top)
    }

    @Test
    fun aFileOfAnUnknownVersionIsRefused() {
        val bytes = synthetic(2).also { it[4] = 3 }
        try {
            SiteCatalog.read(bytes.inputStream())
            throw AssertionError("read a catalogue of version 3")
        } catch (_: IllegalArgumentException) {
        }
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
