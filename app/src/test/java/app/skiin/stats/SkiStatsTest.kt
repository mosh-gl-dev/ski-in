package app.skiin.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

/** Segmentation and statistics on synthetic tracks: noise, bad fixes, holes, a lift stop, the 15 s mode. */
class SkiStatsTest {

    /** A made-up skier on a straight slope that runs east: builds the true track, then records it with noise. */
    private class Sim(seed: Long, val doppler: Boolean = true, val posSigma: Double = 1.3, val altSigma: Double = 1.1, val badShare: Double = 0.01) {
        val rnd = Random(seed)
        val buf = TrackBuffer(64)
        var timeMs = 1_800_000_000_000L
        var x = 0.0
        var alt = 1500.0
        var trueDist = 0.0
        var trueTop = 0.0

        fun fix(speed: Double, intervalMs: Long = 1000L, skip: Boolean = false) {
            if (!skip) {
                val bad = rnd.nextDouble() < badShare
                val sigma = if (bad) 40.0 else posSigma
                val nx = x + rnd.nextGaussian() * sigma
                val ny = rnd.nextGaussian() * sigma
                buf.add(
                    timeMs, 45.0 + ny / 111_132.0, 6.0 + nx / (111_320.0 * Math.cos(Math.toRadians(45.0))),
                    alt + rnd.nextGaussian() * (if (bad) 20.0 else altSigma),
                    if (bad) 60.0 else 4.0,
                    if (doppler) Math.max(0.0, speed + rnd.nextGaussian() * 0.25) else null,
                )
            }
            timeMs += intervalMs
        }

        fun stand(seconds: Int, intervalMs: Long = 1000L) {
            var s = 0L
            while (s < seconds * 1000L) {
                fix(0.1, intervalMs)
                s += intervalMs
            }
        }

        /** Rides up [gain] metres over [seconds] at [speed] m/s (back towards x = 0). */
        fun lift(seconds: Int, gain: Double, speed: Double = 4.5, stopAt: Int = -1, stopFor: Int = 0) {
            for (i in 0 until seconds) {
                if (i == stopAt) stand(stopFor)
                x -= speed
                alt += gain / seconds
                fix(speed)
            }
        }

        /** Skis down [drop] metres on a slope of [grade], speed swinging around [speed]. */
        fun run(drop: Double, grade: Double, speed: Double, hole: IntRange? = null) {
            val len = drop / grade
            var s = 0.0
            var i = 0
            while (s < len) {
                val v = speed + 3.0 * Math.sin(i / 9.0)
                trueTop = Math.max(trueTop, v)
                s += v
                x += v
                alt -= v * grade
                trueDist += v
                fix(v, skip = hole != null && i in hole)
                i++
            }
        }

        fun lap(gain: Double = 300.0, grade: Double = 0.22, speed: Double = 13.0) {
            stand(40)
            lift(400, gain)
            stand(20)
            run(gain, grade, speed)
        }

        fun stats(): DayStats = SkiStats.analyze("t", 0L, buf)
    }

    private fun near(expected: Double, actual: Double, tolerance: Double, what: String) {
        assertTrue("$what: expected $expected +-$tolerance, got $actual", abs(expected - actual) <= tolerance)
    }

    @Test
    fun threeLapsWithNoiseAndBadFixes() {
        val sim = Sim(1)
        repeat(3) { sim.lap() }
        sim.stand(120)
        val d = sim.stats()
        val s = d.summary
        assertEquals(3, s.runs)
        assertEquals(3, s.lifts)
        near(900.0, s.vertM.toDouble(), 30.0, "vertical")
        near(sim.trueDist, s.distM.toDouble(), sim.trueDist * 0.04, "distance")
        // top speed: the 16 m/s crest of the rhythm, held for a few seconds - not a noisy single fix
        near(sim.trueTop, s.topMs.toDouble(), 0.8, "top speed")
        near(13.0, s.avgMs.toDouble(), 1.0, "average speed")
        near(1800.0, s.maxAlt.toDouble(), 6.0, "max altitude")
        near(1500.0, s.minAlt.toDouble(), 6.0, "min altitude")
        assertTrue("bad fixes dropped", sim.buf.dropped > 0)
        // lifts took 400 s each, the queue is not part of them
        near(1200_000.0, s.liftMs.toDouble(), 30_000.0, "lift time")
        assertTrue("first lift before last run", s.firstLiftMs in 1 until s.lastRunMs)
        // segments in time order, alternating, with rests in between
        val types = d.segments.filter { it.type != SkiStats.REST }.map { it.type }
        assertEquals(listOf(SkiStats.LIFT, SkiStats.RUN, SkiStats.LIFT, SkiStats.RUN, SkiStats.LIFT, SkiStats.RUN), types)
        for (r in d.runs) {
            assertEquals(SkiStats.DIFF_BLUE, r.difficulty)
            near(0.22, r.steepest.toDouble(), 0.05, "pitch")
        }
        // every sample of a run carries the type (charts and replay use it)
        val run = d.runs[0]
        assertEquals(SkiStats.RUN, d.type[(run.i0 + run.i1) / 2].toInt())
    }

    @Test
    fun liftThatStopsIsOneLift() {
        val sim = Sim(2)
        sim.stand(30)
        sim.lift(400, 300.0, stopAt = 200, stopFor = 90)
        sim.stand(15)
        sim.run(300.0, 0.3, 12.0)
        sim.stand(60)
        val s = sim.stats().summary
        assertEquals(1, s.lifts)
        assertEquals(1, s.runs)
        near(490_000.0, s.liftMs.toDouble(), 15_000.0, "lift time incl. the stop")
    }

    @Test
    fun counterSlopeDoesNotCutARun() {
        val sim = Sim(3)
        sim.stand(20)
        sim.lift(300, 260.0)
        sim.run(120.0, 0.25, 12.0)
        // a 12 m rise taken with speed
        for (i in 0 until 12) {
            sim.x += 8.0; sim.alt += 1.0; sim.fix(8.0)
        }
        sim.run(152.0, 0.25, 12.0)
        sim.stand(60)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        assertEquals(1, s.lifts)
        near(260.0, s.vertM.toDouble(), 12.0, "net drop")
    }

    @Test
    fun longStopSplitsTheRunShortStopDoesNot() {
        val sim = Sim(4)
        sim.stand(20)
        sim.lift(400, 400.0)
        sim.run(150.0, 0.3, 11.0)
        sim.stand(45) // waiting for a friend
        sim.run(100.0, 0.3, 11.0)
        sim.stand(420) // lunch on the piste
        sim.run(150.0, 0.3, 11.0)
        sim.stand(60)
        val d = sim.stats()
        assertEquals(2, d.summary.runs)
        near(400.0, d.summary.vertM.toDouble(), 15.0, "vertical")
        // the short stop is inside the first run: its moving time is shorter than its duration
        val first = d.runs[0]
        assertTrue(first.durationMs - first.movingMs in 35_000L..60_000L)
        // lunch is rest, not skiing
        assertTrue(d.summary.restMs >= 420_000L)
    }

    @Test
    fun holeInTheRecordingKeepsTheRun() {
        val sim = Sim(5)
        sim.stand(20)
        sim.lift(300, 300.0)
        sim.run(300.0, 0.25, 12.0, hole = 30..75)
        sim.stand(60)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        near(sim.trueDist, s.distM.toDouble(), sim.trueDist * 0.06, "distance across the hole")
        near(300.0, s.vertM.toDouble(), 10.0, "vertical")
    }

    @Test
    fun stationaryPhoneIn15sModeSkisNothing() {
        // two hours on a table: 15 s fixes, jitter, and an altitude that wanders by +-8 m
        val sim = Sim(6, posSigma = 3.0, altSigma = 2.5)
        for (i in 0 until 480) {
            sim.alt = 1500.0 + 8.0 * Math.sin(i / 60.0)
            sim.fix(0.05, 15_000L)
        }
        val d = sim.stats()
        assertEquals(0, d.summary.runs)
        assertEquals(0, d.summary.lifts)
        assertEquals(0f, d.summary.distM, 0f)
        assertEquals(0f, d.summary.topMs, 0f)
    }

    @Test
    fun modeSwitchesBetween15sAnd1Hz() {
        val sim = Sim(7)
        sim.stand(600, 15_000L) // breakfast, slow mode
        sim.lap()
        sim.stand(900, 15_000L) // lunch, slow mode again
        sim.lap()
        sim.stand(300, 15_000L)
        val s = sim.stats().summary
        assertEquals(2, s.runs)
        assertEquals(2, s.lifts)
        near(600.0, s.vertM.toDouble(), 20.0, "vertical")
    }

    @Test
    fun impossibleJumpIsDropped() {
        val sim = Sim(8, badShare = 0.0)
        sim.stand(20)
        sim.lift(300, 300.0)
        sim.stand(10)
        // one fix two kilometres away that claims to be accurate
        assertTrue(!sim.buf.add(sim.timeMs, 45.02, 6.0, sim.alt, 5.0, 3.0))
        sim.timeMs += 1000L
        sim.run(300.0, 0.25, 12.0)
        sim.stand(30)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        near(sim.trueTop, s.topMs.toDouble(), 0.8, "top speed")
    }

    @Test
    fun aRealMoveAfterAJumpIsAcceptedAgain() {
        val b = TrackBuffer()
        var t = 1000L
        for (i in 0 until 10) {
            b.add(t, 45.0, 6.0, 1000.0, 5.0, 0.0); t += 1000L
        }
        var kept = 0
        for (i in 0 until 10) {
            if (b.add(t, 45.1, 6.0, 1000.0, 5.0, 0.0)) kept++
            t += 1000L
        }
        assertEquals(5, kept)
    }

    @Test
    fun withoutReceiverSpeedTheTrackGivesIt() {
        val sim = Sim(9, doppler = false, badShare = 0.0)
        sim.lap(speed = 14.0)
        sim.stand(120)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        near(sim.trueTop, s.topMs.toDouble(), 1.5, "top speed from positions")
        near(sim.trueDist, s.distM.toDouble(), sim.trueDist * 0.06, "distance from positions")
    }

    @Test
    fun difficultyFollowsTheGradient() {
        for ((grade, want) in listOf(0.18 to SkiStats.DIFF_BLUE, 0.32 to SkiStats.DIFF_RED, 0.5 to SkiStats.DIFF_BLACK)) {
            val sim = Sim(10)
            sim.stand(20)
            sim.lift(300, 300.0)
            sim.run(300.0, grade, 11.0)
            sim.stand(40)
            val d = sim.stats()
            assertEquals(1, d.runs.size)
            assertEquals("grade $grade", want, d.runs[0].difficulty)
        }
    }

    @Test
    fun aDriveUpTheValleyIsNotALift() {
        val sim = Sim(11)
        sim.stand(30)
        sim.lift(300, 400.0, speed = 18.0)
        sim.stand(60)
        assertEquals(0, sim.stats().summary.lifts)
    }

    @Test
    fun theDriveHomeIsNotARun() {
        // a real morning first, then 9 km down the valley road: 6 % at 50 km/h, slowing for the bends
        val sim = Sim(14)
        sim.lap()
        sim.stand(300)
        val before = sim.trueTop
        sim.run(540.0, 0.06, 14.0)
        sim.stand(120)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        near(300.0, s.vertM.toDouble(), 12.0, "vertical without the road")
        near(before, s.topMs.toDouble(), 0.8, "top speed without the road")
    }

    @Test
    fun aSlowFlatCatTrackIsStillARun() {
        // 5 % at 20 km/h: slow enough to be skied
        val sim = Sim(15)
        sim.stand(20)
        sim.lift(300, 200.0)
        sim.stand(10)
        sim.run(200.0, 0.05, 5.5)
        sim.stand(60)
        assertEquals(1, sim.stats().summary.runs)
    }

    @Test
    fun theGondolaDownIsNotARun() {
        val sim = Sim(16)
        sim.lap()
        sim.stand(200)
        // down again in the cabin: 300 m lower, straight, a steady 5 m/s
        for (i in 0 until 360) {
            sim.x += 5.0
            sim.alt -= 300.0 / 360
            sim.fix(5.0)
        }
        sim.stand(120)
        val s = sim.stats().summary
        assertEquals(1, s.runs)
        near(300.0, s.vertM.toDouble(), 12.0, "vertical without the ride down")
    }

    @Test
    fun emptyAndTinyTracks() {
        assertEquals(0, SkiStats.analyze("t", 0L, TrackBuffer()).summary.runs)
        val b = TrackBuffer()
        b.add(1000L, 45.0, 6.0, null, null, null)
        b.add(2000L, 45.0, 6.0, null, null, null)
        val d = SkiStats.analyze("t", 0L, b)
        assertEquals(2, d.summary.fixes)
        assertTrue(!d.summary.active)
        // no altitude at all: nothing to segment, nothing crashes
        val c = TrackBuffer()
        for (i in 0 until 500) c.add(1000L * (i + 1), 45.0 + i * 1e-4, 6.0, null, 5.0, 11.0)
        val e = SkiStats.analyze("t", 0L, c)
        assertEquals(0, e.summary.runs)
        assertTrue(e.summary.maxAlt.isNaN())
    }

    @Test
    fun summaryRoundTripAndRecords() {
        val a = Sim(12).also { s -> repeat(2) { s.lap() }; s.stand(60) }.stats().summary
        val b = Sim(13).also { s -> repeat(4) { s.lap(gain = 200.0, speed = 10.0) }; s.stand(60) }.stats().summary.copy(dayStartMs = 86_400_000L)
        val back = DaySummary.decode(a.encode())
        assertNotNull(back)
        assertEquals(a.runs, back!!.runs)
        assertEquals(a.topMs, back.topMs, 1e-3f)
        assertEquals(a.vertM, back.vertM, 0.01f)
        assertEquals(a.lastRunMs, back.lastRunMs)
        assertNull(DaySummary.decode("garbage"))
        assertNull(DaySummary.decode(""))
        val all = SkiStats.allTime(listOf(a, b, DaySummary.decode(a.encode())!!.copy(runs = 0, lifts = 0)))
        assertEquals(2, all.days)
        assertEquals(6, all.runs)
        assertEquals(a.dayStartMs, all.top!!.dayStartMs) // the faster day
        assertEquals(b.dayStartMs, all.mostRuns!!.dayStartMs)
        assertEquals(b.dayStartMs, all.mostVert!!.dayStartMs) // 800 m against 600 m
    }

    @Test
    fun liveSpeedIsTheMedianOfTheLastSeconds() {
        val t = longArrayOf(10_000, 9_000, 8_000, 7_000, 1_000)
        val v = floatArrayOf(12f, 40f, 11f, 13f, 0f)
        assertEquals(13f, SkiStats.liveSpeed(t, v), 0f)
        assertTrue(SkiStats.liveSpeed(LongArray(0), FloatArray(0)).isNaN())
        assertEquals(45f, SkiStats.degrees(1f), 1e-3f)
        assertEquals(36f, SkiStats.kmh(10f), 1e-4f)
    }
}
