package app.skiin.tracking

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Adaptive sampling rate decision (pure logic, no Android dependencies, single-threaded use).
 *
 * FAST (1 s) -> SLOW (15 s): for [STILL_WINDOW_MS] every fix stayed within [STILL_RADIUS_M] of the
 * stationary anchor and reported speed below [STILL_SPEED_MPS].
 * SLOW -> FAST: immediately when one fix is displaced more than [MOVE_RADIUS_M] from the anchor
 * (widened up to [MOVE_RADIUS_MAX_M] by a poor reported accuracy, so indoor jitter does not flap)
 * or reports a speed above [MOVE_SPEED_MPS].
 *
 * Every error of this logic is on the safe side: it only ever chooses between two sampling
 * intervals, it never stops sampling.
 */
internal class AdaptiveRate {

    var mode: TrackingMode = TrackingMode.FAST
        private set

    private var hasAnchor = false
    private var anchorLat = 0.0
    private var anchorLon = 0.0
    private var anchorSinceMs = 0L

    /** Forgets the anchor and returns to FAST (used on (re)start). */
    fun reset() {
        mode = TrackingMode.FAST
        hasAnchor = false
    }

    /**
     * Feeds one fresh fix.
     * @param speed m/s or null when the fix has no speed
     * @param hAcc horizontal accuracy in metres or null
     * @param nowMs monotonic clock (SystemClock.elapsedRealtime)
     * @return the new mode when it changed, else null
     */
    fun onFix(lat: Double, lon: Double, speed: Float?, hAcc: Float?, nowMs: Long): TrackingMode? {
        if (!hasAnchor) {
            setAnchor(lat, lon, nowMs)
            return null
        }
        val dist = distanceM(anchorLat, anchorLon, lat, lon)
        return when (mode) {
            TrackingMode.FAST -> {
                val moving = dist > STILL_RADIUS_M || (speed != null && speed >= STILL_SPEED_MPS)
                if (moving || nowMs < anchorSinceMs) {
                    setAnchor(lat, lon, nowMs)
                    null
                } else if (nowMs - anchorSinceMs >= STILL_WINDOW_MS) {
                    mode = TrackingMode.SLOW
                    TrackingMode.SLOW
                } else {
                    null
                }
            }

            TrackingMode.SLOW -> {
                val acc = hAcc ?: 0f
                val radius = maxOf(MOVE_RADIUS_M, min(acc.toDouble(), MOVE_RADIUS_MAX_M))
                val fast = speed != null && speed > MOVE_SPEED_MPS && acc <= SPEED_TRUST_ACC_M
                if (dist > radius || fast) {
                    mode = TrackingMode.FAST
                    setAnchor(lat, lon, nowMs)
                    TrackingMode.FAST
                } else {
                    null
                }
            }
        }
    }

    private fun setAnchor(lat: Double, lon: Double, nowMs: Long) {
        hasAnchor = true
        anchorLat = lat
        anchorLon = lon
        anchorSinceMs = nowMs
    }

    companion object {
        const val STILL_WINDOW_MS = 5 * 60 * 1000L
        const val STILL_RADIUS_M = 20.0
        const val STILL_SPEED_MPS = 0.7f
        const val MOVE_RADIUS_M = 30.0
        const val MOVE_RADIUS_MAX_M = 100.0
        const val MOVE_SPEED_MPS = 1.5f
        const val SPEED_TRUST_ACC_M = 50f

        /** Equirectangular approximation; exact enough for tens of metres. */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val x = Math.toRadians(lon2 - lon1) * cos((p1 + p2) / 2.0)
            val y = p2 - p1
            return sqrt(x * x + y * y) * r
        }
    }
}
