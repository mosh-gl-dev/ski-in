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
 */
class NavGuide(
    private val planner: NavPlanner,
    route: NavRoute,
    level: Level,
    val kind: OptionKind,
    private val cond: NavConditions = NavConditions(),
    val toFriend: Boolean = false,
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
        if (blocked) {
            // still no way: look again once the skier has moved on
            if (SiteNet.dist(fix.e, fix.n, triedE, triedN) >= Rules.RUN_SNAP_M.toFloat()) return replan(fix.tMs, fix.e, fix.n, blockedBy)
            followFriend(fix.tMs)
            return emptyList()
        }
        val events = tracker.onFix(fix.tMs, fix.e, fix.n)
        val out = ArrayList(said(fix.tMs, events))
        if (events.any { it is NavEvent.OffRoute }) out += replan(fix.tMs, fix.e, fix.n)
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

    private fun followFriend(tMs: Long): Boolean {
        if (!toFriend || tracker.arrived) return false
        if (SiteNet.dist(friendE, friendN, aimE, aimN) <= Rules.NAV_FRIEND_MOVED_M) return false
        if (retargetedMs != Long.MIN_VALUE && tMs - retargetedMs < Rules.NAV_FRIEND_RETARGET_GAP_MS) return false
        // tried now, found or not: the next try waits for the gap as well
        retargetedMs = tMs
        val fromE: Float; val fromN: Float
        when {
            !usableE.isNaN() -> { fromE = usableE; fromN = usableN }
            !meE.isNaN() -> { fromE = meE; fromN = meN }
            else -> { fromE = route.from.e; fromN = route.from.n }
        }
        val found = planner.replan(NavEnd(route.from.name, route.from.nameHe, fromE, fromN), destination(), level, kind, tMs, cond)
        val next = found.route
        if (next == null) {
            // no way to them at all just now (off the runs, out of the site): the old route stays, tried again later
            val above = found.aboveLevel ?: return false
            aimE = friendE; aimN = friendN
            triedE = fromE; triedN = fromN
            blocked = true; harder = above; blockedBy = GuideNotice.DEST_MOVED
            return true
        }
        aimE = friendE; aimN = friendN
        take(tMs, next, GuideNotice.DEST_MOVED)
        return true
    }

    /** The clock moved without a position: nothing is said, but notices end and "הגעת" ends. */
    fun onTime(nowMs: Long) {
        if (notice != null && nowMs >= noticeUntilMs) notice = null
    }

    /**
     * A whole new route from a place, at the level and of the kind that were chosen. When there is none inside
     * the level the old route is gone and the question of [blocked] is up; nothing harder is taken unasked.
     */
    fun replan(tMs: Long, e: Float, n: Float): List<VoicePrompt> = replan(tMs, e, n, GuideNotice.OFF_ROUTE)

    /** [why]: what the new route is told with; a question still open tells what first put it up. */
    private fun replan(tMs: Long, e: Float, n: Float, why: GuideNotice): List<VoicePrompt> {
        triedE = e; triedN = n
        val from = NavEnd(route.from.name, route.from.nameHe, e, n)
        // to a friend: to where they are now, so the new route needs no second change for their move
        val to = destination()
        if (toFriend) { aimE = friendE; aimN = friendN }
        val found = planner.replan(from, to, level, kind, tMs, cond)
        val next = found.route
        if (next == null) {
            blocked = true
            harder = found.aboveLevel
            blockedBy = why
            return emptyList()
        }
        return take(tMs, next, why)
    }

    /** "המשך ברמה גבוהה יותר": the skier agreed to the harder way that was offered. */
    fun acceptHarder(tMs: Long): List<VoicePrompt> {
        val next = harder ?: return emptyList()
        level = raised(level, next)
        return take(tMs, next, blockedBy)
    }

    private fun take(tMs: Long, next: NavRoute, why: GuideNotice): List<VoicePrompt> {
        route = next
        tracker = RouteTracker(next, arriveAtEnd = !toFriend)
        blocked = false; harder = null
        notice = why
        noticeUntilMs = tMs + Rules.NAV_NOTICE_MS
        if (why == GuideNotice.DEST_MOVED) {
            // shown, not said: the prompts of spec 04 are those of its table and nothing else
            retargets++
            return emptyList()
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
        if (events.any { it is NavEvent.Arrived }) arrivedAtMs = tMs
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
