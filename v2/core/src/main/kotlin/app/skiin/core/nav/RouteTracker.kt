package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [Rules.RUN_SNAP_M] in the single precision the network is kept in. */
private const val RUN_SNAP = Rules.RUN_SNAP_M.toFloat()

/** What happened on the route, for the guidance screen, the notification and the voice. */
sealed class NavEvent {
    /** Leg [index] (from 0) became the current one and every leg before it is done. */
    class LegStarted(val index: Int, val estimated: Boolean) : NavEvent()

    /** Speak this now (if the voice is on); it is never repeated by the tracker. */
    class Say(val prompt: VoicePrompt) : NavEvent()

    /** The skier left the route: plan a new one from here. [wrongLiftId]: a ride began on a lift that is not on the way. */
    class OffRoute(val wrongLiftId: String?) : NavEvent()

    object Arrived : NavEvent()
}

/** The four sums under the route during guidance: over what is left, the rest of the current leg included. */
class Remaining(val minutes: Int, val skiMeters: Float, val lifts: Int, val hardest: Grade?)

/**
 * Follows a skier along a [NavRoute]: which leg is the current one, how far along it they are, when to speak,
 * and whether they left the route. It is fed only positions that are usable and confirmed (in site metres),
 * the rides the live tracking opens and closes, and the altitude; it holds no speed and gives none.
 * Legs only move forward. After [NavEvent.OffRoute] or [NavEvent.Arrived] it is finished.
 * Not safe for use from several threads: call it from the one thread that handles positions.
 * [arriveAtEnd]: arriving is reaching the end of the route; false when the destination moves (a friend), and then
 * whoever follows it says when the skier arrived ([arrive]).
 */
class RouteTracker(val route: NavRoute, private val arriveAtEnd: Boolean = true) {
    private val legs = route.legs

    /** Index of the current leg, from 0. */
    var current = 0
        private set
    /** How much of the current leg is behind, 0..1. */
    var fraction = 0f
        private set
    /** The place on the route comes from the altitude, not from a position ("מיקום משוער"). */
    var estimated = false
        private set
    /** The altitude fits neither the current leg nor the change to the next ("מחפש מיקום"). */
    var searching = false
        private set
    var arrived = false
        private set
    var offRoute = false
        private set

    /** The ride of the current lift leg has begun, so its wait is behind. */
    private var rideStarted = false
    /** The live tracking says a ride on a lift of the route is going on. */
    private var rideOpen = false
    private var lastFixMs = Long.MIN_VALUE
    private var nextSince = -1L
    private var laterLeg = -1
    private var laterSince = -1L
    private var offSince = -1L
    private var lastFarMs = -1L
    private var lowAlt = Float.NaN
    private val recent = ArrayDeque<FloatArray>() // t (seconds from the first fix), e, n
    private var t0 = Long.MIN_VALUE
    private val spoken = HashSet<Int>()
    private val saidAt = HashMap<String, Long>()
    private val along = FloatArray(1)

    private val finished: Boolean get() = arrived || offRoute

    /** Guidance begins: the opening prompt. */
    fun start(tMs: Long): List<NavEvent> {
        val ev = ArrayList<NavEvent>()
        say(tMs, VoicePrompt.start(route), ev)
        return ev
    }

    /** A usable, confirmed position. */
    fun onFix(tMs: Long, e: Float, n: Float): List<NavEvent> {
        val ev = ArrayList<NavEvent>()
        if (finished) return ev
        lastFixMs = tMs
        estimated = false; searching = false
        val standing = standing(tMs, e, n)

        val last = legs.lastOrNull()
        if (arriveAtEnd && current >= legs.size - 1) {
            val endE = last?.points?.let { it[it.size - 2].toFloat() } ?: route.to.e
            val endN = last?.points?.let { it[it.size - 1].toFloat() } ?: route.to.n
            if (min(SiteNet.dist(e, n, route.to.e, route.to.n), SiteNet.dist(e, n, endE, endN)) <= Rules.NAV_ARRIVE_M) {
                arrived = true
                fraction = 1f
                ev.add(NavEvent.Say(VoicePrompt(PromptKind.ARRIVED, destination = route.to)))
                ev.add(NavEvent.Arrived)
                return ev
            }
        }
        if (legs.isEmpty()) return ev

        var cur = legs[current]
        var dCur = cur.path.near(e, n, along)
        var alongCur = along[0]
        val next = legs.getOrNull(current + 1)
        var dNext = Float.MAX_VALUE
        // the end of this leg is spoken of before the next one takes over (a run often ends at the station itself)
        progress(cur, dCur, alongCur, e, n)
        prompts(tMs, ev)

        // ---- a later leg becomes the current one
        var moved = false
        if (next != null) {
            dNext = next.path.near(e, n, along)
            if (next.isLift) {
                if (SiteNet.dist(e, n, next.points[0].toFloat(), next.points[1].toFloat()) <= Rules.NAV_STATION_M) moved = true
            } else {
                val pastEnd = alongCur >= cur.path.length - Rules.NAV_NODE_STEP_M
                if (dNext <= RUN_SNAP && (dNext + Rules.NAV_CLEARLY_NEARER_M < dCur || pastEnd)) {
                    if (nextSince < 0) nextSince = tMs
                    if (tMs - nextSince >= Rules.NAV_NEXT_LEG_SNAP_MS) moved = true
                } else nextSince = -1
            }
            if (moved) advance(current + 1, false, ev)
        }
        if (!moved) {
            var on = -1
            for (j in current + 2 until legs.size) {
                if (legs[j].isLift) continue
                val d = legs[j].path.near(e, n, along)
                if (d <= RUN_SNAP && d + Rules.NAV_CLEARLY_NEARER_M < min(dCur, dNext)) {
                    on = j
                    break
                }
            }
            if (on < 0 || on != laterLeg) {
                laterLeg = on; laterSince = if (on < 0) -1 else tMs
            } else if (tMs - laterSince >= Rules.NAV_NEXT_LEG_SNAP_MS) {
                advance(on, false, ev)
                moved = true
            }
        }
        if (moved) {
            cur = legs[current]
            dCur = cur.path.near(e, n, along)
            alongCur = along[0]
            dNext = legs.getOrNull(current + 1)?.path?.near(e, n, along) ?: Float.MAX_VALUE
        }

        progress(cur, dCur, alongCur, e, n)

        // ---- off the route?
        val far = dCur > Rules.NAV_OFF_ROUTE_M && dNext > Rules.NAV_OFF_ROUTE_M && !betweenLegs(e, n)
        if (!far || rideOpen || standing || nearStation(e, n)) {
            offSince = -1
        } else {
            if (offSince < 0 || tMs - lastFarMs > Rules.NAV_OFF_ROUTE_MS) offSince = tMs
            lastFarMs = tMs
            if (tMs - offSince >= Rules.NAV_OFF_ROUTE_MS) {
                offRoute = true
                ev.add(NavEvent.OffRoute(null))
                return ev
            }
        }
        prompts(tMs, ev)
        return ev
    }

    /** How far along the current leg a position is; it only ever grows. */
    private fun progress(cur: Leg, dCur: Float, alongCur: Float, e: Float, n: Float) {
        if (dCur > (if (cur.isLift) Rules.NAV_OFF_ROUTE_M else RUN_SNAP) || cur.path.length <= 0f) return
        fraction = max(fraction, (alongCur / cur.path.length).coerceIn(0f, 1f))
        if (cur.isLift && SiteNet.dist(e, n, cur.points[0].toFloat(), cur.points[1].toFloat()) > Rules.NAV_STATION_M) rideStarted = true
    }

    /**
     * The skier arrived, wherever on the route they are: the destination is a friend and a usable position is near
     * their point now (spec 04, "ליעד שהוא חבר: 30 מ׳ ממיקומו הנוכחי"). Said once, like arriving at the end.
     * Also after [NavEvent.OffRoute]: a skier who left the route and found no new one still arrives when they reach
     * the friend.
     */
    fun arrive(tMs: Long): List<NavEvent> {
        val ev = ArrayList<NavEvent>()
        if (arrived) return ev
        offRoute = false
        arrived = true
        fraction = 1f
        estimated = false; searching = false
        say(tMs, VoicePrompt(PromptKind.ARRIVED, destination = route.to), ev)
        ev.add(NavEvent.Arrived)
        return ev
    }

    /** The live tracking opened ([opened]) or ended a ride on a lift. */
    fun onRide(tMs: Long, liftId: String, opened: Boolean): List<NavEvent> {
        val ev = ArrayList<NavEvent>()
        if (finished || legs.isEmpty()) return ev
        if (opened) {
            val j = (current until legs.size).firstOrNull { legs[it].isLift && legs[it].id == liftId }
            if (j == null) {
                offRoute = true
                ev.add(NavEvent.OffRoute(liftId))
                return ev
            }
            if (j > current) advance(j, false, ev)
            rideOpen = true; rideStarted = true
        } else if (legs[current].isLift && legs[current].id == liftId) {
            rideOpen = false
            if (current + 1 < legs.size) advance(current + 1, false, ev) else fraction = 1f
        }
        prompts(tMs, ev)
        return ev
    }

    /**
     * The calibrated altitude, in the same metres as the legs' heights. It moves the route on only while there
     * has been no usable position for [Rules.NAV_NO_FIX_MS]; such a move is an estimate and is never "off route".
     */
    fun onAltitude(tMs: Long, h: Float): List<NavEvent> {
        val ev = ArrayList<NavEvent>()
        if (finished || legs.isEmpty() || h.isNaN()) return ev
        if (lastFixMs != Long.MIN_VALUE && tMs - lastFixMs < Rules.NAV_NO_FIX_MS) return ev
        val cur = legs[current]
        if (cur.startH.isNaN() || cur.endH.isNaN()) return ev
        val next = legs.getOrNull(current + 1)
        val span = cur.endH - cur.startH
        if (cur.isLift) {
            searching = false; estimated = true
            if (abs(span) > 1f) fraction = max(fraction, ((h - cur.startH) / span).coerceIn(0f, 1f))
            if (abs(h - cur.startH) >= Rules.NAV_ALT_BOARD_RISE_M) rideStarted = true
            val atEnd = if (cur.down) h <= cur.endH + Rules.NAV_ALT_LIFT_TOP_M else h >= cur.endH - Rules.NAV_ALT_LIFT_TOP_M
            if (atEnd) {
                if (next != null) advance(current + 1, true, ev) else fraction = 1f
            }
        } else {
            if (next != null && next.isLift && !next.down && abs(h - cur.endH) <= Rules.NAV_ALT_MATCH_M) {
                lowAlt = if (lowAlt.isNaN()) h else min(lowAlt, h)
            }
            if (!lowAlt.isNaN() && h - lowAlt >= Rules.NAV_ALT_BOARD_RISE_M) {
                advance(current + 1, true, ev)
                rideStarted = true
            } else if (h < cur.endH - Rules.NAV_ALT_MATCH_M || h > cur.startH + Rules.NAV_ALT_MATCH_M) {
                searching = true
                return ev
            } else {
                searching = false; estimated = true
                if (span < -1f) fraction = max(fraction, ((h - cur.startH) / span).coerceIn(0f, 1f))
            }
        }
        prompts(tMs, ev)
        return ev
    }

    /** What is left, the rest of the current leg included. */
    fun remaining(): Remaining {
        if (arrived || legs.isEmpty()) return Remaining(0, 0f, 0, null)
        val cur = legs[current]
        var minutes = (cur.minutes * (1f - fraction)).roundToInt() + if (cur.isLift && !rideStarted) cur.waitMinutes else 0
        var ski = if (cur.isLift) 0f else cur.meters * (1f - fraction)
        for (j in current + 1 until legs.size) {
            minutes += legs[j].minutes + legs[j].waitMinutes
            if (!legs[j].isLift) ski += legs[j].meters
        }
        val left = legs.subList(current, legs.size)
        return Remaining(
            minutes, ski, left.count { it.isLift },
            left.mapNotNull { it.grade }.maxWithOrNull(compareBy({ it.rank }, { it != Grade.LINK })),
        )
    }

    fun arrivalMs(nowMs: Long): Long = nowMs + remaining().minutes * 60_000L

    /** The ride of the current leg, a lift, has begun: the skier is on it and can no longer take another way. */
    val riding: Boolean get() = !finished && legs.isNotEmpty() && legs[current].isLift && rideStarted

    /**
     * This route keeps the lift that [old] was riding as its first leg, the very same leg (a closure ahead, seen on
     * the lift): the ride goes on where it was. Without this the lift would wait for a position to count as begun
     * again, which in a gondola may not come for minutes, and meanwhile it would count as still ahead (its closing
     * would turn the skier away from the lift they sit on) and its wait would be counted again.
     */
    internal fun goOnRiding(old: RouteTracker) {
        if (current != 0 || legs.isEmpty() || !old.riding || old.legs[old.current] !== legs[0]) return
        rideStarted = true
        rideOpen = old.rideOpen
        fraction = old.fraction
        estimated = old.estimated
    }

    /**
     * Whole minutes from now until leg [j] begins, counted like [remaining]: the rest of the current leg, its wait
     * while the ride has not begun, and every leg in between. 0 for the current leg and any leg before it.
     */
    fun minutesTo(j: Int): Int {
        if (j <= current || legs.isEmpty()) return 0
        val cur = legs[current]
        var minutes = (cur.minutes * (1f - fraction)).roundToInt() + if (cur.isLift && !rideStarted) cur.waitMinutes else 0
        for (k in current + 1 until min(j, legs.size)) minutes += legs[k].minutes + legs[k].waitMinutes
        return minutes
    }

    /** The leg the warning row is about: the earliest leg not yet done that closes soon or is busy; -1 when none. */
    fun warningLeg(): Int = (current until legs.size).firstOrNull {
        legs[it].closingAtMs != null || (legs[it].busy && !(it == current && rideStarted))
    } ?: -1

    private fun advance(to: Int, byAltitude: Boolean, ev: MutableList<NavEvent>) {
        current = to
        fraction = 0f
        estimated = byAltitude; searching = false
        rideStarted = false; rideOpen = false
        nextSince = -1; laterLeg = -1; laterSince = -1; offSince = -1
        lowAlt = Float.NaN
        ev.add(NavEvent.LegStarted(to, byAltitude))
    }

    /** The prompts before the end of the current leg: each once, and on entering a leg shorter than the lead. */
    private fun prompts(tMs: Long, ev: MutableList<NavEvent>) {
        if (searching || finished) return
        val cur = legs[current]
        val left = cur.path.length * (1f - fraction)
        if (cur.isLift) {
            if (left / cur.rideMps <= Rules.NAV_PROMPT_LIFT_S && spoken.add(current * 4)) say(tMs, VoicePrompt.legEnd(route, current, 0), ev)
            return
        }
        if (left <= Rules.NAV_PROMPT_FIRST_M && spoken.add(current * 4 + 1)) {
            say(tMs, VoicePrompt.legEnd(route, current, 1), ev)
            // a leg that starts inside the second lead gets the one prompt
            if (left <= Rules.NAV_PROMPT_SECOND_M) spoken.add(current * 4 + 2)
        } else if (left <= Rules.NAV_PROMPT_SECOND_M && spoken.add(current * 4 + 2)) {
            say(tMs, VoicePrompt.legEnd(route, current, 2), ev)
        }
    }

    /** The same prompt is not spoken twice within [Rules.NAV_PROMPT_REPEAT_MS]. */
    private fun say(tMs: Long, p: VoicePrompt, ev: MutableList<NavEvent>) {
        val key = "${p.kind}|${p.first?.id}|${p.second?.id}|${p.stage}"
        val before = saidAt[key]
        if (before != null && tMs - before < Rules.NAV_PROMPT_REPEAT_MS) return
        saidAt[key] = tMs
        ev.add(NavEvent.Say(p))
    }

    /** On the way from the leg before to the current leg, from it to the next, or from the last leg to the destination. */
    private fun betweenLegs(e: Float, n: Float): Boolean {
        val ways = listOf(
            legs[current].approachPath, legs.getOrNull(current + 1)?.approachPath,
            if (current == legs.size - 1) route.finishPath else null,
        )
        return ways.any { it != null && it.near(e, n, along) <= Rules.NAV_OFF_ROUTE_M }
    }

    private fun nearStation(e: Float, n: Float): Boolean = legs.any {
        it.isLift && (
            SiteNet.dist(e, n, it.points[0].toFloat(), it.points[1].toFloat()) <= Rules.NAV_STATION_M ||
                SiteNet.dist(e, n, it.points[it.points.size - 2].toFloat(), it.points[it.points.size - 1].toFloat()) <= Rules.NAV_STATION_M
            )
    }

    /** Hardly moved over the off-route window: the mean over the window, never a momentary speed. */
    private fun standing(tMs: Long, e: Float, n: Float): Boolean {
        if (t0 == Long.MIN_VALUE) t0 = tMs
        val t = (tMs - t0) / 1000f
        while (recent.isNotEmpty() && t - recent.first()[0] > Rules.NAV_OFF_ROUTE_MS / 1000f) recent.removeFirst()
        recent.addLast(floatArrayOf(t, e, n))
        val old = recent.first()
        val dt = t - old[0]
        if (dt < Rules.NAV_OFF_ROUTE_MS / 2000f) return false
        return SiteNet.dist(e, n, old[1], old[2]) < Rules.STOP_SPEED_MPS * dt
    }
}
