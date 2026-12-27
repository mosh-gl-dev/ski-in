package app.skiin.core.nav

import app.skiin.core.Rules

/**
 * One position as guidance takes it: site metres, the clock of whoever feeds it (the phone's, or the
 * simulation's), and the accuracy the phone claims. A position from anything but the satellites is given
 * an accuracy no position is usable with.
 */
class GuideFix(val tMs: Long, val e: Float, val n: Float, val accuracyM: Float) {
    /** "מיקום שמיש": only such a position moves the route on or can say the skier left it. */
    val usable: Boolean get() = accuracyM <= Rules.USABLE_ACCURACY_M
}

/** The strip shown over the route map for [Rules.NAV_NOTICE_MS] after the route was replaced. */
enum class GuideNotice {
    /** "יצאת מהמסלול · זה המסלול החדש, מהמקום שבו אתה עכשיו" */
    OFF_ROUTE,
    /** "היעד זז, המסלול עודכן": the friend the route leads to moved more than [Rules.NAV_FRIEND_MOVED_M] (spec 04). */
    DEST_MOVED,
    /**
     * "המסלול השתנה · רכבל [קוד] סגור. זה המסלול החדש" (or "מסלול [קוד] סגור" for a run): a lift or run ahead closed,
     * or is reached only after its lift stops, and a whole new route replaced the old one (spec 04).
     * [GuideSnap.closedSign] and [GuideSnap.closedLift] say which.
     */
    CLOSED,
}

/**
 * Everything the guidance screen, the notification and the tests read at one moment. Immutable, so it can be
 * handed from the thread that handles positions to the screen.
 */
class GuideSnap(
    val route: NavRoute,
    /** Index of the current leg, from 0; every leg before it is done. */
    val current: Int,
    /** How much of the current leg is behind, 0..1. */
    val fraction: Float,
    val remaining: Remaining,
    val arrivalMs: Long,
    val notice: GuideNotice?,
    /** "מיקום משוער". */
    val estimated: Boolean,
    /** "מחפש מיקום": no usable position for [Rules.NAV_NO_FIX_MS]. */
    val searching: Boolean,
    val arrived: Boolean,
    /** The skier left the route and there is no way inside the level from here ("אין דרך מכאן ליעד ברמה שבחרת"). */
    val blocked: Boolean,
    /** When [blocked]: the way above the level that "המשך ברמה גבוהה יותר" takes; null when there is none at all. */
    val harder: NavRoute?,
    /** The leg the warning row is about, -1 when none. */
    val warningLeg: Int,
    /** Where the skier was last seen, site metres; NaN before the first position. */
    val meE: Float,
    val meN: Float,
    /** Which legs the strip shows. */
    val window: LegWindow,
    /** When the destination is a friend: their point now, site metres (it moves less than a new route needs); NaN otherwise. */
    val friendE: Float = Float.NaN,
    val friendN: Float = Float.NaN,
    /** When [notice] is [GuideNotice.CLOSED]: the sign of what closed, and whether it is a lift (else a run). */
    val closedSign: String = "",
    val closedLift: Boolean = true,
) {
    val hasPosition: Boolean get() = !meE.isNaN()
}

/**
 * Guidance along a route from start to arrival: follows the skier with a [RouteTracker], and when they leave
 * the route plans a whole new one from where they are, at the same level and of the same kind, and follows that.
 * It never raises the level by itself. It is fed positions and the clock, and answers with what to say; what to
 * show is read with [snap]. No Android, no threads: call it from the one thread that handles positions.
 *
 * [toFriend]: the destination is a friend of the group (spec 04). Their live point is handed in with [onFriend];
 * when it is more than [Rules.NAV_FRIEND_MOVED_M] from the point the route leads to, a whole new route is planned to
 * it, at most once in [Rules.NAV_FRIEND_RETARGET_GAP_MS], and "היעד זז, המסלול עודכן" is shown. Arriving is a usable
 * position within [Rules.NAV_ARRIVE_M] of their point now, not the end of the route.
 *
 * Closures (spec 04, "רכבל או מסלול גלישה בהמשך שנסגר"): a run or lift ahead that the planner's closures (the site
 * channel) or [NavConditions.closed] say is shut, or a lift ahead that would be reached after
 * [NavConditions.closesAtMs], replaces the route with a whole new one from where the skier is, at the same level and
 * of the same kind, once it has stayed so for [Rules.NAV_CLOSED_SETTLE_MS] ([ClosureWatch]). What is behind the
 * skier, the run they are skiing and the lift they ride do not count. The planning is split in three
 * ([closureAhead], [planClosure], [closed]) so that it can run off the thread of guidance; [onClosures] does all three.
 *
 * [planLater]: the new routes of leaving the route, of a new try while [blocked], and of a friend who moved are not
 * planned inside [onFix] and [onFriend] either, which on a big site takes long enough to stall the thread of guidance.
 * They are asked for ([RouteAsk]), taken by whoever runs the planning ([nextAsk], at most one out at a time), planned
 * anywhere ([planRoute]) and handed back ([replanned]); an answer that went stale meanwhile is dropped. Without it
 * (the tests, the screenshots) all of that happens at once, inside the call that asked.
 */
class NavGuide(
    private val planner: NavPlanner,
    route: NavRoute,
    level: Level,
    val kind: OptionKind,
    private val cond: NavConditions = NavConditions(),
    val toFriend: Boolean = false,
    val planLater: Boolean = false,
) {
    var route: NavRoute = route
        private set
    var tracker = RouteTracker(route, arriveAtEnd = !toFriend)
        private set

    /** The friend's point now, site metres: where the route leads until a first point is handed in. */
    private var friendE = route.to.e
    private var friendN = route.to.n
    /** The friend's point the current route was planned to. */
    private var aimE = route.to.e
    private var aimN = route.to.n
    private var retargetedMs = Long.MIN_VALUE
    /** The last usable position: a new route for a friend who moved starts there. */
    private var usableE = Float.NaN
    private var usableN = Float.NaN
    /** What made [blocked] come up, so that taking the harder way tells the same thing. */
    private var blockedBy = GuideNotice.OFF_ROUTE

    /** How many times the route was replaced because the friend it leads to moved. */
    var retargets = 0
        private set

    /** The level new routes are planned at: the chosen one, raised to what the skier agreed to ski. */
    var level: Level = raised(level, route)
        private set

    /** How many times the route was replaced because the skier left it. */
    var replans = 0
        private set
    var blocked = false
        private set
    var harder: NavRoute? = null
        private set

    private var notice: GuideNotice? = null
    private var noticeUntilMs = 0L
    private var arrivedAtMs = -1L
    private var lastUsableMs = Long.MIN_VALUE
    private var startedMs = Long.MIN_VALUE
    private var meE = Float.NaN
    private var meN = Float.NaN
    private var triedE = Float.NaN
    private var triedN = Float.NaN
    private var offSaidMs = Long.MIN_VALUE

    /** When each prompt was last said, by what it says. It outlives a re-plan, which starts a new [RouteTracker]. */
    private val saidAt = HashMap<String, Long>()

    /** When the opening prompt of the current route ("מתחילים", "יצאת מהמסלול. מסלול חדש") was said. */
    private var openedMs = Long.MIN_VALUE

    private val watch = ClosureWatch()
    /** The closure that last replaced the route (or put up the question of [blocked]): its sign and whether it is a lift. */
    private var closedSign = ""
    private var closedLift = true
    private var closedSaidMs = Long.MIN_VALUE
    /**
     * While the question of [blocked] is up for a closure seen on a lift: that lift, until the skier is away from its
     * line. The line is no place to plan from (it would snap to a run passing under it, or to nothing and lose the
     * offer of the harder way), so no new try is made while on it.
     */
    private var blockedRide: Leg? = null

    /** How many times the route was replaced because a run or lift ahead closed. */
    var closureReroutes = 0
        private set

    /**
     * The new route asked for and not answered yet (only with [planLater]). Leaving the route replaces an ask that is
     * waiting or being planned; nothing else asks while one is open, so there is never a storm of plannings.
     */
    private var asked: RouteAsk? = null
    /** [asked] was handed out by [nextAsk] and has not come back. */
    private var askOut = false
    /**
     * A planning of leaving the route failed (it threw): the tracker of the old route is finished and will not ask
     * again, so the next usable position [Rules.RUN_SNAP_M] from where it was asked asks again, as a new try of
     * [blocked] does. What the new route is to be told with.
     */
    private var owed: GuideNotice? = null

    /** A new route has been asked for and is not answered yet: the screen still shows the old one. */
    val replanPending: Boolean get() = asked != null

    /** Guidance is over: "הגעת" was shown for [Rules.NAV_ARRIVED_SHOW_MS]. */
    fun ended(nowMs: Long): Boolean = arrivedAtMs >= 0 && nowMs - arrivedAtMs >= Rules.NAV_ARRIVED_SHOW_MS

    /** Guidance begins: the opening prompt. */
    fun start(tMs: Long): List<VoicePrompt> {
        startedMs = tMs
        val out = said(tMs, tracker.start(tMs))
        if (out.isNotEmpty()) openedMs = tMs
        return out
    }

    /** A position arrived. A position that is not usable only moves the marker. */
    fun onFix(fix: GuideFix): List<VoicePrompt> {
        meE = fix.e; meN = fix.n
        if (!fix.usable) return emptyList()
        lastUsableMs = fix.tMs
        usableE = fix.e; usableN = fix.n
        // at the friend, wherever on the route that is (spec 04: 30 m from their point now)
        if (toFriend && !tracker.arrived && SiteNet.dist(fix.e, fix.n, friendE, friendN) <= Rules.NAV_ARRIVE_M) {
            blocked = false; harder = null
            return said(fix.tMs, tracker.arrive(fix.tMs))
        }
        if (blocked || owed != null) {
            // still no way (or the last try failed): look again once the skier has moved on, not while a try is open
            if (asked == null && !stillOnBlockedRide(fix.e, fix.n) && SiteNet.dist(fix.e, fix.n, triedE, triedN) >= Rules.RUN_SNAP_M.toFloat()) {
                val why = owed ?: blockedBy
                owed = null
                return ask(fix.tMs, fix.e, fix.n, why)
            }
            followFriend(fix.tMs)
            return emptyList()
        }
        val events = tracker.onFix(fix.tMs, fix.e, fix.n)
        val out = ArrayList(said(fix.tMs, events))
        if (events.any { it is NavEvent.OffRoute }) out += ask(fix.tMs, fix.e, fix.n, GuideNotice.OFF_ROUTE)
        // a move of the friend that came inside the gap is taken once the gap is over
        else followFriend(fix.tMs)
        return out
    }

    /**
     * The friend the route leads to is at ([e], [n]) now, site metres (only when [toFriend]). When they moved far
     * enough the route is replaced (or, when no way inside the level leads there, the question of [blocked] is put
     * up); nothing is said for that, the spec's prompts have none for it, the change is shown
     * ([GuideNotice.DEST_MOVED]). When they came to within [Rules.NAV_ARRIVE_M] of where I was last seen, by a usable
     * position not older than [Rules.NAV_NO_FIX_MS], I arrived: the skier who stopped and waits for the friend gets
     * "הגעת" when the friend comes, not at their next position. Answers what to say.
     * A friend who stops sharing is simply no longer handed in: guidance goes on to the last point seen.
     */
    fun onFriend(tMs: Long, e: Float, n: Float): List<VoicePrompt> {
        if (!toFriend || e.isNaN() || n.isNaN() || tracker.arrived) return emptyList()
        friendE = e; friendN = n
        if (!usableE.isNaN() && tMs - lastUsableMs < Rules.NAV_NO_FIX_MS && SiteNet.dist(usableE, usableN, e, n) <= Rules.NAV_ARRIVE_M) {
            blocked = false; harder = null
            return said(tMs, tracker.arrive(tMs))
        }
        followFriend(tMs)
        return emptyList()
    }

    /**
     * [onFriend] for the tests: true when it replaced the route or put up a new question of [blocked]. What an
     * arrival would say is dropped, so guidance itself calls [onFriend].
     */
    internal fun friendAt(tMs: Long, e: Float, n: Float): Boolean {
        val before = route
        val above = harder
        onFriend(tMs, e, n)
        return route !== before || (blocked && harder !== above)
    }

    /** Where new routes go: the friend's point now, under the destination's name; else the destination. */
    private fun destination(): NavEnd =
        if (toFriend) NavEnd(route.to.name, route.to.nameHe, friendE, friendN, route.to.liftId) else route.to

    private fun followFriend(tMs: Long) {
        // a new route asked for already goes to where they are now
        if (!toFriend || tracker.arrived || asked != null) return
        if (SiteNet.dist(friendE, friendN, aimE, aimN) <= Rules.NAV_FRIEND_MOVED_M) return
        if (retargetedMs != Long.MIN_VALUE && tMs - retargetedMs < Rules.NAV_FRIEND_RETARGET_GAP_MS) return
        // tried now, found or not: the next try waits for the gap as well
        retargetedMs = tMs
        val (fromE, fromN) = here()
        ask(tMs, fromE, fromN, GuideNotice.DEST_MOVED, friendMove = true)
    }

    /**
     * Asks for a whole new route from ([e], [n]) to the destination now, at the level and of the kind that were chosen,
     * told with [why]. With [planLater] it only waits for [nextAsk] (replacing what waited); else it is planned and
     * taken at once, and what to say comes back.
     */
    private fun ask(tMs: Long, e: Float, n: Float, why: GuideNotice, friendMove: Boolean = false): List<VoicePrompt> {
        // a friend's move that finds no way at all leaves the next try of [blocked] where it was ([answer] moves it
        // only when this ask puts the question up)
        if (!friendMove) { triedE = e; triedN = n }
        val a = RouteAsk(route, NavEnd(route.from.name, route.from.nameHe, e, n), destination(), level, kind, tMs, why, friendMove)
        if (planLater) {
            asked = a
            askOut = false
            return emptyList()
        }
        asked = null
        return answer(tMs, a, planRoute(a))
    }

    /** The new route to plan now: once per ask, and null while the open one is being planned or there is none. */
    fun nextAsk(): RouteAsk? {
        val a = asked ?: return null
        if (askOut) return null
        askOut = true
        return a
    }

    /** Plans [ask]. Touches nothing of this guidance, so it may run on any thread. */
    fun planRoute(ask: RouteAsk): Replan = planner.replan(ask.from, ask.to, ask.level, ask.kind, ask.tMs, cond)

    /**
     * The planning of [ask] came back with [found] (null: it failed). Dropped when a newer ask replaced it, when the
     * route was replaced meanwhile ("המשך ברמה גבוהה יותר") or when the skier arrived; else taken as [onFix] would have
     * taken it at once. A failed planning of leaving the route is asked again from the next usable position
     * [Rules.RUN_SNAP_M] away; a failed one for a friend who moved, after the gap.
     */
    fun replanned(tMs: Long, ask: RouteAsk, found: Replan?): List<VoicePrompt> {
        if (ask !== asked) return emptyList()
        asked = null
        askOut = false
        if (ask.route !== route || tracker.arrived) return emptyList()
        if (found == null) {
            if (!ask.friendMove) owed = ask.why
            return emptyList()
        }
        return answer(tMs, ask, found)
    }

    /**
     * Takes what the planning of [ask] found. With no way inside the level the old route is gone and the question of
     * [blocked] is up; nothing harder is taken unasked. For a friend who moved and has no way to them at all (off the
     * runs, out of the site) the old route stays, tried again after the gap.
     */
    private fun answer(tMs: Long, ask: RouteAsk, found: Replan): List<VoicePrompt> {
        val next = found.route
        if (next == null && ask.friendMove && found.aboveLevel == null) return emptyList()
        // to a friend: the route now leads where they were when it was asked for
        if (toFriend) { aimE = ask.to.e; aimN = ask.to.n }
        if (next == null) {
            blocked = true
            harder = found.aboveLevel
            blockedBy = ask.why
            // the next try waits until the skier is RUN_SNAP_M from where this one was planned
            triedE = ask.from.e; triedN = ask.from.n
            return emptyList()
        }
        return take(tMs, next, ask.why)
    }

    /** The clock moved without a position: nothing is said, but notices end and "הגעת" ends. */
    fun onTime(nowMs: Long) {
        if (notice != null && nowMs >= noticeUntilMs) notice = null
    }

    /**
     * A whole new route from a place, at the level and of the kind that were chosen, planned and taken at once on
     * this thread, whatever [planLater] says (an ask still open is dropped). When there is none inside the level the
     * old route is gone and the question of [blocked] is up; nothing harder is taken unasked. To a friend: to where
     * they are now, so the new route needs no second change for their move.
     */
    fun replan(tMs: Long, e: Float, n: Float): List<VoicePrompt> {
        triedE = e; triedN = n
        asked = null
        askOut = false
        val a = RouteAsk(route, NavEnd(route.from.name, route.from.nameHe, e, n), destination(), level, kind, tMs, GuideNotice.OFF_ROUTE)
        return answer(tMs, a, planRoute(a))
    }

    /** "המשך ברמה גבוהה יותר": the skier agreed to the harder way that was offered. */
    fun acceptHarder(tMs: Long): List<VoicePrompt> {
        val next = harder ?: return emptyList()
        level = raised(level, next)
        return take(tMs, next, blockedBy)
    }

    /**
     * Looks at the closures ahead (cheap: call it every tick and whenever the site's state changes). Null while
     * nothing ahead has stayed closed for [Rules.NAV_CLOSED_SETTLE_MS], or while the route is over or blocked, or while
     * a new route asked for by [onFix] is open (it leaves out what is closed now anyway); else what to plan, for
     * [planClosure].
     */
    fun closureAhead(tMs: Long): ClosureAsk? {
        if (tracker.arrived || blocked || asked != null || owed != null || route.legs.isEmpty()) return null
        val shut = shutAhead(tMs)
        val settled = watch.settled(tMs, shut.keys)
        if (settled.isEmpty()) return null
        val legs = route.legs
        val j = (firstAhead() until legs.size).first { legs[it].id in settled }
        val to = destination()
        val keep = if (tracker.riding) legs[tracker.current] else null
        val from = if (keep != null) {
            // on the lift there is no other way: the new one starts where it ends
            val p = keep.points
            NavEnd(route.from.name, route.from.nameHe, p[p.size - 2].toFloat(), p[p.size - 1].toFloat())
        } else {
            val (e, n) = here()
            NavEnd(route.from.name, route.from.nameHe, e, n)
        }
        return ClosureAsk(route, legs[j], from, to, level, kind, keep, tMs, settled)
    }

    /**
     * Plans the new route of [ask]. Touches nothing of this guidance, so it may run on any thread. A lift the skier
     * rides stays the first leg of the new route, so the tracker does not take them for gone off it.
     */
    fun planClosure(ask: ClosureAsk): Replan {
        val left = if (ask.shut.isEmpty()) cond else NavConditions(cond.closed + ask.shut, cond.queues, cond.closesAtMs)
        val found = planner.replan(ask.from, ask.to, ask.level, ask.kind, ask.tMs, left)
        val keep = ask.keep ?: return found
        fun kept(r: NavRoute?) = r?.let { NavRoute(NavEnd(ask.from.name, ask.from.nameHe, keep.points[0].toFloat(), keep.points[1].toFloat()), it.to, listOf(keep) + it.legs, it.finish) }
        return Replan(kept(found.route), kept(found.aboveLevel))
    }

    /**
     * The planning of [ask] came back with [found]: the new route is taken and "רכבל [קוד] סגור. מסלול חדש" said.
     * Dropped when the route was replaced meanwhile, or when what closed has opened again (a flap during the
     * planning); a closure still there is asked again at the next look. With no way inside the level the question
     * of [blocked] is put up, as after leaving the route; nothing harder is taken unasked. Dropped as well when the
     * skier left the route meanwhile: the new route of that ([RouteAsk]) starts where they are now.
     */
    fun closed(tMs: Long, ask: ClosureAsk, found: Replan): List<VoicePrompt> {
        if (ask.route !== route || blocked || asked != null || owed != null || tracker.arrived) return emptyList()
        if (ask.leg.id !in shutAhead(tMs)) return emptyList()
        // planned to keep the lift under the skier, who got off it meanwhile (or planned from here, and they got on
        // one): stale, asked again at the next look
        val riddenNow = if (tracker.riding) route.legs[tracker.current] else null
        if (ask.keep !== riddenNow) return emptyList()
        watch.clear()
        closedSign = ask.leg.sign
        closedLift = ask.leg.isLift
        triedE = ask.from.e; triedN = ask.from.n
        if (toFriend) { aimE = ask.to.e; aimN = ask.to.n }
        val next = found.route
        if (next == null) {
            blocked = true
            harder = found.aboveLevel
            blockedBy = GuideNotice.CLOSED
            blockedRide = ask.keep
            return emptyList()
        }
        return take(tMs, next, GuideNotice.CLOSED)
    }

    /** [closureAhead], [planClosure] and [closed] in one go, on this thread. */
    fun onClosures(tMs: Long): List<VoicePrompt> {
        val ask = closureAhead(tMs) ?: return emptyList()
        return closed(tMs, ask, planClosure(ask))
    }

    /**
     * The first leg a closure can still matter for: the current lift while its ride has not begun (the skier waits
     * at it), else the leg after the current one. The run being skied is not turned away from: the skier is on it.
     */
    private fun firstAhead(): Int {
        val t = tracker
        val cur = route.legs.getOrNull(t.current) ?: return route.legs.size
        return if (cur.isLift && !t.riding) t.current else t.current + 1
    }

    /**
     * The legs ahead that are shut now, by id, with the leg: closed by the site channel or by the call's conditions,
     * or a lift that the skier would reach later than it closes: [NavConditions.closesAtMs] of the call, else the
     * planner's closing hours ([NavPlanner.closingAtMs]).
     */
    private fun shutAhead(tMs: Long): Map<String, Leg> {
        val legs = route.legs
        val first = firstAhead()
        if (first >= legs.size) return emptyMap()
        val closedNow = planner.closures()
        val out = LinkedHashMap<String, Leg>()
        for (j in first until legs.size) {
            val l = legs[j]
            val closes = if (l.isLift) cond.closesAtMs[l.id] ?: planner.closingAtMs(l.id, tMs) else null
            val shut = l.id in closedNow || l.id in cond.closed ||
                (closes != null && tMs + tracker.minutesTo(j) * 60_000L > closes)
            if (shut) out.putIfAbsent(l.id, l)
        }
        return out
    }

    /**
     * [blockedRide] may still be under the skier at ([e], [n]): they are near its line. Past its top that ends once
     * they are [Rules.NAV_OFF_ROUTE_M] from the top station, and the next try (planned from the top) waits for
     * [Rules.RUN_SNAP_M] from there anyway.
     */
    private fun stillOnBlockedRide(e: Float, n: Float): Boolean {
        val lift = blockedRide ?: return false
        if (lift.path.near(e, n, FloatArray(1)) > Rules.NAV_OFF_ROUTE_M) blockedRide = null
        return blockedRide != null
    }

    /** Where the skier is for a new route: the last usable position, else the last one at all, else the route's start. */
    private fun here(): Pair<Float, Float> = when {
        !usableE.isNaN() -> usableE to usableN
        !meE.isNaN() -> meE to meN
        else -> route.from.e to route.from.n
    }

    private fun take(tMs: Long, next: NavRoute, why: GuideNotice): List<VoicePrompt> {
        route = next
        val old = tracker
        tracker = RouteTracker(next, arriveAtEnd = !toFriend)
        // a new route that keeps the lift being ridden (a closure seen on it) goes on with the ride
        tracker.goOnRiding(old)
        blocked = false; harder = null; blockedRide = null; owed = null
        // what was asked for the old route is not wanted any more; its answer, should one come, is dropped
        asked = null; askOut = false
        notice = why
        noticeUntilMs = tMs + Rules.NAV_NOTICE_MS
        if (why == GuideNotice.DEST_MOVED) {
            // shown, not said: the prompts of spec 04 are those of its table and nothing else
            retargets++
            return emptyList()
        }
        if (why == GuideNotice.CLOSED) {
            closureReroutes++
            // spec 04: a prompt of the same kind is not said again within 60 s; the strip is shown for both
            if (closedSaidMs != Long.MIN_VALUE && tMs - closedSaidMs < Rules.NAV_PROMPT_REPEAT_MS) return emptyList()
            closedSaidMs = tMs
            openedMs = tMs
            return listOf(VoicePrompt.closedNew(next, closedSign, closedLift))
        }
        replans++
        // two departures within the repeat time are spoken of once; the strip is shown for both
        if (offSaidMs != Long.MIN_VALUE && tMs - offSaidMs < Rules.NAV_PROMPT_REPEAT_MS) return emptyList()
        offSaidMs = tMs
        openedMs = tMs
        return listOf(VoicePrompt.offRouteNew(next))
    }

    /**
     * What of [events] is really said. Two things the tracker of one route cannot know are dropped here: a prompt
     * that says the same as one said less than [Rules.NAV_PROMPT_REPEAT_MS] ago on the route this one replaced,
     * and the end of the first leg while the opening prompt, which has just named that leg and the one after it,
     * is still being spoken (a newer prompt would cut it off).
     */
    private fun said(tMs: Long, events: List<NavEvent>): List<VoicePrompt> {
        if (events.any { it is NavEvent.Arrived }) {
            arrivedAtMs = tMs
            // arrived: a new route asked for is no longer wanted
            asked = null; askOut = false; owed = null
        }
        val first = route.legs.firstOrNull()
        return events.filterIsInstance<NavEvent.Say>().map { it.prompt }.filter { p ->
            val legEnd = p.kind in LEG_END
            if (legEnd && p.first === first && openedMs != Long.MIN_VALUE && tMs - openedMs < Rules.NAV_PROMPT_MAX_MS) return@filter false
            if (!legEnd) return@filter true
            val key = "${p.kind}|${p.first?.id}|${p.second?.id}|${p.stage}"
            val before = saidAt[key]
            if (before != null && tMs - before < Rules.NAV_PROMPT_REPEAT_MS) return@filter false
            saidAt[key] = tMs
            true
        }
    }

    fun snap(nowMs: Long): GuideSnap {
        onTime(nowMs)
        val t = tracker
        val since = if (lastUsableMs == Long.MIN_VALUE) startedMs else lastUsableMs
        val searching = !t.arrived && (t.searching || (since != Long.MIN_VALUE && nowMs - since >= Rules.NAV_NO_FIX_MS))
        return GuideSnap(
            route, t.current, t.fraction, t.remaining(), t.arrivalMs(nowMs), notice, t.estimated, searching, t.arrived,
            blocked, harder, if (t.arrived) -1 else t.warningLeg(), meE, meN, LegWindow.go(route.legs.size, t.current),
            if (toFriend) friendE else Float.NaN, if (toFriend) friendN else Float.NaN,
            closedSign, closedLift,
        )
    }

    private companion object {
        /** The prompts before the end of a leg. */
        val LEG_END = setOf(
            PromptKind.RUN_END_LIFT, PromptKind.RUN_END_RUN, PromptKind.LIFT_END_RUN, PromptKind.LIFT_END_LIFT, PromptKind.LAST_LEG_END,
        )

        /** The lowest level that allows everything on [route], and never below [level]. */
        fun raised(level: Level, route: NavRoute): Level =
            Level.entries.firstOrNull { it.maxRank >= route.hardestRank && it.maxRank >= level.maxRank } ?: Level.ANY
    }
}
