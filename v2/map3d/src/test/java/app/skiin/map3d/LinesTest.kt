package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinesTest {
    /** Height of every ribbon vertex, and of points inside every triangle, over the drawn ground. */
    private fun drape(doc: SiteDoc, grid: Heights, name: String) {
        val ground = Ground.around(grid, doc.bounds)
        val r = Ribbons(doc, ground)
        val v = r.vertices
        val f = Ribbons.FLOATS
        assertTrue(v.all { it.isFinite() })
        assertTrue(r.vertexCount > 0)
        val pos = Array(r.vertexCount) { k ->
            val half = v[k * f + 8]
            doubleArrayOf(
                (v[k * f] + v[k * f + 3] * half).toDouble(), (v[k * f + 1] + v[k * f + 4] * half).toDouble(),
                (v[k * f + 2] + v[k * f + 5] * half).toDouble(),
            )
        }
        var lowV = Double.MAX_VALUE; var highV = -Double.MAX_VALUE
        for (p in pos) {
            val over = p[2] - ground.heightAt(p[0], p[1])
            lowV = minOf(lowV, over); highV = maxOf(highV, over)
        }
        // at its vertices a ribbon is exactly its lift over the ground (float rounding of km-sized coordinates aside)
        assertTrue("$name vertex $lowV..$highV", lowV > Map3dRules.RIBBON_LIFT_M - 0.05 && highV < Map3dRules.RIBBON_LIFT_M + 0.05)

        var low = Double.MAX_VALUE; var high = -Double.MAX_VALUE
        var under = 0; var samples = 0
        val idx = r.indices[0]
        assertEquals(0, idx.size % 3)
        val w = arrayOf(doubleArrayOf(.5, .5, 0.0), doubleArrayOf(0.0, .5, .5), doubleArrayOf(.5, 0.0, .5), doubleArrayOf(1 / 3.0, 1 / 3.0, 1 / 3.0))
        var t = 0
        while (t < idx.size) {
            val a = pos[idx[t]]; val b = pos[idx[t + 1]]; val c = pos[idx[t + 2]]
            for (k in w) {
                val x = a[0] * k[0] + b[0] * k[1] + c[0] * k[2]
                val y = a[1] * k[0] + b[1] * k[1] + c[1] * k[2]
                val z = a[2] * k[0] + b[2] * k[1] + c[2] * k[2]
                val over = z - ground.heightAt(x, y)
                low = minOf(low, over); high = maxOf(high, over)
                samples++
                if (over < 0) under++
            }
            t += 3
        }
        Fixtures.report(
            "$name ribbons: %d vertices, %d / %d / %d triangles per level; inside the triangles %.2f..%.2f m over the ground, %.2f%% of %d samples under it".format(
                r.vertexCount, r.indices[0].size / 3, r.indices[1].size / 3, r.indices[2].size / 3, low, high, 100.0 * under / samples, samples,
            ),
        )
        // the task: a ribbon stays within 2 m above the terrain. Between its vertices it may cut a crease of the
        // ground by a little; the shader's pull towards the eye covers that.
        assertTrue("$name ribbon $high m over the ground", high <= 2.0)
        assertTrue("$name ribbon $low m under the ground", low >= -0.5)
        for (l in 0 until Ribbons.LEVELS) assertTrue(r.indices[l].all { it >= 0 && it < r.vertexCount })
        assertTrue(r.indices[1].size < r.indices[0].size && r.indices[2].size < r.indices[1].size)
    }

    @Test fun toyRibbonsLieOnTheGround() = drape(Fixtures.toyDoc, Fixtures.hills, "toy")

    @Test fun ischglRibbonsLieOnTheGround() {
        val (doc, heights) = Fixtures.ischgl ?: return
        drape(doc, heights, "ischgl")
    }

    @Test fun ribbonStylesAndWidths() {
        val ground = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val r = Ribbons(Fixtures.toyDoc, ground)
        val f = Ribbons.FLOATS
        val styles = HashSet<Float>()
        for (k in 0 until r.vertexCount) {
            styles.add(r.vertices[k * f + 13])
            val across = r.vertices[k * f + 6]
            assertEquals((k % 3 - 1).toFloat(), across, 0f)
            val sideLen = Math.hypot(r.vertices[k * f + 3].toDouble(), r.vertices[k * f + 4].toDouble())
            assertEquals(if (across == 0f) 0.0 else 1.0, sideLen, 1e-4)
        }
        assertEquals(setOf(Ribbons.STYLE_PLAIN, Ribbons.STYLE_RED, Ribbons.STYLE_BLACK, Ribbons.STYLE_CLOSED), styles)
        // far away the coarser levels are used
        assertEquals(0, r.levelFor(1f))
        assertEquals(1, r.levelFor(5f))
        assertEquals(2, r.levelFor(30f))
    }

    @Test fun smoothLinePassesThroughTheDocumentPoints() {
        val p = doubleArrayOf(0.0, 0.0, 100.0, 40.0, 180.0, 160.0, 400.0, 170.0)
        val s = Polyline.smooth(p, 8f)
        for (k in 0 until 4) {
            var found = false
            var i = 0
            while (i < s.size) { if (Math.hypot(s[i] - p[k * 2], s[i + 1] - p[k * 2 + 1]) < 1e-9) found = true; i += 2 }
            assertTrue("point $k", found)
        }
        var i = 2
        while (i < s.size) { assertTrue(Math.hypot(s[i] - s[i - 2], s[i + 1] - s[i - 1]) < 12.0); i += 2 }
    }

    private fun cables(doc: SiteDoc, grid: Heights, name: String) {
        val ground = Ground.around(grid, doc.bounds)
        val l = Lifts(doc, ground)
        assertTrue(l.cables.all { it.isFinite() } && l.stations.all { it.isFinite() })
        assertEquals(0, l.cables.size % (Lifts.CABLE_FLOATS * 4))
        val stationVertices = 5 * 6 // a roof and four walls, two triangles each
        assertEquals(0, l.stations.size % (Lifts.STATION_FLOATS * stationVertices))
        assertEquals(l.cables.size / Lifts.CABLE_FLOATS / 4 * 6, l.cableIndices.size)
        assertEquals(doc.lifts.sumOf { it.lines.size } * 2, l.stations.size / (Lifts.STATION_FLOATS * stationVertices))
        var low = Float.MAX_VALUE; var high = 0f
        for (line in l.samples) for (k in 0 until line.size / 3) {
            val over = line[k * 3 + 2] - ground.heightAt(line[k * 3].toDouble(), line[k * 3 + 1].toDouble())
            low = minOf(low, over); high = maxOf(high, over)
        }
        Fixtures.report("$name lifts: %d cable and pylon segments, %d stations, cables %.1f..%.1f m over the ground".format(l.cableIndices.size / 6, l.stations.size / (Lifts.STATION_FLOATS * stationVertices), low, high))
        // never lower than a drag lift's height over the ground
        assertTrue("$name cable $low m over the ground", low >= Map3dRules.CABLE_LOW_HEIGHT_M - 0.01f)
    }

    @Test fun toyCablesHangOverTheGround() = cables(Fixtures.toyDoc, Fixtures.hills, "toy")

    @Test fun ischglCablesHangOverTheGround() {
        val (doc, heights) = Fixtures.ischgl ?: return
        cables(doc, heights, "ischgl")
    }

    @Test fun labelsOfADocument() {
        val ground = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val lines = SceneLines(Fixtures.toyDoc, ground)
        val texts = lines.labels.map { it.text }
        assertTrue(texts.containsAll(listOf("פסגה", "מסעדה", "A1 רכבל בדיקה", "B1", "1", "2", "3", "4")))
        assertEquals(LabelKind.PEAK, lines.labels.first().kind) // most important first
        assertTrue(lines.labels.all { it.z.isFinite() && it.z > ground.heightAt(it.x, it.y) })
        val mid = Labels.midpoint(doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 30.0))!!
        assertEquals(10.0, mid[0], 1e-9); assertEquals(10.0, mid[1], 1e-9)
    }

    @Test fun aDocumentWithNothingOrWithEmptyObjectsStillBuilds() {
        fun doc(runs: List<app.skiin.core.sitedoc.Run>, lifts: List<app.skiin.core.sitedoc.Lift>) =
            SiteDoc("x", "x", "", "", 1, 47.0, 10.0, 3.0, runs, lifts, emptyList(), emptyMap())
        val empty = doc(emptyList(), emptyList())
        val ground = Ground.around(Fixtures.hills, empty.bounds)
        val lines = SceneLines(empty, ground)
        assertEquals(0, lines.ribbons.vertexCount)
        assertEquals(0, lines.lifts.cableIndices.size)
        assertTrue(lines.labels.isEmpty())
        val c = MapCamera()
        c.setViewport(1080, 2340)
        c.setGround(ground, empty.bounds)
        c.fit()
        assertTrue(c.frame().vp.all { it.isFinite() })
        TerrainLod(TerrainMesh(ground)).select(c.frame())
        // objects without a line, and a line of one repeated point: skipped, not a crash
        val dot = app.skiin.core.sitedoc.Line("l", intArrayOf(5, 5, 5, 5))
        val odd = doc(
            listOf(
                app.skiin.core.sitedoc.Run("r1", "1", null, app.skiin.core.sitedoc.Grade.BLUE, true, emptyList()),
                app.skiin.core.sitedoc.Run("r2", "2", null, app.skiin.core.sitedoc.Grade.RED, true, listOf(dot)),
            ),
            listOf(
                app.skiin.core.sitedoc.Lift("l1", "A", null, null, "chair", null, true, emptyList()),
                app.skiin.core.sitedoc.Lift("l2", "B", null, null, "chair", null, true, listOf(dot)),
            ),
        )
        val oddLines = SceneLines(odd, Ground.around(Fixtures.hills, odd.bounds))
        assertEquals(0, oddLines.ribbons.vertexCount)
        assertEquals(0, oddLines.lifts.cableIndices.size)
        assertEquals(listOf("B"), oddLines.labels.map { it.text })
    }

    @Test fun labelsNeverOverlap() {
        val layout = LabelLayout()
        assertTrue(layout.take(0f, 0f, 100f, 20f, 6f))
        assertFalse(layout.take(90f, 10f, 150f, 30f, 6f))   // overlaps
        assertFalse(layout.take(103f, 0f, 150f, 20f, 6f))   // closer than the gap
        assertTrue(layout.take(107f, 0f, 150f, 20f, 6f))
        for (k in 0 until 200) layout.take(k * 300f, 500f, k * 300f + 50f, 520f, 6f) // grows past its first size
        assertFalse(layout.take(199 * 300f + 10f, 505f, 199 * 300f + 20f, 510f, 6f))
        layout.reset()
        assertTrue(layout.take(90f, 10f, 150f, 30f, 6f))
    }
}
