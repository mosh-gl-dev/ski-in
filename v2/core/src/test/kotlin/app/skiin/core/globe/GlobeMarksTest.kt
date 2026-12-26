package app.skiin.core.globe

import app.skiin.core.sites.Site
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Marks and group marks ("סמן קבוצה") of one frame. */
class GlobeMarksTest {
    private val cam = GlobeCamera().apply { w = 1000; h = 1000; lat = 46.0; lon = 10.0; zoom = 6.0 }

    /** A site at a pixel of [cam]. */
    private fun at(id: String, x: Float, y: Float, km: Double): Site {
        val p = DoubleArray(2)
        assertTrue(cam.pick(x, y, p))
        return site(id, id, p[0], p[1], km)
    }

    @Test
    fun sitesFivePixelsApartMergeAndTheBiggerLeads() {
        val sites = listOf(at("small", 500f, 500f, 20.0), at("big", 505f, 500f, 120.0))
        val marks = GlobeMarks.cluster(cam, sites, null, 44f)
        assertEquals(1, marks.size)
        assertEquals(2, marks[0].count)
        assertEquals(1, marks[0].lead)
        assertArrayEquals(intArrayOf(1, 0), marks[0].members)
        // the mark stands on its lead
        assertEquals(505f, marks[0].x, 0.5f)
        assertEquals(500f, marks[0].y, 0.5f)
    }

    @Test
    fun sitesAHundredPixelsApartStaySeparate() {
        val sites = listOf(at("a", 500f, 500f, 20.0), at("b", 600f, 500f, 120.0))
        val marks = GlobeMarks.cluster(cam, sites, null, 44f)
        assertEquals(2, marks.size)
        assertEquals("the bigger one first", 1, marks[0].lead)
        assertEquals(0, marks[1].lead)
        assertTrue(marks.all { it.count == 1 })
    }

    @Test
    fun aChainJoinsTheFirstLeadNotTheNearestMember() {
        // b is within reach of a's lead; c is within reach of b but not of a: c starts its own mark
        val sites = listOf(at("a", 500f, 500f, 100.0), at("b", 530f, 500f, 50.0), at("c", 560f, 500f, 10.0))
        val marks = GlobeMarks.cluster(cam, sites, null, 44f)
        assertEquals(2, marks.size)
        assertArrayEquals(intArrayOf(0, 1), marks[0].members)
        assertArrayEquals(intArrayOf(2), marks[1].members)
    }

    @Test
    fun theOrderIsTheSameWhateverOrderTheSitesComeIn() {
        val rnd = Random(7)
        val sizes = List(400) { it * 0.5 }.shuffled(rnd)
        val sites = List(400) { at("s$it", rnd.nextFloat() * 1000f, rnd.nextFloat() * 1000f, sizes[it]) }
        fun ids(list: List<Site>): List<List<String>> = GlobeMarks.cluster(cam, list, null, 44f).map { m -> m.members.map { list[it].id } }
        val once = ids(sites)
        assertTrue("some sites merged", once.size in 2 until 400)
        assertEquals(once, ids(sites))
        assertEquals(once, ids(sites.shuffled(Random(3))))
        assertEquals("the biggest site leads the first mark", "s${sizes.indexOf(199.5)}", once[0][0])
    }

    @Test
    fun equalSizesLeadInTheOrderGiven() {
        val sites = listOf(at("a", 500f, 500f, 50.0), at("b", 502f, 500f, 50.0))
        assertArrayEquals(intArrayOf(0, 1), GlobeMarks.cluster(cam, sites, null, 44f)[0].members)
        val back = sites.reversed()
        assertEquals("b", back[GlobeMarks.cluster(cam, back, null, 44f)[0].lead].id)
    }

    @Test
    fun onlyTheChosenSitesAreMarked() {
        val sites = listOf(at("a", 500f, 500f, 10.0), at("b", 505f, 500f, 100.0), at("c", 800f, 800f, 5.0))
        val marks = GlobeMarks.cluster(cam, sites, intArrayOf(0, 2), 44f)
        assertEquals(2, marks.size)
        assertArrayEquals(intArrayOf(0), marks[0].members)
        assertArrayEquals(intArrayOf(2), marks[1].members)
        assertEquals(0, GlobeMarks.cluster(cam, sites, IntArray(0), 44f).size)
    }

    @Test
    fun theKeptOrderFollowsAChangedChoiceOfSites() {
        // the order is kept between frames: the same array with other contents must not reuse it
        val sites = listOf(at("a", 500f, 500f, 10.0), at("b", 700f, 500f, 100.0), at("c", 800f, 800f, 5.0))
        val only = intArrayOf(0, 2)
        assertEquals(listOf(0, 2), GlobeMarks.cluster(cam, sites, only, 44f).map { it.lead })
        only[1] = 1
        assertEquals(listOf(1, 0), GlobeMarks.cluster(cam, sites, only, 44f).map { it.lead })
        assertEquals(listOf(1, 0, 2), GlobeMarks.cluster(cam, sites, null, 44f).map { it.lead })
    }

    @Test
    fun theFarSideHasNoMarks() {
        val sites = listOf(site("here", "here", 46.0, 10.0, 10.0), site("antipode", "antipode", -46.0, -170.0, 500.0))
        val marks = GlobeMarks.cluster(cam, sites, null, 44f)
        assertEquals(1, marks.size)
        assertEquals(0, marks[0].lead)
    }

    @Test
    fun threeThousandSitesClusterFast() {
        val rnd = Random(11)
        val sites = List(3000) { site("s$it", "s$it", 30.0 + rnd.nextDouble() * 40.0, -20.0 + rnd.nextDouble() * 60.0, rnd.nextDouble() * 300.0) }
        val far = GlobeCamera().apply { w = 1080; h = 2280; lat = 46.0; lon = 10.0; zoom = 1.0 }
        val near = GlobeCamera().apply { w = 1080; h = 2280; lat = 46.0; lon = 10.0; zoom = 12.0 }
        for (c in listOf(far, near)) {
            repeat(5) { GlobeMarks.cluster(c, sites, null, 110f) } // warm the JIT
            val t = System.nanoTime()
            val marks = GlobeMarks.cluster(c, sites, null, 110f)
            val ms = (System.nanoTime() - t) / 1e6
            assertTrue("3,000 sites in $ms ms", ms < 50.0)
            val seen = sites.count { c.project(it.lat, it.lon, FloatArray(2)) }
            assertEquals("every site on the near side is in exactly one mark", seen, marks.sumOf { it.count })
            assertEquals(seen, marks.flatMap { it.members.toList() }.toSet().size)
            // no two leads are within the radius of each other
            for (i in marks.indices) for (j in i + 1 until marks.size) {
                val dx = marks[i].x - marks[j].x
                val dy = marks[i].y - marks[j].y
                assertTrue(dx * dx + dy * dy > 110f * 110f)
            }
        }
    }
}
