package app.skiin.resorts

import app.skiin.logic.AltitudeBias
import app.skiin.logic.FixQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.Random

/** The shipped resort data (world index, Europe pack), the matcher, and the fix-quality logic. */
class ResortDataTest {

    private fun asset(name: String): File? =
        listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name")).firstOrNull { it.isFile }

    private val index: ResortIndex? by lazy { asset(Resorts.ASSET_WORLD)?.let { f -> FileInputStream(f).use { ResortIndex.read(it) } } }

    private val pack: ResortPack? by lazy {
        asset(Resorts.ASSET_EUROPE)?.let { f ->
            ResortPack { offset, length ->
                RandomAccessFile(f, "r").use { raf ->
                    val n = minOf(length.toLong(), raf.length() - offset).coerceAtLeast(0L).toInt()
                    val b = ByteArray(n)
                    raf.seek(offset)
                    raf.readFully(b)
                    b
                }
            }
        }
    }

    private val ischglId = "7c2f2690d339d9df6f820e7c6e596a9b0ba3dce5"

    @Test
    fun worldIndexLoadsAndFindsIschgl() {
        val idx = index
        assumeTrue(idx != null)
        idx!!
        assertTrue(idx.size > 12_000)
        val r = idx.byId(ischglId)
        assertNotNull(r)
        r!!
        assertEquals("Silvretta Arena Ischgl/Samnaun", r.name)
        assertEquals("AT", r.cc)
        assertTrue(r.hasDetail)
        assertTrue(r.km > 100f)
        assertTrue(r.contains(46.9790, 10.3180))
        assertFalse(r.contains(47.2, 10.9))
        assertEquals(0.0, r.distanceM(46.9790, 10.3180), 0.01)
        // which resort is this point in
        val hit = idx.locate(46.9790, 10.3180)
        assertNotNull(hit)
        assertTrue(hit!!.inside)
        assertEquals(ischglId, hit.resort.id)
        // nearest resorts around a point outside every outline (Landeck), nearest first
        val around = idx.around(47.14, 10.57, 25_000.0)
        assertTrue(around.size >= 3)
        for (i in 1 until around.size) assertTrue(around[i - 1].distanceM <= around[i].distanceM)
        // nothing in the middle of the ocean
        assertNull(idx.locate(40.0, -40.0))
        assertTrue(idx.around(-80.0, 179.9, 20_000.0).isEmpty())
    }

    @Test
    fun searchByNameCountryAndDistance() {
        val idx = index
        assumeTrue(idx != null)
        idx!!
        assertEquals(ischglId, idx.search("ischgl").first().id)
        // accents and case do not matter, every word must match
        assertTrue(idx.search("VAL THORENS").isNotEmpty())
        assertTrue(idx.search("zurs").any { it.displayName.contains("Zürs") || it.searchKey.contains("zurs") })
        assertTrue(idx.search("ischgl zzzz").isEmpty())
        // country filter, biggest first
        val at = idx.search("", "AT")
        assertTrue(at.size > 50)
        assertTrue(at.all { it.cc == "AT" })
        for (i in 1 until at.size) assertTrue(at[i - 1].km >= at[i].km)
        // nearest first when a position is known
        val near = idx.search("", "", 46.9790, 10.3180, 20)
        assertEquals(ischglId, near.first().id)
        for (i in 1 until near.size) assertTrue(near[i - 1].centreDistanceM(46.9790, 10.3180) <= near[i].centreDistanceM(46.9790, 10.3180))
        assertTrue(idx.countries().first().third > 100)
    }

    @Test
    fun pointInPolygonAndDistance() {
        val square = Resort(
            "s", "Square", "", "", "", "", "", Resort.STATUS_OPERATING, false, Resort.SRC_OSM, true, false, 1f, 1, IntArray(8),
            0, 0, 0.5, 0.5, 0.0, 0.0, 1.0, 1.0, arrayOf(doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0, 0.0, 1.0)),
        )
        assertTrue(square.contains(0.5, 0.5))
        assertTrue(square.contains(0.01, 0.99))
        assertFalse(square.contains(1.01, 0.5))
        assertFalse(square.contains(0.5, -0.01))
        assertEquals(0.0, square.distanceM(0.5, 0.5), 0.0)
        // 0.1 degree of latitude north of the top edge
        assertEquals(0.1 * Resort.M_PER_DEG, square.distanceM(1.1, 0.5), 5.0)
        // a point-only area is a 1 km disc
        val point = Resort("p", "P", "", "", "", "", "", 0, false, Resort.SRC_POINT, true, false, 0f, 1, IntArray(8), 0, 0, 10.0, 10.0, 9.99, 9.99, 10.01, 10.01, emptyArray())
        assertTrue(point.contains(10.005, 10.0))
        assertEquals(4000.0, point.distanceM(10.0 + 5000.0 / Resort.M_PER_DEG, 10.0), 5.0)
        val idx = ResortIndex(listOf(square, point))
        assertEquals("s", idx.locate(0.5, 0.5)!!.resort.id)
        assertEquals("p", idx.locate(10.0, 10.02)!!.resort.id)
        assertNull(idx.locate(5.0, 5.0))
    }

    @Test
    fun europePackLoadsIschglLazily() {
        val p = pack
        assumeTrue(p != null)
        p!!
        assertTrue(p.size > 3000)
        assertTrue(p.has(ischglId))
        assertNull(p.load("no-such-id"))
        val d = p.load(ischglId)!!
        assertEquals(536, d.runs.size)
        assertEquals(49, d.lifts.size)
        assertTrue(d.lifts.any { it.name == "Velillbahn" && it.type == ResortLift.TYPE_CHAIR })
        val km = d.kmByGrade
        // red is the most common in Ischgl; all classes are there
        assertTrue(km[Grade.INTERMEDIATE.ordinal] > km[Grade.EASY.ordinal])
        assertTrue(km[Grade.EASY.ordinal] > 20f && km[Grade.ADVANCED.ordinal] > 10f && km[Grade.FREERIDE.ordinal] > 1f)
        assertTrue(km.sum() in 120f..400f)
        val ele = d.eleRange
        assertTrue(ele[0] in 1200f..1500f && ele[1] in 2700f..3000f)
        // every resort of the index that claims detail is in the pack
        val idx = index
        if (idx != null) assertTrue(idx.areas.filter { it.hasDetail }.all { p.has(it.id) })
    }

    @Test
    fun matcherNamesLiftAndRunAndReadsElevation() {
        val p = pack
        assumeTrue(p != null)
        val d = p!!.load(ischglId)!!
        val m = ResortMatcher(d)
        // a ride up the Velillbahn (bottom to top, 60 fixes, 6 m of GPS noise)
        val lift = d.lifts.first { it.name == "Velillbahn" }.lines[0]
        val rnd = Random(3)
        val n = 60
        val lat = DoubleArray(n)
        val lon = DoubleArray(n)
        for (i in 0 until n) {
            val t = i / (n - 1.0)
            lat[i] = lift.lat[0] + (lift.lat[lift.size - 1] - lift.lat[0]) * t + rnd.nextGaussian() * 6.0 / Resort.M_PER_DEG
            lon[i] = lift.lon[0] + (lift.lon[lift.size - 1] - lift.lon[0]) * t + rnd.nextGaussian() * 6.0 / 76_000.0
        }
        assertEquals(listOf("Velillbahn"), m.name(lat, lon, 0, n, lift = true))
        // the same fixes are not a named RUN far from any piste line ... but a descent along a numbered run is
        val run = d.runs.filter { it.ref.isNotEmpty() && it.isDownhill }.flatMap { r -> r.lines.filter { !it.closed && it.lengthM() > 600.0 }.map { r to it } }.first()
        val line = run.second
        val k = line.size
        val rl = DoubleArray(k * 4)
        val ro = DoubleArray(k * 4)
        var c = 0
        for (i in 0 until k - 1) for (s in 0 until 4) {
            val t = s / 4.0
            rl[c] = line.lat[i] + (line.lat[i + 1] - line.lat[i]) * t + rnd.nextGaussian() * 4.0 / Resort.M_PER_DEG
            ro[c] = line.lon[i] + (line.lon[i + 1] - line.lon[i]) * t + rnd.nextGaussian() * 4.0 / 76_000.0
            c++
        }
        val names = m.name(rl, ro, 0, c, lift = false)
        assertTrue("$names should contain ${run.first.label}", names.contains(run.first.label))
        // a track across open country matches nothing
        val fl = DoubleArray(50) { 47.30 + it * 0.0002 }
        val fo = DoubleArray(50) { 10.90 + it * 0.0002 }
        assertTrue(m.name(fl, fo, 0, 50, lift = false).isEmpty())
        assertTrue(m.name(fl, fo, 0, 50, lift = true).isEmpty())
        // official elevation under a point of the run
        val near = ResortMatcher.Near()
        assertTrue(m.nearest(line.lat[1], line.lon[1], 20f, false, near))
        assertEquals(line.ele[1], near.ele, 15f)
        assertFalse(m.nearest(47.30, 10.90, 40f, false, near))
    }

    // ---- fix quality

    private fun feedLine(q: FixQuality, n: Int, noise: Float, seed: Long, hook: ((Int, FloatArray) -> Boolean)? = null): DoubleArray {
        // a straight descent at 12 m/s heading north-east, one fix a second
        val rnd = Random(seed)
        val out = FixQuality.Out()
        var rawErr = 0.0
        var smoothErr = 0.0
        var count = 0
        val xy = FloatArray(2)
        for (i in 0 until n) {
            val tx = i * 8.5f
            val ty = i * 8.5f
            xy[0] = tx + rnd.nextGaussian().toFloat() * noise
            xy[1] = ty + rnd.nextGaussian().toFloat() * noise
            val mock = hook?.invoke(i, xy) ?: false
            q.feed(i * 1000L, xy[0], xy[1], 5f, 12f + rnd.nextGaussian().toFloat() * 0.3f, 45f, mock, out)
            if (out.accept && i > 10) {
                // distance from the true line (perpendicular: along-track lag is not noise)
                rawErr += Math.abs((xy[0] - xy[1]) / Math.sqrt(2.0))
                smoothErr += Math.abs((out.x - out.y) / Math.sqrt(2.0))
                count++
            }
        }
        return doubleArrayOf(rawErr / count, smoothErr / count)
    }

    @Test
    fun smoothingReducesNoiseWithoutMovingTheTrack() {
        val q = FixQuality()
        val e = feedLine(q, 300, 4f, 1)
        assertTrue("raw ${e[0]} smooth ${e[1]}", e[1] < e[0] * 0.6)
        assertEquals(300L, q.accepted)
        assertEquals(0L, q.rejected)
    }

    @Test
    fun gatesRejectMockJumpsDuplicatesAndPoorAccuracy() {
        val out = FixQuality.Out()
        val q = FixQuality()
        q.feed(0L, 0f, 0f, 5f, 0f, Float.NaN, false, out)
        assertTrue(out.accept)
        q.feed(1000L, 1f, 1f, 5f, 1f, 45f, true, out)
        assertEquals(FixQuality.MOCK, out.reason)
        q.feed(2000L, 2f, 2f, 80f, 1f, 45f, false, out)
        assertEquals(FixQuality.ACCURACY, out.reason)
        q.feed(0L, 2f, 2f, 5f, 1f, 45f, false, out)
        assertEquals(FixQuality.TIME, out.reason)
        // a 900 m jump in one second
        q.feed(3000L, 900f, 0f, 5f, 1f, 45f, false, out)
        assertEquals(FixQuality.JUMP, out.reason)
        assertFalse(out.accept)
        // back on track: accepted again
        q.feed(4000L, 4f, 4f, 5f, 1f, 45f, false, out)
        assertTrue(out.accept)
        // the phone really is somewhere else: believed after five rejections
        var accepted = -1
        for (i in 0 until 8) {
            q.feed(5000L + i * 1000L, 5000f + i, 5000f, 5f, 1f, 90f, false, out)
            if (out.accept && accepted < 0) accepted = i
        }
        assertEquals(FixQuality.REANCHOR_AFTER, accepted)
        assertEquals(5000f + accepted, out.x - (7 - accepted), 20f)
    }

    @Test
    fun singleSpikeInsideARunIsDropped() {
        val q = FixQuality()
        val e = feedLine(q, 200, 2f, 5) { i, xy ->
            if (i == 100) { xy[0] += 400f }
            false
        }
        assertEquals(1L, q.rejected)
        assertTrue(e[1] < 3.0)
    }

    @Test
    fun sparseSamplingPassesThrough() {
        // 15 s and 60 s sampling: no smoothing across the pauses, nothing rejected for being slow
        val q = FixQuality()
        val out = FixQuality.Out()
        for (i in 0 until 50) {
            val x = i * 37f
            q.feed(i * 15_000L, x, -x, 6f, Float.NaN, Float.NaN, false, out)
            assertTrue(out.accept)
            assertEquals(x, out.x, 0.001f)
        }
    }

    @Test
    fun altitudeBiasIsTheMedianWhenTheSamplesAgree() {
        val rnd = Random(9)
        val a = FloatArray(200) { 50f + rnd.nextGaussian().toFloat() * 6f }
        assertEquals(50f, AltitudeBias.estimate(a, 200)!!, 1.5f)
        // too few, or all over the place (not the same ground)
        assertNull(AltitudeBias.estimate(a, 20))
        val b = FloatArray(200) { rnd.nextFloat() * 400f - 200f }
        assertNull(AltitudeBias.estimate(b, 200))
    }
}
