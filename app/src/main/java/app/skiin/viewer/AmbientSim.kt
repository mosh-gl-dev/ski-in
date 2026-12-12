package app.skiin.viewer

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The anonymous skiers that keep the mountain alive, as pure arithmetic (no Android, no GL; tested on
 * the JVM in AmbientSimTest).
 *
 * Input: polylines of pistes (top to bottom, with a half width) and of lifts (base to top) from every
 * layer of the map - recorded, official, hand-drawn ([AmbSource]). [AmbientWorld.build] links them into
 * a network (a piste bottom near a lift base, a lift top near a piste, a piste that runs into another
 * one or forks off it) and gives every skier a fixed TOUR through it: run, glide to the lift, wait for
 * a chair, ride up, glide to the next run ... A tour that comes back to its first run closes without a
 * seam; any other ends with the skier fading out, and he fades in again at the top of his first run.
 *
 * Nothing is integrated over time: where a skier is at clock time t is a closed formula of
 * (t + his phase) modulo the length of his tour, so the simulation cannot drift, costs a few hundred
 * nanoseconds per skier and frame, allocates nothing per frame, and two calls with the same clock give
 * the same picture. Lift carriers (chairs, cabins, T-bars) are just as stateless: carrier k of a lift
 * is at (speed * t + k * spacing) along the loop, and tours are timed so that a skier boards exactly
 * when a carrier passes the base.
 */
internal class AmbLine(
    /** x, y (frame metres) and true altitude per point; a piste from its top, a lift from its base. */
    val xyz: FloatArray,
    val n: Int,
    /** Piste: half width per point (null = [halfConst] everywhere). */
    val half: FloatArray?,
    val halfConst: Float,
    /** Piste: [AmbientWorld.GRADE_BLUE] .. ; lift: [AmbientWorld.LIFT_CHAIR] .. */
    val grade: Int,
    /** Lift: half the distance between the uphill and the downhill cable (0 = a single line). */
    val gap: Float = 0f,
)

/** Everything one layer of the map contributes. Immutable. */
internal class AmbSource(val pistes: List<AmbLine>, val lifts: List<AmbLine>) {
    /**
     * Changes when the lines change by a metre or more (the cables of the lifts: also in height), so
     * that a rebuild of the map that leaves them where they were does not rebuild the crowd.
     */
    val signature: Long

    init {
        var h = 1125899906842597L
        for (pass in 0 until 2) {
            for (l in if (pass == 0) pistes else lifts) {
                h = h * 31 + l.n + pass * 7 + l.grade * 131
                h = h * 31 + Math.round(l.halfConst + l.gap * 10f)
                for (i in 0 until l.n) {
                    h = h * 31 + Math.round(l.xyz[i * 3])
                    h = h * 31 + Math.round(l.xyz[i * 3 + 1])
                    if (pass == 1) h = h * 31 + Math.round(l.xyz[i * 3 + 2] * 0.5f)
                    val hw = l.half
                    if (hw != null) h = h * 31 + Math.round(hw[i])
                }
            }
        }
        signature = h
    }

    companion object {
        val EMPTY = AmbSource(emptyList(), emptyList())
    }
}

/** Where one skier (or carrier) is right now; filled by [AmbientWorld.skier] / [AmbientWorld.carrier]. */
internal class AmbState {
    var x = 0f
    var y = 0f
    /** Altitude hint from the path (the renderer puts feet on the drawn snow); for [aerial] the cable. */
    var z = 0f
    /** Compass heading of travel, degrees (0 = north, clockwise). */
    var heading = 0f
    /** Lean into the turn, radians, positive = to the skier's right. */
    var lean = 0f
    /** 0 = not there (between two rounds), 1 = fully there. */
    var alpha = 0f
    /** Hanging from a cable ([z] is the cable) instead of standing on the snow. */
    var aerial = false
    /** Riding inside a cabin: not drawn. */
    var hidden = false
    var speed = 0f
    /** Index into [AmbientWorld.paths] (-1 between paths), arc along it and signed offset from its centre line. */
    var path = -1
    var s = 0f
    var offset = 0f
    var legType = 0
}

/** A piste or a lift, resampled to even steps (so that a position along it is one array lookup). */
internal class AmbPath(val lift: Boolean, val grade: Int, src: AmbLine, step: Float) {
    val n: Int
    val ds: Float
    val length: Float
    val x: FloatArray
    val y: FloatArray
    val z: FloatArray
    val half: FloatArray
    /** Unit normal to the left of the direction of travel. */
    val nx: FloatArray
    val ny: FloatArray
    /**
     * Compass heading of the line at every sample, degrees, UNWRAPPED along the path (it may leave
     * -180..180), so that a plain interpolation between two samples never goes the long way round.
     */
    val hd: FloatArray
    /** Pistes: seconds from the top at the nominal speed of every stretch. */
    val tn: FloatArray
    val gap = src.gap
    val cx: Float
    val cy: Float
    val radius: Float
    /** Stable identity (ends rounded to 16 m): the same piste keeps its skiers across rebuilds. */
    val key: Int

    init {
        val m = src.n
        val cum = FloatArray(m)
        for (i in 1 until m) {
            val dx = src.xyz[i * 3] - src.xyz[i * 3 - 3]
            val dy = src.xyz[i * 3 + 1] - src.xyz[i * 3 - 2]
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
        }
        length = max(0.001f, cum[m - 1])
        n = max(2, ceil(length / step).toInt() + 1)
        ds = length / (n - 1)
        x = FloatArray(n); y = FloatArray(n); z = FloatArray(n); half = FloatArray(n)
        var seg = 1
        for (k in 0 until n) {
            val target = min(length, k * ds)
            while (seg < m - 1 && cum[seg] < target) seg++
            val l = cum[seg] - cum[seg - 1]
            val t = if (l > 1e-4f) ((target - cum[seg - 1]) / l).coerceIn(0f, 1f) else 0f
            val a = (seg - 1) * 3
            val b = seg * 3
            x[k] = src.xyz[a] + (src.xyz[b] - src.xyz[a]) * t
            y[k] = src.xyz[a + 1] + (src.xyz[b + 1] - src.xyz[a + 1]) * t
            z[k] = src.xyz[a + 2] + (src.xyz[b + 2] - src.xyz[a + 2]) * t
            val h = src.half
            half[k] = if (h == null) src.halfConst else h[seg - 1] + (h[seg] - h[seg - 1]) * t
        }
        if (!lift && n > 4) {
            // round the corners of a drawn line (the ends stay where they are); the half width shrinks
            // by however far a point moved, so "inside the piste" still means inside the original one
            val ox = x.copyOf()
            val oy = y.copyOf()
            val tx = FloatArray(n)
            val ty = FloatArray(n)
            for (pass in 0 until 2) {
                for (k in 1 until n - 1) {
                    tx[k] = (x[k - 1] + 2f * x[k] + x[k + 1]) * 0.25f
                    ty[k] = (y[k - 1] + 2f * y[k] + y[k + 1]) * 0.25f
                }
                for (k in 1 until n - 1) { x[k] = tx[k]; y[k] = ty[k] }
            }
            for (k in 1 until n - 1) {
                val dx = x[k] - ox[k]
                val dy = y[k] - oy[k]
                half[k] = max(0f, half[k] - sqrt(dx * dx + dy * dy))
            }
        }
        nx = FloatArray(n); ny = FloatArray(n)
        var minX = x[0]; var maxX = x[0]; var minY = y[0]; var maxY = y[0]
        for (k in 0 until n) {
            val a = max(0, k - 1)
            val b = min(n - 1, k + 1)
            val dx = x[b] - x[a]
            val dy = y[b] - y[a]
            val l = max(1e-4f, sqrt(dx * dx + dy * dy))
            nx[k] = -dy / l
            ny[k] = dx / l
            if (x[k] < minX) minX = x[k] else if (x[k] > maxX) maxX = x[k]
            if (y[k] < minY) minY = y[k] else if (y[k] > maxY) maxY = y[k]
        }
        hd = FloatArray(n)
        for (k in 0 until n) {
            // tangent = the normal turned a quarter to the right: (ny, -nx)
            var h = Math.toDegrees(atan2(ny[k].toDouble(), -nx[k].toDouble())).toFloat()
            if (k > 0) {
                while (h - hd[k - 1] > 180f) h -= 360f
                while (h - hd[k - 1] < -180f) h += 360f
            }
            hd[k] = h
        }
        cx = (minX + maxX) / 2f
        cy = (minY + maxY) / 2f
        radius = 0.5f * sqrt((maxX - minX) * (maxX - minX) + (maxY - minY) * (maxY - minY))
        tn = FloatArray(n)
        if (!lift) {
            var prev = nominalSpeed(0)
            for (k in 1 until n) {
                val v = nominalSpeed(k)
                tn[k] = tn[k - 1] + ds / ((prev + v) * 0.5f)
                prev = v
            }
        }
        var h = if (lift) 17 else 31
        h = h * 31 + Math.round(x[0] / 16f)
        h = h * 31 + Math.round(y[0] / 16f)
        h = h * 31 + Math.round(x[n - 1] / 16f)
        h = h * 31 + Math.round(y[n - 1] / 16f)
        key = h
    }

    /**
     * How fast people ski a stretch (metres per second along the piste): slow on the flat, quickest
     * on a good red pitch, slower again where it gets steep and the turns get short.
     */
    fun nominalSpeed(k: Int): Float {
        val a = max(0, k - 3)
        val b = min(n - 1, k + 3)
        val slope = if (b > a) (z[a] - z[b]) / ((b - a) * ds) else 0f
        val v = when {
            slope <= 0.03f -> 4.5f
            slope <= 0.24f -> 4.5f + (slope - 0.03f) / 0.21f * 8.5f
            slope <= 0.42f -> 13f - (slope - 0.24f) / 0.18f * 4f
            else -> 9f
        }
        return when (grade) {
            AmbientWorld.GRADE_BLACK -> min(v, 10.5f)
            AmbientWorld.GRADE_BLUE -> min(v, 11.5f)
            else -> v
        }
    }

    fun speedAt(s: Float): Float = nominalSpeed((s / ds + 0.5f).toInt().coerceIn(0, n - 1))

    fun timeAt(s: Float): Float {
        val f = (s / ds).coerceIn(0f, (n - 1).toFloat())
        val k = min(f.toInt(), n - 2)
        return tn[k] + (tn[k + 1] - tn[k]) * (f - k)
    }

    /** Arc at which [timeAt] is [t] (binary search over the samples). */
    fun arcAtTime(t: Float): Float {
        if (t <= 0f) return 0f
        if (t >= tn[n - 1]) return length
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (tn[mid] <= t) lo = mid else hi = mid
        }
        val d = tn[hi] - tn[lo]
        return (lo + (if (d > 1e-6f) (t - tn[lo]) / d else 0f)) * ds
    }

    fun halfAt(s: Float): Float {
        val f = (s / ds).coerceIn(0f, (n - 1).toFloat())
        val k = min(f.toInt(), n - 2)
        return half[k] + (half[k + 1] - half[k]) * (f - k)
    }

    /** Centre line at arc [s] plus [offset] metres to the left; writes x, y, z and the heading of the line. */
    fun at(s: Float, offset: Float, out: AmbState) {
        val f = (s / ds).coerceIn(0f, (n - 1).toFloat())
        val k = min(f.toInt(), n - 2)
        val t = f - k
        val ax = nx[k] + (nx[k + 1] - nx[k]) * t
        val ay = ny[k] + (ny[k + 1] - ny[k]) * t
        out.x = x[k] + (x[k + 1] - x[k]) * t + ax * offset
        out.y = y[k] + (y[k + 1] - y[k]) * t + ay * offset
        out.z = z[k] + (z[k + 1] - z[k]) * t
        out.heading = hd[k] + (hd[k + 1] - hd[k]) * t
        out.s = s
        out.offset = offset
    }
}

internal class AmbientWorld private constructor(
    val paths: Array<AmbPath>,
    private val legType: ByteArray,
    private val legPath: IntArray,
    private val legA: FloatArray,
    private val legB: FloatArray,
    private val legC: FloatArray,
    private val legD: FloatArray,
    /** End of the leg, seconds from the start of the tour. */
    private val legEnd: FloatArray,
    private val skLeg0: IntArray,
    private val skLegN: IntArray,
    private val skPeriod: FloatArray,
    private val skPhase: FloatArray,
    private val skSpeed: FloatArray,
    private val skPhi1: FloatArray,
    private val skPhi2: FloatArray,
    private val skSeamless: BooleanArray,
    /** End of the last leg in which the skier is on the mountain (he fades out towards it). */
    private val skVisibleEnd: FloatArray,
    /** Look: index into [JACKETS] in the low byte, [PANTS] in the next, bit 16 = snowboard. */
    val skLook: IntArray,
    /** Paths that are lifts, their speed (m/s) and number of carriers. */
    val lifts: IntArray,
    val liftSpeed: FloatArray,
    val liftCarriers: IntArray,
    val pisteLengthM: Float,
) {
    val skierCount: Int get() = skLeg0.size

    /** Length of the tour of skier [i], seconds: he is at the same place again that much later. */
    fun period(i: Int): Float = skPeriod[i]

    /** The tour of skier [i] comes back to its first piste by lift (he never fades). */
    fun seamless(i: Int): Boolean = skSeamless[i]
    val liftCount: Int get() = lifts.size

    /** Where skier [i] is at clock [t] (seconds, any epoch). No allocation. */
    fun skier(i: Int, t: Double, out: AmbState) {
        val period = skPeriod[i]
        var tau = ((t + skPhase[i]) % period).toFloat()
        if (tau < 0f) tau += period
        val l0 = skLeg0[i]
        val lN = l0 + skLegN[i]
        var l = l0
        while (l < lN - 1 && legEnd[l] <= tau) l++
        val start = if (l == l0) 0f else legEnd[l - 1]
        val tl = tau - start
        val dur = max(1e-3f, legEnd[l] - start)
        out.aerial = false
        out.hidden = false
        out.lean = 0f
        out.path = -1
        out.offset = 0f
        out.legType = legType[l].toInt()
        when (legType[l].toInt()) {
            LEG_RUN -> {
                val p = paths[legPath[l]]
                val sA = legA[l]
                val sB = legB[l]
                val s = min(sB, p.arcAtTime(legC[l] + tl * skSpeed[i]))
                val lambda = legD[l]
                // the carve fades in after the start of the stretch and out before its end, so that the
                // skier leaves and enters every stretch on its centre line
                val e = min(s - sA, sB - s)
                var taper = (e / TAPER_M).coerceIn(0f, 1f)
                taper = taper * taper * (3f - 2f * taper)
                val amp = min(max(0f, p.halfAt(s) - EDGE_MARGIN_M) * WIDTH_USE, lambda / 5.2f) * taper
                val w = (2.0 * PI / lambda).toFloat()
                val ph = s * w + skPhi1[i]
                val ph2 = ph * 0.37f + skPhi2[i]
                val off = amp * (0.82f * sin(ph) + 0.18f * sin(ph2))
                p.at(s, off, out)
                out.path = legPath[l]
                // direction of travel = the line plus the sideways slide of the carve
                val slide = amp * w * (0.82f * cos(ph) + 0.18f * 0.37f * cos(ph2))
                out.heading -= fastAtan(slide) * 57.29578f
                val v = p.speedAt(s) * skSpeed[i]
                out.speed = v
                // pressed into the turn by its sideways acceleration (damped: these are holiday skiers)
                val acc = amp * 0.82f * w * w * v * v * sin(ph)
                out.lean = (fastAtan(acc / 9.81f) * 0.8f).coerceIn(-MAX_LEAN, MAX_LEAN)
            }
            LEG_GLIDE -> {
                val u = (tl / dur).coerceIn(0f, 1f)
                val dx = legC[l] - legA[l]
                val dy = legD[l] - legB[l]
                out.x = legA[l] + dx * u
                out.y = legB[l] + dy * u
                out.z = Float.NaN
                out.heading = Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())).toFloat()
                out.speed = sqrt(dx * dx + dy * dy) / dur
            }
            LEG_WAIT -> {
                out.x = legA[l]
                out.y = legB[l]
                out.z = Float.NaN
                out.heading = legC[l]
                out.speed = 0f
            }
            LEG_LIFT -> {
                val p = paths[legPath[l]]
                val s = min(p.length, tl * legC[l])
                // uphill carriers travel on the right of the line
                p.at(s, -p.gap, out)
                out.path = legPath[l]
                out.speed = legC[l]
                when (p.grade) {
                    LIFT_GONDOLA -> { out.aerial = true; out.hidden = true }
                    LIFT_CHAIR -> out.aerial = true
                    else -> out.z = Float.NaN
                }
            }
            else -> {
                out.x = legA[l]
                out.y = legB[l]
                out.z = Float.NaN
                out.heading = 0f
                out.speed = 0f
            }
        }
        out.alpha = when {
            legType[l].toInt() == LEG_GAP -> 0f
            skSeamless[i] -> 1f
            else -> min(1f, min(tau, skVisibleEnd[i] - tau) / FADE_S).coerceAtLeast(0f)
        }
    }

    /**
     * Carrier [k] of lift number [li] (index into [lifts]) at clock [t]: position on its cable
     * ([AmbState.z] = the cable), heading of travel, and in [AmbState.s] whether it is going up (>= 0)
     * or coming back down (< 0). [AmbState.offset] is a number that changes every time the carrier passes
     * the base (for "is somebody sitting on it").
     */
    fun carrier(li: Int, k: Int, t: Double, out: AmbState) {
        val p = paths[lifts[li]]
        val loop = 2.0 * p.length
        val count = liftCarriers[li]
        val pos = liftSpeed[li] * t + k * (loop / count)
        val round = floor(pos / loop)
        val u = (pos - round * loop).toFloat()
        if (u < p.length) {
            p.at(u, -p.gap, out)
            out.s = 1f
        } else {
            p.at(2f * p.length - u, p.gap, out)
            out.heading += 180f
            out.s = -1f
        }
        out.offset = (round.toLong() * 31L + k).toFloat()
        out.aerial = true
        out.alpha = 1f
        out.hidden = false
        out.lean = 0f
    }

    companion object {
        const val GRADE_BLUE = 0
        const val GRADE_RED = 1
        const val GRADE_BLACK = 2

        const val LIFT_CHAIR = 0
        const val LIFT_GONDOLA = 1
        const val LIFT_TBAR = 2
        const val LIFT_CARPET = 3

        const val LEG_RUN = 0
        const val LEG_GLIDE = 1
        const val LEG_WAIT = 2
        const val LEG_LIFT = 3
        const val LEG_GAP = 4

        /** Every carrier period is this or twice this; every tour is a whole number of [TOUR_GRID_S]. */
        const val CARRIER_PERIOD_S = 6f
        const val TOUR_GRID_S = 12f

        const val STEP_M = 6f
        const val FADE_S = 1.6f
        private const val TAPER_M = 22f
        /** Skiers keep this far from the edge of the piste ... */
        const val EDGE_MARGIN_M = 1.5f
        /** ... and use this share of what is left. */
        const val WIDTH_USE = 0.85f
        private const val MAX_LEAN = 0.66f
        private const val GLIDE_MPS = 4.5f

        private const val R_LIFT_M = 200f
        private const val R_TOP_M = 230f
        private const val R_JOIN_M = 48f
        private const val R_FORK_M = 40f
        private const val MAX_RUNS = 8

        /** One skier per this many metres of piste; raised when a big resort would exceed the cap. */
        const val SPACING_M = 60f
        const val MAX_SKIERS = 1200
        private const val MAX_LEGS_TOTAL = 60_000

        /**
         * Jackets and trousers of the crowd, rgb. A little washed out on purpose: next to the real
         * people (bright avatars with a name bubble) nobody takes these for a friend.
         */
        val JACKETS = floatArrayOf(
            0.80f, 0.36f, 0.33f,   // brick red
            0.30f, 0.50f, 0.74f,   // denim blue
            0.88f, 0.70f, 0.30f,   // ochre
            0.36f, 0.62f, 0.52f,   // sage
            0.62f, 0.44f, 0.70f,   // heather
            0.90f, 0.52f, 0.30f,   // burnt orange
            0.26f, 0.60f, 0.68f,   // teal
            0.84f, 0.86f, 0.90f,   // off white
            0.70f, 0.34f, 0.50f,   // raspberry
            0.44f, 0.48f, 0.56f,   // slate
        )
        val PANTS = floatArrayOf(
            0.24f, 0.27f, 0.34f,
            0.30f, 0.36f, 0.50f,
            0.44f, 0.38f, 0.34f,
            0.56f, 0.58f, 0.63f,
        )

        /** Inverse tangent to within a quarter of a degree, without the cost of the real one. */
        fun fastAtan(x: Float): Float {
            val a = if (x < 0f) -x else x
            val r = if (a <= 1f) a / (1f + 0.28f * a * a) else 1.5707964f - a / (a * a + 0.28f)
            return if (x < 0f) -r else r
        }

        private fun hash(a: Int, b: Int): Int {
            var h = a * 374761393 + b * 668265263
            h = (h xor (h ushr 13)) * 1274126177
            return h xor (h ushr 16)
        }

        /** A small deterministic generator (xorshift): one per skier, seeded from his piste and number. */
        private class Rnd(seed: Int) {
            private var s = if (seed == 0) 0x2545F491 else seed

            fun next(): Float {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                return (s ushr 8) / 16777216f
            }
        }

        private class Tour {
            var type = ByteArray(64)
            var path = IntArray(64)
            var a = FloatArray(64); var b = FloatArray(64); var c = FloatArray(64); var d = FloatArray(64)
            var end = FloatArray(64)
            var n = 0
            var time = 0f

            fun add(t: Int, p: Int, fa: Float, fb: Float, fc: Float, fd: Float, dur: Float) {
                if (n == type.size) return
                time += max(0.01f, dur)
                type[n] = t.toByte(); path[n] = p
                a[n] = fa; b[n] = fb; c[n] = fc; d[n] = fd
                end[n] = time
                n++
            }
        }

        /**
         * Builds the network and the tours. [sources] = the layers of the map; [seed] varies the crowd
         * (the same inputs and seed give the same world); [maxSkiers] caps the crowd.
         */
        fun build(sources: List<AmbSource>, seed: Int = 1, maxSkiers: Int = MAX_SKIERS, spacingM: Float = SPACING_M): AmbientWorld {
            val list = ArrayList<AmbPath>()
            for (src in sources) {
                for (p in src.pistes) if (usable(p)) list.add(AmbPath(false, p.grade.coerceIn(GRADE_BLUE, GRADE_BLACK), p, STEP_M))
            }
            val pisteCount = list.size
            for (src in sources) {
                for (l in src.lifts) if (usable(l)) list.add(AmbPath(true, l.grade.coerceIn(LIFT_CHAIR, LIFT_CARPET), l, 12f))
            }
            val paths = list.toTypedArray()
            val liftIdx = IntArray(paths.size - pisteCount) { pisteCount + it }
            val liftSpeed = FloatArray(liftIdx.size)
            val liftCarriers = IntArray(liftIdx.size)
            for (i in liftIdx.indices) {
                val p = paths[liftIdx[i]]
                val nominal = when (p.grade) {
                    LIFT_GONDOLA -> 5.5f
                    LIFT_TBAR -> 3.2f
                    LIFT_CARPET -> 1.3f
                    else -> 4.5f
                }
                val period = carrierPeriod(p.grade)
                // a whole number of carriers on the loop, exactly one period apart: the speed gives way
                val k = max(2, Math.round(2f * p.length / (nominal * period)))
                liftCarriers[i] = k
                liftSpeed[i] = 2f * p.length / (k * period)
            }
            var pisteLen = 0f
            for (i in 0 until pisteCount) pisteLen += paths[i].length

            // ---- the network
            val grid = Grid(paths, pisteCount)
            // per piste: where it forks into another piste (arc on it, the other piste) ...
            val forkArc = ArrayList<FloatArray>(pisteCount)
            val forkTo = ArrayList<IntArray>(pisteCount)
            // ... and the piste it forks off (-1 = it starts on its own)
            val parent = IntArray(pisteCount) { -1 }
            val parentArc = FloatArray(pisteCount)
            val near = IntArray(2)
            val nearF = FloatArray(2)
            run {
                val arcs = Array(pisteCount) { ArrayList<Float>() }
                val tos = Array(pisteCount) { ArrayList<Int>() }
                for (k in 0 until pisteCount) {
                    val p = paths[k]
                    if (p.length < 60f) continue
                    if (grid.nearest(p.x[0], p.y[0], R_FORK_M, k, 30f, 30f, near, nearF) && paths[near[0]].z[near[1]] >= p.z[0] - 30f) {
                        val i = near[0]
                        // (two pistes that start side by side are not a fork of each other)
                        if (parent[i] == k) continue
                        parent[k] = i
                        parentArc[k] = near[1] * paths[i].ds
                        arcs[i].add(parentArc[k])
                        tos[i].add(k)
                    }
                }
                for (i in 0 until pisteCount) {
                    val order = arcs[i].indices.sortedBy { arcs[i][it] }
                    forkArc.add(FloatArray(order.size) { arcs[i][order[it]] })
                    forkTo.add(IntArray(order.size) { tos[i][order[it]] })
                }
            }
            // bottom of every piste: the lifts within reach, and the piste it runs into
            val bottomLifts = Array(pisteCount) { IntArray(0) }
            val contPath = IntArray(pisteCount) { -1 }
            val contArc = FloatArray(pisteCount)
            for (i in 0 until pisteCount) {
                val p = paths[i]
                val bx = p.x[p.n - 1]
                val by = p.y[p.n - 1]
                var found = IntArray(0)
                for (j in liftIdx.indices) {
                    val l = paths[liftIdx[j]]
                    val dx = l.x[0] - bx
                    val dy = l.y[0] - by
                    if (dx * dx + dy * dy <= R_LIFT_M * R_LIFT_M) found += j
                }
                bottomLifts[i] = found
                if (grid.nearest(bx, by, R_JOIN_M, i, 0f, 60f, near, nearF) && parent[near[0]] != i) {
                    contPath[i] = near[0]
                    contArc[i] = near[1] * paths[near[0]].ds
                }
            }
            // top of every lift: where one can start skiing (piste, arc)
            val topPath = Array(liftIdx.size) { IntArray(0) }
            val topArc = Array(liftIdx.size) { FloatArray(0) }
            for (j in liftIdx.indices) {
                val l = paths[liftIdx[j]]
                val tx = l.x[l.n - 1]
                val ty = l.y[l.n - 1]
                var ps = IntArray(0)
                var arcs = FloatArray(0)
                for (i in 0 until pisteCount) {
                    val p = paths[i]
                    if (p.length < 100f) continue
                    val dx = p.cx - tx
                    val dy = p.cy - ty
                    val reach = p.radius + R_TOP_M
                    if (dx * dx + dy * dy > reach * reach) continue
                    // its own top when that is in reach; otherwise the closest point further down
                    val d0x = p.x[0] - tx
                    val d0y = p.y[0] - ty
                    var arc = -1f
                    if (d0x * d0x + d0y * d0y <= R_TOP_M * R_TOP_M) {
                        arc = 0f
                    } else {
                        var best = R_TOP_M * R_TOP_M * 0.36f
                        var at = -1
                        var k = 0
                        while (k < p.n) {
                            val ex = p.x[k] - tx
                            val ey = p.y[k] - ty
                            val d2 = ex * ex + ey * ey
                            if (d2 < best) { best = d2; at = k }
                            k += 2
                        }
                        if (at >= 0 && (p.n - 1 - at) * p.ds >= 150f) arc = at * p.ds
                    }
                    if (arc >= 0f) {
                        ps += i
                        arcs += arc
                    }
                }
                topPath[j] = ps
                topArc[j] = arcs
            }

            // ---- the crowd
            var spacing = spacingM
            if (pisteLen / spacing > maxSkiers) spacing = pisteLen / maxSkiers
            val type = ByteArrayList()
            val lp = IntList()
            val la = FloatList(); val lb = FloatList(); val lc = FloatList(); val ld = FloatList(); val le = FloatList()
            val s0 = IntList(); val sn = IntList()
            val sPeriod = FloatList(); val sPhase = FloatList(); val sSpeed = FloatList()
            val sPhi1 = FloatList(); val sPhi2 = FloatList(); val sVis = FloatList()
            val sSeam = ArrayList<Boolean>()
            val sLook = IntList()
            val tour = Tour()
            val chain = IntArray(4)
            for (home in 0 until pisteCount) {
                val hp = paths[home]
                var count = (hp.length / spacing).toInt()
                val frac = hp.length / spacing - count
                if ((hash(hp.key, seed) and 0xFFFF) / 65536f < frac) count++
                // (a resort too big for one skier per piste keeps to the plain share by length)
                if (spacing <= spacingM * 1.5f) {
                    if (hp.length >= 250f) count = max(count, 1)
                    if (hp.length >= 700f) count = max(count, 2)
                }
                for (j in 0 until count) {
                    if (s0.n >= maxSkiers + maxSkiers / 4 || type.n > MAX_LEGS_TOTAL) break
                    val rnd = Rnd(hash(hp.key, seed * 7919 + j))
                    val speed = 0.78f + 0.40f * rnd.next()
                    val lambdaK = 0.85f + 0.35f * rnd.next()
                    val phase = rnd.next()
                    val phi1 = rnd.next() * 6.2831f
                    val phi2 = rnd.next() * 6.2831f
                    val look = (rnd.next() * (JACKETS.size / 3)).toInt().coerceIn(0, JACKETS.size / 3 - 1) or
                        ((rnd.next() * (PANTS.size / 3)).toInt().coerceIn(0, PANTS.size / 3 - 1) shl 8) or
                        (if (rnd.next() < 0.22f) 1 shl 16 else 0)
                    // start at the top of the piste the home piste forks off (and of the one that forks off ...)
                    var depth = 0
                    var root = home
                    while (depth < chain.size && parent[root] >= 0) {
                        chain[depth++] = root
                        root = parent[root]
                    }
                    tour.n = 0
                    tour.time = 0f
                    // (the phase is fixed before the tour is laid out: waiting for a chair depends on it)
                    var cur = root
                    var sA = 0f
                    var seamless = false
                    var runs = 0
                    while (runs < MAX_RUNS) {
                        runs++
                        val p = paths[cur]
                        // how far down this piste: to the fork we were sent to, to a fork we fancy, or to the end
                        var sB = p.length
                        var next = -1
                        if (depth > 0 && parent[chain[depth - 1]] == cur && parentArc[chain[depth - 1]] > sA) {
                            next = chain[depth - 1]
                            sB = parentArc[next]
                            depth--
                        } else {
                            val fa = forkArc[cur]
                            for (q in fa.indices) {
                                if (fa[q] > sA + 40f && rnd.next() < 0.3f) {
                                    next = forkTo[cur][q]
                                    sB = fa[q]
                                    break
                                }
                            }
                        }
                        val lambda = lambdaK * when (p.grade) {
                            GRADE_BLACK -> 24f
                            GRADE_RED -> 40f
                            else -> 54f
                        }
                        tour.add(LEG_RUN, cur, sA, sB, p.timeAt(sA), lambda, (p.timeAt(sB) - p.timeAt(sA)) / speed)
                        val ex = xAt(p, sB)
                        val ey = yAt(p, sB)
                        if (next >= 0) {
                            val q = paths[next]
                            glide(tour, ex, ey, q.x[0], q.y[0])
                            cur = next
                            sA = 0f
                            continue
                        }
                        val lifts = bottomLifts[cur]
                        val cont = contPath[cur]
                        // a lift that leads somewhere, if there is one
                        var lift = -1
                        if (lifts.isNotEmpty() && (cont < 0 || rnd.next() < 0.75f)) {
                            val pick = (rnd.next() * lifts.size).toInt().coerceIn(0, lifts.size - 1)
                            for (q in lifts.indices) {
                                val cand = lifts[(pick + q) % lifts.size]
                                if (topPath[cand].isNotEmpty()) { lift = cand; break }
                            }
                            if (lift < 0 && cont < 0) lift = lifts[pick]
                        }
                        if (lift >= 0) {
                            val l = paths[liftIdx[lift]]
                            // to the base, on the side where the uphill carriers leave
                            val st = AmbState()
                            l.at(0f, -l.gap, st)
                            glide(tour, ex, ey, st.x, st.y)
                            // wait until a carrier passes the base: carriers are there whenever the
                            // clock is a whole number of periods, and the clock is (tour time - phase)
                            val period = carrierPeriod(l.grade)
                            val phaseS = phase * TOUR_GRID_S * 64f
                            var wait = (phaseS - tour.time) % period
                            if (wait < 0f) wait += period
                            if (wait < 1.2f) wait += period
                            tour.add(LEG_WAIT, -1, st.x, st.y, st.heading, 0f, wait)
                            tour.add(LEG_LIFT, liftIdx[lift], 0f, l.length, liftSpeed[lift], 0f, l.length / liftSpeed[lift])
                            l.at(l.length, -l.gap, st)
                            val exits = topPath[lift]
                            if (exits.isEmpty()) break
                            // home again when the lift leads there (the tour closes without a seam)
                            var pick = -1
                            for (q in exits.indices) if (exits[q] == root && topArc[lift][q] == 0f) pick = q
                            if (pick >= 0 && rnd.next() < 0.6f) {
                                glide(tour, st.x, st.y, paths[root].x[0], paths[root].y[0])
                                seamless = true
                                break
                            }
                            pick = (rnd.next() * exits.size).toInt().coerceIn(0, exits.size - 1)
                            cur = exits[pick]
                            sA = topArc[lift][pick]
                            glide(tour, st.x, st.y, xAt(paths[cur], sA), yAt(paths[cur], sA))
                            continue
                        }
                        if (cont >= 0) {
                            sA = contArc[cur]
                            cur = cont
                            glide(tour, ex, ey, xAt(paths[cur], sA), yAt(paths[cur], sA))
                            continue
                        }
                        break
                    }
                    var visibleEnd = tour.time
                    // every tour is a whole number of grid steps long (see the wait for a chair above)
                    val rp = paths[root]
                    val padded = ceil((tour.time + (if (seamless) 0.5f else 2f + 9f * rnd.next())) / TOUR_GRID_S) * TOUR_GRID_S
                    if (seamless) {
                        // standing at the top for a moment, looking down the piste
                        val st = AmbState()
                        rp.at(0f, 0f, st)
                        tour.add(LEG_WAIT, -1, rp.x[0], rp.y[0], st.heading, 0f, padded - tour.time)
                        visibleEnd = padded
                    } else {
                        tour.add(LEG_GAP, -1, rp.x[0], rp.y[0], 0f, 0f, padded - tour.time)
                    }
                    s0.add(type.n)
                    sn.add(tour.n)
                    for (q in 0 until tour.n) {
                        type.add(tour.type[q]); lp.add(tour.path[q])
                        la.add(tour.a[q]); lb.add(tour.b[q]); lc.add(tour.c[q]); ld.add(tour.d[q])
                        le.add(tour.end[q])
                    }
                    // (the padded length, exactly: float sums must not shorten the period)
                    le.a[le.n - 1] = padded
                    sPeriod.add(padded)
                    sPhase.add(phase * TOUR_GRID_S * 64f)
                    sSpeed.add(speed)
                    sPhi1.add(phi1); sPhi2.add(phi2)
                    sVis.add(visibleEnd)
                    sSeam.add(seamless)
                    sLook.add(look)
                }
            }
            return AmbientWorld(
                paths, type.trim(), lp.trim(), la.trim(), lb.trim(), lc.trim(), ld.trim(), le.trim(),
                s0.trim(), sn.trim(), sPeriod.trim(), sPhase.trim(), sSpeed.trim(), sPhi1.trim(), sPhi2.trim(),
                BooleanArray(sSeam.size) { sSeam[it] }, sVis.trim(), sLook.trim(),
                liftIdx, liftSpeed, liftCarriers, pisteLen,
            )
        }

        fun carrierPeriod(liftGrade: Int): Float = if (liftGrade == LIFT_GONDOLA) CARRIER_PERIOD_S * 2f else CARRIER_PERIOD_S

        private fun usable(l: AmbLine): Boolean {
            if (l.n < 2 || l.xyz.size < l.n * 3) return false
            var len = 0f
            for (i in 1 until l.n) {
                val dx = l.xyz[i * 3] - l.xyz[i * 3 - 3]
                val dy = l.xyz[i * 3 + 1] - l.xyz[i * 3 - 2]
                if (dx.isNaN() || dy.isNaN()) return false
                len += sqrt(dx * dx + dy * dy)
            }
            return len >= 40f
        }

        private fun xAt(p: AmbPath, s: Float): Float {
            val f = (s / p.ds).coerceIn(0f, (p.n - 1).toFloat())
            val k = min(f.toInt(), p.n - 2)
            return p.x[k] + (p.x[k + 1] - p.x[k]) * (f - k)
        }

        private fun yAt(p: AmbPath, s: Float): Float {
            val f = (s / p.ds).coerceIn(0f, (p.n - 1).toFloat())
            val k = min(f.toInt(), p.n - 2)
            return p.y[k] + (p.y[k + 1] - p.y[k]) * (f - k)
        }

        private fun glide(t: Tour, ax: Float, ay: Float, bx: Float, by: Float) {
            val d = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
            if (d < 0.5f) return
            t.add(LEG_GLIDE, -1, ax, ay, bx, by, d / GLIDE_MPS)
        }

        /** Sample points of the pistes in 64 m cells, for "which piste is near this spot". */
        private class Grid(val paths: Array<AmbPath>, pisteCount: Int) {
            private val cells = HashMap<Long, IntArray>()
            private val fill = HashMap<Long, Int>()

            init {
                for (i in 0 until pisteCount) {
                    val p = paths[i]
                    for (k in 0 until p.n) {
                        val key = key(p.x[k], p.y[k])
                        var a = cells[key]
                        val n = fill[key] ?: 0
                        if (a == null || n + 2 > a.size) {
                            a = a?.copyOf(a.size * 2) ?: IntArray(16)
                            cells[key] = a
                        }
                        a[n] = i
                        a[n + 1] = k
                        fill[key] = n + 2
                    }
                }
            }

            private fun key(x: Float, y: Float): Long =
                (floor(x / CELL).toLong() shl 32) or (floor(y / CELL).toLong() and 0xFFFFFFFFL)

            /**
             * The closest sample of another piste than [except] within [radius] of (x, y) that is at
             * least [minBefore] metres from that piste's top and [minAfter] from its bottom.
             * out = piste, sample index.
             */
            fun nearest(x: Float, y: Float, radius: Float, except: Int, minBefore: Float, minAfter: Float, out: IntArray, outF: FloatArray): Boolean {
                var best = radius * radius
                var found = false
                val r = ceil(radius / CELL).toInt()
                val cx = floor(x / CELL).toInt()
                val cy = floor(y / CELL).toInt()
                for (gy in cy - r..cy + r) {
                    for (gx in cx - r..cx + r) {
                        val key = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFFFFFFL)
                        val a = cells[key] ?: continue
                        val n = fill[key] ?: 0
                        var q = 0
                        while (q < n) {
                            val i = a[q]
                            val k = a[q + 1]
                            q += 2
                            if (i == except) continue
                            val p = paths[i]
                            if (k * p.ds < minBefore || (p.n - 1 - k) * p.ds < minAfter) continue
                            val dx = p.x[k] - x
                            val dy = p.y[k] - y
                            val d2 = dx * dx + dy * dy
                            if (d2 < best) {
                                best = d2
                                out[0] = i
                                out[1] = k
                                found = true
                            }
                        }
                    }
                }
                outF[0] = sqrt(best)
                return found
            }

            companion object {
                const val CELL = 64f
            }
        }

        private class IntList {
            var a = IntArray(256)
            var n = 0
            fun add(v: Int) {
                if (n == a.size) a = a.copyOf(n * 2)
                a[n++] = v
            }
            fun trim(): IntArray = a.copyOf(n)
        }

        private class FloatList {
            var a = FloatArray(256)
            var n = 0
            fun add(v: Float) {
                if (n == a.size) a = a.copyOf(n * 2)
                a[n++] = v
            }
            fun trim(): FloatArray = a.copyOf(n)
        }

        private class ByteArrayList {
            var a = ByteArray(256)
            var n = 0
            fun add(v: Byte) {
                if (n == a.size) a = a.copyOf(n * 2)
                a[n++] = v
            }
            fun trim(): ByteArray = a.copyOf(n)
        }
    }
}
