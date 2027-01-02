package app.skiin.nav

import app.skiin.transfer.HotelPoints
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.Plan
import app.skiin.group.GroupRepo
import app.skiin.map.KeepGroupLive
import app.skiin.map.KeepMapLoaded
import app.skiin.map.rememberPlanOnly
import app.skiin.rec.RecState
import app.skiin.ui.Dest
import app.skiin.ui.Ink
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// The routes of navigation: they join the plan screen, the lists, the guidance screen and the simulation to
// the loaded map (ShellState.map), to what was chosen (ShellState.nav) and to the running guidance (NavGuidance).

/**
 * Keeps the navigation network equal to the loaded map: built once per document object, off the main thread.
 * A map file saved on the PC therefore changes the routes as well as the picture.
 */
@Composable
fun KeepNavSite(state: ShellState) {
    KeepMapLoaded(state.map)
    val doc = state.map.loaded?.doc
    val heights = state.map.heights
    LaunchedEffect(doc, heights) {
        if (doc == null || state.nav.site?.doc === doc) return@LaunchedEffect
        val site = withContext(Dispatchers.Default) { NavSite.build(doc, heights) }
        state.nav.use(site, System.currentTimeMillis())
    }
}

/**
 * Where the phone is, as a start of a route on the loaded map; null without a position. The last position of a
 * recording that has stopped is not one: guidance, which gets its positions from the recording, could not follow it.
 */
@Composable
fun myPosition(state: ShellState): NavEnd? {
    val rec by RecState.status.collectAsStateWithLifecycle()
    val doc = state.map.loaded?.doc ?: return null
    val fix = rec.lastFix?.takeIf { rec.running } ?: return null
    val name = stringResource(R.string.nav_my_position)
    // whole steps of the run-snap distance: the options are not planned again for every metre moved
    val step = Rules.RUN_SNAP_M
    val e = Math.round(doc.east(fix.lon) / step) * step
    val n = Math.round(doc.north(fix.lat) / step) * step
    return remember(e, n, name) { NavEnd(name, name, e.toFloat(), n.toFloat()) }
}

/** "תכנון מסלול": plans whenever an end, the level or the map changes, off the main thread. */
@Composable
fun NavPlanRoute(state: ShellState) {
    KeepNavSite(state)
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val nav = state.nav
    if (!nav.levelRestored) {
        nav.levelRestored = true
        Level.entries.firstOrNull { it.name == prefs.navLevel }?.let { nav.level = it }
    }
    // a plan opened from a map in "צפייה" only plans: it neither uses my position nor starts guidance
    val planOnly = rememberPlanOnly(state.map, depth = { state.depth })
    val me = myPosition(state).takeIf { !planOnly }
    val site = nav.site
    KeepGroupLive()
    val group by GroupRepo.state.collectAsStateWithLifecycle()
    val noName = stringResource(R.string.friends_no_name)
    // a friend who is the destination and moves takes the destination along (spec 04)
    // a friend who hides is not followed: the destination stays at the last point that was shared (spec 04)
    val friendNow = nav.friend?.id?.let { FriendTargets.current(it, group, noName) }
    LaunchedEffect(friendNow) {
        if (friendNow != null) nav.followFriend(friendNow)
    }
    // the moment the shown options were planned for: their arrival times are counted from it
    val now = remember(site, nav.from, nav.to, nav.level, me) { System.currentTimeMillis() }
    val from = nav.from?.end ?: me
    val to = nav.to?.end
    val level = nav.level
    // spec 04: the options change within 60 s of a run or lift closing (the site channel brings the closure)
    val siteUi by app.skiin.site.SiteChannel.ui.collectAsStateWithLifecycle()
    val closed = remember(site, siteUi) { site?.planner?.closures() ?: emptySet() }
    // the lifts' closing times come with the same state (decision 135); the same object while they do not change
    val hours = remember(site, siteUi) { site?.let { app.skiin.site.SiteChannel.closingHours(it.doc) } }
    val planned by produceState<Pair<Long, Plan?>?>(null, site, from, to, level, closed, hours) {
        value = null
        value = now to if (site == null || from == null || to == null) null else withContext(Dispatchers.Default) { site.planner.plan(from, to, level, now) }
    }
    val plan = planned?.takeIf { it.first == now }?.second
    val open = nav.openOption(plan)
    val here = stringResource(R.string.nav_point_here)
    NavPlanScreen(
        NavPlanView(
            // a friend chosen before the network was built is the destination already
            from = nav.from?.title, hasPosition = me != null, to = nav.to?.title ?: nav.friend?.name, level = nav.level, plan = plan,
            planning = site == null || (planned?.first != now && to != null && from != null),
            open = open, nowMs = now, quick = nav.quick, friends = group.group != null,
        ),
        NavPlanActions(
            back = { state.back() },
            pickFrom = { state.go(Dest.NavPick(start = true)) },
            pickTo = { state.go(Dest.NavPick(start = false)) },
            swap = { nav.swap(me?.let { NavTarget(HERE_ID, TargetKind.OTHER, here, null, NavEnd(here, here, it.e, it.n), true) }) },
            level = {
                nav.level = it
                prefs.navLevel = it.name
            },
            open = { nav.opened = it },
            show = {
                if (open != null) {
                    nav.show(open)
                    // back to the map this screen was opened from; from "עוד" the map is opened in its place
                    state.back()
                    if (state.top != Dest.DevMap && state.top !is Dest.SiteMap) state.go(Dest.DevMap)
                }
            },
            quick = { q ->
                val hotel = site?.let { s ->
                    val marked = HotelPoints.of(context, s.doc.site)
                    val t = s.target(marked.ifEmpty { prefs.navHotel })?.takeIf { it.onMap }
                    // a hotel kept from before the hotels had a site, found on this site's map, becomes this site's hotel
                    if (marked.isEmpty() && t != null) HotelPoints.adopt(context, s.doc.site, prefs.navHotel)
                    t
                }
                // "למלון" leads to the marked hotel; a second tap on it opens the list to mark another
                if (q == Quick.HOTEL && hotel != null && nav.quick != Quick.HOTEL) nav.pickTo(hotel, Quick.HOTEL)
                else state.go(Dest.NavPick(start = false, quick = q))
            },
            start = {
                val doc = site?.doc
                if (open != null && site != null && doc != null && nav.from == null && !planOnly) {
                    nav.show(open)
                    NavGuidance.start(context, GuideStart(doc, site.planner, open.route, nav.level, open.kinds.first(), friend = nav.friend))
                    // the guidance screen takes the place of this one: back from it leads to where planning began
                    state.back()
                    state.go(Dest.NavGo)
                }
            },
        ),
    )
}

/** The list of lifts and places a start or a destination is picked from; with [quick], the list of that quick destination. */
@Composable
fun NavPickRoute(state: ShellState, start: Boolean, quick: Quick? = null) {
    KeepNavSite(state)
    val nav = state.nav
    if (quick == null) {
        val navSite = nav.site
        val noName = stringResource(R.string.w7_pick_no_name)
        // the point "בחר נקודה במפה" handed back: it is the start or the destination, and the list closes
        LaunchedEffect(navSite) {
            val s = navSite ?: return@LaunchedEffect
            val t = app.skiin.map.PickedPoint.take(s, app.skiin.map.MapSite.current.value, start, noName) ?: return@LaunchedEffect
            if (start) nav.from = t else nav.pickTo(t)
            state.back()
        }
        NavPickScreen(
            stringResource(if (start) R.string.nav_pick_start else R.string.nav_pick_destination),
            // not for a plan opened from a map in "צפייה": it has no position of mine to start from
            nav.site?.targets ?: emptyList(), withMe = start && !state.map.planOnly(state.depth - 1),
            onBack = { state.back() },
            onMe = {
                nav.from = null
                state.back()
            },
            onPick = {
                if (start) nav.from = it else nav.pickTo(it)
                state.back()
            },
            onMap = { state.go(Dest.MapPick(app.skiin.map.MapSite.current.value, app.skiin.map.PickedPoint.purpose(start))) },
        )
        return
    }
    val context = LocalContext.current
    val site = nav.site
    val from = nav.from?.end ?: myPosition(state).takeIf { !state.map.planOnly(state.depth - 1) }
    val level = nav.level
    val title = stringResource(
        when (quick) {
            Quick.FRIEND -> R.string.nav_quick_friend_title
            Quick.FOOD -> R.string.nav_quick_food_title
            Quick.LIFT -> R.string.nav_quick_lift_title
            Quick.TOILETS -> R.string.nav_quick_toilets_title
            Quick.HOTEL -> R.string.nav_quick_hotel_title
        },
    )
    val group = stringResource(
        when (quick) {
            Quick.FRIEND -> R.string.nav_friend_group
            Quick.FOOD -> R.string.nav_pick_food
            Quick.LIFT -> R.string.nav_pick_lifts
            Quick.TOILETS -> R.string.nav_quick_toilets
            Quick.HOTEL -> R.string.nav_quick_hotel_group
        },
    )
    if (quick == Quick.FRIEND) {
        NavFriendRoute(state, title, group, from)
        return
    }
    val lines by produceState<List<QuickLine>?>(null, site, from, level, quick) {
        value = null
        if (site != null) value = withContext(Dispatchers.Default) { QuickLines.of(site, quick, from, level, System.currentTimeMillis()) }
    }
    NavQuickScreen(
        title = title,
        group = group,
        sub = if (quick == Quick.HOTEL) stringResource(R.string.nav_quick_hotel_sub) else null,
        lines = lines,
        onBack = { state.back() },
        onPick = {
            if (quick == Quick.HOTEL) { val s = site; if (s != null) HotelPoints.mark(context, s.doc.site, it.id) else Prefs(context).navHotel = it.id }
            nav.pickTo(it, quick)
            state.back()
        },
    )
}

/** The list of "חבר": the friends of the group, planned to from [from] whenever one of them moves. */
@Composable
private fun NavFriendRoute(state: ShellState, title: String, group: String, from: NavEnd?) {
    KeepGroupLive()
    val nav = state.nav
    val site = nav.site
    val level = nav.level
    val ui by GroupRepo.state.collectAsStateWithLifecycle()
    val noName = stringResource(R.string.friends_no_name)
    val lines by produceState<List<FriendLine>?>(null, site, ui, from, level) {
        if (site != null) value = withContext(Dispatchers.Default) { FriendTargets.lines(site, ui, from, level, System.currentTimeMillis(), noName) }
    }
    NavFriendScreen(title, group, lines, onBack = { state.back() }, onPick = { picked ->
        // the list may be a moment old: a friend who has just hidden is not picked, one who moved is picked where they are now
        val now = FriendTargets.current(picked.id, GroupRepo.state.value, noName) ?: return@NavFriendScreen
        nav.pickFriend(now)
        state.back()
    })
}

/** What the list of a quick destination holds. */
object QuickLines {
    /**
     * The places of [quick] in [site], the nearest in minutes from [from] first; one with no way from there
     * comes last and cannot be picked. Without a start, and for the hotel, they come in the order of the
     * map's list and without minutes. A few milliseconds a place: call it off the main thread.
     */
    fun of(site: NavSite, quick: Quick, from: NavEnd?, level: Level, nowMs: Long): List<QuickLine> {
        val all = site.targets.filter { it.onMap && if (quick == Quick.HOTEL) it.kind != TargetKind.LIFT else it.kind == quick.kind }
        if (quick == Quick.HOTEL || from == null) return all.map { QuickLine(it, null) }
        return all.map { t ->
            // the first option is always the easiest way, the one the plan screen opens
            val minutes = site.planner.plan(from, t.end, level, nowMs).options.firstOrNull()?.route?.totalMinutes
            QuickLine(t, minutes, minutes != null)
        }.sortedBy { it.minutes ?: Int.MAX_VALUE }.take(Rules.NAV_QUICK_SHOWN)
    }
}

/** "הנחיה בזמן גלישה": shows the running guidance, and closes when it ends. */
@Composable
fun NavGoRoute(state: ShellState) {
    KeepMapLoaded(state.map)
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val ui by NavGuidance.ui.collectAsStateWithLifecycle()
    KeepGroupLive()
    val group by GroupRepo.state.collectAsStateWithLifecycle()
    // spec 05: guidance goes on to the last point seen, and says why the friend no longer moves
    val friend = NavGuidance.friend
    // a right-to-left mark first: a name in Latin letters would otherwise turn the whole line left-to-right
    val friendNote = if (friend != null && FriendTargets.stoppedSharing(friend.id, group)) "‏" + stringResource(R.string.nav_friend_stopped, friend.name) else null
    var seen by remember { mutableStateOf(false) }
    val now = ui
    if (now != null) seen = true
    LaunchedEffect(now == null) {
        if (now != null) return@LaunchedEffect
        // guidance that has just been asked for takes a moment to come up; one that was seen and is gone has ended
        if (!seen) delay(Rules.NAV_START_WAIT_MS)
        if (NavGuidance.ui.value == null && state.top == Dest.NavGo) state.back()
    }
    if (now == null) {
        Box(Modifier.fillMaxSize().background(Ink.Bg))
        return
    }
    val doc = state.map.loaded?.doc
    val noName = stringResource(R.string.friends_no_name)
    // "[שם] מחכה ביעד" (spec 04): at the friend's point now when the way leads to one, else at the destination.
    // The group's points carry the real time, also in the simulation.
    val snap = now.snap
    val wall = System.currentTimeMillis()
    val destE = (if (snap.friendE.isNaN()) snap.route.to.e else snap.friendE).toDouble()
    val destN = (if (snap.friendN.isNaN()) snap.route.to.n else snap.friendN).toDouble()
    val waiting = if (doc == null) null else FriendTargets.waiting(group, doc, destE, destN, friend?.id, wall, noName)
    // the figures at the destination, and the card a tap on one opens (spec 04, spec 05)
    val figures = if (doc == null) emptyList() else GuideFriends.figures(group, doc, destE, destN, friend?.id, wall, noName) {
        context.getString(R.string.friends_age, it)
    }
    var cardFor by rememberSaveable { mutableStateOf<String?>(null) }
    // a friend who hides or leaves the site meanwhile takes the card away with their figure
    val card = cardFor?.let { id -> doc?.let { GuideFriends.card(group, it, id, snap.meE, snap.meN, friend?.id, wall, noName) } }
    if (card == null && cardFor != null) LaunchedEffect(cardFor) { cardFor = null }
    if (card != null) GuideFriendCard(
        card,
        onClose = { cardFor = null },
        onShowOnMap = {
            cardFor = null
            // the mountain map on them; back from it returns here, and guidance goes on
            state.map.focusFriend = card.member.id
            state.go(Dest.DevMap)
        },
        onNavigate = {
            cardFor = null
            // as "מסלול אחר": the plan screen with them as the destination; this guidance goes on until "התחל ניווט" there
            val p = GroupRepo.state.value.points[card.member.id] ?: return@GuideFriendCard
            state.nav.from = null
            state.nav.pickFriend(FriendDest.of(card.member, p, noName))
            state.go(Dest.NavPlan)
        },
    )
    NavGoScreen(
        now, doc,
        NavGoActions(
            back = { state.back() },
            voice = { NavGuidance.toggleVoice(prefs) },
            dismissNote = { NavGuidance.dismissNote() },
            other = {
                // the plan screen with the same destination and level, from where the skier is now
                state.nav.from = null
                state.back()
                if (state.top != Dest.NavPlan) state.go(Dest.NavPlan)
            },
            harder = { NavGuidance.acceptHarder() },
            end = { NavGuidance.stop(context) },
            // over guidance: back from the group screen returns here, and guidance goes on (spec 05)
            group = { state.go(Dest.Group) },
        ),
        friendNote,
        waiting,
        figures,
        onFriend = { cardFor = it },
    )
}

/** More > "פיתוח" > "הדמיית ניווט": the way chosen on the plan screen, else a long way of this site, replayed. */
@Composable
fun NavSimRoute(state: ShellState) {
    KeepNavSite(state)
    val context = LocalContext.current
    val nav = state.nav
    val site = nav.site
    val from = nav.from
    val to = nav.to
    val level = nav.level
    val chosen by produceState<SimWay?>(null, site, from, to, level) {
        value = null
        if (site != null) value = withContext(Dispatchers.Default) { SimWay.of(site, from, to, level, System.currentTimeMillis()) }
    }
    val way = chosen
    NavSimScreen(
        NavSimView(loading = site == null || way == null, from = way?.from?.title, to = way?.to?.title, route = way?.route),
        onBack = { state.back() },
        onStart = { kind ->
            val route = way?.route
            if (site != null && route != null) {
                NavGuidance.start(context, GuideStart(site.doc, site.planner, route, level, way.kind, kind))
                state.go(Dest.NavGo)
            }
        },
    )
}

/** The way the simulation replays. */
class SimWay(val from: NavTarget?, val to: NavTarget?, val route: NavRoute?, val kind: OptionKind) {
    companion object {
        /**
         * Between the two chosen ends when both are chosen; else from the first lift of the site to the
         * restaurant whose easiest way has the most legs, so that every kind of prompt is heard.
         */
        fun of(site: NavSite, from: NavTarget?, to: NavTarget?, level: Level, nowMs: Long): SimWay {
            fun easiest(a: NavTarget, b: NavTarget) = site.planner.plan(a.end, b.end, level, nowMs).options.firstOrNull()
            if (from != null && to != null) {
                val o = easiest(from, to)
                return SimWay(from, to, o?.route, o?.kinds?.first() ?: OptionKind.EASIEST)
            }
            val start = from ?: site.targets.firstOrNull { it.kind == TargetKind.LIFT } ?: return SimWay(null, null, null, OptionKind.EASIEST)
            val ends = if (to != null) listOf(to) else site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
            val best = ends.mapNotNull { t -> easiest(start, t)?.let { t to it } }
                .maxWithOrNull(compareBy({ it.second.route.legs.size.coerceAtMost(Rules.NAV_LEGS_SHOWN) }, { -it.second.route.totalMinutes }))
            return SimWay(start, best?.first ?: to, best?.second?.route, best?.second?.kinds?.first() ?: OptionKind.EASIEST)
        }
    }
}

/**
 * While guidance is running, coming back to the app (from the lock-screen line, from another app) opens the
 * guidance screen. The map's own bar "ניווט פעיל" will take this over when it exists.
 */
@Composable
fun GuideWatch(state: ShellState) {
    LifecycleResumeEffect(Unit) {
        if (NavGuidance.active && state.top != Dest.NavGo) state.go(Dest.NavGo)
        onPauseOrDispose {}
    }
}

private const val HERE_ID = "here"
