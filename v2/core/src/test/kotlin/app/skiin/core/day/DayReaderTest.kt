package app.skiin.core.day

import app.skiin.core.rec.Fix
import app.skiin.core.rec.RecFormat
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

/**
 * The reader on made-up recordings that need no real file. The mountain is a plane that rises 25 m for every
 * 100 m north, with one chair lift straight up it (2 km, 500 m) and one or two runs back down.
 */
class DayReaderTest {
    private val lift = """"lift:l1":{"kind":"lift","name":"L","props":{"lift_kind":"chair"},"sections":[{"id":"lift:l1/sec.1","line":[[0,0],[0,2000]]}]}"""
    private val run1 = """"run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"id":"run:1/s01","line":[[0,2000],[300,1800],[300,200],[0,0]]}]}"""
    private val run2 = """"run:2":{"kind":"run","ref":"2","props":{"grade":"red"},"segs":[{"id":"run:2/s01","line":[[0,2000],[-400,1800],[-400,200],[0,0]]}]}"""

    private fun site(vararg objects: String): SiteDoc =
        SiteDocParser.parse("""{"doc":"sitedoc/1","site":"t","key":"t","frame":{"origin_ll":[46.9,10.3],"r_km":5},"objects":{${objects.joinToString(",")}}}""")

    private val oneRun = site(lift, run1)
    private val twoRuns = site(lift, run1, run2)
    private val heights = Heights.of(100, -3000, -3000, 61, 61) { _, n -> ground(n.toDouble()) }

    private fun ground(n: Double) = 500.0 + 0.25 * n

    private val runLine = arrayOf(doubleArrayOf(0.0, 2000.0), doubleArrayOf(300.0, 1800.0), doubleArrayOf(300.0, 200.0), doubleArrayOf(0.0, 0.0))

    /** Writes a recording second by second, the way the service would have. */
    private inner class Sim(val doc: SiteDoc = oneRun) {
        val lines = ArrayList<String>()
        var t = 1_797_300_000_000L
        val t0 = t
        var e = 0.0
        var n = 0.0
        private var seed = 12345L
        /** The weather: how many metres an hour the barometer's altitude creeps up while nothing moves. */
        var driftMPerHour = 0.0

        private fun noise(): Double {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return ((seed ushr 33) % 2001 - 1000) / 1000.0
        }

        /** The pressure a phone 1,500 m above the map's base would read at this height of the map. */
        private fun pressure(): Float =
            (1013.25 * (1.0 - (1500.0 + ground(n) + driftMPerHour * (t - t0) / 3_600_000.0) / 44330.77).pow(1.0 / 0.190263)).toFloat()

        fun fix(pe: Double = e, pn: Double = n, acc: Float = 5f, speed: Float? = 0f, provider: String = "fused") {
            val lat = doc.originLat + pn / 111_200.0
            val lon = doc.originLon + pe / (111_320.0 * cos(Math.toRadians(doc.originLat)))
            lines.add(RecFormat.point("dev", Fix(t, (t - 1_797_000_000_000L) * 1_000_000, lat, lon, 2000.0, acc, 3f, speed, null, null, provider, pressure(), 80, false)))
        }

        fun baro() {
            lines.add(RecFormat.baro("dev", t, (t - 1_797_000_000_000L) * 1_000_000, pressure()))
        }

        fun at(pe: Double, pn: Double): Sim {
            e = pe; n = pn
            return this
        }

        /** Stays in one place; the positions wander up to [wander] metres around it. */
        fun stand(seconds: Int, wander: Double = 0.0, seen: Boolean = true): Sim {
            repeat(seconds) {
                if (seen) fix(e + noise() * wander, n + noise() * wander, speed = abs(noise()).toFloat()) else if (it % 5 == 0) baro()
                t += 1000
            }
            return this
        }

        /** Moves in a straight line at [speed] m/s; [seen] = a position every second, else only the pressure every 5 s. */
        fun go(toE: Double, toN: Double, speed: Double, seen: Boolean = true): Sim {
            val d = hypot(toE - e, toN - n)
            val steps = maxOf(1, (d / speed).toInt())
            val fromE = e
            val fromN = n
            for (i in 1..steps) {
                e = fromE + (toE - fromE) * i / steps; n = fromN + (toN - fromN) * i / steps
                t += 1000
                if (seen) fix(speed = speed.toFloat()) else if (i % 5 == 0) baro()
            }
            return this
        }

        fun read(): DayStory = DayReader(doc, heights).read(lines.asSequence()).also { dump(it, t0) }
    }

    /** What was read, for whoever looks into a failing test: build/synthetic-days.txt. */
    private fun dump(s: DayStory, t0: Long) {
        val sb = StringBuilder("---- ${Throwable().stackTrace.first { it.methodName != "dump" && it.methodName != "read" && !it.methodName.contains("\$") }.methodName}\n")
        sb.append("marks ${s.report.marks} stands ${s.report.stands} level ${s.report.levelKnown}\n")
        for (p in s.points) if (p.mark == Mark.JUMP) sb.append("  jump #${p.raw.index} at ${(p.t - t0) / 1000} (${p.e.toInt()},${p.n.toInt()})\n")
        for (l in s.legs) sb.append("${(l.startMs - t0) / 1000}..${(l.endMs - t0) / 1000} ${l.kind} ${l.liftId ?: ""} ${l.runIds} len ${l.lengthM.toInt()} (${l.measuredM.toInt()}+${l.estimatedM.toInt()}) vert ${l.verticalM.toInt()} ${l.estimated} counted ${l.counted} unknown ${l.routeUnknown} avg ${l.avgKmh}\n")
        for (p in s.track) sb.append("  ${(p.startMs - t0) / 1000}..${(p.endMs - t0) / 1000} ${p.kind} ${p.liftId ?: ""} ${p.t.size} pts ${p.lengthM.toInt()} m (${p.e.first().toInt()},${p.n.first().toInt()})..(${p.e.last().toInt()},${p.n.last().toInt()})\n")
        File("build").mkdirs()
        File("build/synthetic-days.txt").appendText(sb.toString())
    }

    /** The few metres between a station and the first position beside it are drawn, and are no completed gap. */
    private val JOIN_M = 50.0

    private fun distanceToRun(e: Double, n: Double, line: Array<DoubleArray> = runLine): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until line.size - 1) {
            val dx = line[i + 1][0] - line[i][0]
            val dy = line[i + 1][1] - line[i][1]
            val u = (((e - line[i][0]) * dx + (n - line[i][1]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(line[i][0] + dx * u - e, line[i][1] + dy * u - n))
        }
        return best
    }

    /** Up the lift with positions all the way, so the descent after it starts at a known place. */
    private fun Sim.rideUp(): Sim = at(0.0, 0.0).stand(30, 3.0).go(0.0, 2000.0, 5.0)

    @Test
    fun aDriftWhileStandingAddsNothing() {
        // ten minutes in a lift queue: positions wander 8 m around the place, and once 22 m
        val sim = Sim().at(300.0, 1000.0)
        sim.stand(300, 8.0)
        sim.fix(322.0, 1000.0); sim.t += 1000
        sim.stand(300, 8.0)
        val s = sim.read()
        assertEquals(1, s.report.stands)
        assertTrue("the wander of the raw positions is real", s.report.usableM > 1000)
        assertEquals(0.0, s.report.usableAfterStandingM, 0.001)
        assertEquals(0.0, s.track.filter { it.kind == PartKind.MEASURED }.sumOf { it.lengthM }, 0.001)
        val standing = s.points.filter { it.mark == Mark.STANDING }
        // (the 22 m position and its two neighbours are taken out as a jump: out of the stand either way)
        assertTrue(standing.size >= 590)
        assertEquals(601, standing.size + (s.report.marks[Mark.JUMP] ?: 0))
        assertTrue("every standing point is at the one place of the stand", standing.all { it.e == standing[0].e && it.n == standing[0].n })
        assertTrue(hypot(standing[0].e - 300.0, standing[0].n - 1000.0) < 5.0)
        assertEquals(0, s.totals.runs)
        assertEquals(0.0, s.totals.skiM, 0.001)
        assertEquals(0.0, s.totals.descentM, 0.001)
        assertFalse(s.totals.skiDay)
        // nothing recorded was touched
        assertTrue(s.points.all { it.raw.hAcc == 5f })
    }

    @Test
    fun aJumpOf300KmhIsTakenOut() {
        fun descent(withJump: Boolean): DayStory {
            val sim = Sim().rideUp().go(300.0, 1800.0, 10.0).go(300.0, 1000.0, 10.0)
            if (withJump) {
                // one position 83 m to the side one second after the last one, then back on the run
                sim.t += 1000
                sim.fix(383.0, 990.0, speed = 10f)
                sim.n = 990.0
            }
            return sim.go(300.0, 200.0, 10.0).go(0.0, 0.0, 10.0).stand(40, 3.0).read()
        }
        val clean = descent(false)
        val jumped = descent(true)
        assertEquals(0, clean.report.marks[Mark.JUMP] ?: 0)
        assertEquals(1, jumped.report.marks[Mark.JUMP])
        assertTrue(jumped.report.fastPairsRaw > clean.report.fastPairsRaw)
        assertEquals(0, jumped.report.fastPairsClean)
        assertEquals(1, jumped.totals.runs)
        assertEquals(clean.totals.skiM, jumped.totals.skiM, 5.0)
        // the line never goes out to the wild position
        assertTrue(jumped.track.filter { it.liftId == null && it.kind != PartKind.GAP }.all { p -> p.e.all { it < 340.0 } })
        // real fast skiing is left alone: 85 km/h between positions, and the receiver says so too
        val fast = Sim().rideUp().go(300.0, 1800.0, 23.6).go(300.0, 200.0, 23.6).go(0.0, 0.0, 23.6).stand(40, 3.0).read()
        assertEquals(0, fast.report.marks[Mark.JUMP] ?: 0)
        assertEquals(2320.0, fast.totals.skiM, 2320 * 0.03)
    }

    @Test
    fun aGapOnALiftIsFilledAlongItsLine() {
        // the signal is lost 20 s after boarding and comes back at the top station
        val s = Sim().at(0.0, 0.0).stand(30, 3.0).go(0.0, 100.0, 5.0).go(0.0, 2000.0, 5.0, seen = false).stand(40, 3.0).read()
        val lifts = s.lifts
        assertEquals(1, lifts.size)
        val ride = lifts[0]
        assertEquals("lift:l1", ride.liftId)
        assertFalse(ride.down)
        assertEquals(Estimated.PART, ride.estimated)
        assertEquals(2000.0, ride.lengthM, 30.0)
        assertEquals(100.0, ride.measuredM, 30.0)
        assertEquals(500.0, ride.verticalM, 15.0)
        assertEquals(1, s.totals.lifts)
        assertEquals(0, s.totals.runs)
        val filled = s.track.filter { it.kind == PartKind.ESTIMATED && it.lengthM > JOIN_M }
        assertTrue(filled.isNotEmpty() && filled.all { it.liftId == "lift:l1" })
        // drawn on the lift line, from where the signal was lost to the top, and in step with the altitude
        for (p in filled) for (i in p.t.indices) assertEquals(0.0, p.e[i], 0.5)
        val part = filled.maxByOrNull { it.lengthM }!!
        assertTrue(part.n.first() < 150.0 && part.n.last() > 1990.0)
        val mid = part.t.size / 2
        val expected = 100.0 + (part.t[mid] - part.t[0]) / 1000.0 * 5.0
        assertEquals(expected, part.n[mid], 60.0)
        assertTrue("no rest and no stop on a ride", s.rests.isEmpty())
    }

    @Test
    fun aGapOnARunWithOneWayIsFilledAlongTheRun() {
        // down run 1: seen for the first 100 m, then nothing for almost four minutes, then seen again at the bottom
        val s = Sim().rideUp().go(83.0, 1945.0, 10.0).go(300.0, 1800.0, 10.0, seen = false).go(300.0, 200.0, 8.0, seen = false)
            .go(150.0, 100.0, 8.0, seen = false).go(0.0, 0.0, 8.0).stand(40, 3.0).read()
        assertEquals(1, s.totals.runs)
        val d = s.descents[0]
        assertEquals(listOf("run:1"), d.runIds)
        assertEquals(Estimated.PART, d.estimated)
        assertFalse(d.routeUnknown)
        assertTrue(d.estimatedM > 1800.0)
        // the estimated part counts the centre line of the run and a tenth more for the turns
        assertEquals(100.0 + (2320.0 - 280.0) * 1.1 + 180.0, d.lengthM, 120.0)
        assertEquals(500.0, d.verticalM, 15.0)
        assertNull("a descent with an estimated part shows no speed", d.avgKmh)
        val filled = s.track.filter { it.kind == PartKind.ESTIMATED && it.liftId == null && it.lengthM > JOIN_M }
        assertEquals(1, filled.size)
        for (i in filled[0].t.indices) assertTrue(distanceToRun(filled[0].e[i], filled[0].n[i]) < 1.0)
        assertTrue(filled[0].runIds.drop(1).dropLast(1).all { it == "run:1" })
        // where on the run at which time follows the altitude: 126 s after the signal was lost the skier was
        // half way down the long side (26 s to the bend at 10 m/s, then 800 m at 8 m/s)
        val k = filled[0].t.indices.minByOrNull { abs(filled[0].t[it] - filled[0].t[0] - 126_000L) }!!
        assertEquals(1000.0, filled[0].n[k], 60.0)
        assertEquals(d.estimatedM, s.totals.skiEstimatedM, 0.001)
    }

    @Test
    fun aGapWithTwoPossibleWaysStaysAGap() {
        // the same recording on a map with a second run from the same top to the same bottom
        val s = Sim(twoRuns).rideUp().go(0.0, 1990.0, 10.0).go(300.0, 1800.0, 10.0, seen = false).go(300.0, 200.0, 8.0, seen = false)
            .go(10.0, 10.0, 8.0, seen = false).go(0.0, 0.0, 8.0).stand(40, 3.0).read()
        assertTrue("nothing is drawn where the way is not known", s.track.none { it.kind == PartKind.ESTIMATED && it.liftId == null && it.lengthM > JOIN_M })
        assertTrue(s.track.any { it.kind == PartKind.GAP && it.endMs - it.startMs > 200_000 })
        // the altitude was measured, so it is a descent with its metres down, and no kilometres
        assertEquals(1, s.totals.runs)
        val d = s.descents[0]
        assertTrue(d.routeUnknown)
        assertEquals(500.0, d.verticalM, 15.0)
        assertEquals(d.verticalM, d.unknownVerticalM, 15.0)
        assertTrue(d.lengthM < 50.0)
        assertTrue(d.estimatedM < JOIN_M)
        assertTrue(d.runIds.isEmpty())
        assertNull(d.avgKmh)
        // on the map with one run the same recording is filled
        val one = Sim(oneRun).rideUp().go(0.0, 1990.0, 10.0).go(300.0, 1800.0, 10.0, seen = false).go(300.0, 200.0, 8.0, seen = false)
            .go(10.0, 10.0, 8.0, seen = false).go(0.0, 0.0, 8.0).stand(40, 3.0).read()
        assertTrue(one.descents[0].estimatedM > 2000.0)
    }

    @Test
    fun aMeasuredDescentHasAnAverageSpeedAndNoOther() {
        val s = Sim().rideUp().go(300.0, 1800.0, 12.0).go(300.0, 200.0, 12.0).go(0.0, 0.0, 12.0).stand(60, 3.0).read()
        val d = s.descents.single()
        assertEquals(Estimated.NONE, d.estimated)
        assertEquals(listOf("run:1"), d.runIds)
        assertEquals(2320.0, d.lengthM, 60.0)
        assertEquals(43.0, d.avgKmh!!.toDouble(), 2.0)
        assertEquals(0.0, d.unknownVerticalM, 0.001)
        assertEquals(2320.0, d.avgOverM, 80.0)
        assertEquals(2320.0, s.totals.skiMByGrade.values.sum(), 80.0)
        assertEquals(1, s.totals.lifts)
        assertEquals("lift:l1", s.lifts[0].liftId)
        assertEquals(Estimated.NONE, s.lifts[0].estimated)
        assertTrue(s.report.levelKnown)
    }

    @Test
    fun aLonePositionFarAwayIsNoEndOfAGap() {
        // four minutes without a position on the way down, with one usable position 2 km away in the middle
        val sim = Sim().rideUp().go(83.0, 1945.0, 10.0).go(300.0, 1800.0, 10.0, seen = false).go(300.0, 1000.0, 8.0, seen = false)
        sim.fix(2300.0, 1000.0, speed = 8f)
        val s = sim.go(300.0, 200.0, 8.0, seen = false).go(150.0, 100.0, 8.0, seen = false).go(0.0, 0.0, 8.0).stand(40, 3.0).read()
        val wild = s.points.single { it.raw.hasPosition && it.e > 2000.0 }
        assertTrue(wild.mark == Mark.UNCONFIRMED || wild.mark == Mark.JUMP)
        assertTrue("no line goes to it", s.track.all { p -> p.e.all { it.isNaN() || it < 400.0 } })
    }

    @Test
    fun lunchWithoutASignalIsARestBetweenTwoDescents() {
        // half way down the signal is lost, then 40 minutes in a hut, then the rest of the way down
        val s = Sim().rideUp().go(300.0, 1800.0, 10.0).go(300.0, 1000.0, 10.0).go(300.0, 900.0, 5.0, seen = false).stand(2400, seen = false)
            .go(300.0, 800.0, 5.0, seen = false).go(300.0, 200.0, 10.0).go(0.0, 0.0, 10.0).stand(60, 3.0).read()
        assertEquals(1, s.rests.size)
        assertEquals(40.0, s.rests[0].durationMs / 60_000.0, 2.0)
        assertEquals(2, s.totals.runs)
        assertEquals(500.0, s.totals.descentM, 25.0)
        assertTrue(s.totals.netSkiMs < 6 * 60_000L)
    }

    @Test
    fun recordingLinesAreReadInBothFormats() {
        val rec = RecReader.read(
            sequenceOf(
                "H,1,dev,,1000,1.0",
                "P,dev,1000,1000000000,46.9675651,10.3428812,2300.5,,8,4,12.25,,181,gps,771.123,80,0",
                "B,dev,6000,6000000000,770.5",
                "E,dev,7000,DOZE,\"a,b\"",
                "P,dev,broken",
                "X,what",
            ),
        )
        assertEquals(2, rec.points.size)
        assertTrue(rec.points[0].hasPosition)
        assertEquals(12.25f, rec.points[0].speed)
        assertEquals(771.123f, rec.points[0].pressureHpa)
        assertFalse(rec.points[1].hasPosition)
        assertEquals(770.5f, rec.points[1].pressureHpa)
        assertEquals("a,b", rec.events.single().detail)
        // a position by the network alone is never usable, however sure the phone says it is
        fun p(acc: String, speed: String, provider: String) =
            RecReader.read(sequenceOf("P,d,1,1,46.9,10.3,0,,$acc,,$speed,,,$provider,,,0")).points[0]
        assertEquals(Accuracy.USABLE, Ordering.classOf(p("20", "", "gps")))
        assertEquals(Accuracy.USABLE, Ordering.classOf(p("20", "1.5", "fused")))
        assertEquals(Accuracy.DISPLAY_ONLY, Ordering.classOf(p("20", "", "fused")))
        assertEquals(Accuracy.DISPLAY_ONLY, Ordering.classOf(p("40", "1.5", "fused")))
        assertEquals(Accuracy.UNUSABLE, Ordering.classOf(p("40", "", "fused")))
        assertEquals(Accuracy.UNUSABLE, Ordering.classOf(p("60", "3", "gps")))
    }

    @Test
    fun aRestartOfThePhoneIsAGapAndNoPointOutOfOrder() {
        // the boot clock starts again from zero in the middle of the file; a late line of the same boot is out of order
        val lines = listOf(
            "P,d,1797300000000,500000000000,46.9,10.3,0,,5,,1,,,gps,800,,0",
            "P,d,1797300001000,501000000000,46.9,10.3,0,,5,,1,,,gps,800,,0",
            "P,d,1797300000500,500500000000,46.9,10.3,0,,5,,1,,,gps,800,,0",
            "P,d,1797300060000,20000000000,46.9,10.3,0,,5,,1,,,gps,800,,0",
            "P,d,1797300061000,21000000000,46.9,10.3,0,,5,,1,,,gps,800,,0",
        )
        val pts = Ordering.order(RecReader.read(lines.asSequence()).points, oneRun)
        assertEquals(listOf(0, 0, 0, 1, 1), pts.sortedBy { it.raw.index }.map { it.boot })
        assertEquals(1, pts.count { it.mark == Mark.OUT_OF_ORDER })
        assertEquals(Mark.OUT_OF_ORDER, pts.single { it.raw.index == 2 }.mark)
        assertTrue(pts.zipWithNext().all { (a, b) -> a.t <= b.t })
    }

    @Test
    fun theHeightGridOfIschglIsRead() {
        val h = Heights.parse(File("../app/src/main/assets/maps/3e67d6a45d39.heights.json").readText())
        assertEquals("3e67d6a45d39", h.site)
        assertEquals(100, h.stepM)
        assertEquals(255, h.nx)
        // the first node of the file, and a place between four nodes
        assertEquals(311f, h.at(-12700.0, -12700.0))
        val around = listOf(h.at(-4200.0, 4700.0), h.at(-4100.0, 4700.0), h.at(-4200.0, 4800.0), h.at(-4100.0, 4800.0))
        val mid = h.at(-4150.0, 4750.0)
        assertTrue(mid >= around.min() && mid <= around.max())
        assertTrue(h.covers(0.0, 0.0))
        assertFalse(h.covers(13_000.0, 0.0))
        // the valley station of the Silvrettabahn lies about 950 m below Idalp
        val site = SiteDocParser.parse(File("../app/src/main/assets/maps/3e67d6a45d39.doc.json").readText(Charsets.UTF_8))
        val a1 = site.lifts.first { it.id == "lift:a1" }
        val first = a1.lines.first().xy
        val last = a1.lines.last().xy
        val rise = h.at(last[last.size - 2].toDouble(), last[last.size - 1].toDouble()) - h.at(first[0].toDouble(), first[1].toDouble())
        assertEquals(946f, rise, 30f)
    }

    @Test
    fun twoHoursInARestaurantWithoutASignalAreOneRest() {
        // spec 13, acceptance: the last position 3 minutes before the stop, none during the meal; meanwhile the
        // weather moves the barometer by 14 m, which is more than the 9 m of a stop but never 9 m in ten minutes
        val sim = Sim()
        sim.rideUp().go(300.0, 1800.0, 10.0).go(300.0, 1400.0, 10.0).go(300.0, 1000.0, 2.2, seen = false)
        sim.driftMPerHour = 7.0
        val s = sim.stand(7200, seen = false).go(300.0, 800.0, 5.0, seen = false).go(300.0, 200.0, 10.0).go(0.0, 0.0, 10.0).stand(60, 3.0).read()
        assertEquals(1, s.rests.size)
        assertEquals(120.0, s.rests[0].durationMs / 60_000.0, 3.0)
        assertEquals(1, s.totals.lifts)
        assertEquals(2, s.totals.runs)
        assertEquals("nothing starts inside the meal", 0, s.legs.count { it.kind != LegKind.REST && it.startMs > s.rests[0].startMs && it.startMs < s.rests[0].endMs })
        // the creep of the barometer is no skiing: the metres down are those of the slope (500 m) and no more
        assertEquals(500.0, s.totals.descentM, 30.0)
    }

    @Test
    fun aRideThatPositionsSawOnlyInPartLastsAsLongAsItsClimb() {
        // the recording starts half way up the lift with the pressure alone; positions come for a minute, further up
        val sim = Sim().at(0.0, 1000.0)
        sim.go(0.0, 1400.0, 5.0, seen = false).go(0.0, 1700.0, 5.0).go(0.0, 2000.0, 5.0, seen = false).stand(40, 3.0)
        val s = sim.go(300.0, 1800.0, 12.0).go(300.0, 200.0, 12.0).go(0.0, 0.0, 12.0).stand(60, 3.0).read()
        val ride = s.lifts.single()
        assertEquals("lift:l1", ride.liftId)
        // 200 s of climbing, of which positions saw 60: the ride is the climb, and its metres up are the climb's
        assertEquals(200.0, ride.durationMs / 1000.0, 25.0)
        assertEquals(250.0, ride.verticalM, 15.0)
        assertEquals(300.0, ride.measuredM, 30.0)
        assertEquals(1, s.totals.runs)
        assertTrue("no descent starts before the ride is over", s.legs.none { it.kind == LegKind.DESCENT && it.startMs < ride.endMs })
        assertEquals(500.0, s.totals.descentM, 15.0)
    }

    private fun gondola(e: Int) = """"lift:g1":{"kind":"lift","name":"G","props":{"lift_kind":"gondola"},"sections":[{"id":"lift:g1/sec.1","line":[[$e,0],[$e,2000]]}]}"""

    /** Up and down with the pressure alone; positions only while standing on run 1 before, and at the bottom after. */
    private fun blindRound(doc: SiteDoc): DayStory {
        val sim = Sim(doc).at(300.0, 200.0).stand(120, 3.0)
        sim.go(0.0, 2000.0, 5.0, seen = false).stand(20, seen = false).go(-400.0, 1800.0, 9.0, seen = false).go(-400.0, 200.0, 9.0, seen = false).go(0.0, 0.0, 9.0, seen = false)
        return sim.stand(120, 3.0).read()
    }

    @Test
    fun aDropWithNoPositionCountsUnlessAClosedLiftNextToItExplainsIt() {
        // a gondola as high as the drop, 2.5 km away from both ends: it explains nothing (spec "ירידה בלי מיקום")
        val far = blindRound(site(lift, run1, run2, gondola(2500)))
        assertTrue(far.report.levelKnown)
        assertEquals(1, far.totals.runs)
        val d = far.descents.single()
        assertTrue(d.routeUnknown)
        assertEquals(500.0, d.verticalM, 20.0)
        assertEquals(0.0, far.totals.skiM, 1.0)
        assertEquals(1, far.totals.lifts)
        // the same gondola with its valley station 100 m from where the positions come back: it may have been the gondola
        val near = blindRound(site(lift, run1, run2, gondola(100)))
        assertEquals(0, near.totals.runs)
        assertEquals(0.0, near.totals.descentM, 0.001)
    }

    @Test
    fun aDropAfterAWaitAtTheTopStationStartsAtThatStation() {
        // the signal is lost low on the lift; three minutes at the top, then down one of two runs, all without a position
        val s = Sim(twoRuns).at(0.0, 0.0).stand(30, 3.0).go(0.0, 300.0, 5.0).go(0.0, 2000.0, 5.0, seen = false).stand(180, seen = false)
            .go(300.0, 1800.0, 10.0, seen = false).go(300.0, 200.0, 8.0, seen = false).go(10.0, 10.0, 8.0, seen = false).go(0.0, 0.0, 8.0).stand(40, 3.0).read()
        assertEquals("lift:l1", s.lifts.single().liftId)
        // the gap lies between the top station and the bottom of the runs, whatever the wait cut off its start
        assertEquals(1, s.totals.runs)
        val d = s.descents.single()
        assertTrue(d.routeUnknown)
        assertEquals(500.0, d.verticalM, 20.0)
        // (280 s of skiing, and the first seconds of the queue at the bottom before a stand can be told)
        assertTrue("the wait at the top is no skiing", d.movingMs in 270_000L..340_000L && d.startMs - s.lifts[0].endMs > 150_000L)
    }

    // ---- spec 13, "בדיקות קבלה", "מצבים כלליים"

    @Test
    fun aPhoneLeftInTheRoomIsNoSkiDay() {
        // seven hours in one place, 1.5 km from the runs, while the weather moves the barometer by 25 m
        val sim = Sim().at(1800.0, 100.0)
        sim.driftMPerHour = -3.6
        val s = sim.stand(7 * 3600, 6.0).read()
        assertFalse(s.totals.skiDay)
        assertEquals(0, s.totals.lifts)
        assertEquals(0.0, s.totals.skiM, 0.001)
        assertEquals(0.0, s.totals.descentM, 0.001)
        assertEquals(0.0, s.report.usableAfterStandingM, 0.001)
    }

    @Test
    fun aWalkInTheVillageIsNoDescentAndNoLift() {
        // 400 m and 55 m down at 4 km/h, then 30 m up on foot, far from every run
        val s = Sim().at(1800.0, 420.0).stand(60, 3.0).go(1900.0, 200.0, 1.1).go(1900.0, 320.0, 1.1).stand(60, 3.0).read()
        assertEquals(0, s.totals.runs)
        assertEquals(0, s.totals.lifts)
        assertEquals(0.0, s.totals.skiM, 0.001)
        assertEquals(0.0, s.totals.descentM, 0.001)
        assertFalse(s.totals.skiDay)
        assertTrue(s.legs.none { it.kind == LegKind.LIFT || (it.kind == LegKind.DESCENT && it.counted) })
    }

    @Test
    fun aBusFromTheValleyStationIsNoDescent() {
        // 3 km with 60 m down on a road that is far from every run but for its first 100 m
        for (speed in doubleArrayOf(13.9, 8.3)) {
            val s = Sim().at(0.0, 0.0).stand(60, 3.0).go(3000.0, -240.0, speed).stand(60, 3.0).read()
            assertEquals("at $speed m/s", 0, s.totals.runs)
            assertEquals(0.0, s.totals.skiM, 0.001)
            assertEquals(0.0, s.totals.descentM, 0.001)
        }
        // the same ride with no position on the way
        val blind = Sim().at(0.0, 0.0).stand(60, 3.0).go(3000.0, -240.0, 13.9, seen = false).stand(60, 3.0).read()
        assertEquals(0, blind.totals.runs)
        assertEquals(0.0, blind.totals.descentM, 0.001)
        assertTrue(blind.legs.none { it.kind == LegKind.DESCENT && it.counted })
    }

    @Test
    fun fastSkiingOffTheRunsCounts() {
        // 70 km/h for 90 s down a slope of 25 percent, 400 m from the nearest run, with a good signal
        val s = Sim().rideUp().go(700.0, 1950.0, 10.0).go(700.0, 200.0, 19.4).stand(60, 3.0).read()
        assertEquals(1, s.totals.runs)
        val d = s.descents.single()
        assertEquals(700.0 + 1750.0, d.lengthM, 80.0)
        assertEquals(450.0, d.verticalM, 15.0)
        assertTrue(s.legs.none { it.kind == LegKind.NOT_SKIING })
        // drawn where it was measured: no point is pulled to a run
        val off = s.track.filter { it.kind == PartKind.MEASURED && it.liftId == null }.flatMap { p -> p.e.indices.map { p.e[it] to p.n[it] } }.filter { it.second < 1900.0 && it.second > 300.0 }
        assertTrue(off.isNotEmpty() && off.all { abs(it.first - 700.0) < 1.0 })
    }

    @Test
    fun aChairThatHaltsForSixMinutesIsOneRideAndNoRest() {
        val s = Sim().at(0.0, 0.0).stand(30, 3.0).go(0.0, 1000.0, 5.0).stand(360, 4.0).go(0.0, 2000.0, 5.0).stand(40, 3.0)
            .go(300.0, 1800.0, 12.0).go(300.0, 200.0, 12.0).go(0.0, 0.0, 12.0).stand(60, 3.0).read()
        assertEquals(1, s.totals.lifts)
        assertEquals("lift:l1", s.lifts.single().liftId)
        assertTrue(s.rests.isEmpty())
        assertEquals(2000.0, s.lifts[0].lengthM, 30.0)
        assertEquals(1, s.totals.runs)
    }

    @Test
    fun aGondolaRiddenDownIsALiftRideAndNoDescent() {
        val doc = site(run1, gondola(0))
        val s = Sim(doc).at(0.0, 0.0).stand(30, 3.0).go(0.0, 2000.0, 5.0).stand(120, 3.0).go(0.0, 0.0, 5.0).stand(60, 3.0).read()
        assertEquals(2, s.totals.lifts)
        assertTrue(s.lifts.all { it.liftId == "lift:g1" })
        assertEquals(listOf(false, true), s.lifts.map { it.down })
        assertEquals(0, s.totals.runs)
        assertEquals(0.0, s.totals.descentM, 0.001)
        assertEquals(0.0, s.totals.skiM, 0.001)
        assertEquals(4000.0, s.totals.liftM, 60.0)
        assertEquals(500.0, s.totals.liftUpM, 15.0)
    }

    @Test
    fun metresDownAreNotLostAtTheSeamsOfParts() {
        // 3 m down every 10 s: no span of 10 s reaches the 5 m that count, the whole line does
        val n = 61
        val line = AltLine(LongArray(n) { it * 10_000L }, DoubleArray(n) { 1000.0 - 3.0 * it }, true)
        val cuts = LongArray(60) { (it + 1) * 10_000L }
        val shared = line.descentBy(0, 600_000, cuts)
        assertEquals(180.0, line.descent(0, 600_000), 0.001)
        assertEquals(180.0, shared.sum(), 0.001)
        assertEquals(0.0, (0 until 60).sumOf { line.descent(it * 10_000L, (it + 1) * 10_000L) }, 0.001)
        // a wobble under 5 m counts in neither
        val flat = AltLine(LongArray(n) { it * 10_000L }, DoubleArray(n) { 1000.0 + if (it % 2 == 0) 0.0 else 4.0 }, true)
        assertEquals(0.0, flat.descentBy(0, 600_000, cuts).sum(), 0.001)
    }

    @Test
    fun emptyAndOddRecordingsAreReadWithoutAnError() {
        val bare = SiteDocParser.parse("""{"doc":"sitedoc/1","site":"t","key":"t","frame":{"origin_ll":[46.9,10.3],"r_km":5},"objects":{}}""")
        val p = "P,d,%d,%d,46.9%03d,10.3,%s,,%s,,%s,,,%s,%s,,0"
        val recordings = listOf(
            emptyList(),
            listOf("", "garbage", "P,", "B,d,x,y,z", "E,d"),
            listOf(p.format(1_797_300_000_000L, 5_000_000_000L, 0, "2000", "5", "1", "gps", "800")),
            // the pressure alone
            (0 until 200).map { "B,d,${1_797_300_000_000L + it * 5000},${(it + 1) * 5_000_000_000L},${800 - it * 0.1}" },
            // positions with no altitude, no pressure, no accuracy and no speed
            (0 until 200).map { p.format(1_797_300_000_000L + it * 1000, (it + 1) * 1_000_000_000L, it, "", "", "", "network", "") },
            // every position at the same moment, and a clock that runs backwards
            (0 until 50).map { p.format(1_797_300_000_000L, 1_000_000_000L, it, "2000", "5", "1", "gps", "800") },
            (0 until 50).map { p.format(1_797_300_000_000L - it * 1000, 0L, it, "2000", "5", "1", "gps", "800") },
            // a latitude that is no number, and one that is no place
            listOf("P,d,1797300000000,1000000000,NaN,10.3,2000,,5,,1,,,gps,800,,0", "P,d,1797300001000,2000000000,146.9,10.3,2000,,5,,1,,,gps,800,,0", "P,d,1797300002000,3000000000,46.9,Infinity,2000,,5,,1,,,gps,800,,0"),
            // usable positions that leap about, with a broken pressure
            (0 until 300).map { p.format(1_797_300_000_000L + it * 1000, (it + 1) * 1_000_000_000L, (it * 37) % 900, "${2000 + (it * 91) % 700}", "5", "3", "gps", if (it % 3 == 0) "0" else "NaN") },
        )
        for (doc in listOf(bare, oneRun, twoRuns)) for (h in listOf(heights, Heights.flat())) {
            val reader = DayReader(doc, h)
            for (r in recordings) {
                val s = reader.read(r.asSequence())
                assertEquals(RecReader.read(r.asSequence()).points.size, s.points.size)
                assertTrue(s.legs.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
                assertTrue(s.legs.all { it.endMs >= it.startMs && !it.lengthM.isNaN() && !it.verticalM.isNaN() })
                assertFalse(s.totals.skiM.isNaN() || s.totals.descentM.isNaN() || s.totals.liftM.isNaN())
                assertTrue("a position is a place on earth", s.points.all { !it.raw.hasPosition || (!it.e.isNaN() && !it.n.isNaN()) })
                // a window that holds nothing
                assertEquals(0, reader.read(r.asSequence(), 10, 5).points.size)
            }
        }
        // the synthetic days themselves, cut at any moment, are read too
        val day = Sim(twoRuns).rideUp().go(300.0, 1800.0, 10.0).go(300.0, 200.0, 10.0, seen = false).go(0.0, 0.0, 10.0).stand(40, 3.0)
        val reader = DayReader(twoRuns, heights)
        for (cut in 0..day.lines.size step 37) reader.read(day.lines.subList(0, cut).asSequence())
        for (cut in 0..day.lines.size step 53) reader.read(day.lines.subList(cut, day.lines.size).asSequence())
    }

    @Test
    fun aBrokenHeightGridIsRefusedWithAReason() {
        for (bad in listOf("", "[]", "{}", """{"heights":"sitedoc-heights/2"}""", """{"heights":"sitedoc-heights/1","nx":2,"ny":2,"step_m":100,"e0":0,"n0":0,"i16le_b64":"AAA="}""",
            """{"heights":"sitedoc-heights/1","nx":1,"ny":2,"step_m":100,"e0":0,"n0":0,"i16le_b64":""}""", """{"heights":"sitedoc-heights/1","nx":2,"ny":2,"step_m":100,"e0":0,"n0":0,"i16le_b64":"***"}""")) {
            try {
                Heights.parse(bad)
                org.junit.Assert.fail("read: $bad")
            } catch (e: app.skiin.core.sitedoc.HeightsError) {
                assertTrue(e.message!!.startsWith("heights:"))
            }
        }
        // 2 x 2 nodes of 100, 200, 300 and 400: the middle is their mean, outside the grid the edge repeats
        val h = Heights.parse("""{"heights":"sitedoc-heights/1","site":"x","nx":2,"ny":2,"step_m":100,"e0":0,"n0":0,"i16le_b64":"ZADIACwBkAE="}""")
        assertEquals(250f, h.at(50.0, 50.0))
        assertEquals(100f, h.at(-500.0, -500.0))
        assertEquals(400f, h.at(900.0, 900.0))
        try {
            Heights.of(100, 0, 0, 1, 5) { _, _ -> 0.0 }
            org.junit.Assert.fail("a grid of one column")
        } catch (e: app.skiin.core.sitedoc.HeightsError) {
        }
    }
}
