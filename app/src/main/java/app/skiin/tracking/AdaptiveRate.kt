package app.skiin.tracking

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Is the phone on the move, and how often is it worth asking where it is (pure logic, no Android
 * dependencies, single-threaded use).
 *
 * Moving: a fix a second ([TrackingMode.FAST]), and every one of them is kept.
 * Still for [PAUSE_MS] (within [STILL_RADIUS_M] of one place): [moving] is false. The fixes keep coming,
 * [PointFilter] keeps one in ten minutes. A lift queue ends here without a metre of the run being lost.
 * Still for [REST_MS]: one fix in 15 s is asked for ([TrackingMode.SLOW]).
 * Still for [IDLE_MS] (lunch, the hotel, the night): one fix in ten minutes ([TrackingMode.IDLE]), in a
 * ski area one a minute; the motion sensor of the phone ([onMotion]) brings back the 15 s before that.
 *
 * Moving again: one fix further than [MOVE_RADIUS_M] from the place (more when the fix is vague, so that
 * indoor jitter does not count), or one that reports more than [MOVE_SPEED_MPS].
 */
internal class AdaptiveRate {

    var mode: TrackingMode = TrackingMode.FAST
        private set

    /** False while the phone stays in one place. */
    var moving = true
        private set

    private var hasAnchor = false
    private var anchorLat = 0.0
    private var anchorLon = 0.0
    private var anchorSinceMs = 0L

    /** Forgets the place and starts as if moving (used on (re)start). */
    fun reset() {
        mode = TrackingMode.FAST
        moving = true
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
        if (!hasAnchor || nowMs < anchorSinceMs) {
            setAnchor(lat, lon, nowMs)
            return null
        }
        val acc = (hAcc ?: 0f).toDouble()
        val limit = maxOf(if (moving) STILL_RADIUS_M else MOVE_RADIUS_M, min(acc, MOVE_RADIUS_MAX_M))
        val fast = speed != null && acc <= SPEED_TRUST_ACC_M && speed >= (if (moving) STILL_SPEED_MPS else MOVE_SPEED_MPS)
        if (fast || distanceM(anchorLat, anchorLon, lat, lon) > limit) {
            moving = true
            setAnchor(lat, lon, nowMs)
            return change(TrackingMode.FAST)
        }
        val still = nowMs - anchorSinceMs
        if (still >= PAUSE_MS) moving = false
        return when {
            still >= IDLE_MS -> change(TrackingMode.IDLE)
            still >= REST_MS && mode == TrackingMode.FAST -> change(TrackingMode.SLOW)
            else -> null
        }
    }

    /** The motion sensor of the phone went off: look closer for a while. @return the new mode when it changed. */
    fun onMotion(nowMs: Long): TrackingMode? {
        if (mode != TrackingMode.IDLE) return null
        anchorSinceMs = nowMs - IDLE_MS + LOOK_MS
        return change(TrackingMode.SLOW)
    }

    private fun change(to: TrackingMode): TrackingMode? {
        if (to == mode) return null
        mode = to
        return to
    }

    private fun setAnchor(lat: Double, lon: Double, nowMs: Long) {
        hasAnchor = true
        anchorLat = lat
        anchorLon = lon
        anchorSinceMs = nowMs
    }

    companion object {
        const val PAUSE_MS = 45_000L
        const val REST_MS = 5 * 60_000L
        const val IDLE_MS = 20 * 60_000L
        /** After the motion sensor went off and nobody went anywhere, the rest is back this much later. */
        const val LOOK_MS = 3 * 60_000L
        const val STILL_RADIUS_M = 20.0
        const val STILL_SPEED_MPS = 0.7f
        const val MOVE_RADIUS_M = 30.0
        const val MOVE_RADIUS_MAX_M = 100.0
        const val MOVE_SPEED_MPS = 1.5f
        const val SPEED_TRUST_ACC_M = 50.0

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

/**
 * Which fixes are recorded (and so sent): all of them while the phone moves in a ski area, otherwise one in
 * [SPARSE_MS]. Pure, single-threaded.
 *
 * The newest fix that was left out is kept aside and comes back when the recording gets dense again: it
 * is the end of the stop, without it a run would seem to start up to ten minutes early.
 */
internal class PointFilter<T : Any> {
    private var lastKeptMs = NEVER
    private var held: T? = null

    fun reset() {
        lastKeptMs = NEVER
        held = null
    }

    /** @param dense every fix counts now. @return what to record, oldest first (often nothing). */
    fun offer(fix: T, dense: Boolean, nowMs: Long): List<T> {
        if (!dense && lastKeptMs != NEVER && nowMs - lastKeptMs in 0 until SPARSE_MS - SLACK_MS) {
            held = fix
            return emptyList()
        }
        val before = held
        held = null
        lastKeptMs = nowMs
        return if (dense && before != null) listOf(before, fix) else listOf(fix)
    }

    companion object {
        const val SPARSE_MS = 10 * 60_000L
        /** A fix that comes a little early is the one that was asked for. */
        private const val SLACK_MS = 30_000L
        private const val NEVER = Long.MIN_VALUE
    }
}
