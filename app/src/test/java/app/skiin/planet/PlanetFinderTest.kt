package app.skiin.planet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** A name that is only a part of a merged site is found on the shipped planets, and leads to its own place. */
class PlanetFinderTest {

    private fun planet(name: String): Planet? = listOf(File("src/main/assets/planets/$name.planet"), File("app/src/main/assets/planets/$name.planet"))
        .firstOrNull { it.isFile }?.let { Planet.parse(name, it.readBytes()) }

    private fun km(p: Planet, a: FloatArray, b: FloatArray) = kotlin.math.acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1f, 1f)) * p.radiusKm

    @Test
    fun theSkiAreasOfTheDolomitesAreFoundByTheirOwnNames() {
        val p = planet("it_22k")
        assumeTrue(p != null)
        val f = PlanetFinder(p!!)
        for (q in listOf("cortina", "קורטינה", "gardena", "badia", "fassa", "arabba", "civetta")) {
            val hit = f.find(q).firstOrNull()
            assertNotNull(q, hit)
            assertTrue("$q: ${hit!!.title} in ${hit.site.title}", hit.site.parts.size > 5)
        }
        val cortina = f.find("cortina").first()
        val gardena = f.find("gardena").first()
        assertEquals(cortina.site, gardena.site)
        assertTrue(km(p, cortina.at, gardena.at) > 12f)
        // sent here from the globe with what was typed there
        assertEquals(cortina.at.toList(), f.inside(cortina.site, "cortina")!!.at.toList())
        assertNull(f.inside(cortina.site, cortina.site.name))
    }

    @Test
    fun nothingTypedShowsTheSitesTheBiggestFirst() {
        val p = planet("at_20k")
        assumeTrue(p != null)
        val all = PlanetFinder(p!!).find("")
        assertEquals(p.sites.size, all.size)
        assertEquals(p.sites.maxOf { it.km }, all.first().site.km)
    }
}
