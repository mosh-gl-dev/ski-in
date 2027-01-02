package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.tan

/** The ground point under the middle of the view ([MapCamera.centreGround]) and the camera's reach outside the lines. */
class CentreGroundTest {
    /** A plane that climbs 40 m per 100 m to the east and is level from south to north. */
    private val slope: Heights by lazy { Fixtures.heights { x, _ -> 3000 + 0.4 * x } }

    private fun camera(grid: Heights): Pair<MapCamera, Ground> {
        val g = Ground.around(grid, Fixtures.toyDoc.bounds)
        val c = MapCamera()
        c.setViewport(W, H)
        c.setGround(g, Fixtures.toyDoc.bounds)
        c.fit()
        return Pair(c, g)
    }

    @Test fun beforeThereIsGroundThereIsNoPoint() {
        val c = MapCamera()
        c.setViewport(W, H)
        assertFalse(c.centreGround(DoubleArray(3)))
    }

    @Test fun onASlopeTheGroundUnderTheMiddleIsNotTheTarget() {
        val (c, g) = camera(slope)
        val out = DoubleArray(3)
        val px = DoubleArray(3)
        c.lookAt(0.0, 0.0, 3000.0)
        // a camera that stands still turns about the ground: the middle of the view is the target
        assertTrue(c.centreGround(out))
        assertEquals(0.0, out[0], 0.5)
        assertEquals(0.0, out[1], 0.5)
        // one drag to the right takes the camera west, down the slope; the height it turns about stays behind
        c.beginGesture(540f, 1170f)
        c.gesture(840f, 1170f, 1f, 0f)
        c.endGesture()
        val ground = g.heightAt(c.targetX, c.targetY).toDouble()
        val over = c.targetZ - ground
        assertTrue("the turning point is $over m over the ground", over > 20.0)
        assertTrue(c.tilt > Math.toRadians(20.0))
        assertTrue(c.centreGround(out))
        // the point is on the ground, and it is the one seen in the middle of the screen
        assertEquals(g.heightAt(out[0], out[1]).toDouble(), out[2], 0.05)
        assertTrue(c.project(out[0], out[1], out[2], px))
        assertTrue(hypot(px[0] - W / 2.0, px[1] - H / 2.0) < 0.05)
        // looking north over ground that is level from south to north, the sight line goes on past the target
        // until it has come down the height the target is over the ground
        assertEquals(c.targetX, out[0], 0.5)
        assertEquals(c.targetY + over * tan(c.tilt), out[1], 1.0)
        assertTrue("the middle is ${out[1] - c.targetY} m past the target", out[1] - c.targetY > 10.0)
        Fixtures.report("centre of the view after one drag on a 40 %% slope: %.0f m from the camera target".format(out[1] - c.targetY))
    }

    @Test fun theMiddleOfTheViewIsThePickAtTheMiddlePixel() {
        val g = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val c = MapCamera()
        c.setViewport(W, H)
        c.setGround(g, Fixtures.toyDoc.bounds)
        val rnd = Random(11)
        val out = DoubleArray(3)
        var seen = 0
        var far = 0.0
        repeat(40) {
            c.fit()
            repeat(5) {
                val x = 100f + rnd.nextFloat() * 880f
                val y = 300f + rnd.nextFloat() * 1700f
                c.beginGesture(x, y)
                repeat(4) { k ->
                    c.gesture(x + k * (rnd.nextFloat() - 0.5f) * 160f, y + k * (rnd.nextFloat() - 0.5f) * 160f, 0.8f + rnd.nextFloat() * 0.8f, (rnd.nextFloat() - 0.5f) * 0.5f)
                }
                c.endGesture()
            }
            val p = c.pick(W / 2f, H / 2f)
            assertTrue(c.centreGround(out))
            assertEquals(g.heightAt(out[0], out[1]).toDouble(), out[2], 0.05)
            if (p != null) {
                seen++
                assertTrue(hypot(p[0] - out[0], p[1] - out[1]) < 0.01)
                assertTrue(abs(p[2] - out[2]) < 0.01)
            }
            far = maxOf(far, hypot(out[0] - c.targetX, out[1] - c.targetY))
        }
        assertTrue(seen > 20)
        Fixtures.report("centre of the view on the toy hills: up to %.0f m from the camera target over 40 views".format(far))
    }

    @Test fun thePickerReachesTwoKilometresOutsideTheLines() {
        val (c, g) = camera(slope)
        val b = Fixtures.toyDoc.bounds
        val out = DoubleArray(3)
        // as it was: the target stays inside the lines
        c.lookAt(b[2] + 9000.0, 0.0, 1500.0)
        assertEquals(b[2].toDouble(), c.targetX, 0.0)
        val whole = c.maxDistance
        c.setReach(2000)
        assertEquals(2000, c.reachM)
        // the farthest view is still the one that holds the lines
        assertEquals(whole, c.maxDistance, 0.0)
        c.lookAt(b[2] + 9000.0, 0.0, 1500.0)
        assertEquals(b[2] + 2000.0, c.targetX, 0.0)
        assertFalse("the target is past the drawn ground", g.inside(c.targetX, c.targetY))
        // out there the ground goes on as the edge of the drawn surface: there is a point under the cross
        assertTrue(c.centreGround(out))
        assertEquals(c.targetX, out[0], 1.0)
        assertEquals(c.targetY, out[1], 1.0)
        assertEquals(g.heightAt(out[0], out[1]).toDouble(), out[2], 0.05)
        // and a finger holds it: the map can be dragged back as anywhere
        assertNotNull(c.pick(W / 2f, H / 2f))
        val north = c.targetY
        c.beginGesture(540f, 1170f)
        c.gesture(540f, 1370f, 1f, 0f) // the finger goes down: the map follows, so the camera goes north
        c.endGesture()
        assertTrue("the camera went ${c.targetY - north} m north", c.targetY > north + 30)
        // every side, and no further
        c.lookAt(b[0] - 9000.0, b[1] - 9000.0, 1500.0)
        assertEquals(b[0] - 2000.0, c.targetX, 0.0)
        assertEquals(b[1] - 2000.0, c.targetY, 0.0)
        c.lookAt(0.0, b[3] + 9000.0, 1500.0)
        assertEquals(b[3] + 2000.0, c.targetY, 0.0)
        // the reach taken back brings the camera back inside the lines
        c.setReach(0)
        assertEquals(b[3].toDouble(), c.targetY, 0.0)
        assertTrue(c.centreGround(out))
        assertTrue(g.inside(out[0], out[1]))
    }

    @Test fun theWholeSiteButtonLooksAtTheMiddleOfTheLinesWithAnyReach() {
        val (c, _) = camera(Fixtures.hills)
        val x = c.targetX
        val y = c.targetY
        c.setReach(2000)
        c.lookAt(5000.0, 5000.0, 1000.0)
        c.fit()
        assertEquals(x, c.targetX, 0.0)
        assertEquals(y, c.targetY, 0.0)
        assertEquals(c.maxDistance, c.distance, 0.0)
    }

    private companion object {
        const val W = 1080
        const val H = 2340
    }
}
