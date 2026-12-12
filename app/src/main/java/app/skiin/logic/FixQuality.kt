package app.skiin.logic

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Judges and smooths the fixes of ONE device before they shape the map (terrain grid, piste
 * detection). Nothing is ever deleted: the raw fixes stay in the database exactly as received;
 * this only decides what the derived pictures are built from. Pure, single-threaded; feed the
 * fixes in the order they were stored.
 *
 * Gates (a rejected fix does not touch the grid):
 *  - mock fixes;
 *  - horizontal accuracy worse than [MAX_ACC_M];
 *  - a timestamp that does not advance (duplicate / replayed / out of order);
 *  - an impossible jump: the speed implied from the last good fix is above [MAX_SPEED_MPS], or
 *    it changed by more than [MAX_ACCEL_MPS2] within a few seconds, and the jump is larger than
 *    the reported accuracies explain. After [REANCHOR_AFTER] rejections in a row the new place
 *    is believed (the phone really is somewhere else: tunnel, flight, long gap).
 *
 * Smoothing: a constant-velocity Kalman filter per axis. The position is measured with the
 * reported accuracy; when the receiver reports Doppler speed and bearing, the velocity is
 * measured too (it is far better than differencing positions). Tuned lightly: at 1 Hz a turn
 * is not cut, the metre-scale jitter is. Across a pause longer than [RESET_GAP_MS] the filter
 * starts again (15 s / 60 s sampling passes through untouched).
 *
 * Weight: 1 for a clean fix, less for a vague one or one right after a re-anchor.
 */
class FixQuality {

    class Out {
        var accept = false
        var reason = OK
        /** Smoothed position, metres east / north. */
        var x = 0f
        var y = 0f
        /** 0..1, how much this fix should count. */
        var weight = 0f
    }

    private var has = false
    private var lastT = 0L
    private var rawX = 0f
    private var rawY = 0f
    private var lastAcc = 5f
    private var lastSpeed = 0f
    private var rejects = 0

    // Kalman state: position / velocity per axis, one shared covariance (the axes are symmetric)
    private var px = 0.0
    private var py = 0.0
    private var vx = 0.0
    private var vy = 0.0
    private var p00 = 0.0
    private var p01 = 0.0
    private var p11 = 0.0
    private var filterOn = false

    var accepted = 0L
        private set
    var rejected = 0L
        private set

    fun reset() {
        has = false
        filterOn = false
        rejects = 0
    }

    /**
     * @param hAcc metres, NaN = unknown
     * @param speed Doppler speed m/s, NaN = none
     * @param bearingDeg 0 = north, clockwise; NaN = none
     */
    fun feed(tMs: Long, x: Float, y: Float, hAcc: Float, speed: Float, bearingDeg: Float, mock: Boolean, out: Out) {
        out.accept = false
        out.x = x
        out.y = y
        out.weight = 0f
        if (mock) return reject(out, MOCK)
        if (!hAcc.isNaN() && hAcc > MAX_ACC_M) return reject(out, ACCURACY)
        if (x.isNaN() || y.isNaN()) return reject(out, ACCURACY)
        val acc = if (hAcc.isNaN()) 12f else max(hAcc, 1f)
        var w = (8f / acc).coerceIn(0.25f, 1f)
        if (has) {
            val dt = tMs - lastT
            if (dt <= 0L) return reject(out, TIME)
            val dx = x - rawX
            val dy = y - rawY
            val d = sqrt(dx * dx + dy * dy)
            val dtS = dt / 1000f
            val v = d / dtS
            // what the two accuracies alone could explain
            val slack = 2f * (acc + lastAcc) + 5f
            val tooFast = v > MAX_SPEED_MPS && d > slack
            // (a speed differenced from two noisy positions is itself noisy: only a jump well beyond the noise counts)
            val jerk = dtS <= 5f && d > 1.5f * slack + 10f && abs(v - lastSpeed) / dtS > MAX_ACCEL_MPS2 && v > 12f
            if ((tooFast || jerk) && rejects < REANCHOR_AFTER) {
                rejects++
                return reject(out, JUMP)
            }
            if (rejects >= REANCHOR_AFTER) {
                // believed after all: a new place, start over there with a modest weight
                filterOn = false
                w *= 0.5f
            }
            lastSpeed = if (rejects > 0) 0f else v
            if (dt > RESET_GAP_MS) filterOn = false
        }
        rejects = 0
        has = true
        val dtMs = tMs - lastT
        lastT = tMs
        rawX = x
        rawY = y
        lastAcc = acc

        val r = max(MIN_SIGMA_M, acc * 0.8f).toDouble().let { it * it }
        if (!filterOn) {
            px = x.toDouble(); py = y.toDouble()
            vx = 0.0; vy = 0.0
            if (!speed.isNaN() && !bearingDeg.isNaN() && speed >= 0f && speed < MAX_SPEED_MPS) {
                val b = Math.toRadians(bearingDeg.toDouble())
                vx = speed * sin(b); vy = speed * cos(b)
            }
            p00 = r; p01 = 0.0; p11 = 100.0
            filterOn = true
        } else {
            val dt = dtMs / 1000.0
            // predict
            px += vx * dt
            py += vy * dt
            val q = ACCEL_SIGMA * ACCEL_SIGMA
            val n00 = p00 + dt * (2 * p01 + dt * p11) + q * dt * dt * dt * dt / 4
            val n01 = p01 + dt * p11 + q * dt * dt * dt / 2
            val n11 = p11 + q * dt * dt
            p00 = n00; p01 = n01; p11 = n11
            // position measurement
            var s = p00 + r
            var k0 = p00 / s
            var k1 = p01 / s
            val ix = x - px
            val iy = y - py
            px += k0 * ix; vx += k1 * ix
            py += k0 * iy; vy += k1 * iy
            val a00 = (1 - k0) * p00
            val a01 = (1 - k0) * p01
            val a11 = p11 - k1 * p01
            p00 = a00; p01 = a01; p11 = a11
            // velocity measurement (Doppler)
            if (!speed.isNaN() && !bearingDeg.isNaN() && speed >= 0.5f && speed < MAX_SPEED_MPS) {
                val b = Math.toRadians(bearingDeg.toDouble())
                val rv = VEL_SIGMA * VEL_SIGMA
                s = p11 + rv
                k0 = p01 / s
                k1 = p11 / s
                val jx = speed * sin(b) - vx
                val jy = speed * cos(b) - vy
                px += k0 * jx; vx += k1 * jx
                py += k0 * jy; vy += k1 * jy
                val b00 = p00 - k0 * p01
                val b01 = p01 - k0 * p11
                val b11 = (1 - k1) * p11
                p00 = b00; p01 = b01; p11 = b11
            }
        }
        // the filter may only tidy up, never move a fix away from where it was measured
        val ox = (px - x).toFloat()
        val oy = (py - y).toFloat()
        val o = sqrt(ox * ox + oy * oy)
        val lim = min(MAX_SHIFT_M, acc * 1.5f)
        if (o > lim) {
            px = x + ox * lim / o.toDouble()
            py = y + oy * lim / o.toDouble()
        }
        out.accept = true
        out.reason = OK
        out.x = px.toFloat()
        out.y = py.toFloat()
        out.weight = w
        accepted++
    }

    private fun reject(out: Out, why: Int) {
        out.accept = false
        out.reason = why
        rejected++
    }

    companion object {
        const val OK = 0
        const val MOCK = 1
        const val ACCURACY = 2
        const val TIME = 3
        const val JUMP = 4

        const val MAX_ACC_M = 30f
        /** 250 km/h: faster than anybody skis, slower than GPS glitches jump. */
        const val MAX_SPEED_MPS = 70f
        const val MAX_ACCEL_MPS2 = 14f
        const val REANCHOR_AFTER = 5
        const val RESET_GAP_MS = 5_000L
        private const val ACCEL_SIGMA = 3.5
        private const val VEL_SIGMA = 1.2
        private const val MIN_SIGMA_M = 2.5f
        private const val MAX_SHIFT_M = 12f
    }
}

/**
 * Altitude datum of a device that reports only ellipsoid heights, measured against the official
 * elevations of the runs it skied: the median of (reported altitude - official elevation under the
 * fix). In the Alps that is the geoid undulation (about +50 m) plus whatever constant error the
 * receiver has.
 */
object AltitudeBias {
    const val MIN_SAMPLES = 40
    const val MAX_SPREAD_M = 30f

    /**
     * @param diffs reported minus official, metres; the first [n] entries are used (and reordered)
     * @return the bias to SUBTRACT from the reported altitude, or null when the samples are too
     * few or disagree too much to be a datum shift (then nothing is corrected)
     */
    fun estimate(diffs: FloatArray, n: Int): Float? {
        if (n < MIN_SAMPLES) return null
        java.util.Arrays.sort(diffs, 0, n)
        val med = diffs[n / 2]
        // spread: half the distance between the quartiles
        val spread = (diffs[n * 3 / 4] - diffs[n / 4]) / 2f
        if (spread > MAX_SPREAD_M || abs(med) > 200f) return null
        return med
    }
}
