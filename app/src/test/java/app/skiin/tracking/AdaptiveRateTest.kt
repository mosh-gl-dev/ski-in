package app.skiin.tracking

import app.skiin.stats.SkiStats
import app.skiin.stats.TrackBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Moving or resting, what is recorded of it, and that a ski day loses nothing by it. */
class AdaptiveRateTest {

    private class Fix(val t: Long, val lat: Double, val lon: Double, val alt: Double, val speed: Double, val acc: Double)

    private val mLat = 1.0 / 111_132.0
    private val mLon = 1.0 / (111_320.0 * Math.cos(Math.toRadians(47.0)))

    /** What the service does with the fixes of a phone in a ski area: asks at the interval of the mode, records through the filter. */
    private class Recorder {
        val rate = AdaptiveRate()
        val filter = PointFilter<Fix>()
        val kept = ArrayList<Fix>()
        var asked = 0
        private var nextAt = 0L

        fun feed(f: Fix) {
            if (f.t < nextAt) return
            asked++
            rate.onFix(f.lat, f.lon, f.speed.toFloat(), f.acc.toFloat(), f.t)
            kept.addAll(filter.offer(f, rate.moving, f.t))
            nextAt = f.t + minOf(rate.mode.intervalMs, 60_000L) // (in a ski area)
        }

        fun motion(t: Long) {
            if (rate.onMotion(t) != null) nextAt = t
        }
    }

    private inner class Walk(var t: Long = 0L) {
        val out = ArrayList<Fix>()
        private val rnd = Random(5)
        private var x = 0.0
        private var alt = 1500.0

        private var y = 0.0

        /** Down the piste in turns, now faster, now slower. (A straight line at one speed is a ride in a gondola.) */
        fun ski(seconds: Int, speed: Double, climb: Double) {
            for (i in 0 until seconds) {
                y += 6.0 * Math.cos(t / 1000 * 0.6)
                go(1, speed * (1.0 + 0.35 * Math.sin(i * 0.13)), climb)
            }
        }

        fun go(seconds: Int, speed: Double, climb: Double, acc: Double = 5.0, noise: Double = 1.5) {
            for (i in 0 until seconds) {
                x += speed
                alt += climb
                out.add(Fix(t, 47.0 + (y + rnd.nextGaussian() * noise) * mLat, 10.0 + (x + rnd.nextGaussian() * noise) * mLon, alt + rnd.nextGaussian() * 2, speed, acc))
                t += 1000L
            }
        }
    }

    @Test
    fun aRestIsOnePointInTenMinutes() {
        val w = Walk()
        w.go(120, 8.0, -1.5)
        w.go(3 * 3600, 0.0, 0.0)
        val r = Recorder()
        w.out.forEach { r.feed(it) }
        assertEquals(TrackingMode.IDLE, r.rate.mode)
        // the two minutes of the run, the time it takes to see that he stands, and 18 in three hours
        assertTrue("kept ${r.kept.size}", r.kept.size in 120 + 44 + 16..120 + 48 + 20)
        for (i in r.kept.size - 10 until r.kept.size) assertTrue(r.kept[i].t - r.kept[i - 1].t in 570_000L..615_000L)
        assertTrue("asked ${r.asked}", r.asked < 120 + 300 + 60 + 165)
    }

    @Test
    fun indoorJitterIsARestToo() {
        val w = Walk()
        // a hut with walls of stone: the fixes wander about 25 m with a claimed accuracy of 70 m
        w.go(3600, 0.0, 0.0, acc = 70.0, noise = 18.0)
        val r = Recorder()
        w.out.forEach { r.feed(it) }
        assertTrue("kept ${r.kept.size}", r.kept.size < 120)
    }

    @Test
    fun aRunAfterAQueueIsWholeFromItsFirstMetres() {
        val w = Walk()
        w.go(100, 5.0, 0.0)
        w.go(180, 0.0, 0.0)
        val start = w.t
        w.go(60, 8.0, -2.0)
        val r = Recorder()
        w.out.forEach { r.feed(it) }
        val after = r.kept.filter { it.t >= start }
        assertTrue("first at ${after.first().t - start}", after.first().t - start <= 2000L)
        assertTrue(after.size >= 58)
        // ... and the end of the stop is there too
        assertTrue(r.kept.last { it.t < start }.t >= start - 2000L)
    }

    @Test
    fun theMotionSensorEndsALongRest() {
        val w = Walk()
        w.go(60, 5.0, 0.0)
        w.go(3600, 0.0, 0.0)
        val start = w.t
        w.go(120, 8.0, -2.0)
        val r = Recorder()
        for (f in w.out) {
            // (the sensor takes a few seconds to be sure)
            if (f.t == start + 5000L) r.motion(f.t)
            r.feed(f)
        }
        assertEquals(TrackingMode.FAST, r.rate.mode)
        assertTrue(r.kept.count { it.t >= start } >= 110)
    }

    @Test
    fun withoutTheSensorALongRestCostsAMinuteAtMost() {
        val w = Walk()
        w.go(3600, 0.0, 0.0)
        val start = w.t
        w.ski(200, 8.0, -2.0)
        val r = Recorder()
        w.out.forEach { r.feed(it) }
        assertTrue(r.kept.count { it.t >= start } >= 138)
    }

    @Test
    fun aFalseAlarmGoesBackToRestAndRecordsNothing() {
        val a = AdaptiveRate()
        val f = PointFilter<Long>()
        var t = 0L
        while (t <= 21 * 60_000L) { a.onFix(47.0, 10.0, 0f, 8f, t); f.offer(t, a.moving, t); t += 15_000L }
        assertEquals(TrackingMode.IDLE, a.mode)
        assertEquals(TrackingMode.SLOW, a.onMotion(t))
        assertNull(a.onMotion(t + 1))
        val from = t
        var kept = 0
        while (a.mode != TrackingMode.IDLE && t < from + 600_000L) { a.onFix(47.0, 10.0, 0f, 8f, t); kept += f.offer(t, a.moving, t).size; t += 15_000L }
        assertTrue("back after ${t - from}", t - from in AdaptiveRate.LOOK_MS..AdaptiveRate.LOOK_MS + 30_000L)
        assertFalse(a.moving)
        assertTrue(kept <= 1)
    }

    @Test
    fun theStatisticsOfADayStayTheSame() {
        val w = Walk()
        for (lap in 0 until 4) {
            w.go(400, 4.0, 1.0)          // up
            w.go(90, 0.0, 0.0)           // the view
            w.ski(60, 9.0, -2.5)
            w.go(70, 0.0, 0.0)           // waiting for the others in the middle of the run
            w.ski(100, 9.0, -2.5)
            w.go(if (lap == 1) 3000 else 240, 0.0, 0.0) // lunch, or the queue
        }
        val r = Recorder()
        var stoodSince = 0L
        for (f in w.out) {
            if (f.speed == 0.0) stoodSince = f.t
            if (f.t - stoodSince == 8000L) r.motion(f.t)
            r.feed(f)
        }
        val a = stats(w.out)
        val b = stats(r.kept)
        assertEquals(4, a.runs)
        assertEquals(a.runs, b.runs)
        assertEquals(a.lifts, b.lifts)
        assertEquals(a.vertM, b.vertM, a.vertM * 0.03f)
        assertEquals(a.distM, b.distM, a.distM * 0.03f)
        assertEquals(a.topMs, b.topMs, 0.3f)
        assertTrue("${r.kept.size} of ${w.out.size}", r.kept.size < w.out.size * 2 / 3)
    }

    private fun stats(fixes: List<Fix>) = TrackBuffer().let { b ->
        fixes.forEach { b.add(it.t + 1_700_000_000_000L, it.lat, it.lon, it.alt, it.acc, it.speed) }
        SkiStats.analyze("d", 1_700_000_000_000L, b).summary
    }
}
