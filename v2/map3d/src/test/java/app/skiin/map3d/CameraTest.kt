package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

class CameraTest {
    private fun camera(doc: SiteDoc, grid: Heights): Pair<MapCamera, Ground> {
        val g = Ground.around(grid, doc.bounds)
        val c = MapCamera()
        c.setViewport(1080, 2340)
        c.setGround(g, doc.bounds)
        c.fit()
        return Pair(c, g)
    }

    /** A camera somewhere over the site, by gestures only, as a user would get there. */
    private fun wander(c: MapCamera, rnd: Random) {
        c.fit()
        repeat(6) {
            val x = 100f + rnd.nextFloat() * 880f
            val y = 300f + rnd.nextFloat() * 1700f
            c.beginGesture(x, y)
            repeat(5) { k ->
                c.gesture(x + k * (rnd.nextFloat() - 0.5f) * 120f, y + k * (rnd.nextFloat() - 0.5f) * 120f, 0.8f + rnd.nextFloat() * 0.8f, (rnd.nextFloat() - 0.5f) * 0.5f)
            }
            c.endGesture()
        }
    }

    private fun roundTrip(doc: SiteDoc, grid: Heights, name: String) {
        val (c, g) = camera(doc, grid)
        val rnd = Random(7)
        val out = DoubleArray(3)
        val clip = DoubleArray(4)
        var worstPx = 0.0; var worstM = 0.0; var worstMatrix = 0.0
        var picks = 0; var lowestEye = Double.MAX_VALUE
        repeat(60) {
            wander(c, rnd)
            val f = c.frame()
            assertTrue(f.vp.all { it.isFinite() } && f.eye.all { it.isFinite() })
            assertTrue(c.distance >= Map3dRules.MIN_DISTANCE_M && c.distance <= c.maxDistance)
            lowestEye = minOf(lowestEye, c.eyeClearance())
            repeat(20) {
                val sx = rnd.nextFloat() * 1080f
                val sy = rnd.nextFloat() * 2340f
                val p = c.pick(sx, sy) ?: return@repeat
                picks++
                // the picked point is on the ground ...
                assertEquals(g.heightAt(p[0], p[1]).toDouble(), p[2], 0.05)
                // ... and it is seen at the pixel it was picked at
                assertTrue(c.project(p[0], p[1], p[2], out))
                worstPx = maxOf(worstPx, hypot(out[0] - sx, out[1] - sy))
                // the matrix the shaders get says the same as the camera's own arithmetic
                c.clip(p[0], p[1], p[2], clip)
                val mx = (clip[0] / clip[3] + 1) * 540
                val my = (1 - clip[1] / clip[3]) * 1170
                worstMatrix = maxOf(worstMatrix, hypot(mx - out[0], my - out[1]))
                assertTrue(clip[2] / clip[3] > -1.0 && clip[2] / clip[3] < 1.0)
                // and back: picking at the projected pixel finds the same ground point
                val q = c.pick(out[0].toFloat(), out[1].toFloat())
                assertNotNull(q)
                worstM = maxOf(worstM, hypot(q!![0] - p[0], q[1] - p[1]) / c.metresPerPixel(out[2]))
            }
        }
        Fixtures.report(
            "$name camera: %d picks over 60 views; pick -> project off by at most %.4f px, matrix against camera %.4f px, project -> pick %.3f px of ground; lowest eye %.1f m over the ground".format(
                picks, worstPx, worstMatrix, worstM, lowestEye,
            ),
        )
        assertTrue(picks > 500)
        assertTrue("pick/project $worstPx px", worstPx < 0.05)
        assertTrue("matrix $worstMatrix px", worstMatrix < 0.05)
        assertTrue("project/pick $worstM px", worstM < 1.0)
        assertTrue("eye $lowestEye m over the ground", lowestEye >= Map3dRules.EYE_CLEAR_M - 0.01)
    }

    @Test fun pickAndProjectAgreeOnTheToyHills() = roundTrip(Fixtures.toyDoc, Fixtures.hills, "toy")

    @Test fun pickAndProjectAgreeOnIschgl() {
        val (doc, heights) = Fixtures.ischgl ?: return
        roundTrip(doc, heights, "ischgl")
    }

    private fun held(doc: SiteDoc, grid: Heights, name: String) {
        val (c, _) = camera(doc, grid)
        val rnd = Random(11)
        val out = DoubleArray(3)
        var worst = 0.0; var checked = 0; var limited = 0
        val b = doc.bounds
        repeat(300) {
            if (it % 10 == 0) wander(c, rnd)
            val x0 = 150f + rnd.nextFloat() * 780f
            val y0 = 500f + rnd.nextFloat() * 1300f
            val a = c.pick(x0, y0) ?: return@repeat
            c.beginGesture(x0, y0)
            val x1 = x0 + (rnd.nextFloat() - 0.5f) * 300f
            val y1 = y0 + (rnd.nextFloat() - 0.5f) * 300f
            c.gesture(x1, y1, 0.85f + rnd.nextFloat() * 0.3f, (rnd.nextFloat() - 0.5f) * 0.3f)
            c.endGesture()
            // where the target was stopped at the edge of the site the point cannot follow the fingers
            val atEdge = c.targetX <= b[0] || c.targetX >= b[2] || c.targetY <= b[1] || c.targetY >= b[3]
            if (atEdge) { limited++; return@repeat }
            assertTrue(c.project(a[0], a[1], a[2], out))
            worst = maxOf(worst, hypot(out[0] - x1, out[1] - y1))
            checked++
        }
        Fixtures.report("$name gestures: the ground point under the fingers stayed within %.3f px over %d drag + pinch + turn moves (%d more stopped at the site edge)".format(worst, checked, limited))
        assertTrue(checked > 100)
        assertTrue("anchor drifted $worst px", worst < 1.5)
    }

    @Test fun theGroundStaysUnderTheFingersOnTheToyHills() = held(Fixtures.toyDoc, Fixtures.hills, "toy")

    @Test fun theGroundStaysUnderTheFingersOnIschgl() {
        val (doc, heights) = Fixtures.ischgl ?: return
        held(doc, heights, "ischgl")
    }

    @Test fun tiltGrowsAsTheCameraComesCloser() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        assertEquals(Map3dRules.TILT_FAR_DEG, Math.toDegrees(c.wantedTilt()), 1e-6)
        var last = c.wantedTilt()
        c.beginGesture(540f, 1170f)
        repeat(60) {
            c.gesture(540f, 1170f, 1.1f, 0f)
            assertTrue(c.wantedTilt() >= last)
            assertTrue(c.tilt <= c.wantedTilt() + 1e-12) // the ground may only take tilt away
            last = c.wantedTilt()
        }
        assertEquals(Map3dRules.MIN_DISTANCE_M, c.distance, 1e-6)
        assertEquals(Map3dRules.TILT_NEAR_DEG, Math.toDegrees(c.wantedTilt()), 1e-6)
    }

    @Test fun twoFingersTiltBetweenTheLimits() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        val x = c.targetX; val y = c.targetY; val d = c.distance
        // a centre that is not a number: nothing is held, the camera turns about what it looks at
        c.beginGesture(540f, 1170f)
        c.gesture(Float.NaN, Float.NaN, 1f, 0f, Math.toRadians(10.0).toFloat())
        assertEquals(Map3dRules.TILT_FAR_DEG + 10.0, Math.toDegrees(c.wantedTilt()), 1e-4)
        assertEquals(x, c.targetX, 0.0); assertEquals(y, c.targetY, 0.0); assertEquals(d, c.distance, 0.0)
        // a long slide stops at the limit and is not owed back: one step the other way moves at once
        repeat(200) { c.gesture(Float.NaN, Float.NaN, 1f, 0f, 0.05f) }
        assertEquals(Map3dRules.TILT_MAX_DEG, Math.toDegrees(c.wantedTilt()), 1e-6)
        c.gesture(Float.NaN, Float.NaN, 1f, 0f, -0.05f)
        assertEquals(Map3dRules.TILT_MAX_DEG - Math.toDegrees(0.05), Math.toDegrees(c.wantedTilt()), 1e-4)
        repeat(200) {
            c.gesture(Float.NaN, Float.NaN, 1f, 0f, -0.05f)
            assertTrue(c.tilt <= c.wantedTilt() + 1e-12)
            assertTrue(c.frame().vp.all { it.isFinite() })
        }
        assertEquals(Map3dRules.TILT_MIN_DEG, Math.toDegrees(c.wantedTilt()), 1e-6)
        assertEquals(Map3dRules.TILT_MIN_DEG, Math.toDegrees(c.tilt), 1e-6) // straight down nothing is in the way
        c.endGesture()
        // tilted as far as it goes and close to the ground, the eye still keeps its room over it
        val rnd = Random(5)
        var lowest = Double.MAX_VALUE
        repeat(40) {
            wander(c, rnd)
            c.beginGesture(540f, 1170f)
            repeat(60) { c.gesture(Float.NaN, Float.NaN, 1.05f, 0.02f, 0.05f) }
            c.endGesture()
            lowest = minOf(lowest, c.eyeClearance())
            assertTrue(c.frame().vp.all { it.isFinite() })
        }
        Fixtures.report("toy tilt: with two-finger tilt at its limit the eye stayed %.1f m or more over the ground in 40 close views".format(lowest))
        assertTrue("eye $lowest m over the ground", lowest >= Map3dRules.EYE_CLEAR_M - 0.01)
        // the whole-site button forgets the user's tilt
        c.fit()
        assertEquals(Map3dRules.TILT_FAR_DEG, Math.toDegrees(c.wantedTilt()), 1e-6)
    }

    @Test fun theGroundStaysUnderTheFingersAfterATilt() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        val out = DoubleArray(3)
        c.lookAt(0.0, 0.0, 3000.0)
        c.beginGesture(540f, 1170f)
        repeat(10) { c.gesture(Float.NaN, Float.NaN, 1f, 0f, -0.04f) }
        c.endGesture()
        val a = c.pick(400f, 1500f)!!
        c.beginGesture(400f, 1500f)
        c.gesture(520f, 1380f, 1.1f, 0.1f)
        assertTrue(c.project(a[0], a[1], a[2], out))
        assertTrue(hypot(out[0] - 520, out[1] - 1380) < 1.5)
    }

    @Test fun aNewScreenShapeKeepsTheWholeSiteInView() {
        // the scene may arrive before the view knows its size, and the phone may be turned
        val g = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val c = MapCamera()
        c.setGround(g, Fixtures.toyDoc.bounds)
        c.fit()
        c.setViewport(1080, 2340)
        assertEquals(c.maxDistance, c.distance, 0.0)
        assertEquals(Map3dRules.TILT_FAR_DEG, Math.toDegrees(c.tilt), 1e-6)
        val portrait = c.maxDistance
        c.setViewport(2340, 1080)
        assertTrue(c.maxDistance < portrait)
        assertEquals(c.maxDistance, c.distance, 0.0)
        // a camera that was zoomed in stays where it was
        c.lookAt(0.0, 0.0, 2000.0)
        c.setViewport(1080, 2340)
        assertEquals(2000.0, c.distance, 0.0)
    }

    @Test fun theMapTurnsWithTheFingers() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        val out = DoubleArray(3)
        // a ground point to the right of the middle of the screen
        val p = c.pick(840f, 1170f)!!
        c.beginGesture(540f, 1170f)
        c.gesture(540f, 1170f, 1f, 0.2f) // fingers turn clockwise
        assertTrue(c.project(p[0], p[1], p[2], out))
        assertTrue("the point went ${out[1] - 1170} px down", out[1] > 1170.0 + 20) // clockwise: right goes down
        assertTrue(abs(out[0] - 840) < 60)
    }

    @Test fun oneFingerDragMovesTheMapWithTheFinger() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        val x = c.targetX
        c.beginGesture(540f, 1170f)
        c.gesture(740f, 1170f, 1f, 0f) // finger goes right: the map follows, so the camera goes west
        assertTrue(c.targetX < x - 100)
        assertEquals(0.0, c.yaw, 0.0)
    }

    @Test fun theCameraNeverLeavesTheSite() {
        val (c, _) = camera(Fixtures.toyDoc, Fixtures.hills)
        val b = Fixtures.toyDoc.bounds
        c.beginGesture(540f, 1170f)
        repeat(200) { c.gesture(540f - it * 40f, 1170f + it * 25f, 1.02f, 0.01f) }
        assertTrue(c.targetX >= b[0] && c.targetX <= b[2] && c.targetY >= b[1] && c.targetY <= b[3])
        assertTrue(c.frame().vp.all { it.isFinite() })
        c.gesture(Float.NaN, 0f, 0f, Float.NaN) // a broken event changes nothing for the worse
        c.lookAt(1e9, -1e9, 1.0)
        assertTrue(c.targetX <= b[2] && c.targetY >= b[1])
        assertEquals(Map3dRules.MIN_DISTANCE_M, c.distance, 1e-9)
        assertTrue(c.frame().vp.all { it.isFinite() })
    }

    private fun lod(doc: SiteDoc, grid: Heights, name: String) {
        val (c, g) = camera(doc, grid)
        val mesh = TerrainMesh(g)
        val pick = TerrainLod(mesh)
        val lines = SceneLines(doc, g)
        val rnd = Random(3)
        // the whole site in view: every chunk the site's lines touch is drawn
        pick.select(c.frame())
        val fitTriangles = pick.triangles
        val drawn = (0 until pick.count).map { pick.chunk[it] }.toSet()
        val size = mesh.quads * g.step
        val b = doc.bounds
        for (k in 0 until mesh.chunkCount) {
            val inside = mesh.chunkX0(k) >= b[0] && mesh.chunkX0(k) + size <= b[2] && mesh.chunkY0(k) >= b[1] && mesh.chunkY0(k) + size <= b[3]
            if (inside) assertTrue("chunk $k missing from the fit view", k in drawn)
        }
        var most = 0; var mostAll = 0; var sum = 0L; var finest = 0
        val views = 200
        repeat(views) {
            wander(c, rnd)
            val f = c.frame()
            pick.select(f)
            // the chunk under the target is always drawn
            val tc = ((c.targetY - g.y0) / size).toInt().coerceIn(0, mesh.chunksY - 1) * mesh.chunksX + ((c.targetX - g.x0) / size).toInt().coerceIn(0, mesh.chunksX - 1)
            assertTrue((0 until pick.count).any { pick.chunk[it] == tc })
            for (k in 0 until pick.count) {
                assertTrue(pick.level[k] in 0 until mesh.levels)
                if (pick.level[k] == 0) finest++
            }
            val all = pick.triangles + lines.ribbons.indices[lines.ribbons.levelFor(f.distance * f.metresPerPixelAtOne)].size / 3 +
                lines.lifts.cableIndices.size / 3 + lines.lifts.stations.size / Lifts.STATION_FLOATS / 3
            most = maxOf(most, pick.triangles); mostAll = maxOf(mostAll, all); sum += pick.triangles
        }
        Fixtures.report(
            "$name level of detail: whole site %d terrain triangles; over %d views at most %d terrain triangles (mean %d), at most %d with lines; all levels %d triangles".format(
                fitTriangles, views, most, sum / views, mostAll, mesh.chunkCount * mesh.trianglesAt(0),
            ),
        )
        assertTrue(finest > 0) // close views do reach the finest level
        assertTrue("terrain $most triangles", most < 120_000)
    }

    @Test fun levelOfDetailOnTheToyHills() = lod(Fixtures.toyDoc, Fixtures.hills, "toy")

    @Test fun levelOfDetailOnIschgl() {
        val (doc, heights) = Fixtures.ischgl ?: return
        lod(doc, heights, "ischgl")
    }
}
