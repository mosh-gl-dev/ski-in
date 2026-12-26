package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import kotlin.math.max
import kotlin.math.roundToInt

/** The level limit the skier chose: "רק כחולים", "עד אדום", "הכול". */
enum class Level(val maxRank: Int) { BLUE_ONLY(0), UP_TO_RED(1), ANY(3) }

/** How hard a grade is for the level limit: blue and connectors 0, red 1, black 2, ungraded ski routes 3. */
val Grade.rank: Int
    get() = when (this) {
        Grade.GREEN, Grade.BLUE, Grade.LINK -> 0
        Grade.RED -> 1
        Grade.BLACK -> 2
        Grade.OTHER -> 3
    }

enum class LegKind { SKI, LIFT }

/** Where a route starts or ends. [liftId] set: the bottom station of that lift, whatever [e]/[n] say. */
class NavEnd(val name: String, val nameHe: String?, val e: Float, val n: Float, val liftId: String? = null)

/**
 * One leg of a navigation route ("קטע"): one run skied down, or one lift ridden. Holds everything the leg
 * strip, the "now" card, the route map and the height profile show for it. Its number is its place in
 * [NavRoute.legs] plus one. The minutes are the planned ones and never change during guidance.
 */
class Leg(
    val kind: LegKind,
    /** Stable id of the run or lift in the site document. */
    val id: String,
    /** Ids of the drawn pieces travelled, in order, connectors folded into the leg included. */
    val pieceIds: List<String>,
    /** What the sign says: the run number or lift code, else up to three letters of the name; may be empty. */
    val sign: String,
    val name: String?,
    val nameHe: String?,
    /** SKI: the hardest grade on the leg. LIFT: null. */
    val grade: Grade?,
    /** LIFT: the kind in the site document (`bubble`, `drag`...). */
    val liftKind: String?,
    /** LIFT: ridden downwards, which only a lift with closed cabins allows. */
    val down: Boolean,
    val meters: Float,
    /** Skiing or riding minutes, whole, at least 1. */
    val minutes: Int,
    /** LIFT: minutes before the ride starts, counted in the total: the reported queue when [busy], else the usual wait. */
    val waitMinutes: Int,
    /** LIFT: the lift is busy ("רכבל עמוס") and [waitMinutes] is its reported queue, to show as "+N תור". */
    val busy: Boolean,
    /** LIFT: set when the planned arrival at the lift is close before it closes; the closing time, epoch ms. */
    val closingAtMs: Long?,
    /** Ground heights at the two ends in the height provider's metres; NaN when there are no heights. */
    val startH: Float,
    val endH: Float,
    /** The line on the map in travel order: e0, n0, e1, n1, ... in site metres. */
    val points: IntArray,
    /** LIFT: metres a second, for the prompt before the top station. Never shown. */
    val rideMps: Float,
    /**
     * The way to the start of this leg from the end of the leg before (or from where the route starts), when the
     * two do not touch: crossed between lines, or on a piece too small to be a leg. Same form as [points]; empty
     * when there is none. It is no leg and has no minutes, but who is on it has not left the route.
     */
    val approach: IntArray = IntArray(0),
) {
    val path: Polyline by lazy { Polyline(points) }
    val approachPath: Polyline? by lazy { if (approach.size >= 4) Polyline(approach) else null }
    val isLift: Boolean get() = kind == LegKind.LIFT
}

/**
 * A whole navigation route ("מסלול הניווט"): every leg from the start to the destination, in order, with the
 * totals the plan card and the guidance screen show. Immutable; a re-plan makes a new one.
 */
class NavRoute(
    val from: NavEnd,
    val to: NavEnd,
    val legs: List<Leg>,
    /** The last steps from the end of the last leg to the destination, like [Leg.approach]; empty when there are none. */
    val finish: IntArray = IntArray(0),
) {
    val finishPath: Polyline? by lazy { if (finish.size >= 4) Polyline(finish) else null }

    /** The sum of what the strip shows: every leg's minutes and every lift's wait. */
    val totalMinutes: Int = legs.sumOf { it.minutes + it.waitMinutes }
    val liftCount: Int = legs.count { it.isLift }
    val skiMeters: Float = legs.filter { !it.isLift }.sumOf { it.meters.toDouble() }.toFloat()

    /** The hardest grade among the ski legs, null when there is none. */
    val hardest: Grade? = legs.mapNotNull { it.grade }.maxWithOrNull(compareBy({ it.rank }, { it != Grade.LINK }))
    val hardestRank: Int = hardest?.rank ?: 0

    val startH: Float = legs.firstOrNull()?.startH ?: Float.NaN
    val endH: Float = legs.lastOrNull()?.endH ?: Float.NaN
    /** The highest point of the route ("שיא"). */
    val peakH: Float = legs.fold(Float.NaN) { m, l -> maxNaN(maxNaN(m, l.startH), l.endH) }

    /** Ids of the legs in order: two routes with the same list are the same option. */
    val signature: List<String> = legs.map { it.id + if (it.down) "-" else "" }

    fun arrivalMs(nowMs: Long): Long = nowMs + totalMinutes * 60_000L

    /**
     * The heights the profile labels: both ends and every point where down turns to up or back.
     * Each entry: the leg index the point is the start of (legs.size = the destination), and the height.
     */
    fun profileLabels(): List<Pair<Int, Float>> {
        if (legs.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Int, Float>>()
        out.add(0 to legs[0].startH)
        for (i in 1 until legs.size) if (legs[i].endH > legs[i].startH != legs[i - 1].endH > legs[i - 1].startH) out.add(i to legs[i].startH)
        out.add(legs.size to legs.last().endH)
        return out
    }

    companion object {
        fun skiMinutes(meters: Float): Int = max(1, (meters / 1000.0 * Rules.NAV_PACE_MIN_PER_KM).roundToInt())
        fun rideMinutes(seconds: Float): Int = max(1, (seconds / 60f).roundToInt())
        private fun maxNaN(a: Float, b: Float): Float = if (a.isNaN()) b else if (b.isNaN()) a else max(a, b)
    }
}

/** A lift's queue as the server last reported it. */
class LiftQueue(val minutes: Int, val reportedMs: Long)

/**
 * What changes during the day and comes from the server: closures, queues, closing times.
 * Ids are those of the site document (`lift:c1`, `run:16`). Empty = everything in the document is as drawn.
 */
class NavConditions(
    /** Runs and lifts whose state is not "open". */
    val closed: Set<String> = emptySet(),
    val queues: Map<String, LiftQueue> = emptyMap(),
    /** When a lift stops taking people today, epoch ms. */
    val closesAtMs: Map<String, Long> = emptyMap(),
) {
    /** The queue to count for a lift now: 0 unless it is busy and the report is fresh. */
    fun busyMinutes(liftId: String, nowMs: Long): Int {
        val q = queues[liftId] ?: return 0
        if (q.minutes < Rules.NAV_BUSY_QUEUE_MIN || nowMs - q.reportedMs > Rules.NAV_STATUS_MAX_AGE_MS) return 0
        return q.minutes
    }
}

/** Which legs the strip and the profile show when a route has more than [Rules.NAV_LEGS_SHOWN]: the rest are "+N" cells. */
class LegWindow(val first: Int, val count: Int, val hiddenBefore: Int, val hiddenAfter: Int) {
    companion object {
        /** Planning: the first legs. */
        fun plan(legs: Int): LegWindow = go(legs, 0)

        /** Guidance: starts at the current leg, and never later than the sixth leg from the end. */
        fun go(legs: Int, current: Int): LegWindow {
            val shown = minOf(legs, Rules.NAV_LEGS_SHOWN)
            val first = current.coerceIn(0, legs - shown)
            return LegWindow(first, shown, first, legs - shown - first)
        }
    }
}
