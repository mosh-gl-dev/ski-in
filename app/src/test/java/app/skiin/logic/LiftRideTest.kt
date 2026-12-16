package app.skiin.logic

import app.skiin.resorts.ResortDetail
import app.skiin.resorts.ResortLine
import app.skiin.resorts.ResortPack
import app.skiin.resorts.Resorts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** Rides and runs on the real lifts and pistes of Ischgl, recorded by a made-up phone with an imperfect GPS. */
class LiftRideTest {

    private val detail: ResortDetail? by lazy {
        listOf(File("src/main/assets/${Resorts.ASSET_EUROPE}"), File("app/src/main/assets/${Resorts.ASSET_EUROPE}")).firstOrNull { it.isFile }?.let { f ->
            ResortPack { offset, length ->
                RandomAccessFile(f, "r").use { raf ->
                    val b = ByteArray(minOf(length.toLong(), raf.length() - offset).coerceAtLeast(0L).toInt())
                    raf.seek(offset)
                    raf.readFully(b)
                    b
                }
            }.load("7c2f2690d339d9df6f820e7c6e596a9b0ba3dce5")
        }
    }

    private class Lift(val track: LiftTrack, val line: ResortLine, val name: String)

    private fun lifts(d: ResortDetail): List<Lift> {
        val out = ArrayList<Lift>()
        for (l in d.lifts) for (q in l.lines) {
            if (q.closed || q.size < 2 || q.lengthM() < 250.0) continue
            val dz = q.ele.last() - q.ele.first()
            val rise = if (dz.isNaN() || kotlin.math.abs(dz) < 0.03 * q.lengthM()) 0 else if (dz > 0) 1 else -1
            out.add(Lift(LiftTrack(out.size, q.lat, q.lon, rise, l.isCabin), q, l.ref + " " + l.name))
        }
        return out
    }

    /** A phone whose error wanders slowly, as that of a real receiver does, with a little jitter on top. */
    private class Phone(val tracker: LiftRideTracker, seed: Long, val sigma: Double = 4.0) {
        val rnd = Random(seed)
        var t = 1_800_000_000_000L
        private var ex = 0.0
        private var ey = 0.0
        var lat = 0.0
        var lon = 0.0

        fun at(la: Double, lo: Double, side: Double = 0.0, hx: Double = 0.0, hy: Double = 0.0, dtMs: Long = 1000L) {
            val k = 0.97
            val w = sigma * Math.sqrt(1 - k * k)
            ex = ex * k + rnd.nextGaussian() * w; ey = ey * k + rnd.nextGaussian() * w
            lat = la; lon = lo
            val x = ex + rnd.nextGaussian() * 0.6 - hy * side; val y = ey + rnd.nextGaussian() * 0.6 + hx * side
            tracker.add(t, la + y / M, lo + x / (M * cos(Math.toRadians(la))), sigma * 1.4 + rnd.nextDouble() * 2)
            t += dtMs
        }

        fun stand(seconds: Int) = repeat(seconds) { at(lat, lon) }

        /** Along a line at [speed] (by the second and the metre); [each] is told the share that is behind. */
        fun along(q: ResortLine, forward: Boolean, from: Double = 0.0, to: Double = 1.0, speed: (Int) -> Double, side: (Int, Double) -> Double = { _, _ -> 0.0 }, each: (Double) -> Unit = {}) {
            val len = q.lengthM()
            var s = from * len
            var i = 0
            while (s < to * len) {
                val w = if (forward) s else len - s
                var a = 0
                var c = 0.0
                while (a < q.size - 2) {
                    val d = ResortLine.dist(q.lat[a], q.lon[a], q.lat[a + 1], q.lon[a + 1])
                    if (c + d >= w) break
                    c += d; a++
                }
                val d = ResortLine.dist(q.lat[a], q.lon[a], q.lat[a + 1], q.lon[a + 1]).coerceAtLeast(1e-6)
                val u = ((w - c) / d).coerceIn(0.0, 1.0)
                val la = q.lat[a] + (q.lat[a + 1] - q.lat[a]) * u; val lo = q.lon[a] + (q.lon[a + 1] - q.lon[a]) * u
                val hx = (q.lon[a + 1] - q.lon[a]) * M * cos(Math.toRadians(la)) / d; val hy = (q.lat[a + 1] - q.lat[a]) * M / d
                at(la, lo, side(i, s), hx, hy)
                each(s / len)
                s += speed(i++)
            }
        }
    }

    /** The ends of two lines that lie on each other for their whole length cannot be told apart. */
    private fun sameCable(a: ResortLine, b: ResortLine): Boolean {
        fun far(p: ResortLine, i: Int, q: ResortLine): Double {
            var best = 1e9
            for (k in 0 until q.size - 1) for (u in 0..20) {
                val f = u / 20.0
                best = minOf(best, ResortLine.dist(p.lat[i], p.lon[i], q.lat[k] + (q.lat[k + 1] - q.lat[k]) * f, q.lon[k] + (q.lon[k + 1] - q.lon[k]) * f))
            }
            return best
        }
        return (far(a, 0, b) < 45 && far(a, a.size - 1, b) < 45) || (far(b, 0, a) < 45 && far(b, b.size - 1, a) < 45)
    }

    @Test
    fun everyLiftOfIschglIsRecognisedOnTheWayUp() {
        assumeTrue(detail != null)
        val all = lifts(detail!!)
        assertTrue("lifts: ${all.size}", all.size > 30)
        val wrong = ArrayList<String>()
        var latest = 0.0
        for ((i, l) in all.withIndex()) for (sigma in doubleArrayOf(3.0, 7.0)) {
            if (l.track.rise == 0) continue
            val tr = LiftRideTracker(all.map { it.track })
            val p = Phone(tr, 100L + i, sigma)
            val up = l.track.rise > 0
            val a = if (up) 0 else l.line.size - 1
            p.lat = l.line.lat[a]; p.lon = l.line.lon[a]
            p.stand(60)
            assertNull("${l.name}: standing in the queue is not a ride", tr.ride)
            val len = l.line.lengthM()
            var known = 0; var good = 0; var seen = 0; var firstM = -1.0; var worst = 0.0
            val v = if (len < 700) 2.6 else 5.5
            p.along(l.line, up, speed = { v }) { share ->
                val r = tr.ride
                if (share * len > 60 * v && share * len < len - 40) {
                    seen++
                    if (r != null) {
                        known++
                        val o = all[r.lift.key]
                        if (o === l || sameCable(o.line, l.line)) good++
                        if (o === l) worst = maxOf(worst, Math.abs((if (up) r.share else 1 - r.share) - share) * len)
                    }
                }
                if (r != null && firstM < 0) firstM = share * len / v
            }
            latest = maxOf(latest, firstM)
            if (seen > 0 && (known < seen * 0.95 || good < known * 0.9 || worst > 45)) wrong.add("${l.name} sigma $sigma len ${len.toInt()}: known $known good $good of $seen, off by ${worst.toInt()} m")
            p.stand(40)
            if (tr.ride != null) wrong.add("${l.name} sigma $sigma: still riding in the station")
        }
        println("slowest recognition ${latest.toInt()} s")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun theGondolaDownToTheVillageIsRecognised() {
        assumeTrue(detail != null)
        val all = lifts(detail!!)
        var tried = 0
        for ((i, l) in all.withIndex()) {
            if (!l.track.cabins || l.track.rise == 0 || l.line.lengthM() < 1200) continue
            tried++
            val tr = LiftRideTracker(all.map { it.track })
            val p = Phone(tr, 300L + i)
            var seen = 0; var good = 0
            p.along(l.line, l.track.rise < 0, speed = { 5.5 }) { share ->
                if (share in 0.4..0.97) {
                    seen++
                    val r = tr.ride
                    if (r != null && (all[r.lift.key] === l || sameCable(all[r.lift.key].line, l.line)) && r.way == -r.lift.rise) good++
                }
            }
            assertTrue("${l.name}: $good of $seen", good > seen * 0.9)
        }
        assertTrue("cabins: $tried", tried >= 4)
    }

    @Test
    fun skiingIsNeverALiftRide() {
        assumeTrue(detail != null)
        val all = lifts(detail!!)
        val wrong = ArrayList<String>()
        var runs = 0; var seconds = 0; var bad = 0
        for ((i, r) in detail!!.runs.withIndex()) for (q in r.lines) {
            if (q.closed || q.lengthM() < 300 || q.ele.first().isNaN() || q.ele.last().isNaN()) continue
            for (style in 0..2) {
                runs++
                val tr = LiftRideTracker(all.map { it.track })
                val p = Phone(tr, 1000L * style + i)
                val down = q.ele.first() >= q.ele.last()
                val v0 = doubleArrayOf(5.0, 9.0, 15.0)[style]; val w = doubleArrayOf(9.0, 5.0, 2.0)[style]
                var here = 0
                p.along(q, down, speed = { v0 * (1 + 0.3 * sin(it / 11.0) + 0.12 * sin(it / 2.7)) }, side = { k, _ -> w * sin(k * 0.8) }) {
                    seconds++
                    if (tr.ride != null) here++
                }
                if (here > 0) {
                    bad += here
                    wrong.add("${r.label} style $style: $here s on ${tr.ride?.let { all[it.lift.key].name }}")
                }
            }
        }
        println("$runs descents, $seconds s, $bad s wrong")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    private fun straight(len: Double): LiftTrack = LiftTrack(7, doubleArrayOf(47.0, 47.0), doubleArrayOf(10.0, 10.0 + len / (M * cos(Math.toRadians(47.0)))), 1, true)
    private fun lineOf(t: LiftTrack) = ResortLine(t.lon, t.lat, FloatArray(2), false)

    @Test
    fun aLiftThatStopsAndAHoleInTheFixesKeepTheRide() {
        val t = straight(2000.0)
        val tr = LiftRideTracker(listOf(t))
        val p = Phone(tr, 5)
        p.along(lineOf(t), true, 0.0, 0.3, { 5.0 })
        val a = tr.ride
        assertNotNull(a)
        assertEquals(0.3, a!!.share.toDouble(), 0.02)
        assertEquals(5.0, a.speedMs.toDouble(), 0.8)
        p.stand(180)
        assertNotNull("the lift stands", tr.ride)
        assertTrue(tr.ride!!.speedMs < 0.6f)
        assertEquals(0.3, tr.ride!!.share.toDouble(), 0.02)
        p.along(lineOf(t), true, 0.3, 0.4, { 5.0 })
        p.t += 60_000L                                     // a minute without a fix: 300 m
        p.along(lineOf(t), true, 0.55, 0.6, { 5.0 })
        assertNotNull(tr.ride)
        assertEquals(0.6, tr.ride!!.share.toDouble(), 0.02)
        assertEquals("one and the same ride", a.sinceMs, tr.ride!!.sinceMs)
    }

    @Test
    fun withoutGoodFixesTheRideLastsAsLongAsTheWayAndNoLonger() {
        val t = straight(2000.0)
        val tr = LiftRideTracker(listOf(t))
        val p = Phone(tr, 9)
        p.along(lineOf(t), true, 0.0, 0.5, { 5.0 })
        val at = tr.ride!!.timeMs
        // in the restaurant at the top: only fixes that are a hundred metres off
        for (i in 1..600) tr.add(at + i * 1000L, 47.0, t.lon[1], 120.0)
        assertTrue(tr.ride!!.stillOn(at + 150_000L))
        assertTrue(!tr.ride!!.stillOn(at + 400_000L))
    }

    @Test
    fun whoSkisAwayIsNoLongerOnTheLift() {
        val t = straight(2000.0)
        val tr = LiftRideTracker(listOf(t))
        val p = Phone(tr, 6)
        p.along(lineOf(t), true, 0.0, 0.5, { 5.0 })
        assertNotNull(tr.ride)
        val la = p.lat; val lo = p.lon
        for (i in 1..20) p.at(la - i * 8.0 / M, lo)
        assertNull(tr.ride)
        // and down the piste right under the cable
        val tr2 = LiftRideTracker(listOf(t))
        val q = Phone(tr2, 7)
        q.along(lineOf(t), true, 0.0, 0.5, { 5.0 })
        q.along(lineOf(t), false, 0.5, 0.9, { 9.0 * (1 + 0.3 * sin(it / 9.0)) }, { k, _ -> 7 * sin(k * 0.7) })
        assertNull(tr2.ride)
    }

    @Test
    fun crossingUnderACableOrStandingThereIsNothing() {
        val t = straight(2000.0)
        val tr = LiftRideTracker(listOf(t))
        val p = Phone(tr, 8)
        val mid = (t.lon[0] + t.lon[1]) / 2
        for (i in -40..40) p.at(47.0 + i * 5.0 / M, mid + i * 2.0 / M)
        assertNull(tr.ride)
        p.lat = 47.0; p.lon = mid
        p.stand(400)
        assertNull(tr.ride)
        // walking up along it
        p.along(lineOf(t), true, 0.5, 0.6, { 0.8 })
        assertNull(tr.ride)
    }

    private companion object {
        const val M = 111_195.0
    }
}
