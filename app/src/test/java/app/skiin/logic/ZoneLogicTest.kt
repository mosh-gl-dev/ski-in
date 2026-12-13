package app.skiin.logic

import app.skiin.data.Gaps
import app.skiin.resorts.Resort
import app.skiin.resorts.ResortIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/** The resort-aware sampling logic: classifier, rate state machine, ski-motion override, gaps. */
class ZoneLogicTest {

    // ---- a synthetic world: one square resort of 4 x 4 km around (47.0, 10.0)
    private val dLat = 2000.0 / Resort.M_PER_DEG
    private val dLon = 2000.0 / (Resort.M_PER_DEG * Math.cos(Math.toRadians(47.0)))

    private fun resort(id: String, lat: Double, lon: Double, status: Int = Resort.STATUS_OPERATING, downhill: Boolean = true) = Resort(
        id, "Test $id", "AT", "", "", "Austria", "", status, false, Resort.SRC_OSM, downhill, false, 50f, 10, IntArray(8),
        1000, 2000, lat, lon, lon - dLon, lat - dLat, lon + dLon, lat + dLat,
        arrayOf(doubleArrayOf(lon - dLon, lat - dLat, lon + dLon, lat - dLat, lon + dLon, lat + dLat, lon - dLon, lat + dLat)),
    )

    private val index = ResortIndex(listOf(resort("a", 47.0, 10.0)))
    private val classifier = ZoneClassifier(index)

    /** A point [m] metres north of the northern edge of the test resort. */
    private fun north(m: Double) = 47.0 + dLat + m / Resort.M_PER_DEG

    private fun policy() = SamplingPolicy { lat, lon, prev -> classifier.classify(lat, lon, prev) }

    /** Feeds one fix a second for [seconds] at a fixed place; returns the changes that happened. */
    private fun dwell(p: SamplingPolicy, lat: Double, lon: Double, fromMs: Long, seconds: Int, alt: Double? = 500.0): List<SamplingPolicy.Change> {
        val out = ArrayList<SamplingPolicy.Change>()
        for (i in 0 until seconds) p.onFix(lat, lon, alt, 5f, fromMs + i * 1000L)?.let { out.add(it) }
        return out
    }

    @Test
    fun classifierZonesAndHysteresis() {
        assertEquals(Zone.INSIDE, classifier.classify(47.0, 10.0, Zone.FAR).zone)
        assertEquals(0.0, classifier.classify(47.0, 10.0, Zone.FAR).distanceM, 0.1)
        // the 2 km buffer
        assertEquals(Zone.INSIDE, classifier.classify(north(1500.0), 10.0, Zone.FAR).zone)
        assertEquals(Zone.NEAR, classifier.classify(north(2300.0), 10.0, Zone.FAR).zone)
        // ... which is left only 2.6 km out
        assertEquals(Zone.INSIDE, classifier.classify(north(2300.0), 10.0, Zone.INSIDE).zone)
        assertEquals(Zone.NEAR, classifier.classify(north(2800.0), 10.0, Zone.INSIDE).zone)
        // near: within 15 km, left at 17.5 km
        assertEquals(Zone.NEAR, classifier.classify(north(14_000.0), 10.0, Zone.FAR).zone)
        assertEquals(Zone.FAR, classifier.classify(north(16_000.0), 10.0, Zone.FAR).zone)
        assertEquals(Zone.NEAR, classifier.classify(north(16_000.0), 10.0, Zone.NEAR).zone)
        assertEquals(Zone.FAR, classifier.classify(north(19_000.0), 10.0, Zone.NEAR).zone)
        // hundreds of kilometres from any resort
        val far = classifier.classify(32.08, 34.78, Zone.INSIDE)
        assertEquals(Zone.FAR, far.zone)
        assertEquals("", far.resortName)
        assertEquals("Test a", classifier.classify(north(5000.0), 10.0, Zone.FAR).resortName)
    }

    @Test
    fun abandonedAndCrossCountryAreasDoNotCount() {
        val idx = ResortIndex(listOf(resort("old", 47.0, 10.0, Resort.STATUS_ABANDONED), resort("xc", 48.0, 11.0, downhill = false).let {
            Resort(it.id, it.name, it.cc, "", "", "", "", it.status, false, Resort.SRC_OSM, false, true, 0f, 0, IntArray(8), 0, 0, it.lat, it.lon, it.west, it.south, it.east, it.north, it.rings)
        }))
        val c = ZoneClassifier(idx)
        assertEquals(Zone.FAR, c.classify(47.0, 10.0, Zone.INSIDE).zone)
        assertEquals(Zone.FAR, c.classify(48.0, 11.0, Zone.INSIDE).zone)
        // (the browser still finds them by position)
        assertNotNull(idx.locate(47.0, 10.0))
    }

    @Test
    fun startsAtFullRateAndGoesSparseOnlyAfterConfirmation() {
        val p = policy()
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(0L, p.floorIntervalMs)
        // far from everything: three evaluations (0, 30, 60, 90 s) must agree over at least 90 s
        var changes = dwell(p, 32.08, 34.78, 0L, 89)
        assertTrue(changes.isEmpty())
        assertEquals(Zone.INSIDE, p.zone)
        changes = dwell(p, 32.08, 34.78, 89_000L, 40)
        assertEquals(1, changes.size)
        assertEquals(Zone.FAR, changes[0].to)
        assertEquals(Zone.FAR, p.zone)
        assertEquals(60_000L, p.floorIntervalMs)
        assertTrue(p.known)
        assertEquals(SamplingPolicy.REASON_FAR, p.reason)
    }

    @Test
    fun driveFromFarToInsideSpeedsUpAtOnce() {
        val p = policy()
        dwell(p, north(40_000.0), 10.0, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        // sparse heartbeat: one fix a minute while driving towards the resort at 25 m/s
        var t = 130_000L
        var d = 40_000.0
        var sawNear = false
        while (d > 0.0) {
            val c = p.onFix(north(d), 10.0, 900.0, 8f, t)
            if (c != null && c.to == Zone.NEAR) {
                sawNear = true
                // the very first fix inside 15 km switches (no confirmation towards MORE sampling)
                assertTrue("near at $d", d <= 15_000.0 && d > 15_000.0 - 25.0 * 60.0)
            }
            if (p.zone == Zone.INSIDE) break
            t += p.floorIntervalMs.coerceAtLeast(1000L)
            d -= 25.0 * p.floorIntervalMs.coerceAtLeast(1000L) / 1000.0
        }
        assertTrue(sawNear)
        assertEquals(Zone.INSIDE, p.zone)
        // with 15 s sampling at 25 m/s the 2 km buffer is entered at most 30 s * 25 m late
        assertTrue("inside at $d", d > 2000.0 - 2 * 30 * 25.0)
        assertEquals("Test a", p.resortName)
        assertEquals(SamplingPolicy.REASON_RESORT, p.reason)
    }

    @Test
    fun ischglDayStaysAtFullRate() {
        val p = policy()
        // all day inside the resort: never a floor
        val changes = dwell(p, 47.0, 10.0, 0L, 600)
        assertTrue(changes.isEmpty() || changes.all { it.to == Zone.INSIDE })
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(0L, p.floorIntervalMs)
        assertEquals(SamplingPolicy.REASON_RESORT, p.reason)
    }

    @Test
    fun missingIndexFailsOpen() {
        val p = SamplingPolicy { _, _, _ -> null }
        dwell(p, 32.08, 34.78, 0L, 600)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(0L, p.floorIntervalMs)
        assertFalse(p.known)
        assertEquals(SamplingPolicy.REASON_NO_INDEX, p.reason)
    }

    @Test
    fun indexArrivingLateTakesEffectAndLosingItFailsOpen() {
        var have = false
        val p = SamplingPolicy { lat, lon, prev -> if (have) classifier.classify(lat, lon, prev) else null }
        dwell(p, 32.08, 34.78, 0L, 200)
        assertEquals(Zone.INSIDE, p.zone)
        have = true
        dwell(p, 32.08, 34.78, 200_000L, 130)
        assertEquals(Zone.FAR, p.zone)
        have = false
        val c = dwell(p, 32.08, 34.78, 330_000L, 40)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(1, c.size)
    }

    @Test
    fun throwingClassifierFailsOpen() {
        var broken = false
        val p = SamplingPolicy { lat, lon, prev -> if (broken) throw IllegalStateException("boom") else classifier.classify(lat, lon, prev) }
        dwell(p, 32.08, 34.78, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        broken = true
        dwell(p, 32.08, 34.78, 130_000L, 40)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(SamplingPolicy.REASON_ERROR, p.reason)
    }

    @Test
    fun noPositionForFiveMinutesFailsOpen() {
        val p = policy()
        dwell(p, 32.08, 34.78, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        assertNull(p.onTick(130_000L + 4 * 60_000L))
        val c = p.onTick(130_000L + 6 * 60_000L)
        assertNotNull(c)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(SamplingPolicy.REASON_NO_POSITION, p.reason)
        // fixes are back: sparse again only after a fresh confirmation
        assertTrue(dwell(p, 32.08, 34.78, 600_000L, 80).isEmpty())
        assertEquals(Zone.INSIDE, p.zone)
        dwell(p, 32.08, 34.78, 680_000L, 60)
        assertEquals(Zone.FAR, p.zone)
    }

    @Test
    fun fullRateSwitchOverridesAndReleases() {
        val p = policy()
        dwell(p, 32.08, 34.78, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        p.fullRateEverywhere = true
        val c = p.onTick(131_000L)
        assertNotNull(c)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(SamplingPolicy.REASON_FULL_RATE, p.reason)
        dwell(p, 32.08, 34.78, 132_000L, 300)
        assertEquals(Zone.INSIDE, p.zone)
        p.fullRateEverywhere = false
        dwell(p, 32.08, 34.78, 432_000L, 130)
        assertEquals(Zone.FAR, p.zone)
    }

    @Test
    fun boundaryJitterDoesNotFlap() {
        val p = policy()
        dwell(p, 47.0, 10.0, 0L, 60)
        // GPS wandering between 1.9 and 2.4 km from the outline: stays INSIDE (exit is at 2.6 km)
        var changes = 0
        for (i in 0 until 1200) {
            val d = if ((i / 30) % 2 == 0) 1900.0 else 2400.0
            if (p.onFix(north(d), 10.0, 1500.0, 6f, 60_000L + i * 1000L) != null) changes++
        }
        assertEquals(0, changes)
        assertEquals(Zone.INSIDE, p.zone)
        // a single evaluation outside (one bad fix) is not enough to slow down either
        val q = policy()
        dwell(q, 47.0, 10.0, 0L, 60)
        for (i in 0 until 600) {
            val out = i in 300..329
            q.onFix(if (out) north(5000.0) else 47.0, 10.0, 1500.0, 6f, 60_000L + i * 1000L)
            assertEquals(Zone.INSIDE, q.zone)
        }
    }

    @Test
    fun hopelessAccuracyIsIgnored() {
        val p = policy()
        for (i in 0 until 300) p.onFix(32.08, 34.78, 50.0, 2500f, i * 1000L)
        assertEquals(Zone.INSIDE, p.zone)
    }

    @Test
    fun onlyVagueFixesFailOpenAfterFiveMinutes() {
        val p = policy()
        dwell(p, 32.08, 34.78, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        // from now on nothing but cell-tower fixes (bottom of the bag, a train): not a known position
        var t = 130_000L
        var back: SamplingPolicy.Change? = null
        while (t < 130_000L + 7 * 60_000L && back == null) {
            p.onFix(32.08, 34.78, 50.0, 1200f, t)
            back = p.onTick(t)
            t += 10_000L
        }
        assertNotNull("vague fixes kept the sparse rate", back)
        assertEquals(Zone.INSIDE, p.zone)
        assertEquals(0L, p.floorIntervalMs)
        assertTrue(t - 130_000L <= SamplingPolicy.UNKNOWN_AFTER_MS + 20_000L)
    }

    @Test
    fun nearAResortIsFullRateToo() {
        val p = policy()
        // 6 km from the outline (an outline that covers only a part of its resort): no floor
        dwell(p, north(6000.0), 10.0, 0L, 600)
        assertEquals(Zone.NEAR, p.zone)
        assertEquals(0L, p.floorIntervalMs)
    }

    @Test
    fun skiMotionCountsAsInsideWhereTheDatabaseKnowsNothing() {
        val p = policy()
        dwell(p, 60.0, 100.0, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        // a ski day at a place missing from the index: lift up 400 m, ski down, at one fix a minute
        var t = 130_000L
        var alt = 1500.0
        var saw: SamplingPolicy.Change? = null
        outer@ for (lap in 0 until 3) {
            for (up in listOf(true, false)) {
                val step = if (up) 60.0 else -120.0
                val n = if (up) 7 else 4
                for (i in 0 until n) {
                    alt += step
                    val c = p.onFix(60.0, 100.0, alt, 8f, t)
                    t += p.floorIntervalMs.coerceAtLeast(1000L)
                    if (c != null && c.to == Zone.INSIDE) { saw = c; break@outer }
                }
            }
        }
        assertNotNull("ski motion not detected", saw)
        assertEquals(SamplingPolicy.REASON_SKI_MOTION, saw!!.reason)
        assertEquals(Zone.INSIDE, p.zone)
        // it holds through lunch (an hour without legs) ...
        dwell(p, 60.0, 100.0, t, 3600, alt)
        assertEquals(Zone.INSIDE, p.zone)
        // ... and lets go two hours after the last leg
        dwell(p, 60.0, 100.0, t + 3_600_000L, 3 * 3600, alt)
        assertEquals(Zone.FAR, p.zone)
    }

    @Test
    fun aFlatDayIsNotSkiMotion() {
        val m = SkiMotion()
        // noisy altitude at the desk, and a drive over one hill
        for (i in 0 until 5000) m.onFix(40.0 + 25.0 * Math.sin(i * 0.7), 12f, i * 1000L)
        assertFalse(m.active(5_000_000L))
        val m2 = SkiMotion()
        for (i in 0 until 600) m2.onFix(100.0 + i.toDouble(), 8f, i * 1000L)
        for (i in 0 until 600) m2.onFix(700.0 - i.toDouble(), 8f, (600 + i) * 1000L)
        assertFalse(m2.active(1_200_000L))
    }

    // ---- the real index shipped with the app

    private fun realIndex(): ResortIndex? {
        val f = listOf(File("src/main/assets/resorts_world.skibin"), File("app/src/main/assets/resorts_world.skibin")).firstOrNull { it.isFile }
            ?: return null
        return FileInputStream(f).use { ResortIndex.read(it) }
    }

    @Test
    fun realIndexIschglIsInsideAndTheDeskIsFar() {
        val idx = realIndex() ?: return
        val c = ZoneClassifier(idx)
        // Idalp, the Ischgl village and the Samnaun side
        for ((lat, lon) in listOf(46.9790 to 10.3180, 47.0120 to 10.2930, 46.9490 to 10.3600)) {
            val z = c.classify(lat, lon, Zone.FAR)
            assertEquals("$lat,$lon", Zone.INSIDE, z.zone)
        }
        assertTrue(c.classify(46.9790, 10.3180, Zone.FAR).resortName.contains("Ischgl"))
        // Tel Aviv, the middle of the Atlantic, Munich airport
        assertEquals(Zone.FAR, c.classify(32.0853, 34.7818, Zone.INSIDE).zone)
        assertEquals(Zone.FAR, c.classify(40.0, -40.0, Zone.INSIDE).zone)
        assertEquals(Zone.FAR, c.classify(48.3538, 11.7861, Zone.INSIDE).zone)
        // the whole policy on the real index
        val p = SamplingPolicy { lat, lon, prev -> c.classify(lat, lon, prev) }
        dwell(p, 32.0853, 34.7818, 0L, 130)
        assertEquals(Zone.FAR, p.zone)
        assertNotNull(p.onFix(46.9790, 10.3180, 2300.0, 6f, 200_000L))
        assertEquals(Zone.INSIDE, p.zone)
    }

    // ---- gaps with the sparse heartbeat

    @Test
    fun sparseHeartbeatIsNotAGap() {
        val t = ArrayList<Long>()
        var now = 0L
        // dense, then one fix a minute with a late one (125 s) and a missing one
        for (i in 0 until 300) { t.add(now); now += 1000L }
        for (i in 0 until 20) { t.add(now); now += 60_000L }
        now += 65_000L
        for (i in 0 until 20) { t.add(now); now += 61_000L }
        assertTrue(Gaps.compute(t, sparseAware = true).isEmpty())
        // without the flag the late fix is reported (the old behaviour, kept for other callers)
        assertEquals(1, Gaps.compute(t).size)
        // a real hole in the sparse recording is still a hole
        now += 4 * 60_000L
        t.add(now)
        val g = Gaps.compute(t, sparseAware = true)
        assertEquals(1, g.size)
        assertTrue(g[0].durationMs >= 4 * 60_000L)
        // and a trailing one up to "now"
        assertEquals(2, Gaps.compute(t, windowEndMs = now + 10 * 60_000L, sparseAware = true).size)
        assertEquals(1, Gaps.compute(t, windowEndMs = now + 100_000L, sparseAware = true).size)
    }

    @Test
    fun denseRecordingIsJudgedAsBefore() {
        val t = ArrayList<Long>()
        var now = 0L
        for (i in 0 until 100) { t.add(now); now += 1000L }
        now += 130_000L
        for (i in 0 until 100) { t.add(now); now += 15_000L }
        now += 125_000L
        t.add(now)
        assertEquals(Gaps.compute(t).size, Gaps.compute(t, sparseAware = true).size)
        assertEquals(2, Gaps.compute(t, sparseAware = true).size)
    }
}
