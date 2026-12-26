package app.skiin.core.globe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Flights and throws of the globe, on a made-up clock. */
class GlobeMotionTest {
    private val t0 = 5_000_000_000L
    private val frame = 16_666_667L

    @Test
    fun aFlightEndsExactlyOnTheTarget() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        val m = GlobeMotion(cam)
        m.flyTo(47.01, 10.29, 24.0, t0)
        assertTrue(m.moving)
        var t = t0
        var frames = 0
        while (true) {
            t += frame
            frames++
            if (!m.step(t)) break
            assertTrue("between the start and the target", cam.zoom in 1.0..24.0)
        }
        assertFalse(m.moving)
        assertEquals(47.01, cam.lat, 0.0)
        assertEquals(10.29, cam.lon, 0.0)
        assertEquals(24.0, cam.zoom, 0.0)
        // FLY_S at 60 frames a second
        assertEquals((GlobeRules.FLY_S * 60).toInt().toDouble(), frames.toDouble(), 2.0)
    }

    @Test
    fun aFlightHalfWayIsHalfWay() {
        val cam = phoneCam(40.0, 0.0, 2.0)
        val m = GlobeMotion(cam)
        m.flyTo(50.0, 20.0, 4.0, t0)
        m.step(t0 + (GlobeRules.FLY_S * 0.5e9).toLong())
        assertEquals(45.0, cam.lat, 1e-9)
        assertEquals(10.0, cam.lon, 1e-9)
        assertEquals(3.0, cam.zoom, 1e-9)
    }

    @Test
    fun aFlightCrossesTheDateLineTheShortWay() {
        val cam = phoneCam(50.0, 170.0, 3.0)
        val m = GlobeMotion(cam)
        m.flyTo(50.0, -170.0, 3.0, t0)
        var t = t0
        do {
            t += frame
            val more = m.step(t)
            assertTrue("lon ${cam.lon} stays by the date line", abs(cam.lon) >= 170.0 - 1e-9)
        } while (more)
        assertEquals(-170.0, cam.lon, 0.0)
    }

    @Test
    fun aFlightTargetIsClamped() {
        val cam = phoneCam()
        val m = GlobeMotion(cam)
        m.flyTo(89.0, 10.0, 500.0, t0)
        m.step(t0 + 10_000_000_000L)
        assertEquals(GlobeRules.MAX_LAT, cam.lat, 0.0)
        assertEquals(GlobeRules.MAX_ZOOM, cam.zoom, 0.0)
    }

    @Test
    fun aThrowSlowsDownAndStops() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        val m = GlobeMotion(cam)
        m.fling(2000f, 0f, t0)
        assertTrue(m.moving)
        var t = t0
        var lastLon = cam.lon
        var lastStep = Double.MAX_VALUE
        var frames = 0
        while (m.step(t + frame)) {
            t += frame
            frames++
            val stepDeg = lastLon - cam.lon
            assertTrue("a throw to the right turns the globe west", stepDeg > 0)
            assertTrue("and slows down", stepDeg <= lastStep + 1e-12)
            lastStep = stepDeg
            lastLon = cam.lon
            assertTrue("it stops in a few seconds", frames < 600)
        }
        assertFalse(m.moving)
        assertEquals(46.0, cam.lat, 1e-12)
        val still = cam.lon
        assertFalse(m.step(t + 10 * frame))
        assertEquals(still, cam.lon, 0.0)
    }

    @Test
    fun aSlowLetGoIsNotAThrowAndATouchStopsEverything() {
        val cam = phoneCam()
        val m = GlobeMotion(cam)
        m.fling(GlobeRules.FLING_MIN_PX_S - 1f, 0f, t0)
        assertFalse(m.moving)
        m.fling(0f, 3000f, t0)
        assertTrue(m.moving)
        m.stop()
        assertFalse(m.moving)
        m.flyTo(0.0, 0.0, 2.0, t0)
        m.stop()
        assertFalse(m.step(t0 + frame))
        assertEquals(46.0, cam.lat, 0.0)
    }

    @Test
    fun aLateFrameMovesAtMostOneCappedStep() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        val m = GlobeMotion(cam)
        m.fling(0f, 3000f, t0)
        val v = 3000 * cam.degPerPx()
        m.step(t0 + 10_000_000_000L)
        assertEquals(46.0 + v * 0.05, cam.lat, 1e-9)
    }
}
