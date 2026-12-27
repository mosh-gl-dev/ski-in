package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Place

/** The three ways the plan screen offers: "הכי קל", "הכי מהיר", "הכי פחות רכבלים". */
enum class OptionKind { EASIEST, FASTEST, FEWEST_LIFTS }

/** The one warning tag a plan card may carry, in the order of the spec: the first that applies is shown. */
enum class OptionTag {
    /** Not the easiest, and harder than the chosen level: the card does not open. */
    ABOVE_LEVEL,
    /** The easiest at "רק כחולים" still has a harder leg: "אין דרך שכולה כחולה". */
    NO_ALL_BLUE_WAY,
    /** The easiest at "עד אדום" still has a black leg: "אין דרך בלי מסלול שחור". */
    NO_WAY_WITHOUT_BLACK,
    /** A lift that is reached shortly before it closes: [RouteOption.tagLeg] says which and when. */
    LIFT_CLOSING,
    /** A busy lift: [RouteOption.tagLeg]. */
    LIFT_BUSY,
    /** A black run, at the level "הכול": [RouteOption.tagLeg]. */
    BLACK_RUN,
}

/** One plan card: a route, the names it goes by (two when two searches gave the same route), and its tags. */
class RouteOption(
    val kinds: List<OptionKind>,
    val route: NavRoute,
    /** Has a leg harder than the chosen level. */
    val aboveLevel: Boolean,
    /** "מומלץ": the easiest, inside the level. */
    val recommended: Boolean,
    /** The card can be opened and navigation started with it. */
    val canOpen: Boolean,
    val tag: OptionTag?,
    /** Index in the route's legs of the leg the tag is about, -1 when it is about the whole route. */
    val tagLeg: Int,
)

/** Why there are no options. */
enum class NoRoute {
    /** The start is farther than the snap distance from every run and station. */
    START_OFF_MAP,
    /** "הנקודה לא על מסלול". */
    DESTINATION_OFF_MAP,
    /** "לא מצאנו דרך ליעד הזה עכשיו". */
    NO_WAY,
}

/** What the plan screen shows: up to three options, the easiest first, or the reason there is none. */
class Plan(val options: List<RouteOption>, val noRoute: NoRoute?)

/** A new route during guidance, or what stands in its way. */
class Replan(
    /** A whole new route from where the skier is, inside the level. */
    val route: NavRoute?,
    /** No way inside the level, but this one exists above it: offered, never taken without the skier saying so. */
    val aboveLevel: NavRoute?,
)

/**
 * Plans whole routes inside one site: the options of the plan screen, and a single new route when the
 * skier left the old one. Everything is computed on the phone from the [SiteNet] and what the server last said.
 *
 * [closedNow] gives the ids of the runs and lifts whose state is not "open" right now (the site channel, spec 12):
 * every plan and every new route leaves them out (spec 04, "רכבל או מסלול גלישה שמצבו אינו 'פתוח' ... אינם נכללים
 * בחישוב"; spec 10, "מצב מסלול או רכבל"), on top of [NavConditions.closed] of the call. It is asked on every plan, so
 * a closure that arrives during guidance counts from the next new route on. Called from any thread.
 *
 * [hours] gives the closing hours of the lifts today (the site state's `"hours"`, decision 113), null while there are
 * none: asked on every plan like [closedNow], they become [NavConditions.closesAtMs] for every lift the call's own
 * conditions give no time for, so a lift reached after it closes is left out and one reached shortly before is warned
 * of ("רכבל [קוד] נסגר ב-"); guidance asks [closingAtMs] for the lifts ahead. It comes before [closedNow] so that the
 * callers that pass the closures as a trailing lambda keep doing so.
 */
class NavPlanner(
    val net: SiteNet,
    private val hours: () -> ClosingHours? = { null },
    private val closedNow: () -> Set<String> = { emptySet() },
) {
    private val router = Router(net)
    /** Every lift of the network, once. */
    private val liftIds: List<String> = net.rides.map { it.lift.id }.distinct()

    fun endAt(e: Float, n: Float, name: String = ""): NavEnd = NavEnd(name, null, e, n)
    fun endOf(place: Place): NavEnd = NavEnd(place.name, place.he, place.e.toFloat(), place.n.toFloat())

    /** The bottom station of a lift; null when the lift is not in the network. */
    fun endOfLift(liftId: String): NavEnd? {
        val node = net.liftBottom(liftId)
        if (node < 0) return null
        val f = net.lines[net.nodeLine[node]].lift!!
        return NavEnd(f.name ?: f.ref ?: "", f.he, net.nodeE[node], net.nodeN[node], liftId)
    }

    /** The network node an end snaps to, -1 when it is off the map. */
    fun nodeOf(end: NavEnd): Int =
        end.liftId?.let { net.liftBottom(it) } ?: net.nearest(end.e, end.n, Rules.NAV_POINT_SNAP_M)

    fun plan(from: NavEnd, to: NavEnd, level: Level, nowMs: Long, cond0: NavConditions = NavConditions()): Plan {
        val cond = withClosures(cond0, nowMs)
        val start = nodeOf(from)
        if (start < 0) return Plan(emptyList(), NoRoute.START_OFF_MAP)
        val targets = targetsOf(to) ?: return Plan(emptyList(), NoRoute.DESTINATION_OFF_MAP)
        val easiest = easiest(from, to, start, targets, nowMs, cond) ?: return Plan(emptyList(), NoRoute.NO_WAY)
        val searched = listOf(OptionKind.FASTEST to Goal.TIME, OptionKind.FEWEST_LIFTS to Goal.LIFTS).mapNotNull { (kind, goal) ->
            val r = route(from, to, start, targets, level.maxRank, goal, nowMs, cond)
                ?: route(from, to, start, targets, Level.ANY.maxRank, goal, nowMs, cond)
            r?.let { kind to it }
        }
        // The search counts seconds and the steps between lines; the cards show whole minutes of the legs only.
        // A name goes to the route that deserves it by what its card shows, so "fastest" never shows more minutes.
        val pool = listOf(easiest) + searched.map { it.second }
        val found = ArrayList<Pair<OptionKind, NavRoute>>()
        found.add(OptionKind.EASIEST to easiest)
        for ((kind, mine) in searched) {
            val order = if (kind == OptionKind.FASTEST) compareBy<NavRoute> { it.totalMinutes } else compareBy({ it.liftCount }, { it.totalMinutes })
            val rivals = pool.filter { mine.hardestRank > level.maxRank || it.hardestRank <= level.maxRank }
            found.add(kind to rivals.fold(mine) { best, r -> if (order.compare(r, best) < 0) r else best })
        }
        // a route that two searches found is one card with both names
        val cards = ArrayList<Pair<MutableList<OptionKind>, NavRoute>>()
        for ((kind, r) in found) {
            val same = cards.firstOrNull { it.second.signature == r.signature }
            if (same != null) same.first.add(kind) else cards.add(mutableListOf(kind) to r)
        }
        return Plan(cards.map { (kinds, r) -> option(kinds, r, level) }, null)
    }

    /** A whole new route from where the skier is now, of the kind and level that were chosen. */
    fun replan(from: NavEnd, to: NavEnd, level: Level, kind: OptionKind, nowMs: Long, cond0: NavConditions = NavConditions()): Replan {
        val cond = withClosures(cond0, nowMs)
        val start = nodeOf(from)
        val targets = targetsOf(to)
        if (start < 0 || targets == null) return Replan(null, null)
        val inside = when (kind) {
            OptionKind.EASIEST -> easiest(from, to, start, targets, nowMs, cond)?.takeIf { it.hardestRank <= level.maxRank }
            OptionKind.FASTEST -> route(from, to, start, targets, level.maxRank, Goal.TIME, nowMs, cond)
            OptionKind.FEWEST_LIFTS -> route(from, to, start, targets, level.maxRank, Goal.LIFTS, nowMs, cond)
        }
        if (inside != null) return Replan(inside, null)
        return Replan(null, easiest(from, to, start, targets, nowMs, cond))
    }

    /**
     * [cond] with the runs and lifts that are closed now added to its own closures, and the closing hours of the day of
     * [nowMs] added for the lifts it has no time for.
     */
    private fun withClosures(cond: NavConditions, nowMs: Long): NavConditions {
        val now = try { closedNow() } catch (_: Exception) { emptySet() }
        val h = closingHours()
        if (now.isEmpty() && h == null) return cond
        var closes = cond.closesAtMs
        if (h != null) {
            val add = HashMap<String, Long>()
            for (id in liftIds) if (id !in closes) h.closesAtMs(id, nowMs)?.let { add[id] = it }
            if (add.isNotEmpty()) closes = closes + add
        }
        return NavConditions(cond.closed + now, cond.queues, closes)
    }

    private fun closingHours(): ClosingHours? = try { hours()?.takeIf { !it.isEmpty } } catch (_: Exception) { null }

    /** When the lift [liftId] stops taking people on the day of [nowMs] by the closing hours, epoch ms; null when unknown. */
    fun closingAtMs(liftId: String, nowMs: Long): Long? = closingHours()?.closesAtMs(liftId, nowMs)

    /** The ids of the runs and lifts left out of planning now: those of [closedNow]. */
    fun closures(): Set<String> = try { closedNow() } catch (_: Exception) { emptySet() }

    /** Nodes that can be reached from an end with everything open: for "which lifts can I get to" lists. */
    fun reachableFrom(end: NavEnd): BooleanArray? = nodeOf(end).takeIf { it >= 0 }?.let { router.reachable(it) }

    private fun targetsOf(to: NavEnd): List<Int>? {
        val node = nodeOf(to)
        if (node < 0) return null
        return (net.within(net.nodeE[node], net.nodeN[node], Rules.NAV_ARRIVE_M) + node).distinct()
    }

    /** The route whose hardest leg is the lowest possible, with the fewest metres at that grade. */
    private fun easiest(from: NavEnd, to: NavEnd, start: Int, targets: List<Int>, nowMs: Long, cond: NavConditions): NavRoute? {
        for (rank in 0..Level.ANY.maxRank) {
            // all blue: there is no hard part to keep short, so the quickest all-blue way
            route(from, to, start, targets, rank, if (rank == 0) Goal.TIME else Goal.HARD_METERS, nowMs, cond)?.let { return it }
        }
        return null
    }

    private fun route(from: NavEnd, to: NavEnd, start: Int, targets: List<Int>, maxRank: Int, goal: Goal, nowMs: Long, cond: NavConditions): NavRoute? {
        val edges = router.search(start, targets, maxRank, goal, nowMs, cond) ?: return null
        return router.route(from, to, start, edges, nowMs, cond)
    }

    private fun option(kinds: List<OptionKind>, r: NavRoute, level: Level): RouteOption {
        val easiest = OptionKind.EASIEST in kinds
        val above = r.hardestRank > level.maxRank
        var leg = -1
        val tag = when {
            above && !easiest -> OptionTag.ABOVE_LEVEL
            above && level == Level.BLUE_ONLY -> OptionTag.NO_ALL_BLUE_WAY
            above -> OptionTag.NO_WAY_WITHOUT_BLACK
            r.legs.indexOfFirst { it.closingAtMs != null }.also { leg = it } >= 0 -> OptionTag.LIFT_CLOSING
            r.legs.indexOfFirst { it.busy }.also { leg = it } >= 0 -> OptionTag.LIFT_BUSY
            level == Level.ANY && r.legs.indexOfFirst { it.grade == Grade.BLACK }.also { leg = it } >= 0 -> OptionTag.BLACK_RUN
            else -> null
        }
        return RouteOption(kinds, r, above, easiest && !above, easiest || !above, tag, if (tag == null) -1 else leg)
    }
}
