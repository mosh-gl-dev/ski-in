package app.skiin.core.nav

import app.skiin.core.Rules
import java.util.Random
import kotlin.math.sqrt

/**
 * A made-up skier for trying navigation without a mountain: walks to each leg, stands in the queue, rides the
 * lift at its own pace and skis each run at the planning pace, one position for every second of their life.
 * With [detour] they take one wrong turn, sideways off a long run, and come back to whatever route they are
 * then told to [follow]. The same seed gives the same positions, so tests can repeat a trip.
 */
class RouteSim(route: NavRoute, private val detour: Boolean = false, seed: Long = 1L) {
    /** One stretch of the trip: [waitS] seconds standing at its start, then along [path] at [mps]. */
    private class Stage(val path: Polyline, val mps: Float, val waitS: Int, val ski: Boolean)

    private val rnd = Random(seed)
    private var stages: List<Stage> = stagesOf(route)
    private var at = 0
    private var along = 0f
    private var waited = 0
    private val p = FloatArray(2)

    /** Where the skier really is, site metres; the positions given out are this with a little noise. */
    var e = 0f
        private set
    var n = 0f
        private set

    /** The trip is over: the skier stands at the end of the last stretch. */
    var done = false
        private set

    /** The wrong turn: 0 not taken yet, 1 on it, 2 behind. */
    private var turn = if (detour) 0 else 2
    private var turnE = 0f
    private var turnN = 0f
    private var turnS = 0

    /** The skier is on the wrong turn right now. */
    val astray: Boolean get() = turn == 1

    init {
        place()
    }

    /** A new route was planned for where the skier is: they go straight to its start and along it. */
    fun follow(route: NavRoute) {
        val next = stagesOf(route)
        val first = next.firstOrNull()
        val link = if (first == null) null else {
            first.path.at(0f, p)
            line(e, n, p[0], p[1])
        }
        stages = if (link == null) next else listOf(Stage(link, SKI_MPS, 0, false)) + next
        at = 0; along = 0f; waited = 0
        done = stages.isEmpty()
        if (turn == 1) turn = 2
    }

    /** Lives one second. Gives the position the phone would report into [out] (e, n); false when the trip is over. */
    fun step(out: FloatArray): Boolean {
        if (!done) move()
        out[0] = e + rnd.nextGaussian().toFloat() * Rules.NAV_SIM_NOISE_M
        out[1] = n + rnd.nextGaussian().toFloat() * Rules.NAV_SIM_NOISE_M
        return !done
    }

    private fun move() {
        if (turn == 1) {
            e += turnE * Rules.NAV_SIM_DETOUR_MPS; n += turnN * Rules.NAV_SIM_DETOUR_MPS
            if (++turnS >= Rules.NAV_SIM_DETOUR_MAX_S) {
                // nobody called them back: they return to the run by themselves
                turn = 2
                val s = stages[at]
                s.path.at(along, p)
                val back = line(e, n, p[0], p[1])
                if (back != null) {
                    stages = stages.subList(0, at) + Stage(back, SKI_MPS, 0, false) + Stage(Polyline(s.path.slice(along, s.path.length)), s.mps, 0, s.ski) + stages.subList(at + 1, stages.size)
                    along = 0f
                }
            }
            return
        }
        var left = 1f // seconds of this step not lived yet
        while (left > 0f && at < stages.size) {
            val s = stages[at]
            if (waited < s.waitS) {
                waited++
                break
            }
            val room = s.path.length - along
            val go = s.mps * left
            if (go < room) {
                along += go
                left = 0f
            } else {
                left -= room / s.mps
                at++; along = 0f; waited = 0
            }
        }
        if (at >= stages.size) {
            done = true
            stages.lastOrNull()?.let { it.path.at(it.path.length, p); e = p[0]; n = p[1] }
            return
        }
        val s = stages[at]
        place()
        if (turn == 0 && s.ski && s.path.length >= Rules.NAV_SIM_DETOUR_MIN_LEG_M && along >= s.path.length * Rules.NAV_SIM_DETOUR_AT) {
            // sideways: at a right angle to the way the run goes here
            s.path.at((along + Rules.NAV_NODE_STEP_M).coerceAtMost(s.path.length), p)
            val de = p[0] - e; val dn = p[1] - n
            val len = sqrt(de * de + dn * dn)
            if (len > 0f) {
                turnE = -dn / len; turnN = de / len
                turn = 1; turnS = 0
            }
        }
    }

    private fun place() {
        val s = stages.getOrNull(at) ?: return
        s.path.at(along, p)
        e = p[0]; n = p[1]
    }

    private fun stagesOf(route: NavRoute): List<Stage> {
        val out = ArrayList<Stage>()
        for (leg in route.legs) {
            leg.approachPath?.let { if (it.length > 0f) out.add(Stage(it, Rules.NAV_JOIN_MPS, 0, false)) }
            if (leg.path.length <= 0f) continue
            if (leg.isLift) out.add(Stage(leg.path, if (leg.rideMps > 0f) leg.rideMps else Rules.LIFT_MPS.toFloat(), Rules.NAV_SIM_QUEUE_S, false))
            else out.add(Stage(leg.path, SKI_MPS, 0, true))
        }
        route.finishPath?.let { if (it.length > 0f) out.add(Stage(it, Rules.NAV_JOIN_MPS, 0, false)) }
        return out
    }

    private fun line(e0: Float, n0: Float, e1: Float, n1: Float): Polyline? {
        val xy = intArrayOf(Math.round(e0), Math.round(n0), Math.round(e1), Math.round(n1))
        return if (xy[0] == xy[2] && xy[1] == xy[3]) null else Polyline(xy)
    }

    companion object {
        /** Skiing at the pace the plan counts with, so a simulated trip takes the minutes the plan showed. */
        val SKI_MPS: Float = (1000.0 / (Rules.NAV_PACE_MIN_PER_KM * 60.0)).toFloat()
    }
}
