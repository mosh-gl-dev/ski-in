package app.skiin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.day.DayReader
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.Plan
import app.skiin.core.sitedoc.Heights
import app.skiin.dev.DayRead
import app.skiin.dev.DayRows
import app.skiin.dev.DayScreen
import app.skiin.dev.DayView
import app.skiin.map.KeepMapLoaded
import app.skiin.map.MapActions
import app.skiin.map.MapScreen
import app.skiin.nav.NavDraw
import app.skiin.nav.NavPickScreen
import app.skiin.nav.NavPlanActions
import app.skiin.nav.NavPlanScreen
import app.skiin.nav.NavPlanView
import app.skiin.nav.NavSite
import app.skiin.nav.liftCount
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// The routes of the map: they join the map screen, the plan screen and the day screen to the one loaded map
// document (ShellState.map) and to the way planned on it (ShellState.nav). See Routes.kt for the others.

/**
 * Keeps the navigation network equal to the loaded map: built once per document object, off the main thread.
 * A map file saved on the PC therefore changes the routes as well as the picture.
 */
@Composable
private fun KeepNavSite(state: ShellState) {
    KeepMapLoaded(state.map)
    val doc = state.map.loaded?.doc
    val heights = state.map.heights
    LaunchedEffect(doc, heights) {
        if (doc == null || state.nav.site?.doc === doc) return@LaunchedEffect
        val site = withContext(Dispatchers.Default) { NavSite.build(doc, heights) }
        state.nav.use(site, System.currentTimeMillis())
    }
}

/** Where the phone is, as a start of a route on the loaded map; null without a position. */
@Composable
private fun myPosition(state: ShellState): NavEnd? {
    val rec by RecState.status.collectAsStateWithLifecycle()
    val doc = state.map.loaded?.doc ?: return null
    val fix = rec.lastFix ?: return null
    val name = stringResource(R.string.nav_my_position)
    // whole steps of the run-snap distance: the options are not planned again for every metre moved
    val step = Rules.RUN_SNAP_M
    val e = Math.round(doc.east(fix.lon) / step) * step
    val n = Math.round(doc.north(fix.lat) / step) * step
    return remember(e, n, name) { NavEnd(name, name, e.toFloat(), n.toFloat()) }
}

/** "מפת ההר" with the planned way on it. */
@Composable
fun MountainMapRoute(state: ShellState) {
    KeepNavSite(state)
    val shown = state.nav.shown
    val drawn = remember(shown) { shown?.let { NavDraw.of(it) } }
    val title = shown?.let {
        stringResource(R.string.map_route_title, it.to.nameHe ?: it.to.name, it.totalMinutes, liftCount(it.liftCount))
    }
    MapScreen(state.map, drawn, title, MapActions(navigate = { state.go(Dest.NavPlan) }, clearRoute = { state.nav.clear() }))
}

/** "תכנון מסלול": plans whenever an end, the level or the map changes, off the main thread. */
@Composable
fun NavPlanRoute(state: ShellState) {
    KeepNavSite(state)
    val nav = state.nav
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
    NavPlanScreen(
        NavPlanView(
            from = nav.from?.title, hasPosition = me != null, to = nav.to?.title, level = nav.level, plan = plan,
            planning = site == null || (planned?.first != now && to != null && from != null),
            open = open, nowMs = now,
        ),
        NavPlanActions(
            back = { state.back() },
            pickFrom = { state.go(Dest.NavPick(start = true)) },
            pickTo = { state.go(Dest.NavPick(start = false)) },
            swap = { nav.swap() },
            level = { nav.level = it },
            open = { nav.opened = it },
            show = {
                if (open != null) {
                    nav.show(open)
                    // back to the map this screen was opened from; from "עוד" the map is opened in its place
                    state.back()
                    if (state.top != Dest.DevMap) state.go(Dest.DevMap)
                }
            },
        ),
    )
}

/** The list of lifts and places a start or a destination is picked from. */
@Composable
fun NavPickRoute(state: ShellState, start: Boolean) {
    KeepNavSite(state)
    val nav = state.nav
    NavPickScreen(
        stringResource(if (start) R.string.nav_pick_start else R.string.nav_pick_destination),
        nav.site?.targets ?: emptyList(), withMe = start,
        onBack = { state.back() },
        onMe = {
            nav.from = null
            state.back()
        },
        onPick = {
            if (start) nav.from = it else nav.to = it
            state.back()
        },
    )
}

/** The day screen: the recorded days in the recording folder, and the one that is open read by the day reader. */
@Composable
fun DayRoute(state: ShellState) {
    KeepMapLoaded(state.map)
    val context = LocalContext.current
    val dir = remember { RecordingService.recDir(context) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    val files by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            (dir.list() ?: emptyArray()).filter { it.endsWith(".csv") }.sortedDescending().take(Rules.DEV_DAY_FILES_SHOWN)
        }
    }
    val doc = state.map.loaded?.doc
    val heights = state.map.heights
    val read by produceState<Result<DayRead>?>(null, file, doc, heights) {
        value = null
        val name = file
        if (name == null || doc == null) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching {
                val t0 = System.nanoTime()
                val story = File(dir, name).bufferedReader().useLines { DayReader(doc, heights ?: Heights.flat()).read(it) }
                DayRead(story.totals, DayRows.of(story, doc), story.report.points, story.report.usable, (System.nanoTime() - t0) / 1_000_000)
            }
        }
    }
    BackHandler(enabled = file != null) { file = null }
    DayScreen(
        DayView(files, file, reading = file != null && read == null, day = read?.getOrNull(), error = read?.exceptionOrNull()?.toString()),
        onBack = { if (file != null) file = null else state.back() },
        onOpen = { file = it },
    )
}
