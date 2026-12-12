package app.skiin.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The ambient skiers ([AmbientWorld], [AmbientTrace]) as pure arithmetic: they stay inside the width
 * of their piste, never jump while they are visible, their tour closes exactly, a ride on a lift sits
 * on a carrier, and the same clock always gives the same picture.
 */
class AmbientSimTest {

    /** An S-shaped piste of [len] metres down a 20 % slope starting at (x0, y0, z0); the half width varies. */
    private fun piste(x0: Float, y0: Float, z0: Float, len: Float, grade: Int, halfBase: Float = 16f): AmbLine {
        val n = (len / 15f).toInt() + 2
        val xyz = FloatArray(n * 3)
        val half = FloatArray(n)
        for (i in 0 until n) {
            val s = len * i / (n - 1)
            xyz[i * 3] = x0 + 60f * sin(s / 160f)
            xyz[i * 3 + 1] = y0 - s
            xyz[i * 3 + 2] = z0 - 0.2f * s
            half[i] = halfBase + 6f * cos(s / 90f)
        }
        return AmbLine(xyz, n, half, 0f, grade)
    }

    private fun lift(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, type: Int, gap: Float): AmbLine {
        val n = 12
        val xyz = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = i / (n - 1f)
            xyz[i * 3] = ax + (bx - ax) * t
            xyz[i * 3 + 1] = ay + (by - ay) * t
            xyz[i * 3 + 2] = az + (bz - az) * t + 9f
        }
        return AmbLine(xyz, n, null, 0f, type, gap)
    }

    /** Two pistes from one summit to one valley station, a chairlift and a gondola back up, and a lonely piste without a lift. */
    private fun mountain(): AmbSource {
        val a = piste(0f, 0f, 2000f, 1200f, AmbientWorld.GRADE_BLUE)
        val b = piste(40f, 20f, 2004f, 1300f, AmbientWorld.GRADE_RED, 12f)
        val steep = piste(900f, 0f, 2100f, 700f, AmbientWorld.GRADE_BLACK, 9f)
        val ax = a.xyz[(a.n - 1) * 3]
        val ay = a.xyz[(a.n - 1) * 3 + 1]
        val az = a.xyz[(a.n - 1) * 3 + 2]
        val chair = lift(ax + 30f, ay - 20f, az, 20f, 60f, 2006f, AmbientWorld.LIFT_CHAIR, 2.4f)
        val gondola = lift(ax - 60f, ay - 30f, az, -40f, 50f, 2003f, AmbientWorld.LIFT_GONDOLA, 3f)
        return AmbSource(listOf(a, b, steep), listOf(chair, gondola))
    }

    private fun world(): AmbientWorld = AmbientWorld.build(listOf(mountain()))

    private fun distanceToPath(p: AmbPath, x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (k in 0 until p.n - 1) {
            val ax = p.x[k]; val ay = p.y[k]
            val dx = p.x[k + 1] - ax; val dy = p.y[k + 1] - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 1e-9f) (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f) else 0f
            best = min(best, hypot(ax + dx * t - x, ay + dy * t - y))
        }
        return best
    }

    @Test
    fun everyPisteGetsSkiersInProportionToItsLength() {
        val w = world()
        assertEquals(2, w.liftCount)
        // 3.2 km of piste at one skier per SPACING_M metres, and nobody is forgotten
        val expected = 3200f / AmbientWorld.SPACING_M
        assertTrue("skiers: ${w.skierCount}, expected about $expected", w.skierCount >= expected * 0.8f && w.skierCount <= expected * 1.25f)
        val onPath = IntArray(w.paths.size)
        val st = AmbState()
        for (i in 0 until w.skierCount) {
            var t = 0.0
            while (t < w.period(i)) {
                w.skier(i, t, st)
                if (st.legType == AmbientWorld.LEG_RUN) onPath[st.path]++
                t += 7.0
            }
        }
        for (p in 0 until 3) assertTrue("nobody ever skis piste $p", onPath[p] > 0)
    }

    @Test
    fun aSkierStaysInsideTheWidthOfThePiste() {
        val w = world()
        val st = AmbState()
        var checked = 0
        var widest = 0f
        for (i in 0 until w.skierCount) {
            var t = 0.0
            while (t < w.period(i)) {
                w.skier(i, t, st)
                if (st.legType == AmbientWorld.LEG_RUN) {
                    val p = w.paths[st.path]
                    val half = p.halfAt(st.s)
                    assertTrue("offset ${st.offset} at half width $half", abs(st.offset) <= (half - AmbientWorld.EDGE_MARGIN_M).coerceAtLeast(0f) + 1e-3f)
                    // and really so on the ground (the offset is measured along a blended normal)
                    val d = distanceToPath(p, st.x, st.y)
                    assertTrue("skier $i is $d m from the centre line where the piste is $half m to each side", d <= half + 0.05f)
                    if (abs(st.offset) > widest) widest = abs(st.offset)
                    checked++
                }
                t += 0.37
            }
        }
        assertTrue(checked > 5000)
        // they do use the piste: real S-turns, not a walk down the centre line
        assertTrue("widest carve only $widest m", widest > 5f)
    }

    @Test
    fun positionsAreContinuousAndTheTourCloses() {
        val w = world()
        val a = AmbState()
        val b = AmbState()
        val dt = 0.05
        var seamless = 0
        for (i in 0 until w.skierCount) {
            val period = w.period(i).toDouble()
            assertTrue("period $period is not a whole number of grid steps", abs(period / AmbientWorld.TOUR_GRID_S - Math.round(period / AmbientWorld.TOUR_GRID_S)) < 1e-4)
            if (w.seamless(i)) seamless++
            // one and a bit rounds, so that the wrap from the end of the tour to its start is covered
            var t = 1000.0
            w.skier(i, t, a)
            val end = t + period * 1.1
            while (t < end) {
                t += dt
                w.skier(i, t, b)
                val jump = hypot(b.x - a.x, b.y - a.y)
                // 16 m/s down the piste plus the sideways slide of a carve
                if (jump > 22.0 * dt) {
                    assertTrue(
                        "skier $i jumped $jump m in ${dt}s while visible (alpha ${a.alpha} -> ${b.alpha}, leg ${a.legType} -> ${b.legType})",
                        a.alpha < 0.05f || b.alpha < 0.05f,
                    )
                }
                if (w.seamless(i)) assertEquals("a tour that closes never fades", 1f, b.alpha, 0f)
                a.x = b.x; a.y = b.y; a.alpha = b.alpha; a.legType = b.legType
            }
            // the same place one whole tour later
            for (k in 0 until 20) {
                val tt = 333.0 + k * period / 20.0
                w.skier(i, tt, a)
                w.skier(i, tt + period, b)
                assertEquals(a.x, b.x, 0.02f)
                assertEquals(a.y, b.y, 0.02f)
                assertEquals(a.alpha, b.alpha, 0.01f)
            }
        }
        assertTrue("no tour comes back to its first piste by lift", seamless > 0)
    }

    @Test
    fun theSameClockGivesTheSamePicture() {
        val w1 = world()
        val w2 = world()
        assertEquals(w1.skierCount, w2.skierCount)
        val a = AmbState()
        val b = AmbState()
        for (i in 0 until w1.skierCount) {
            for (t in doubleArrayOf(0.0, 12.5, 777.25, 86_400.0, 1.0e6 + 0.125)) {
                w1.skier(i, t, a)
                w2.skier(i, t, b)
                assertEquals(a.x, b.x, 0f)
                assertEquals(a.y, b.y, 0f)
                assertEquals(a.heading, b.heading, 0f)
                assertEquals(a.lean, b.lean, 0f)
                assertEquals(a.alpha, b.alpha, 0f)
                // asking again (in any order) changes nothing: there is no hidden state
                w1.skier((i + 3) % w1.skierCount, t + 5.0, b)
                w1.skier(i, t, b)
                assertEquals(a.x, b.x, 0f)
                assertEquals(a.y, b.y, 0f)
            }
        }
    }

    @Test
    fun aRideOnTheLiftSitsOnACarrier() {
        val w = world()
        val st = AmbState()
        val c = AmbState()
        var rides = 0
        var cabins = 0
        for (i in 0 until w.skierCount) {
            var t = 50.0
            val end = t + w.period(i)
            while (t < end) {
                w.skier(i, t, st)
                // (not in the very first or last metre of the ride: there the carrier is just turning
                // round the station, and "the nearest one going up" is a matter of a millimetre)
                if (st.legType == AmbientWorld.LEG_LIFT && st.s > 1f && st.s < w.paths[st.path].length - 1f) {
                    var li = -1
                    for (q in 0 until w.liftCount) if (w.lifts[q] == st.path) li = q
                    assertTrue(li >= 0)
                    var best = Float.MAX_VALUE
                    for (k in 0 until w.liftCarriers[li]) {
                        w.carrier(li, k, t, c)
                        if (c.s > 0f) best = min(best, hypot(c.x - st.x, c.y - st.y))
                    }
                    assertTrue("skier $i rides ${best} m from the nearest uphill carrier (t=$t s=${st.s} of ${w.paths[st.path].length}, lift $li, period ${w.period(i)}, speed ${w.liftSpeed[li]}, carriers ${w.liftCarriers[li]})", best < 0.35f)
                    val gondola = w.paths[st.path].grade == AmbientWorld.LIFT_GONDOLA
                    assertEquals("inside a cabin he is not drawn, on a chair he is", gondola, st.hidden)
                    if (gondola) cabins++
                    rides++
                }
                t += 1.3
            }
        }
        assertTrue("nobody rides a lift", rides > 50)
        assertTrue("nobody takes the gondola", cabins > 0)
    }

    @Test
    fun carriersAreEvenlySpacedAndGoRoundTheLoop() {
        val w = world()
        val a = AmbState()
        val b = AmbState()
        for (li in 0 until w.liftCount) {
            val p = w.paths[w.lifts[li]]
            val n = w.liftCarriers[li]
            val spacing = 2f * p.length / n
            // one period later every carrier is where its neighbour was
            val period = AmbientWorld.carrierPeriod(p.grade).toDouble()
            assertEquals(spacing / period.toFloat(), w.liftSpeed[li], 1e-3f)
            var up = 0
            for (k in 0 until n) {
                w.carrier(li, k, 100.0, a)
                w.carrier(li, (k + 1) % n, 100.0 - period, b)
                assertEquals(a.x, b.x, 0.05f)
                assertEquals(a.y, b.y, 0.05f)
                if (a.s > 0f) up++
            }
            assertTrue("carriers going up: $up of $n", abs(up - n / 2) <= 1)
        }
    }

    @Test
    fun aPisteWithoutALiftFadesOutAtTheBottomAndInAtTheTop() {
        // one piste, nothing else: ski down, fade, appear at the top again
        val p = piste(0f, 0f, 1500f, 800f, AmbientWorld.GRADE_RED)
        val w = AmbientWorld.build(listOf(AmbSource(listOf(p), emptyList())))
        assertTrue(w.skierCount >= 2)
        val st = AmbState()
        for (i in 0 until w.skierCount) {
            var sawTop = false
            var sawBottom = false
            var sawGone = false
            var t = 0.0
            while (t < w.period(i) * 1.02) {
                w.skier(i, t, st)
                if (st.alpha <= 0.01f) sawGone = true
                if (st.alpha >= 0.99f && st.legType == AmbientWorld.LEG_RUN) {
                    if (st.s < 60f) sawTop = true
                    if (st.s > 700f) sawBottom = true
                }
                t += 0.25
            }
            assertTrue(sawTop && sawBottom && sawGone)
        }
    }

    @Test
    fun aBigResortIsCappedAndASmallOneKeepsItsMinimum() {
        val many = ArrayList<AmbLine>()
        for (k in 0 until 300) many.add(piste(k * 300f, (k % 7) * 500f, 2500f, 1500f, k % 3))
        val big = AmbientWorld.build(listOf(AmbSource(many, emptyList())))
        assertTrue("capped: ${big.skierCount}", big.skierCount <= AmbientWorld.MAX_SKIERS * 5 / 4)
        assertTrue("but full: ${big.skierCount}", big.skierCount >= AmbientWorld.MAX_SKIERS * 3 / 4)
        val small = AmbientWorld.build(listOf(AmbSource(listOf(piste(0f, 0f, 1000f, 260f, 0)), emptyList())))
        // (260 m: its share by length, rounded up or down, and never nobody)
        val share = (260f / AmbientWorld.SPACING_M).toInt()
        assertTrue("a short piste alone: ${small.skierCount}", small.skierCount >= maxOf(1, share) && small.skierCount <= share + 1)
    }

    // ------------------------------------------------------------------ the tracer of the recorded pistes

    /** A straight run, [width] metres wide, down a plane that falls to the south. */
    private class Band(val width: Float, val centreX: Float) : PisteField {
        override val x0 = 0f
        override val y0 = 0f
        override val cell = 5f
        override val w = 80
        override val h = 200
        private fun x(ix: Int) = (ix + 0.5f) * cell
        private fun y(iy: Int) = (iy + 0.5f) * cell
        override fun run(ix: Int, iy: Int): Boolean = abs(x(ix) - centreX) <= width / 2f && y(iy) in 100f..900f
        override fun centre(ix: Int, iy: Int): Float = abs(x(ix) - centreX)
        override fun grade(ix: Int, iy: Int): Int = AmbientWorld.GRADE_RED
    }

    @Test
    fun theTracerFindsTheLineOfARecordedRun() {
        val f = Band(40f, 200f)
        val lines = AmbientTrace.trace(f) { _, y -> 1000f + 0.22f * y }
        assertEquals("one run, one line", 1, lines.size)
        val l = lines[0]
        assertEquals(AmbientWorld.GRADE_RED, l.grade)
        // from the top (north, high) to the bottom
        assertTrue("from y=${l.xyz[1]} to y=${l.xyz[(l.n - 1) * 3 + 1]} n=${l.n}", l.xyz[1] > 850f && l.xyz[(l.n - 1) * 3 + 1] < 150f)
        assertTrue(l.xyz[2] > l.xyz[(l.n - 1) * 3 + 2] + 100f)
        var worst = 0f
        var len = 0f
        for (i in 0 until l.n) {
            worst = maxOf(worst, abs(l.xyz[i * 3] - 200f))
            if (i > 0) len += sqrt((l.xyz[i * 3] - l.xyz[i * 3 - 3]).let { it * it } + (l.xyz[i * 3 + 1] - l.xyz[i * 3 - 2]).let { it * it })
            // the half width is what is really there to each side, never more (the first and last
            // points sit at the ends of the run, where "to the side" soon leaves it)
            if (i in 8 until l.n - 8) assertTrue("half width ${l.half!![i]} at point $i of ${l.n}", l.half!![i] in 12f..21f)
        }
        assertTrue("the line wanders $worst m off the middle of the run", worst < 6f)
        assertTrue("length $len", len in 700f..830f)
        // and a world built from it puts skiers on it who stay inside the run
        val w = AmbientWorld.build(listOf(AmbSource(lines, emptyList())))
        assertTrue(w.skierCount >= 2)
        val st = AmbState()
        for (i in 0 until w.skierCount) {
            var t = 0.0
            while (t < w.period(i)) {
                w.skier(i, t, st)
                if (st.legType == AmbientWorld.LEG_RUN) assertTrue("x = ${st.x}", abs(st.x - 200f) <= 20.5f)
                t += 0.5
            }
        }
    }

    @Test
    fun theTracerDoesNotCircleForeverOnALoop() {
        // a ring-shaped run on nearly flat ground: the walk must stop by itself
        val f = object : PisteField {
            override val x0 = 0f
            override val y0 = 0f
            override val cell = 5f
            override val w = 120
            override val h = 120
            private fun r(ix: Int, iy: Int) = hypot((ix + 0.5f) * cell - 300f, (iy + 0.5f) * cell - 300f)
            override fun run(ix: Int, iy: Int): Boolean = abs(r(ix, iy) - 200f) <= 15f
            override fun centre(ix: Int, iy: Int): Float = abs(r(ix, iy) - 200f)
            override fun grade(ix: Int, iy: Int): Int = 0
        }
        val lines = AmbientTrace.trace(f) { _, y -> 500f + 0.1f * y }
        var total = 0f
        for (l in lines) {
            for (i in 1 until l.n) total += hypot(l.xyz[i * 3] - l.xyz[i * 3 - 3], l.xyz[i * 3 + 1] - l.xyz[i * 3 - 2])
        }
        // the ring is 1257 m round: the lines together cover it at most once (and a bit)
        assertTrue("traced $total m on a ring of 1257 m", total < 1500f)
    }
}
