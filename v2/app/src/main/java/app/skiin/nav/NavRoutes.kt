package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import app.skiin.map.KeepMapLoaded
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
    val me = myPosition(state)
    val site = nav.site
    // the moment the shown options were planned for: their arrival times are counted from it
    val now = remember(site, nav.from, nav.to, nav.level, me) { System.currentTimeMillis() }
    val from = nav.from?.end ?: me
    val to = nav.to?.end
    val level = nav.level
    val planned by produceState<Pair<Long, Plan?>?>(null, site, from, to, level) {
        value = null
        value = now to if (site == null || from == null || to == null) null else withContext(Dispatchers.Default) { site.planner.plan(from, to, level, now) }
    }
    val plan = planned?.takeIf { it.first == now }?.second
    val open = nav.openOption(plan)
    val here = stringResource(R.string.nav_point_here)
    NavPlanScreen(
        NavPlanView(
            from = nav.from?.title, hasPosition = me != null, to = nav.to?.title, level = nav.level, plan = plan,
            planning = site == null || (planned?.first != now && to != null && from != null),
            open = open, nowMs = now, quick = nav.quick,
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
                    if (state.top != Dest.DevMap) state.go(Dest.DevMap)
                }
            },
            quick = { q ->
                val hotel = site?.target(prefs.navHotel)?.takeIf { it.onMap }
                // "למלון" leads to the marked hotel; a second tap on it opens the list to mark another
                if (q == Quick.HOTEL && hotel != null && nav.quick != Quick.HOTEL) nav.pickTo(hotel, Quick.HOTEL)
                else state.go(Dest.NavPick(start = false, quick = q))
            },
            start = {
                val doc = site?.doc
                if (open != null && site != null && doc != null && nav.from == null) {
                    nav.show(open)
                    NavGuidance.start(context, GuideStart(doc, site.planner, open.route, nav.level, open.kinds.first()))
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
        NavPickScreen(
            stringResource(if (start) R.string.nav_pick_start else R.string.nav_pick_destination),
            nav.site?.targets ?: emptyList(), withMe = start,
            onBack = { state.back() },
            onMe = {
                nav.from = null
                state.back()
            },
            onPick = {
                if (start) nav.from = it else nav.pickTo(it)
                state.back()
            },
        )
        return
    }
    val context = LocalContext.current
    val site = nav.site
    val from = nav.from?.end ?: myPosition(state)
    val level = nav.level
    val lines by produceState<List<QuickLine>?>(null, site, from, level, quick) {
        value = null
        if (site != null) value = withContext(Dispatchers.Default) { QuickLines.of(site, quick, from, level, System.currentTimeMillis()) }
    }
    NavQuickScreen(
        title = stringResource(
            when (quick) {
                Quick.FOOD -> R.string.nav_quick_food_title
                Quick.LIFT -> R.string.nav_quick_lift_title
                Quick.TOILETS -> R.string.nav_quick_toilets_title
                Quick.HOTEL -> R.string.nav_quick_hotel_title
            },
        ),
        group = stringResource(
            when (quick) {
                Quick.FOOD -> R.string.nav_pick_food
                Quick.LIFT -> R.string.nav_pick_lifts
                Quick.TOILETS -> R.string.nav_quick_toilets
                Quick.HOTEL -> R.string.nav_quick_hotel_group
            },
        ),
        sub = if (quick == Quick.HOTEL) stringResource(R.string.nav_quick_hotel_sub) else null,
        lines = lines,
        onBack = { state.back() },
        onPick = {
            if (quick == Quick.HOTEL) Prefs(context).navHotel = it.id
            nav.pickTo(it, quick)
            state.back()
        },
    )
}

/** What the list of a quick destination holds. */
object QuickLines {
    /**
     * The places of [quick] in [site], the nearest in minutes from [from] first; one with no way from there
     * comes last and cannot be picked. Without a start, and for the hotel, they come in the order of the
     * map's list and without minutes. A few milliseconds a place: call it off the main thread.
     */
    fun of(site: NavSite, quick: Quick, from: NavEnd?, level: Level, nowMs: Long): List<QuickLine> {
        val all = site.targets.filter { it.onMap && if (quick.kind == null) it.kind != TargetKind.LIFT else it.kind == quick.kind }
        if (quick.kind == null || from == null) return all.map { QuickLine(it, null) }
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
    NavGoScreen(
        now, state.map.loaded?.doc,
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
        ),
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
