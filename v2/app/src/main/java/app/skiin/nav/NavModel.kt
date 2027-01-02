package app.skiin.nav

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.NavPlanner
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.Plan
import app.skiin.core.nav.RouteOption
import app.skiin.core.nav.SiteNet
import app.skiin.core.nav.asGround
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.site.SiteChannel

/** What a line of the destination list is. The list is grouped by it, in this order. */
enum class TargetKind { LIFT, FOOD, TOILETS, VILLAGE, PEAK, OTHER }

/**
 * The quick destinations of the plan screen, in the order of the row. "חבר" is shown only to someone in a group
 * (spec 04); it and "למלון" have no kind of target of the map behind them.
 */
enum class Quick(val kind: TargetKind?) { FRIEND(null), FOOD(TargetKind.FOOD), LIFT(TargetKind.LIFT), TOILETS(TargetKind.TOILETS), HOTEL(null) }

/** One line of the destination list: a lift (its bottom station) or a place of the map. */
class NavTarget(
    /** The id in the site document, `lift:a1` or `place:alpenhaus`. */
    val id: String,
    val kind: TargetKind,
    val title: String,
    /** A lift's code, as on its sign. */
    val sign: String?,
    val end: NavEnd,
    /** False for a place farther from every run and station than the snap distance: it cannot be navigated to. */
    val onMap: Boolean,
)

/** One site ready for planning: its network and everything in it that can be a start or a destination. */
class NavSite(val doc: SiteDoc, val planner: NavPlanner, val targets: List<NavTarget>) {
    fun target(id: String?): NavTarget? = if (id == null) null else targets.firstOrNull { it.id == id }

    companion object {
        /** Builds the network of [doc]. Some tenths of a second for a big site: call it off the main thread. */
        fun build(doc: SiteDoc, heights: Heights?): NavSite {
            // runs and lifts the site channel says are not open are never part of a route (spec 04, spec 12), and a lift
            // reached after its closing time neither (decision 135)
            val planner = NavPlanner(SiteNet(doc, heights?.asGround()), hours = { SiteChannel.closingHours(doc) }) { SiteChannel.closedIds(doc) }
            // lifts by their codes (A1, A2, B1 ...), those without a code after them; places by name inside their kind
            val out = ArrayList<NavTarget>()
            for (l in doc.lifts) {
                if (!l.open) continue
                val end = planner.endOfLift(l.id) ?: continue
                out.add(NavTarget(l.id, TargetKind.LIFT, l.he ?: l.name ?: l.ref ?: l.id, l.ref, end, true))
            }
            for (p in doc.places) {
                val end = planner.endOf(p)
                val kind = when (p.kind) {
                    "food" -> TargetKind.FOOD
                    "toilets", "wc" -> TargetKind.TOILETS
                    "village" -> TargetKind.VILLAGE
                    "peak" -> TargetKind.PEAK
                    else -> TargetKind.OTHER
                }
                out.add(NavTarget(p.id, kind, p.he ?: p.name, null, end, planner.nodeOf(end) >= 0))
            }
            return NavSite(doc, planner, out.sortedWith(compareBy({ it.kind }, { it.kind == TargetKind.LIFT && it.sign == null }, { it.sign?.length ?: 0 }, { it.sign ?: it.title })))
        }
    }
}

/**
 * What the user has chosen for a way on the mountain: from where, to where, at which level, and the route that
 * is drawn on the map. It lives in the shell, so the plan screen, the destination list and the map see the same.
 */
class NavModel {
    var site by mutableStateOf<NavSite?>(null)
        private set
    /** Null: from my position. */
    var from by mutableStateOf<NavTarget?>(null)
    var to by mutableStateOf<NavTarget?>(null)
    /** The friend [to] leads to, when the destination is one; null for a place of the map. */
    var friend by mutableStateOf<FriendDest?>(null)
        private set
    /** The quick destination the current one was picked through; it is the chip that is marked. */
    var quick by mutableStateOf<Quick?>(null)
    var level by mutableStateOf(Level.UP_TO_RED)
    /** The level saved from the last time was put into [level]; done once. */
    var levelRestored = false
    /** The card that is open on the plan screen, by the first of its names. */
    var opened by mutableStateOf(OptionKind.EASIEST)
    /** The route drawn on the map, and the destination it leads to. */
    var shown by mutableStateOf<NavRoute?>(null)
        private set
    private var shownKind = OptionKind.EASIEST
    private var shownFromMe = false

    /**
     * A new network: the map document changed (the quick edit loop). The chosen ends are found again by id, and
     * the shown route is planned again on the new map, from where it started; it goes away when it no longer exists.
     */
    fun use(next: NavSite, nowMs: Long) {
        val old = shown
        site = next
        from = again(from, next)
        to = friend?.let { FriendTargets.target(it, next) } ?: again(to, next)
        val dest = to
        // a route from my position starts again where it started; one from a chosen point, at that point
        val start = if (shownFromMe) old?.from else from?.end
        shown = if (old == null || dest == null || start == null) null
        else next.planner.plan(start, dest.end, level, nowMs).options.firstOrNull { shownKind in it.kinds && it.canOpen }?.route
    }

    /**
     * [t] on the new map [next], found by id. A friend's point that "swap" made a fixed end is no target of the map:
     * it is kept where it is and snapped to the new network.
     */
    private fun again(t: NavTarget?, next: NavSite): NavTarget? {
        if (t == null) return null
        next.target(t.id)?.let { return it }
        if (!t.id.startsWith(FriendTargets.ID_PREFIX) && !t.id.startsWith(app.skiin.map.PickedPoint.ID_PREFIX)) return null
        return NavTarget(t.id, t.kind, t.title, t.sign, t.end, next.planner.nodeOf(t.end) >= 0)
    }

    /** The card that is open: the one the user opened when it can be, else the first that can. */
    fun openOption(plan: Plan?): RouteOption? {
        val options = plan?.options ?: return null
        return options.firstOrNull { opened in it.kinds && it.canOpen } ?: options.firstOrNull { it.canOpen }
    }

    fun show(option: RouteOption) {
        shown = option.route
        shownKind = option.kinds.first()
        shownFromMe = from == null
    }

    fun clear() {
        shown = null
    }

    /**
     * Start and destination change places. When the start is my position, [mine] is the point it stands at
     * now: it becomes the destination, a fixed point of the map from then on.
     */
    fun swap(mine: NavTarget? = null) {
        val a = from ?: mine ?: return
        val b = to ?: return
        from = b
        to = a
        quick = null
        // the friend's point becomes a fixed start; it no longer follows them
        friend = null
    }

    /** The picked destination; [through] is the quick destination it came from, if any. */
    fun pickTo(target: NavTarget, through: Quick? = null) {
        to = target
        quick = through
        friend = null
    }

    /**
     * "נווט אל [שם]" and the list of "חבר" (spec 04, 05): the destination is the friend's last point. It can be
     * called before the network is built; the destination is put on the map as soon as it is ([use]).
     */
    fun pickFriend(f: FriendDest) {
        friend = f
        quick = Quick.FRIEND
        to = site?.let { FriendTargets.target(f, it) }
    }

    /**
     * The friend who is the destination has a new point [now]: the destination follows when they moved more than
     * [FriendTargets.MOVED_M] (spec 04), which plans the options again. A friend who stops sharing sends no point,
     * so the destination stays at the last one seen.
     */
    fun followFriend(now: FriendDest) {
        val was = friend ?: return
        if (was.id != now.id || !FriendTargets.moved(was, now)) return
        friend = now
        to = site?.let { FriendTargets.target(now, it) }
    }
}
