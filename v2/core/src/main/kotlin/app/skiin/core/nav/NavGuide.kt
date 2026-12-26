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
) {
    val hasPosition: Boolean get() = !meE.isNaN()
}

/**
 * Guidance along a route from start to arrival: follows the skier with a [RouteTracker], and when they leave
 * the route plans a whole new one from where they are, at the same level and of the same kind, and follows that.
 * It never raises the level by itself. It is fed positions and the clock, and answers with what to say; what to
 * show is read with [snap]. No Android, no threads: call it from the one thread that handles positions.
 */
class NavGuide(
    private val planner: NavPlanner,
    route: NavRoute,
    level: Level,
    val kind: OptionKind,
    private val cond: NavConditions = NavConditions(),
) {
    var route: NavRoute = route
        private set
    var tracker = RouteTracker(route)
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
        if (blocked) {
            // still no way: look again once the skier has moved on
            if (SiteNet.dist(fix.e, fix.n, triedE, triedN) >= Rules.RUN_SNAP_M.toFloat()) return replan(fix.tMs, fix.e, fix.n)
            return emptyList()
        }
        val events = tracker.onFix(fix.tMs, fix.e, fix.n)
        val out = ArrayList(said(fix.tMs, events))
        if (events.any { it is NavEvent.OffRoute }) out += replan(fix.tMs, fix.e, fix.n)
        return out
    }

    /** The clock moved without a position: nothing is said, but notices end and "הגעת" ends. */
    fun onTime(nowMs: Long) {
        if (notice != null && nowMs >= noticeUntilMs) notice = null
    }

    /**
     * A whole new route from a place, at the level and of the kind that were chosen. When there is none inside
     * the level the old route is gone and the question of [blocked] is up; nothing harder is taken unasked.
     */
    fun replan(tMs: Long, e: Float, n: Float): List<VoicePrompt> {
        triedE = e; triedN = n
        val from = NavEnd(route.from.name, route.from.nameHe, e, n)
        val found = planner.replan(from, route.to, level, kind, tMs, cond)
        val next = found.route
        if (next == null) {
            blocked = true
            harder = found.aboveLevel
            return emptyList()
        }
        return take(tMs, next)
    }

    /** "המשך ברמה גבוהה יותר": the skier agreed to the harder way that was offered. */
    fun acceptHarder(tMs: Long): List<VoicePrompt> {
        val next = harder ?: return emptyList()
        level = raised(level, next)
        return take(tMs, next)
    }

    private fun take(tMs: Long, next: NavRoute): List<VoicePrompt> {
        route = next
        tracker = RouteTracker(next)
        blocked = false; harder = null
        replans++
        notice = GuideNotice.OFF_ROUTE
        noticeUntilMs = tMs + Rules.NAV_NOTICE_MS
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
