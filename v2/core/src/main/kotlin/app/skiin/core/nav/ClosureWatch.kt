package app.skiin.core.nav

import app.skiin.core.Rules

/**
 * Settles the closures ahead on a route before guidance acts on them: an id counts only once it has been closed
 * without a break for [Rules.NAV_CLOSED_SETTLE_MS]. A state that flaps (closed, open, closed again within seconds,
 * or the state kept from yesterday that a fresh one replaces a moment later) starts its count again, so it never
 * replaces the route on its own. Fed the clock of guidance; no threads.
 */
class ClosureWatch(private val settleMs: Long = Rules.NAV_CLOSED_SETTLE_MS) {
    /** id -> since when it has been closed without a break. */
    private val since = HashMap<String, Long>()

    /** The ids of [closedNow] that have stayed closed for the settle time; an id missing from it starts again. */
    fun settled(tMs: Long, closedNow: Set<String>): Set<String> {
        since.keys.retainAll(closedNow)
        for (id in closedNow) since.putIfAbsent(id, tMs)
        return since.filterValues { tMs - it >= settleMs }.keys
    }

    fun clear() = since.clear()
}

/**
 * A new route that a closure ahead calls for ([NavGuide.closureAhead]): everything the planning needs, so it can run
 * on another thread ([NavGuide.planClosure]) and come back to the thread of guidance ([NavGuide.closed]).
 */
class ClosureAsk internal constructor(
    /** The route it was asked for: a result for a route that has been replaced meanwhile is dropped. */
    val route: NavRoute,
    /** The first leg ahead that closed, or that is reached only after its lift stops; it names the change. */
    val leg: Leg,
    val from: NavEnd,
    val to: NavEnd,
    val level: Level,
    val kind: OptionKind,
    /** The lift the skier rides now: kept as the first leg, and the new way is planned from its top station. */
    val keep: Leg?,
    val tMs: Long,
    /**
     * Every id ahead that has settled as shut. The planning leaves them out itself: a lift reached too late by the
     * whole minutes of the route may still be in time by the planner's seconds, and a new route through it would be
     * replaced again and again.
     */
    val shut: Set<String> = emptySet(),
)
