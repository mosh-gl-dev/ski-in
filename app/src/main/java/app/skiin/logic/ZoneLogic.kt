package app.skiin.logic

import app.skiin.resorts.ResortIndex
import kotlin.math.abs

/** Where the phone is relative to the ski areas of the world. */
enum class Zone(
    /**
     * The sampling interval may not be shorter than this. 0 = no floor: the motion of the phone alone decides,
     * and only there every fix of a moving phone is recorded; elsewhere one in ten minutes is.
     */
    val floorIntervalMs: Long,
) {
    /** In a resort (outline + buffer), or skiing somewhere the database does not know: full rate. */
    INSIDE(0L),

    /**
     * Within a short drive of a resort: a look every minute, so that arriving is noticed at once and a ski
     * day outside every outline shows in the altitude ([SkiMotion]). (Measured on the Europe pack: 99.9 % of
     * the points of all pistes and lifts lie within the 2 km around an outline that count as INSIDE.)
     */
    NEAR(60_000L),

    /** Nowhere near a ski area: a sparse heartbeat, one fix in ten minutes. Never zero. */
    FAR(600_000L),
}

/** One classification of a position. */
class ZoneFix(
    val zone: Zone,
    /** Display name of the nearest active resort ("" when none within reach). */
    val resortName: String,
    val resortId: String,
    /** Metres to its outline, 0 inside; [Double.MAX_VALUE] when none within reach. */
    val distanceM: Double,
)

/**
 * Pure geometry: position -> [Zone], against the resort index.
 *
 * INSIDE = inside an outline or within [INSIDE_M] of it (most outlines are approximate hulls, and
 * the valley station, the car park and the hotel belong to the ski day), NEAR = within [NEAR_M].
 * A zone is left only [INSIDE_EXIT_M] / [NEAR_EXIT_M] out, so a position on a boundary does not flap.
 * Only places where people ski downhill today count (no abandoned areas, no cross-country loops).
 */
class ZoneClassifier(private val index: ResortIndex) {

    fun classify(lat: Double, lon: Double, previous: Zone): ZoneFix {
        val hit = index.locate(lat, lon, NEAR_EXIT_M, activeOnly = true)
            ?: return ZoneFix(Zone.FAR, "", "", Double.MAX_VALUE)
        val d = hit.distanceM
        val insideLimit = if (previous == Zone.INSIDE) INSIDE_EXIT_M else INSIDE_M
        val nearLimit = if (previous != Zone.FAR) NEAR_EXIT_M else NEAR_M
        val zone = when {
            d <= insideLimit -> Zone.INSIDE
            d <= nearLimit -> Zone.NEAR
            else -> Zone.FAR
        }
        return ZoneFix(zone, hit.resort.displayName, hit.resort.id, d)
    }

    companion object {
        const val INSIDE_M = 2_000.0
        const val INSIDE_EXIT_M = 2_600.0
        const val NEAR_M = 15_000.0
        const val NEAR_EXIT_M = 17_500.0
    }
}

/**
 * "This phone is being skied with", from the altitude alone: repeated climbs and descents of more
 * than [LEG_M] metres. Makes a resort that is missing from the database sample at full rate too.
 *
 * The altitude is low-passed (GPS altitude wanders by tens of metres) and its turning points are
 * followed with a hysteresis of [LEG_M]: every time it has moved that far away from the last
 * extreme in the other direction, one leg is counted. [MIN_LEGS] legs within [WINDOW_MS] switch
 * it on; it stays on until [HOLD_MS] after the last leg (lunch, a long queue).
 */
class SkiMotion {
    private var smooth = Double.NaN
    private var extreme = Double.NaN
    private var dir = 0
    private val legs = LongArray(MIN_LEGS)
    private var legCount = 0
    private var lastFixMs = 0L

    fun reset() {
        smooth = Double.NaN
        extreme = Double.NaN
        dir = 0
        legCount = 0
        lastFixMs = 0L
    }

    /** @param altM any altitude datum, as long as it is always the same one; null / NaN = none. */
    fun onFix(altM: Double?, hAccM: Float?, nowMs: Long) {
        if (altM == null || altM.isNaN() || altM < -500.0 || altM > 9000.0) return
        if (hAccM != null && hAccM > MAX_ACC_M) return
        if (smooth.isNaN() || nowMs < lastFixMs) {
            smooth = altM
            extreme = altM
            dir = 0
            lastFixMs = nowMs
            return
        }
        val dt = (nowMs - lastFixMs).coerceAtLeast(1L)
        lastFixMs = nowMs
        // time constant of about 8 s; a jump of hundreds of metres in a second is not believed at once
        val k = (dt / (dt + 8000.0)).coerceIn(0.05, 1.0)
        smooth += (altM - smooth) * k
        val d = smooth - extreme
        when (dir) {
            0 -> if (abs(d) >= LEG_M) {
                dir = if (d > 0) 1 else -1
                extreme = smooth
                leg(nowMs)
            }
            1 -> if (d > 0.0) {
                extreme = smooth
            } else if (d <= -LEG_M) {
                dir = -1
                extreme = smooth
                leg(nowMs)
            }
            else -> if (d < 0.0) {
                extreme = smooth
            } else if (d >= LEG_M) {
                dir = 1
                extreme = smooth
                leg(nowMs)
            }
        }
    }

    private fun leg(nowMs: Long) {
        if (legCount < MIN_LEGS) {
            legs[legCount++] = nowMs
        } else {
            System.arraycopy(legs, 1, legs, 0, MIN_LEGS - 1)
            legs[MIN_LEGS - 1] = nowMs
        }
    }

    /** True while the recent altitude history looks like a ski day. */
    fun active(nowMs: Long): Boolean {
        if (legCount < MIN_LEGS) return false
        val first = legs[0]
        val last = legs[MIN_LEGS - 1]
        return last - first <= WINDOW_MS && nowMs - last <= HOLD_MS && nowMs >= last
    }

    companion object {
        const val LEG_M = 100.0
        const val MIN_LEGS = 3
        const val WINDOW_MS = 3 * 60 * 60 * 1000L
        const val HOLD_MS = 2 * 60 * 60 * 1000L
        const val MAX_ACC_M = 60f
    }
}

/**
 * The resort-aware sampling state machine (pure, single-threaded, monotonic clock in ms).
 *
 * It only ever picks a FLOOR for the sampling interval: [Zone.INSIDE] = no floor (exactly the
 * behaviour without this class), [Zone.NEAR] = a minute, [Zone.FAR] = ten minutes. It never stops sampling.
 *
 * FAIL OPEN: whenever the position cannot be judged - no index yet, the classifier throws, no fix
 * for [UNKNOWN_AFTER_MS], only fixes with a hopeless accuracy - the zone is INSIDE.
 *
 * Hysteresis: the position is judged at most every [EVAL_MS]. A change towards MORE sampling is
 * applied at once; a change towards LESS sampling only after [CONFIRM_EVALS] evaluations in a row
 * agreed on it over at least [CONFIRM_MS]. (The distance thresholds have their own hysteresis, see
 * [ZoneClassifier].)
 *
 * @param classify position + current zone -> classification, or null while there is no index.
 */
class SamplingPolicy(private val classify: (lat: Double, lon: Double, previous: Zone) -> ZoneFix?) {

    /** What changed, for the event log and the UI. */
    class Change(val from: Zone, val to: Zone, val resortName: String, val distanceM: Double, val reason: String)

    /** The setting "sample at full rate everywhere". */
    var fullRateEverywhere = false

    var zone = Zone.INSIDE
        private set

    /** Why [zone] is what it is: "start", "resort", "near", "far", "ski-motion", "full-rate", "no-index", "error", "no-position". */
    var reason = REASON_START
        private set

    /** Nearest resort at the last evaluation ("" = none within reach or unknown). */
    var resortName = ""
        private set
    var resortId = ""
        private set
    var distanceM = Double.MAX_VALUE
        private set

    /** True once a position was really classified against the index (the UI may show the zone). */
    var known = false
        private set

    val floorIntervalMs: Long get() = zone.floorIntervalMs

    private val motion = SkiMotion()
    private var lastEvalMs = Long.MIN_VALUE
    private var lastFixMs = Long.MIN_VALUE
    private var candidate = Zone.INSIDE
    private var candidateCount = 0
    private var candidateSinceMs = 0L

    fun reset() {
        zone = Zone.INSIDE
        reason = REASON_START
        resortName = ""
        resortId = ""
        distanceM = Double.MAX_VALUE
        known = false
        motion.reset()
        lastEvalMs = Long.MIN_VALUE
        lastFixMs = Long.MIN_VALUE
        candidateCount = 0
    }

    /**
     * Feeds one fresh fix. @return the change when the zone (or the resort that names it) changed.
     */
    fun onFix(lat: Double, lon: Double, altM: Double?, hAccM: Float?, nowMs: Long): Change? {
        motion.onFix(altM, hAccM, nowMs)
        // (a fix too vague to be judged is not a known position: after UNKNOWN_AFTER_MS of nothing but
        // such fixes onTick fails open to the full rate)
        if (hAccM == null || hAccM <= MAX_ACC_M) lastFixMs = nowMs
        if (lastEvalMs != Long.MIN_VALUE && nowMs - lastEvalMs in 0 until EVAL_MS) return null
        lastEvalMs = nowMs

        // a fix this vague says nothing about which side of a boundary we are on
        if (hAccM != null && hAccM > MAX_ACC_M) {
            return if (fullRateEverywhere) apply(Zone.INSIDE, REASON_FULL_RATE, nowMs, immediate = true) else null
        }
        val fix = try {
            classify(lat, lon, zone)
        } catch (_: Throwable) {
            known = false
            return apply(Zone.INSIDE, if (fullRateEverywhere) REASON_FULL_RATE else REASON_ERROR, nowMs, immediate = true)
        }
        if (fix == null) {
            known = false
            return apply(Zone.INSIDE, if (fullRateEverywhere) REASON_FULL_RATE else REASON_NO_INDEX, nowMs, immediate = true)
        }
        known = true
        val nameChanged = fix.resortId != resortId
        resortName = fix.resortName
        resortId = fix.resortId
        distanceM = fix.distanceM
        if (fullRateEverywhere && fix.zone != Zone.INSIDE) return apply(Zone.INSIDE, REASON_FULL_RATE, nowMs, immediate = true)
        if (fix.zone != Zone.INSIDE && motion.active(nowMs)) {
            return apply(Zone.INSIDE, REASON_SKI_MOTION, nowMs, immediate = true)
        }
        val why = when (fix.zone) {
            Zone.INSIDE -> REASON_RESORT
            Zone.NEAR -> REASON_NEAR
            Zone.FAR -> REASON_FAR
        }
        val c = apply(fix.zone, why, nowMs, immediate = false)
        if (c != null) return c
        // same zone, but another resort names it now (skiing over into the neighbouring area)
        if (nameChanged && zone == fix.zone && zone == Zone.INSIDE) return Change(zone, zone, resortName, distanceM, reason)
        return null
    }

    /**
     * Call regularly (every few seconds is plenty) also while no fix arrives: after
     * [UNKNOWN_AFTER_MS] without one the position is unknown, and unknown means full rate.
     */
    fun onTick(nowMs: Long): Change? {
        if (fullRateEverywhere && zone != Zone.INSIDE) return apply(Zone.INSIDE, REASON_FULL_RATE, nowMs, immediate = true)
        if (zone == Zone.INSIDE) return null
        if (lastFixMs == Long.MIN_VALUE || nowMs - lastFixMs > UNKNOWN_AFTER_MS || nowMs < lastFixMs) {
            known = false
            lastEvalMs = Long.MIN_VALUE
            return apply(Zone.INSIDE, REASON_NO_POSITION, nowMs, immediate = true)
        }
        return null
    }

    private fun apply(target: Zone, why: String, nowMs: Long, immediate: Boolean): Change? {
        if (target == zone) {
            candidateCount = 0
            reason = why
            return null
        }
        // (INSIDE, NEAR, FAR are declared from the densest to the sparsest)
        val denser = target.ordinal < zone.ordinal
        if (!denser && !immediate) {
            // (the position is known again: whatever made us fail open is over, the rest is only confirmation)
            if (reason == REASON_NO_INDEX || reason == REASON_ERROR || reason == REASON_NO_POSITION) reason = REASON_START
            if (candidateCount == 0 || candidate != target) {
                candidate = target
                candidateCount = 1
                candidateSinceMs = nowMs
                return null
            }
            candidateCount++
            if (candidateCount < CONFIRM_EVALS || nowMs - candidateSinceMs < CONFIRM_MS) return null
        }
        val from = zone
        zone = target
        reason = why
        candidateCount = 0
        return Change(from, target, resortName, distanceM, why)
    }

    companion object {
        const val EVAL_MS = 30_000L
        const val CONFIRM_EVALS = 3
        const val CONFIRM_MS = 90_000L
        /** (Longer than two of the intervals of [Zone.FAR]: one late fix is not a lost position.) */
        const val UNKNOWN_AFTER_MS = 25 * 60 * 1000L
        const val MAX_ACC_M = 500f

        const val REASON_START = "start"
        const val REASON_RESORT = "resort"
        const val REASON_NEAR = "near"
        const val REASON_FAR = "far"
        const val REASON_SKI_MOTION = "ski-motion"
        const val REASON_FULL_RATE = "full-rate"
        const val REASON_NO_INDEX = "no-index"
        const val REASON_ERROR = "error"
        const val REASON_NO_POSITION = "no-position"
    }
}
