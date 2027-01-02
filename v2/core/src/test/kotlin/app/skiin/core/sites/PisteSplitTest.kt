package app.skiin.core.sites

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** "המסלולים לפי צבע" of "מידע על אתר" (spec 07): the shares by length, and when there is no split at all. */
class PisteSplitTest {
    private fun run(id: String, grade: Grade, vararg xy: Int, open: Boolean = true) =
        Run(id, null, null, grade, open, listOf(Line("$id/0", xy)))

    private fun doc(vararg runs: Run) =
        SiteDoc("s", "k", "", "", 1, 47.0, 10.0, 5.0, runs.toList(), emptyList(), emptyList(), emptyMap())

    @Test
    fun theSharesAddUpToAHundred() {
        val s = PisteSplit.of(0.0, 1.0, 1.0, 1.0, verified = true)!!
        // three equal thirds: the spare percent goes to the easier colour
        assertEquals(listOf(Grade.BLUE to 34, Grade.RED to 33, Grade.BLACK to 33), s.shares())
        assertEquals(100, PisteSplit.of(12.3, 45.6, 30.1, 9.9, false)!!.shares().sumOf { it.second })
    }

    @Test
    fun aColourTheSiteDoesNotHaveIsLeftOut() {
        val s = PisteSplit.of(0.0, 30.0, 50.0, 20.0, verified = false)!!
        assertEquals(listOf(Grade.BLUE to 30, Grade.RED to 50, Grade.BLACK to 20), s.shares())
        assertEquals(listOf(Grade.GREEN to 100), PisteSplit.of(4.0, 0.0, 0.0, 0.0, false)!!.shares())
    }

    @Test
    fun aSliverOfAColourIsNotWrittenAsZero() {
        val s = PisteSplit.of(0.0, 600.0, 399.0, 1.0, verified = false)!!.shares()
        assertEquals(1, s.first { it.first == Grade.BLACK }.second)
        assertEquals(100, s.sumOf { it.second })
    }

    @Test
    fun noSplitAtAll() {
        assertNull(PisteSplit.of(0.0, 0.0, 0.0, 0.0, verified = true))
        assertNull(PisteSplit.of(-3.0, Double.NaN, 0.0, 0.0, verified = true))
        // a map with connectors and ungraded runs only has no split
        assertNull(PisteSplit.of(doc(run("a", Grade.LINK, 0, 0, 100, 0), run("b", Grade.OTHER, 0, 0, 0, 50))))
        assertNull(PisteSplit.of(doc()))
    }

    @Test
    fun measuredOnTheMapByLength() {
        val d = doc(
            run("b1", Grade.BLUE, 0, 0, 300, 400),               // 500 m
            run("b2", Grade.BLUE, 0, 0, 0, 250, 0, 500),         // 500 m in two steps
            run("r1", Grade.RED, 0, 0, 1000, 0, open = false),   // closed today: still a piste of the site
            run("k1", Grade.BLACK, 0, 0, 0, 500),
            run("l1", Grade.LINK, 0, 0, 5000, 0),                // not a colour
        )
        val s = PisteSplit.of(d)!!
        assertEquals(1000.0, s.blue, 1e-9)
        assertEquals(1000.0, s.red, 1e-9)
        assertEquals(500.0, s.black, 1e-9)
        assertEquals(0.0, s.green, 1e-9)
        assertFalse(s.verified)
        assertEquals(listOf(Grade.BLUE to 40, Grade.RED to 40, Grade.BLACK to 20), s.shares())
    }

    @Test
    fun theServersSplitComesFirst() {
        val server = PisteSplit.of(0.0, 50.0, 40.0, 10.0, verified = true)
        val map = PisteSplit.of(0.0, 1.0, 1.0, 1.0, verified = false)
        assertSame(server, PisteSplit.pick(server, map))
        assertSame(map, PisteSplit.pick(null, map))
        assertNull(PisteSplit.pick(null, null))
        assertTrue(PisteSplit.pick(server, map)!!.verified)
    }

    @Test
    fun aLineOfOnePointHasNoLength() {
        assertEquals(0.0, PisteSplit.lengthM(run("a", Grade.BLUE, 7, 7)), 1e-9)
    }
}
