package app.skiin.universe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The math of the globe: the map on the sphere, the camera that follows the finger, the mesh. */
class GlobeTest {

    private val radius = 1100.0

    private fun camera(): GlobeCamera = GlobeCamera(radius).apply { setViewport(1080, 2340) }

    /** A camera above latitude [latDeg] on the meridian of the map centre. */
    private fun cameraAt(latDeg: Double, spanKm: Double = 1.0e9): GlobeCamera = camera().apply {
        lookAtMap(0.0, Math.toRadians(latDeg) * radius)
        setSpanKm(spanKm)
    }

    /** Screen pixels a point under the camera moves when the camera turns by one radian. */
    private fun pxPerRad(cam: GlobeCamera): Double = 540.0 / (GlobeCamera.TAN_HALF_MIN * (cam.distance() - 1.0))

    /** Unit vector from the centre of the globe towards the camera. */
    private fun towardsCamera(cam: GlobeCamera): DoubleArray {
        val lon = cam.lonRad()
        val lat = cam.latRad()
        return doubleArrayOf(cos(lat) * sin(lon), sin(lat), cos(lat) * cos(lon))
    }

    private fun angle(a: DoubleArray, b: DoubleArray): Double =
        acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1.0, 1.0))

    private fun settle(cam: GlobeCamera, from: Long = 7_000_000_000L): Int {
        var now = from
        var moving = cam.advance(now)
        var frames = 0
        while (moving && frames < 2000) {
            now += 11_111_111L
            moving = cam.advance(now)
            frames++
        }
        assertTrue("came to rest", !moving)
        return frames
    }

    @Test
    fun mapDistancesFromTheCentreAreKeptAlongTheSurface() {
        val p = DoubleArray(3)
        val back = DoubleArray(2)
        for ((x, y) in listOf(0.0 to 0.0, 300.0 to 0.0, 0.0 to -491.0, 609.0 to 491.0, -600.0 to -350.0, 1200.0 to 900.0)) {
            GlobeMath.mapToUnit(x, y, radius, p)
            assertEquals(1.0, sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]), 1e-12)
            // arc from the map centre (+Z) = distance on the map / R
            assertEquals(hypot(x, y) / radius, acos(p[2].coerceIn(-1.0, 1.0)), 1e-9)
            // the bearing is kept: east is +X, north is +Y
            if (hypot(x, y) > 0.0) assertEquals(atan2(x, y), atan2(p[0], p[1]), 1e-9)
            GlobeMath.unitToMap(p[0], p[1], p[2], radius, back)
            assertEquals(x, back[0], 1e-6)
            assertEquals(y, back[1], 1e-6)
        }
    }

    @Test
    fun lookAtMapPutsThePointInTheMiddleOfTheScreen() {
        val cam = camera()
        val p = DoubleArray(3)
        val s = FloatArray(2)
        cam.lookAtMap(29.0, -91.0)
        GlobeMath.mapToUnit(29.0, -91.0, radius, p)
        assertTrue(cam.project(p[0], p[1], p[2], s))
        assertEquals(540f, s[0], 0.01f)
        assertEquals(1170f, s[1], 0.01f)
    }

    @Test
    fun theGrabbedPointStaysUnderTheFinger() {
        val p = DoubleArray(3)
        val s = FloatArray(2)
        for (span in doubleArrayOf(1.0e9, 800.0, GlobeCamera.MIN_SPAN_KM)) {
            val cam = camera()
            cam.setSpanKm(span)
            cam.grab(400f, 1000f)
            cam.pick(400f, 1000f, p)
            var t = 0L
            for ((x, y) in listOf(430f to 1020f, 520f to 1100f, 700f to 1250f, 620f to 900f, 300f to 1300f)) {
                t += 16L
                cam.dragTo(x, y, t)
                assertTrue(cam.project(p[0], p[1], p[2], s))
                assertEquals("span $span x", x, s[0], 0.05f)
                assertEquals("span $span y", y, s[1], 0.05f)
            }
        }
    }

    @Test
    fun pinchKeepsThePointBetweenTheFingersAndStopsAtTheLimits() {
        val cam = camera()
        val p = DoubleArray(3)
        val s = FloatArray(2)
        cam.grab(600f, 1300f)
        cam.pick(600f, 1300f, p)
        var t = 0L
        repeat(40) {
            t += 16L
            cam.pinch(1.2f)
            cam.dragTo(600f, 1300f, t)
            assertTrue(cam.project(p[0], p[1], p[2], s))
            assertEquals(600f, s[0], 0.05f)
            assertEquals(1300f, s[1], 0.05f)
        }
        // all the way in: MIN_SPAN_KM across the narrow side, and still above the ground
        assertEquals(GlobeCamera.MIN_SPAN_KM, cam.spanKm(), 1e-6)
        assertTrue(cam.distance() > 1.0)
        repeat(60) { cam.pinch(0.8f) }
        assertEquals(cam.maxDist, cam.distance(), 1e-12)
        // all the way out: the disc takes FIT of the narrow side of the screen
        val f = GlobeCamera.Frame()
        cam.frame(f)
        assertEquals(GlobeCamera.FIT, (f.discTan / f.tanX).toDouble(), 1e-5)
    }

    @Test
    fun northStaysUpAndTheCameraKeepsAwayFromThePoles() {
        val cam = camera()
        cam.grab(540f, 1170f)
        var t = 0L
        // pull the globe down a long way, again and again: the camera climbs north and stops
        repeat(30) {
            cam.grab(540f, 1000f)
            for (y in 1000..1400 step 40) {
                t += 16L
                cam.dragTo(540f, y.toFloat(), t)
            }
            cam.release(t + 200L, fling = false)
        }
        assertEquals(GlobeCamera.LAT_MAX, cam.latRad(), 1e-9)
        // the north pole is above the middle of the screen, on the vertical through it
        val s = FloatArray(2)
        cam.project(0.0, 1.0, 0.0, s)
        assertEquals(540f, s[0], 0.01f)
        assertTrue(s[1] < 1170f)
    }

    @Test
    fun aFlingKeepsTurningAndComesToRest() {
        val cam = camera()
        cam.grab(300f, 1170f)
        var t = 1000L
        for (x in 300..700 step 25) {
            t += 8L
            cam.dragTo(x.toFloat(), 1170f, t)
        }
        val atRelease = cam.lonRad()
        cam.release(t + 8L, fling = true)
        var now = 1_000_000_000L
        assertTrue(cam.advance(now))
        var frames = 0
        var moving = true
        while (moving && frames < 2000) {
            now += 11_111_111L
            moving = cam.advance(now)
            frames++
        }
        assertTrue("came to rest", !moving)
        // the finger went right, so the globe turned right: the camera went west and kept going
        assertTrue(cam.lonRad() < atRelease - 0.01)
        // a finger that rests before it leaves does not fling
        val still = camera()
        still.grab(300f, 1170f)
        still.dragTo(500f, 1170f, 100L)
        still.dragTo(600f, 1170f, 116L)
        still.release(400L, fling = true)
        assertTrue(!still.advance(1L))
    }

    @Test
    fun doubleTapZoomsInOnTheTappedPoint() {
        val cam = camera()
        val p = DoubleArray(3)
        val s = FloatArray(2)
        cam.pick(700f, 900f, p)
        val before = cam.distance() - 1.0
        cam.doubleTap(700f, 900f)
        var now = 5_000_000_000L
        var moving = cam.advance(now)
        var frames = 0
        while (moving && frames < 200) {
            now += 11_111_111L
            moving = cam.advance(now)
            frames++
        }
        assertEquals(before / GlobeCamera.DOUBLE_TAP_ZOOM, cam.distance() - 1.0, 1e-9)
        assertTrue(cam.project(p[0], p[1], p[2], s))
        assertEquals(700f, s[0], 0.05f)
        assertEquals(900f, s[1], 0.05f)
    }

    @Test
    fun touchingAPointBeyondThePoleDoesNotTurnTheGlobeOver() {
        // camera latitude, pixel, km across the screen: with the camera tilted north the pole is on
        // the screen and these pixels are above it, on the far side of the pole
        val cases = listOf(
            doubleArrayOf(80.0, 540.0, 1000.0, 1.0e9),
            doubleArrayOf(60.0, 540.0, 800.0, 1.0e9),
            doubleArrayOf(45.0, 540.0, 790.0, 1.0e9),
            doubleArrayOf(70.0, 560.0, 700.0, 1.0e9),
            doubleArrayOf(70.0, 580.0, 820.0, 1.0e9),
            doubleArrayOf(79.0, 540.0, 300.0, 300.0),
            doubleArrayOf(30.0, 540.0, 760.0, 1.0e9),
            doubleArrayOf(-80.0, 540.0, 1340.0, 1.0e9),
            doubleArrayOf(-60.0, 500.0, 1560.0, 1.0e9),
        )
        val pole = FloatArray(2)
        val p = DoubleArray(3)
        val s = FloatArray(2)
        for (c in cases) {
            val name = "lat ${c[0]} at (${c[1]}, ${c[2]})"
            val cam = cameraAt(c[0], c[3])
            val x = c[1].toFloat()
            val y = c[2].toFloat()
            if (c[0] != 30.0) {
                // the case really is beyond the pole
                assertTrue(name, cam.project(0.0, if (c[0] > 0) 1.0 else -1.0, 0.0, pole))
                assertTrue(name, if (c[0] > 0) y < pole[1] else y > pole[1])
            }
            val lon0 = cam.lonRad()
            val lat0 = cam.latRad()
            cam.grab(x, y)
            cam.pick(x, y, p)
            // the finger has not moved: neither has the globe
            cam.dragTo(x, y, 16L)
            assertEquals(name, lat0, cam.latRad(), 1e-9)
            assertEquals(name, lon0, cam.lonRad(), 1e-9)
            // three pixels towards the middle of the screen: a small turn, and the point comes along
            // unless the camera is already as far north or south as it goes
            val y3 = if (c[0] > 0) y + 3f else y - 3f
            cam.dragTo(x, y3, 32L)
            assertTrue("$name: latitude moved ${Math.toDegrees(cam.latRad() - lat0)} deg", abs(cam.latRad() - lat0) < Math.toRadians(1.5))
            assertTrue("$name: longitude moved ${Math.toDegrees(cam.lonRad() - lon0)} deg", abs(cam.lonRad() - lon0) < Math.toRadians(1.5))
            // (a finger outside GRAB_LIMIT of the disc holds a point on that circle, not under itself)
            val f = GlobeCamera.Frame()
            cam.frame(f)
            val onDisc = hypot(x - 540.0, y - 1170.0) < 0.88 * 540.0 * f.discTan / f.tanX
            if (abs(c[0]) < 79.5 && onDisc) {
                assertTrue(name, cam.project(p[0], p[1], p[2], s))
                assertEquals(name, x, s[0], 0.05f)
                assertEquals(name, y3, s[1], 0.05f)
            }
        }
    }

    @Test
    fun pullingTheGlobeDownTwiceStopsAtTheLimitAndComesStraightBack() {
        // what was done on the phone: two slow drags from (540, 900) to (540, 1500), whole globe
        val cam = camera()
        val centre = FloatArray(2)
        var t = 0L
        repeat(2) { round ->
            cam.grab(540f, 900f)
            var y = 900f
            while (y < 1500f) {
                y += 3f
                val lon = cam.lonRad()
                val lat = cam.latRad()
                t += 11L
                cam.dragTo(540f, y, t)
                assertTrue("round $round y $y: longitude jumped", abs(cam.lonRad() - lon) < 1e-6)
                assertTrue("round $round y $y: latitude went back or jumped", cam.latRad() - lat > -1e-9 && cam.latRad() - lat < 0.03)
            }
            cam.release(t + 300L, fling = false)
            // the first pull goes most of the way north, the second one runs into the limit
            if (round == 0) {
                assertTrue(cam.latRad() > Math.toRadians(60.0) && cam.latRad() < GlobeCamera.LAT_MAX)
                // so the second pull starts on a pixel that is beyond the pole
                val pole = FloatArray(2)
                assertTrue(cam.project(0.0, 1.0, 0.0, pole))
                assertTrue(pole[1] > 900f)
            } else {
                assertEquals(GlobeCamera.LAT_MAX, cam.latRad(), 1e-9)
            }
            assertEquals(0.0, cam.lonRad(), 1e-6)
            // the map is where it was left: low on the disc, on the vertical through the middle
            assertTrue(cam.project(0.0, 0.0, 1.0, centre))
            assertEquals(540f, centre[0], 0.01f)
            assertTrue(centre[1] > 1500f)
        }
        // and the first pixels of the way back are followed at once: nothing to "unwind" first
        cam.grab(540f, 1500f)
        cam.dragTo(540f, 1470f, t + 400L)
        assertTrue(cam.latRad() < GlobeCamera.LAT_MAX - Math.toRadians(1.0))
        assertEquals(0.0, cam.lonRad(), 1e-6)
    }

    @Test
    fun aWanderingFingerNeverMakesTheCameraJump() {
        // anywhere on the globe, at any zoom, a finger that moves a few pixels moves the camera a
        // little: the point under the middle of the screen travels at most MAX_GAIN times the way of
        // the finger. A globe turned over is tens of degrees for a few pixels; so is the swing that
        // exact following takes where a held point reaches the edge of what the finger can reach.
        val rnd = java.util.Random(20261213L)
        var worstRatio = 0.0
        var worstSpin = 0.0
        repeat(400) { trial ->
            val cam = camera()
            cam.lookAtMap((rnd.nextDouble() - 0.5) * 2.0 * radius * 3.0, (rnd.nextDouble() - 0.5) * 2.0 * radius * 1.39)
            cam.setSpanKm(if (trial % 3 == 0) 1.0e9 else GlobeCamera.MIN_SPAN_KM * Math.pow(2268.0 / GlobeCamera.MIN_SPAN_KM, rnd.nextDouble()))
            var x = 60f + rnd.nextFloat() * 960f
            var y = 300f + rnd.nextFloat() * 1740f
            cam.grab(x, y)
            var t = 0L
            // a heading that drifts: long strokes across the screen, over the poles when they are there
            var heading = rnd.nextDouble() * 2.0 * Math.PI
            repeat(160) { step ->
                heading += (rnd.nextDouble() - 0.5) * 0.6
                val len = 1.0 + rnd.nextDouble() * 5.0
                val nx = (x + len * cos(heading)).toFloat().coerceIn(10f, 1070f)
                val ny = (y + len * sin(heading)).toFloat().coerceIn(10f, 2330f)
                val moved = hypot((nx - x).toDouble(), (ny - y).toDouble())
                x = nx
                y = ny
                val before = towardsCamera(cam)
                val lonBefore = cam.lonRad()
                t += 11L
                cam.dragTo(x, y, t)
                val turned = angle(before, towardsCamera(cam))
                // 1e-7 rad of slack: on the rim of a circle of latitude asin() turns rounding into that much
                val allowed = GlobeCamera.MAX_GAIN * moved / pxPerRad(cam) * 1.02 + 1e-7
                worstRatio = maxOf(worstRatio, turned / allowed)
                worstSpin = maxOf(worstSpin, abs(cam.lonRad() - lonBefore))
                assertTrue("trial $trial step $step: the camera turned ${Math.toDegrees(turned)} deg for $moved px at ($x, $y), " +
                    "latitude ${Math.toDegrees(cam.latRad())}, ${cam.spanKm()} km", turned <= allowed)
                // longitude is cheap next to a pole, but the limit on the latitude keeps even that in bounds
                assertTrue("trial $trial step $step: longitude ${Math.toDegrees(cam.lonRad() - lonBefore)} deg for $moved px",
                    abs(cam.lonRad() - lonBefore) <= allowed / cos(GlobeCamera.LAT_MAX))
                assertTrue(abs(cam.latRad()) <= GlobeCamera.LAT_MAX + 1e-12)
            }
        }
        println("wandering finger: worst turn / allowed = $worstRatio, worst longitude step = ${Math.toDegrees(worstSpin)} deg")
    }

    @Test
    fun aFlingNextToThePoleIsHeldBack() {
        // the camera far north, the finger sweeps past the pole: longitude races, the fling may not
        val cam = cameraAt(70.0)
        val pole = FloatArray(2)
        assertTrue(cam.project(0.0, 1.0, 0.0, pole))
        cam.grab(pole[0] + 40f, pole[1] + 12f)
        var t = 1000L
        for (i in 1..8) {
            t += 8L
            cam.dragTo(pole[0] + 40f - i * 10f, pole[1] + 12f, t)
        }
        val lon0 = cam.lonRad()
        val lat0 = cam.latRad()
        cam.release(t + 8L, fling = true)
        // the speed is cut off a little after the first frame, so step through the coasting
        var now = 3_000_000_000L
        var moving = cam.advance(now)
        assertTrue("the sweep was a fling", moving)
        var fastest = 0.0
        var frames = 0
        while (moving && frames < 2000) {
            val lon = cam.lonRad()
            val lat = cam.latRad()
            now += 11_111_111L
            moving = cam.advance(now)
            fastest = maxOf(fastest, hypot(cam.lonRad() - lon, cam.latRad() - lat) / 0.011111111)
            frames++
        }
        assertTrue("came to rest", !moving)
        assertTrue("fastest $fastest rad/s", fastest <= GlobeCamera.MAX_FLING_RAD_S + 1e-6)
        val travelled = hypot(cam.lonRad() - lon0, cam.latRad() - lat0)
        // (stepped once a frame the coasting comes out about 1.4 % longer than speed x time constant)
        assertTrue("travelled $travelled rad", travelled <= GlobeCamera.MAX_FLING_RAD_S * GlobeCamera.FLING_TAU * 1.02)
        // and the limit was what stopped it: this sweep, left alone, would have gone further
        assertTrue("travelled only $travelled rad", travelled > 0.8 * GlobeCamera.MAX_FLING_RAD_S * GlobeCamera.FLING_TAU)
    }

    @Test
    fun aTapWithTwoFingersZoomsBackOutAndDoubleTapsStopWhereThePictureIsStillSharp() {
        val cam = camera()
        // double taps from the whole globe, each 2.5 times closer, until the limit
        val whole = cam.spanKm()
        repeat(8) {
            cam.doubleTap(540f, 1170f)
            settle(cam)
        }
        assertEquals(GlobeCamera.MIN_SPAN_KM, cam.spanKm(), 1e-6)
        assertEquals(12.0, GlobeCamera.MIN_SPAN_KM, 0.0)
        assertEquals(cam.minDist, cam.distance(), 1e-12)
        // a fourth one changes nothing and asks for no frames
        cam.doubleTap(540f, 1170f)
        assertTrue(!cam.advance(1L))

        // one step back out, the point between the fingers stays between them
        val p = DoubleArray(3)
        val s = FloatArray(2)
        cam.pick(600f, 1300f, p)
        cam.twoFingerTap(600f, 1300f)
        settle(cam)
        assertEquals(GlobeCamera.MIN_SPAN_KM * GlobeCamera.DOUBLE_TAP_ZOOM, cam.spanKm(), 1e-6)
        assertTrue(cam.project(p[0], p[1], p[2], s))
        assertEquals(600f, s[0], 0.05f)
        assertEquals(1300f, s[1], 0.05f)
        // and all the way: the whole globe again, without a pinch
        repeat(8) {
            cam.twoFingerTap(540f, 1170f)
            settle(cam)
        }
        assertEquals(whole, cam.spanKm(), 1e-6)
        assertEquals(cam.maxDist, cam.distance(), 1e-12)
    }

    @Test
    fun homeFliesBackToTheOpeningViewTheShortWayRound() {
        val cam = camera()
        assertTrue(cam.isHome())
        // several turns to the east, then north and close in
        cam.setSpin(Math.toRadians(400.0))
        var now = 1_000_000_000L
        cam.advance(now)
        repeat(300) {
            now += 11_111_111L
            cam.advance(now)
        }
        cam.setSpin(0.0)
        assertTrue(cam.lonRad() > 4.0 * Math.PI)
        cam.grab(540f, 1100f)
        cam.dragTo(540f, 1300f, 16L)
        cam.release(500L, fling = false)
        cam.setSpanKm(200.0)
        assertTrue(!cam.isHome())
        val lonStart = cam.lonRad()
        val latStart = cam.latRad()
        assertTrue(latStart > 0.2)

        cam.goHome()
        now += 1_000_000_000L
        var moving = cam.advance(now)
        var frames = 0
        var lonWay = 0.0
        var lon = cam.lonRad()
        var span = cam.spanKm()
        while (moving && frames < 2000) {
            now += 11_111_111L
            moving = cam.advance(now)
            lonWay += abs(GlobeMath.wrapPi(cam.lonRad() - lon))
            lon = cam.lonRad()
            assertTrue("the zoom only goes out", cam.spanKm() >= span - 1e-9)
            span = cam.spanKm()
            assertTrue(abs(cam.latRad()) <= abs(latStart) + 1e-12)
            frames++
        }
        assertTrue("came to rest", !moving)
        assertTrue("took $frames frames", frames in 30..70)
        assertTrue(cam.isHome())
        assertEquals(0.0, cam.latRad(), 0.0)
        assertEquals(0.0, GlobeMath.wrapPi(cam.lonRad()), 0.0)
        assertEquals(cam.maxDist, cam.distance(), 0.0)
        // never more than half a turn, however many turns were made before
        assertEquals(abs(GlobeMath.wrapPi(lonStart)), lonWay, 1e-9)
        assertTrue(lonWay <= Math.PI + 1e-12)
        // a finger that lands during the flight stops it
        cam.setSpanKm(300.0)
        cam.goHome()
        cam.advance(now + 1_000_000_000L)
        cam.advance(now + 1_100_000_000L)
        cam.grab(540f, 1170f)
        val held = cam.spanKm()
        assertTrue(!cam.advance(now + 1_200_000_000L))
        assertEquals(held, cam.spanKm(), 0.0)
    }

    @Test
    fun theMeshIsAClosedSphereOfEighteenThousandTriangles() {
        val m = GlobeMesh.geodesic(30)
        assertEquals(18_000, m.triangleCount)
        assertEquals(9_002, m.vertexCount)
        for (i in 0 until m.vertexCount) {
            val l = sqrt(m.positions[i * 3] * m.positions[i * 3] + m.positions[i * 3 + 1] * m.positions[i * 3 + 1] +
                m.positions[i * 3 + 2] * m.positions[i * 3 + 2])
            assertEquals(1f, l, 1e-5f)
        }
        // every edge is walked once in each direction: closed, and all triangles face the same way
        val edges = HashMap<Long, Int>()
        var maxEdge = 0.0
        for (t in 0 until m.triangleCount) {
            val v = IntArray(3) { m.indices[t * 3 + it].toInt() and 0xFFFF }
            for (e in 0 until 3) {
                val a = v[e]
                val b = v[(e + 1) % 3]
                edges[a.toLong() * 100_000L + b] = (edges[a.toLong() * 100_000L + b] ?: 0) + 1
                val dx = m.positions[a * 3] - m.positions[b * 3]
                val dy = m.positions[a * 3 + 1] - m.positions[b * 3 + 1]
                val dz = m.positions[a * 3 + 2] - m.positions[b * 3 + 2]
                maxEdge = maxOf(maxEdge, sqrt((dx * dx + dy * dy + dz * dz).toDouble()))
            }
            // outward
            val ax = m.positions[v[0] * 3]; val ay = m.positions[v[0] * 3 + 1]; val az = m.positions[v[0] * 3 + 2]
            val ux = m.positions[v[1] * 3] - ax; val uy = m.positions[v[1] * 3 + 1] - ay; val uz = m.positions[v[1] * 3 + 2] - az
            val wx = m.positions[v[2] * 3] - ax; val wy = m.positions[v[2] * 3 + 1] - ay; val wz = m.positions[v[2] * 3 + 2] - az
            val out = (uy * wz - uz * wy) * ax + (uz * wx - ux * wz) * ay + (ux * wy - uy * wx) * az
            assertTrue(out > 0f)
        }
        assertEquals(m.triangleCount * 3, edges.size)
        for ((k, n) in edges) {
            assertEquals(1, n)
            val a = k / 100_000L
            val b = k % 100_000L
            assertEquals(1, edges[b * 100_000L + a])
        }
        assertTrue("longest edge $maxEdge", abs(maxEdge) < 0.05)
    }
}
