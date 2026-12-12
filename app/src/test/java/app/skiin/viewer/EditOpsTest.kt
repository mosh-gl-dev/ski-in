package app.skiin.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The pure geometry of the comfortable editor: loops, joining, the eraser and the magnets. */
class EditOpsTest {

    private fun line(vararg xy: Float): FloatArray = xy

    private fun circle(cx: Float, cy: Float, r: Float, n: Int, turns: Float = 1f): FloatArray {
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            val a = 2.0 * Math.PI * turns * i / (n - 1)
            out[i * 2] = cx + (cos(a) * r).toFloat()
            out[i * 2 + 1] = cy + (sin(a) * r).toFloat()
        }
        return out
    }

    // ---------------------------------------------------------------- loops

    @Test
    fun aStrokeThatComesBackToItsStartIsALoop() {
        val c = circle(100f, 50f, 80f, 40)
        assertTrue(StrokeOps.closesLoop(c, 40, 10f))
        val poly = StrokeOps.loopPolygon(c, 40, 10f)
        assertTrue("polygon has corners", poly.size >= 8)
        // the polygon keeps the area of the circle (within the simplification)
        val area = abs(StrokeOps.area(poly))
        assertEquals(Math.PI * 80.0 * 80.0, area.toDouble(), Math.PI * 80.0 * 80.0 * 0.12)
        // the closing point is not there twice
        val n = poly.size / 2
        assertTrue(hypot(poly[0] - poly[n * 2 - 2], poly[1] - poly[n * 2 - 1]) > 5f)
    }

    @Test
    fun anOpenArcAStraightLineAndAScribbleAreNotLoops() {
        val arc = circle(0f, 0f, 80f, 40, 0.7f)
        assertFalse("three quarters of a circle", StrokeOps.closesLoop(arc, 40, 10f))
        val straight = line(0f, 0f, 100f, 0f, 200f, 0f, 300f, 0f)
        assertFalse(StrokeOps.closesLoop(straight, 4, 10f))
        // out and back along the same line: the ends meet, but nothing is enclosed
        val back = line(0f, 0f, 100f, 2f, 200f, 0f, 300f, 1f, 200f, 4f, 100f, 3f, 2f, 3f)
        assertFalse("out and back", StrokeOps.closesLoop(back, 7, 10f))
        // a wiggle on the spot, smaller than the brush
        val dab = circle(0f, 0f, 6f, 20)
        assertFalse("a dab", StrokeOps.closesLoop(dab, 20, 20f))
    }

    // ---------------------------------------------------------------- joining

    @Test
    fun strokesThatTouchEndToEndBecomeOneLine() {
        val a = line(0f, 0f, 50f, 0f, 100f, 0f)
        // continues from the end of a
        var j = StrokeOps.join(a, line(105f, 3f, 150f, 20f), 15f)
        assertNotNull(j)
        assertEquals(5, j!!.size / 2)
        assertEquals(0f, j[0], 0f)
        assertEquals(150f, j[8], 0f)
        // drawn towards the end of a: reversed and appended
        j = StrokeOps.join(a, line(150f, 20f, 104f, 2f), 15f)
        assertNotNull(j)
        assertEquals(150f, j!![8], 0f)
        // ends at the start of a: goes in front
        j = StrokeOps.join(a, line(-60f, 10f, -5f, 2f), 15f)
        assertNotNull(j)
        assertEquals(-60f, j!![0], 0f)
        assertEquals(100f, j[8], 0f)
        // starts at the start of a: reversed and put in front
        j = StrokeOps.join(a, line(-4f, 1f, -60f, 10f), 15f)
        assertNotNull(j)
        assertEquals(-60f, j!![0], 0f)
        assertEquals(100f, j[8], 0f)
    }

    @Test
    fun strokesThatDoNotTouchStaySeparate() {
        val a = line(0f, 0f, 100f, 0f)
        assertNull(StrokeOps.join(a, line(140f, 0f, 200f, 0f), 15f))
        // crossing in the middle is not "end to end"
        assertNull(StrokeOps.join(a, line(50f, -60f, 50f, 60f), 15f))
        // and never beyond the size a record may have
        assertNull(StrokeOps.join(a, line(102f, 0f, 200f, 0f), 15f, maxPoints = 3))
    }

    @Test
    fun paintingOverWhatIsPaintedIsDetected() {
        val old = Shape(line(0f, 0f, 200f, 0f), 20f)
        assertTrue(StrokeOps.covered(line(40f, 2f, 120f, -3f), 2, 12f, old))
        assertFalse("wider brush", StrokeOps.covered(line(40f, 2f, 120f, -3f), 2, 30f, old))
        assertFalse("leaves the stroke", StrokeOps.covered(line(40f, 0f, 260f, 0f), 2, 12f, old))
        val poly = Shape(line(0f, 0f, 100f, 0f, 100f, 100f, 0f, 100f), 0f)
        assertTrue(StrokeOps.covered(line(20f, 20f, 80f, 70f), 2, 10f, poly))
        assertFalse(StrokeOps.covered(line(20f, 20f, 180f, 70f), 2, 10f, poly))
    }

    // ---------------------------------------------------------------- eraser

    @Test
    fun theEraserCutsAStrokeInTwo() {
        val stroke = line(0f, 0f, 300f, 0f)
        val pieces = StrokeOps.erase(stroke, 10f, line(150f, -80f, 150f, 80f), 2, 15f)
        assertNotNull(pieces)
        assertEquals(2, pieces!!.size)
        val left = pieces[0]
        val right = pieces[1]
        assertEquals(0f, left[0], 0.01f)
        assertTrue("left piece ends before the eraser", left[left.size - 2] < 150f - 15f)
        assertTrue("right piece starts after the eraser", right[0] > 150f + 15f)
        assertEquals(300f, right[right.size - 2], 0.01f)
        // what is left is no closer to the eraser than its own paint reaches
        assertTrue(left[left.size - 2] <= 150f - 15f - 10f * 0.6f + 0.01f)
    }

    @Test
    fun theEraserShortensAnEndRemovesAllOrLeavesAlone() {
        val stroke = line(0f, 0f, 300f, 0f)
        // over the end only: one shorter piece
        var pieces = StrokeOps.erase(stroke, 10f, line(300f, -50f, 300f, 50f), 2, 20f)
        assertEquals(1, pieces!!.size)
        assertTrue(pieces[0][pieces[0].size - 2] < 285f)
        // along the whole stroke: nothing left
        pieces = StrokeOps.erase(stroke, 10f, line(-10f, 0f, 310f, 0f), 2, 12f)
        assertNotNull(pieces)
        assertTrue(pieces!!.isEmpty())
        // far away: untouched (null, not a copy)
        assertNull(StrokeOps.erase(stroke, 10f, line(0f, 200f, 300f, 200f), 2, 20f))
        // a dab (one point) under the eraser disappears
        pieces = StrokeOps.erase(line(50f, 50f), 10f, line(52f, 48f), 1, 10f)
        assertTrue(pieces!!.isEmpty())
    }

    @Test
    fun cornersCanBeInsertedAndRemoved() {
        val sq = line(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f)
        val five = StrokeOps.insertCorner(sq, 1, 14f, 5f)
        assertEquals(5, five.size / 2)
        assertEquals(14f, five[4], 0f)
        assertEquals(10f, five[6], 0f)
        val again = StrokeOps.removeCorner(five, 2)
        assertTrue(again.contentEquals(sq))
        // after the last corner (the closing edge of a polygon)
        val end = StrokeOps.insertCorner(sq, 3, -4f, 5f)
        assertEquals(-4f, end[8], 0f)
    }

    // ---------------------------------------------------------------- magnets

    private val trace = floatArrayOf(0f, 0f, 100f, 500f, 800f, 190f, 1000f, 1500f, 310f)

    @Test
    fun aStationSnapsToTheEndOfADetectedLift() {
        // beside the base: the base itself
        var h = EditSnap.toTraces(listOf(trace), 3, 18f, -12f, 30f)
        assertNotNull(h)
        assertEquals(0, h!!.end)
        assertEquals(0f, h.x, 0f)
        assertEquals(0f, h.y, 0f)
        // on the cable a little above the base: still the base (a station is what one means)
        h = EditSnap.toTraces(listOf(trace), 3, 10f, 18f, 30f)
        assertEquals(0, h!!.end)
        // near the top
        h = EditSnap.toTraces(listOf(trace), 3, 985f, 1480f, 30f)
        assertEquals(1, h!!.end)
        assertEquals(1000f, h.x, 0f)
        assertEquals(1500f, h.y, 0f)
    }

    @Test
    fun aPointAlongTheCableSnapsOntoIt() {
        // half way up the first leg, 12 m beside it
        val h = EditSnap.toTraces(listOf(trace), 3, 250f + 11f, 400f - 7f, 30f)
        assertNotNull(h)
        assertEquals(-1, h!!.end)
        // the snapped point is on the leg (0,0)-(500,800)
        assertEquals(0f, h.x * 800f - h.y * 500f, 40f)
        assertTrue(h.dist < 14f)
    }

    @Test
    fun farFromEveryLiftNothingSnaps() {
        assertNull(EditSnap.toTraces(listOf(trace), 3, 300f, 100f, 30f))
        assertNull(EditSnap.toTraces(emptyList(), 3, 0f, 0f, 30f))
        // the nearer of two lifts wins
        val other = floatArrayOf(60f, 0f, 0f, 60f, 900f, 0f)
        val h = EditSnap.toTraces(listOf(trace, other), 3, 52f, 6f, 30f)
        assertEquals(1, h!!.trace)
    }

    @Test
    fun aHandDrawnPisteSettlesOnTheCentreOfARecordedRun() {
        // a recorded run along the line x = 100 (strongest there, 30 m wide)
        val field = { x: Float, _: Float -> (1f - abs(x - 100f) / 30f).coerceIn(0f, 1f) }
        val n = 21
        val drawn = FloatArray(n * 2)
        for (i in 0 until n) {
            drawn[i * 2] = 110f + (if (i % 2 == 0) 2f else -2f)
            drawn[i * 2 + 1] = i * 12f
        }
        val moved = IntArray(1)
        val out = EditSnap.toRidge(drawn, n, 18f, 3f, 0.25f, field, moved)
        assertTrue("most points moved", moved[0] > n / 2)
        for (i in 2 until n - 2) assertEquals("point $i on the centre line", 100f, out[i * 2], 3.5f)
        // the line keeps going down the run: y is not disturbed
        for (i in 2 until n - 2) assertEquals(i * 12f, out[i * 2 + 1], 2.5f)
    }

    @Test
    fun whereNobodySkiedTheLineStaysAsDrawn() {
        val nothing = { _: Float, _: Float -> 0f }
        val drawn = line(0f, 0f, 30f, 40f, 70f, 90f, 100f, 160f)
        val moved = IntArray(1)
        val out = EditSnap.toRidge(drawn, 4, 18f, 3f, 0.25f, nothing, moved)
        assertEquals(0, moved[0])
        assertTrue(out.contentEquals(drawn))
        // an unknown field (NaN) is the same as nothing
        val unknown = { _: Float, _: Float -> Float.NaN }
        assertTrue(EditSnap.toRidge(drawn, 4, 18f, 3f, 0.25f, unknown, moved).contentEquals(drawn))
        // a run that is too far away does not pull
        val far = { x: Float, _: Float -> (1f - abs(x - 400f) / 30f).coerceIn(0f, 1f) }
        assertTrue(EditSnap.toRidge(drawn, 4, 18f, 3f, 0.25f, far, moved).contentEquals(drawn))
    }

    @Test
    fun handleValuesAreRoundedToNiceSteps() {
        assertEquals(13f, EditSnap.nice(13.4f), 0f)
        assertEquals(35f, EditSnap.nice(36.9f), 0f)
        assertEquals(240f, EditSnap.nice(243f), 0f)
        assertEquals(-40f, EditSnap.nice(-41f), 0f)
    }
}
