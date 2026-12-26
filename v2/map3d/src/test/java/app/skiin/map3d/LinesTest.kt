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
        assertEquals(setOf(Ribbons.STYLE_PLAIN, Ribbons.STYLE_RED, Ribbons.STYLE_BLACK, Ribbons.STYLE_CLOSED, Ribbons.STYLE_FAINT), styles)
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
        assertEquals(0, l.stations.size % (Lifts.STATION_FLOATS * Lifts.STATION_VERTICES))
        assertEquals(l.cables.size / Lifts.CABLE_FLOATS / 4 * 6, l.cableIndices.size)
        val sections = doc.lifts.sumOf { it.lines.size }
        assertEquals(sections * 2, l.stations.size / (Lifts.STATION_FLOATS * Lifts.STATION_VERTICES))
        assertEquals(sections, l.lines.size)
        var low = Float.MAX_VALUE; var high = 0f; var lowMid = Float.MAX_VALUE; var lowHanging = Float.MAX_VALUE
        for (line in l.lines) for (k in 0 until line.size) {
            val over = line.xyz[k * 3 + 2] - ground.heightAt(line.xyz[k * 3].toDouble(), line.xyz[k * 3 + 1].toDouble())
            low = minOf(low, over); high = maxOf(high, over)
            val fromEnd = minOf(line.along[k], line.length - line.along[k])
            if (line.kind.low) assertEquals(line.kind.clearM, over, 0.05f)
            else {
                lowHanging = minOf(lowHanging, over)
                // past the span next to a station (no span is longer than the distance between pylons) a hanging
                // cable keeps the whole height of its kind over the ground; a line of one span from where it has climbed to it
                val whole = if (line.kind.pylonEveryM > 0f) fromEnd > line.kind.pylonEveryM
                else fromEnd * Map3dRules.STATION_CLIMB + Map3dRules.STATION_CABLE_M >= line.kind.clearM
                if (whole) lowMid = minOf(lowMid, over - line.kind.clearM)
            }
        }
        val tall = pylonHeights(l, ground)
        Fixtures.report(
            "$name lifts: %d cable, pylon and arm segments, %d pylons (tallest %.1f m, half of them under %.1f m), %d stations, cables %.1f..%.1f m over the ground".format(
                l.cableIndices.size / 6, l.pylons, tall.max(), tall.sorted()[tall.size / 2],
                l.stations.size / (Lifts.STATION_FLOATS * Lifts.STATION_VERTICES), low, high,
            ),
        )
        // never under the ground, and never lower than the kind allows between the stations
        assertTrue("$name cable $low m over the ground", low >= Map3dRules.CARPET_HEIGHT_M - 0.05f)
        assertTrue("$name hanging cable $lowHanging m over the ground", lowHanging >= Map3dRules.STATION_SPAN_CLEAR_M - 0.05f)
        assertTrue("$name cable ${lowMid} m under its least height", lowMid >= -0.05f)
        assertEquals(l.pylons, tall.size)
        assertTrue(l.pylons > 0)
    }

    /** Height over the ground of the top of every pylon: the vertical segments among the cables. */
    private fun pylonHeights(l: Lifts, ground: Ground): List<Float> {
        val out = ArrayList<Float>()
        var k = 0
        while (k < l.cables.size) {
            if (l.cables[k] == l.cables[k + 3] && l.cables[k + 1] == l.cables[k + 4]) {
                out.add(l.cables[k + 5] - ground.heightAt(l.cables[k].toDouble(), l.cables[k + 1].toDouble()))
            }
            k += Lifts.CABLE_FLOATS * 4
        }
        return out
    }

    /**
     * A chairlift across a valley 1,250 m deep: the cable goes down into it and up again on pylons no taller than
     * its kind may have, instead of crossing from rim to rim. (Before the review it crossed, on pylons as tall as
     * the valley is deep; on Ischgl chairlifts stood on pylons of 45 to 75 m and trams on pylons of 200 to 350 m.)
     */
    @Test fun aCableGoesDownIntoAValleyOnPylonsThatCanBeBuilt() {
        val valley = Fixtures.heights { x, _ -> 100 + x * x / 5000 }
        val line = app.skiin.core.sitedoc.Line("l", intArrayOf(-2500, 0, 2500, 0))
        for (kind in listOf(LiftKind.CHAIR, LiftKind.GONDOLA, LiftKind.BIG, LiftKind.TRAM)) {
            val doc = SiteDoc(
                "x", "x", "", "", 1, 47.0, 10.0, 3.0, emptyList(),
                listOf(app.skiin.core.sitedoc.Lift("lift:x", "X", null, null, kind.name.lowercase(), 4, true, listOf(line))), emptyList(), emptyMap(),
            )
            val ground = Ground.around(valley, doc.bounds)
            val l = Lifts(doc, ground)
            val cable = l.lines.single()
            val tall = pylonHeights(l, ground)
            assertTrue(tall.isNotEmpty())
            // a tram's spans are 900 m long and sag by tens of metres: its pylons grow by what that takes, and no more
            val sagRoom = if (kind == LiftKind.TRAM) kind.sag * kind.pylonEveryM * 2 else 0.5f
            assertTrue("$kind pylon ${tall.max()} m", tall.max() <= kind.clearM * Map3dRules.PYLON_MAX_SHARE + sagRoom)
            assertTrue("$kind pylon ${tall.min()} m", tall.min() >= kind.clearM - 0.05f)
            // in plain numbers, whatever the rules say: nothing like the 1,250 m from the rims down to the valley floor
            assertTrue("$kind pylon ${tall.max()} m", tall.max() < 130f)
            for (k in 0 until cable.size) {
                val over = cable.xyz[k * 3 + 2] - cable.groundZ[k]
                val fromEnd = minOf(cable.along[k], cable.length - cable.along[k])
                assertTrue("$kind cable $over m over the ground", over >= Map3dRules.STATION_SPAN_CLEAR_M - 0.05f)
                if (fromEnd > kind.pylonEveryM) assertTrue("$kind cable $over m over the ground at $fromEnd m", over >= kind.clearM - 0.05f)
            }
        }
    }

    /** Close to a long lift whose cabins are far apart there are moments with no cabin in the picture: the map must go on drawing. */
    @Test fun theMapKeepsMovingWhileALiftIsInViewAlthoughNoCabinIs() {
        val line = app.skiin.core.sitedoc.Line("l", intArrayOf(-2500, 0, 2500, 0))
        val doc = SiteDoc(
            "x", "x", "", "", 1, 47.0, 10.0, 3.0, emptyList(),
            listOf(app.skiin.core.sitedoc.Lift("lift:x", "X", null, null, "big", 24, true, listOf(line))), emptyList(), emptyMap(),
        )
        val ground = Ground.around(Fixtures.heights { x, _ -> 500 + x / 10 }, doc.bounds)
        val rides = SceneLines(doc, ground).rides
        val cam = MapCamera()
        cam.setViewport(1080, 2340)
        cam.setGround(ground, doc.bounds)
        cam.look(0.0, 0.0, Map3dRules.MIN_DISTANCE_M, 0.0, 0.0)
        var empty = 0; var full = 0
        for (half in 0 until 120) {
            val n = rides.place(cam.frame(), half * 0.5f)
            if (n == 0) empty++ else full++
            assertTrue("at ${half * 0.5f} s", rides.moving)
        }
        assertTrue("$empty moments without a cabin, $full with one", empty > 0 && full > 0)
        // from far away nothing is shown, and nothing asks for another frame
        cam.fit()
        cam.look(0.0, 0.0, 0.0, 0.0, 0.0)
        if (cam.metresPerPixel() > Map3dRules.RIDE_HIDE_MPP * 1.5) {
            assertEquals(0, rides.place(cam.frame(), 3f))
            assertFalse(rides.moving)
        }
    }

    @Test fun aSpanSagsAndItsPylonsReachTheCable() {
        val ground = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val l = Lifts(Fixtures.toyDoc, ground)
        val chair = l.lines.first { it.kind == LiftKind.BUBBLE }
        assertEquals(Map3dRules.CHAIR_GAUGE_M, chair.gauge, 0f)
        // between two supports the cable is lower than the straight line between them
        var sagging = 0
        for (k in 1 until chair.size - 1) {
            val chord = (chair.xyz[(k - 1) * 3 + 2] + chair.xyz[(k + 1) * 3 + 2]) / 2
            if (chair.xyz[k * 3 + 2] < chord - 0.01f) sagging++
        }
        assertTrue("$sagging of ${chair.size} samples sag", sagging > chair.size / 2)
        // the point half way along is on the line, and its direction has unit length
        val p = FloatArray(6)
        chair.at(chair.length / 2, p)
        assertEquals(1.0, Math.hypot(p[3].toDouble(), p[4].toDouble()), 1e-4)
        assertTrue(p[2] - p[5] >= Map3dRules.CHAIR_CLEAR_M - 0.05f)
        // pylon segments: vertical, from under the ground to the height of the cable
        val f = Lifts.CABLE_FLOATS
        var pylons = 0
        var k = 0
        while (k < l.cables.size) {
            val vertical = l.cables[k] == l.cables[k + 3] && l.cables[k + 1] == l.cables[k + 4]
            if (vertical) {
                pylons++
                val g = ground.heightAt(l.cables[k].toDouble(), l.cables[k + 1].toDouble())
                assertTrue(l.cables[k + 2] < g && l.cables[k + 5] > g + Map3dRules.DRAG_HEIGHT_M - 0.1f)
            }
            k += f * 4
        }
        assertEquals(l.pylons, pylons)
    }

    @Test fun whatRidesEachLift() {
        val ground = Ground.around(Fixtures.hills, Fixtures.toyDoc.bounds)
        val lines = SceneLines(Fixtures.toyDoc, ground)
        val rides = lines.rides
        val cam = MapCamera()
        cam.setViewport(1080, 2340)
        cam.setGround(ground, Fixtures.toyDoc.bounds)
        // from far away nothing is big enough to show
        cam.fit()
        assertTrue(cam.metresPerPixel() > Map3dRules.RIDE_HIDE_MPP)
        assertEquals(0, rides.place(cam.frame(), 10f))
        // close to the middle of the chairlift: chairs, each on one of the two cables
        cam.look(-550.0, -300.0, 1500.0, 60.0, 40.0)
        val n = rides.place(cam.frame(), 10f)
        assertTrue("$n riders", n in 2..Map3dRules.RIDE_MAX)
        assertEquals(n, rides.count.sum())
        val chair = lines.lifts.lines.first { it.kind == LiftKind.BUBBLE }
        val at = FloatArray(Rides.INSTANCE_FLOATS * n) { rides.instances[it] }
        assertTrue(at.all { it.isFinite() })
        for (k in 0 until n) {
            val o = k * Rides.INSTANCE_FLOATS
            assertEquals(1.0, Math.hypot(at[o + 4].toDouble(), at[o + 5].toDouble()), 1e-3)
            assertTrue(at[o + 3] > 0f && at[o + 3] <= Map3dRules.RIDE_MAX_GROW)
            assertTrue(at[o + 2] >= ground.heightAt(at[o].toDouble(), at[o + 1].toDouble()))
        }
        assertTrue(rides.moving)
        // a chair hangs on one of the two cables: half the gauge to the side of the middle of the line, on the
        // left of the line when it travels along it and on the right when it comes back
        val ux = 2900.0 / Math.hypot(2900.0, 2600.0)
        val uy = 2600.0 / Math.hypot(2900.0, 2600.0)
        var along = 0; var back = 0
        for (k in 0 until n) {
            val o = k * Rides.INSTANCE_FLOATS
            if (at[o + 2] - ground.heightAt(at[o].toDouble(), at[o + 1].toDouble()) < Map3dRules.DRAG_HEIGHT_M) continue // a skier on the drag lift
            val left = (at[o] + 2000.0) * -uy + (at[o + 1] + 1600.0) * ux
            val forward = at[o + 4] * ux + at[o + 5] * uy
            assertEquals(1.0, Math.abs(forward), 1e-3)
            assertEquals(Map3dRules.CHAIR_GAUGE_M / 2.0 * Math.signum(forward), left, 0.05)
            if (forward > 0) along++ else back++
        }
        assertTrue("$along chairs going up, $back coming down", along > 0 && back > 0)
        // they move
        rides.place(cam.frame(), 11f)
        assertTrue((0 until n * Rides.INSTANCE_FLOATS).any { rides.instances[it] != at[it] })
        // a closed lift is a cable and pylons: nothing rides it
        val closed = SiteDoc(
            "x", "x", "", "", 1, 47.0, 10.0, 3.0, emptyList(),
            Fixtures.toyDoc.lifts.map { app.skiin.core.sitedoc.Lift(it.id, it.ref, it.name, it.he, it.liftKind, it.seats, false, it.lines) },
            emptyList(), emptyMap(),
        )
        val still = SceneLines(closed, ground)
        assertTrue(still.lifts.cableIndices.isNotEmpty())
        assertEquals(0, still.rides.place(cam.frame(), 10f))
        assertFalse(still.rides.moving)
        assertEquals(chair.size, still.lifts.lines.first { it.kind == LiftKind.BUBBLE }.size)
    }

    @Test fun rideModelsByKindAndSeats() {
        val f = RideModels.FLOATS
        val two = RideModels.chair(2, bubble = false, loaded = true, plain = false)
        val eight = RideModels.chair(8, bubble = false, loaded = true, plain = false)
        fun wide(m: FloatArray) = (0 until m.size / f).maxOf { m[it * f + 1] } - (0 until m.size / f).minOf { m[it * f + 1] }
        assertTrue(wide(eight) > wide(two) * 2.5f)
        assertTrue(eight.size > RideModels.chair(8, bubble = false, loaded = false, plain = false).size)
        assertTrue(RideModels.chair(6, bubble = true, loaded = true, plain = true).size < RideModels.chair(6, bubble = true, loaded = true, plain = false).size)
        for (m in listOf(two, eight, RideModels.gondola(false), RideModels.big(false), RideModels.tram(1, false), RideModels.tram(2, false), RideModels.person(0, true, false), RideModels.zip(false))) {
            assertEquals(0, m.size % (f * 3))
            assertTrue(m.all { it.isFinite() })
            // unit normals
            for (k in 0 until m.size / f) assertEquals(1f, Math.abs(m[k * f + 3]) + Math.abs(m[k * f + 4]) + Math.abs(m[k * f + 5]), 1e-6f)
        }
        // what hangs, hangs under its grip; who stands, stands on the ground
        assertTrue((0 until eight.size / f).all { eight[it * f + 2] <= 0.1f })
        val person = RideModels.person(1, false, false)
        assertTrue((0 until person.size / f).all { person[it * f + 2] >= 0f })
        assertTrue(RideModels.reach(RideModels.tram(2, false)) > RideModels.reach(RideModels.tram(1, false)))
        assertEquals(LiftKind.CHAIR, LiftKind.of("something new"))
        assertEquals(LiftKind.DOUBLE, LiftKind.of("double"))
    }

    @Test fun noiseRepeatsAndUsesItsRange() {
        val n = Noise(32)
        assertEquals(32 * 32 * 4, n.rgba.size)
        for (ch in 0 until 4) {
            val v = IntArray(32 * 32) { n.rgba[it * 4 + ch].toInt() and 255 }
            assertEquals(0, v.min()); assertEquals(255, v.max())
            // no seam where it repeats: the step across the edge is as small as the steps inside
            var inside = 0; var across = 0
            for (y in 0 until 32) {
                for (x in 0 until 31) inside = maxOf(inside, Math.abs(v[y * 32 + x + 1] - v[y * 32 + x]))
                across = maxOf(across, Math.abs(v[y * 32] - v[y * 32 + 31]))
            }
            assertTrue("channel $ch: $across across the edge, $inside inside", across <= inside)
        }
    }

    @Test fun aGreenRunIsDrawnGreen() {
        val line = app.skiin.core.sitedoc.Line("l", intArrayOf(-500, -500, 0, 0, 500, 300))
        val doc = SiteDoc(
            "x", "x", "", "", 1, 47.0, 10.0, 3.0,
            listOf(app.skiin.core.sitedoc.Run("r", "9", null, app.skiin.core.sitedoc.Grade.GREEN, true, listOf(line))), emptyList(), emptyList(), emptyMap(),
        )
        val lines = SceneLines(doc, Ground.around(Fixtures.hills, doc.bounds))
        val v = lines.ribbons.vertices
        assertEquals(MapColors.g(MapColors.PISTE_GREEN), v[11], 0f)
        assertEquals(Ribbons.STYLE_PLAIN, v[13], 0f)
        assertEquals(MapColors.PISTE_GREEN, lines.labels.single().colour)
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
        // the name of a lift stands at its bottom station, whichever way its line was drawn
        val up = app.skiin.core.sitedoc.Line("u", intArrayOf(-2000, -1600, 900, 1000))
        val down = app.skiin.core.sitedoc.Line("d", intArrayOf(900, 1000, -2000, -1600))
        val at = listOf(up, down).map { line ->
            val doc = SiteDoc(
                "x", "x", "", "", 1, 47.0, 10.0, 3.0, emptyList(),
                listOf(app.skiin.core.sitedoc.Lift("lift:x", "X", null, null, "chair", 4, true, listOf(line))), emptyList(), emptyMap(),
            )
            Labels.of(doc, ground).single()
        }
        assertEquals(at[0].x, at[1].x, 0.0); assertEquals(at[0].y, at[1].y, 0.0)
        val low = if (ground.heightAt(-2000.0, -1600.0) < ground.heightAt(900.0, 1000.0)) -2000.0 else 900.0
        assertEquals(low, at[0].x, 0.0)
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
