package app.skiin.core.globe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** The globe's camera: pixels to places and back, the finger's drag and pinch, the GL matrix. */
class GlobeCameraTest {
    private val px = 0.5f

    private fun roundTrip(cam: GlobeCamera, x: Float, y: Float) {
        val at = DoubleArray(2)
        val p = FloatArray(2)
        assertTrue("($x,$y) is on the globe", cam.pick(x, y, at))
        assertTrue("($x,$y) projects back", cam.project(at[0], at[1], p))
        assertEquals("x of ($x,$y)", x, p[0], px)
        assertEquals("y of ($x,$y)", y, p[1], px)
    }

    @Test
    fun theMiddlePixelIsTheCameraPlace() {
        for (zoom in listOf(1.0, 7.0, 64.0)) {
            val cam = phoneCam(47.0, 11.0, zoom)
            val at = DoubleArray(2)
            assertTrue(cam.pick(540f, 1140f, at))
            assertEquals(47.0, at[0], 1e-6)
            assertEquals(11.0, at[1], 1e-6)
            val p = FloatArray(2)
            assertTrue(cam.project(47.0, 11.0, p))
            assertEquals(540f, p[0], 1e-3f)
            assertEquals(1140f, p[1], 1e-3f)
        }
    }

    @Test
    fun pickThenProjectComesBackToThePixel() {
        val far = phoneCam(46.0, 10.0, 1.0)
        roundTrip(far, 545f, 1130f)
        roundTrip(far, 300f, 900f)
        roundTrip(far, 800f, 1500f)
        val close = phoneCam(46.0, 10.0, 8.0)
        roundTrip(close, 10f, 10f)
        roundTrip(close, 1070f, 2270f)
        val closest = phoneCam(-33.0, -70.0, 64.0)
        roundTrip(closest, 0f, 0f)
        roundTrip(closest, 1000f, 2000f)
        // across the date line
        roundTrip(phoneCam(60.0, 179.9, 20.0), 1000f, 200f)
    }

    @Test
    fun theSkyPicksNothing() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        assertFalse(cam.pick(5f, 5f, DoubleArray(2)))
        assertFalse(cam.pick(540f, 5f, DoubleArray(2)))
    }

    @Test
    fun theFarSideIsNotProjected() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        val p = FloatArray(2)
        assertFalse("the antipode", cam.project(-46.0, -170.0, p))
        assertFalse("90 degrees away", cam.project(46.0 - 90.0, 10.0, p))
        // just behind the horizon (81 degrees away from the middle) even with no rim at all
        assertFalse("behind the horizon", cam.project(46.0 - 81.0, 10.0, p, rim = 0.0))
        assertTrue("well in front", cam.project(20.0, 20.0, p))
    }

    @Test
    fun aPinchKeepsThePlaceBetweenTheFingers() {
        val cases = listOf(
            Triple(phoneCam(46.0, 10.0, 1.0), floatArrayOf(400f, 1000f), 3.0),
            Triple(phoneCam(46.0, 10.0, 2.0), floatArrayOf(300f, 800f), 6.0),
            Triple(phoneCam(47.0, 11.0, 20.0), floatArrayOf(50f, 2200f), 64.0),
            Triple(phoneCam(47.0, 11.0, 30.0), floatArrayOf(1000f, 100f), 10.0),
            Triple(phoneCam(0.0, 179.99, 8.0), floatArrayOf(1000f, 1140f), 16.0),
        )
        for ((cam, f, zoom) in cases) {
            val held = DoubleArray(2)
            val now = DoubleArray(2)
            assertTrue(cam.pick(f[0], f[1], held))
            cam.zoomAt(f[0], f[1], zoom)
            assertEquals(zoom, cam.zoom, 1e-12)
            assertTrue(cam.pick(f[0], f[1], now))
            assertEquals("lat under the fingers", held[0], now[0], 0.05)
            assertEquals("lon under the fingers", 0.0, GlobeCamera.wrap(held[1] - now[1]), 0.05)
        }
    }

    @Test
    fun aDragMovesThePlaceUnderTheFingerWithIt() {
        for (zoom in listOf(1.0, 8.0, 64.0)) {
            val cam = phoneCam(46.0, 10.0, zoom)
            val k = cam.degPerPx()
            cam.turn(0.0, 10.0)
            assertEquals("lat by 10 px", 46.0 + 10 * k, cam.lat, 1e-9)
            cam.lat = 46.0
            cam.turn(10.0, 0.0)
            assertEquals("lon by 10 px", 10.0 - 10 * k / cos(Math.toRadians(46.0)), cam.lon, 1e-9)

            // what was in the middle is now under the finger, 10 px further
            val c = phoneCam(46.0, 10.0, zoom)
            val p = FloatArray(2)
            c.turn(10.0, -10.0)
            assertTrue(c.project(46.0, 10.0, p))
            assertEquals(550f, p[0], 0.3f)
            assertEquals(1130f, p[1], 0.3f)
        }
    }

    @Test
    fun latitudeStopsAtMaxLatAndZoomInItsRange() {
        val cam = phoneCam(70.0, 10.0, 1.0)
        cam.turn(0.0, 1e5)
        assertEquals(GlobeRules.MAX_LAT, cam.lat, 0.0)
        cam.turn(0.0, -1e6)
        assertEquals(-GlobeRules.MAX_LAT, cam.lat, 0.0)
        cam.zoomAt(540f, 1140f, 1000.0)
        assertEquals(GlobeRules.MAX_ZOOM, cam.zoom, 0.0)
        cam.zoomAt(540f, 1140f, 0.1)
        assertEquals(1.0, cam.zoom, 0.0)
    }

    @Test
    fun wrapKeepsLongitudeInRange() {
        assertEquals(-170.0, GlobeCamera.wrap(190.0), 1e-12)
        assertEquals(170.0, GlobeCamera.wrap(-190.0), 1e-12)
        assertEquals(180.0, GlobeCamera.wrap(540.0), 1e-12)
        assertEquals(10.0, GlobeCamera.wrap(370.0), 1e-12)
        assertEquals(0.0, GlobeCamera.wrap(-720.0), 1e-12)
        assertEquals(-45.5, GlobeCamera.wrap(-45.5), 1e-12)
    }

    @Test
    fun atZoomOneTheBallIsFitOfTheWidth() {
        val cam = phoneCam(46.0, 10.0, 1.0)
        assertEquals(1080 / 2.0 * GlobeRules.FIT, cam.radiusPx, 1e-6)
        assertEquals(GlobeCamera.DIST, cam.dist, 0.0)
    }

    @Test
    fun theGlMatrixPutsPlacesWhereProjectDoes() {
        val cam = phoneCam(46.0, 10.0, 5.0)
        val m = FloatArray(16)
        cam.mvp(m)
        val p = FloatArray(2)
        for ((la, lo) in listOf(46.0 to 10.0, 47.2 to 12.1, 44.5 to 7.3)) {
            val x = cos(Math.toRadians(la)) * cos(Math.toRadians(lo))
            val y = cos(Math.toRadians(la)) * kotlin.math.sin(Math.toRadians(lo))
            val z = kotlin.math.sin(Math.toRadians(la))
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
            val cz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            assertTrue(cam.project(la, lo, p))
            assertEquals((cx / cw + 1) / 2 * 1080, p[0].toDouble(), 0.5)
            assertEquals((1 - cy / cw) / 2 * 2280, p[1].toDouble(), 0.5)
            assertTrue("depth inside the clip range", cz / cw > -1 && cz / cw < 1)
        }
    }
}
