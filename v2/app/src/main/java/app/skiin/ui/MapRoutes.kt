package app.skiin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.community.PointPick
import app.skiin.core.Rules
import app.skiin.core.day.DayReader
import app.skiin.core.sitedoc.Heights
import app.skiin.dev.DayRead
import app.skiin.dev.DayRows
import app.skiin.dev.DayScreen
import app.skiin.dev.DayView
import app.skiin.map.KeepMapLoaded
import app.skiin.map.MapActions
import app.skiin.map.MapMode
import app.skiin.map.MapPick
import app.skiin.map.MapScreen
import app.skiin.map.MapSite
import app.skiin.map.edit.LocalEditMyItems
import app.skiin.map.edit.pendingOverlay
import app.skiin.map3d.LocalPendingOverlay
import app.skiin.nav.KeepNavSite
import app.skiin.nav.NavDraw
import app.skiin.nav.liftCount
import app.skiin.rec.RecordingService
import app.skiin.sites.Sites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// The routes of the map: they join the map screen, the plan screen and the day screen to the one loaded map
// document (ShellState.map) and to the way planned on it (ShellState.nav). The screens of navigation itself are
// in nav/NavRoutes.kt; see Routes.kt for the others.

/** "מפת ההר" with the planned way on it, in "חי" mode or, for a site opened to look at, in "צפייה" ([mode]). */
@Composable
fun MountainMapRoute(state: ShellState, mode: MapMode = MapMode.LIVE) {
    KeepNavSite(state)
    val shown = state.nav.shown
    val drawn = remember(shown) { shown?.let { NavDraw.of(it) } }
    val title = shown?.let {
        stringResource(R.string.map_route_title, it.to.nameHe ?: it.to.name, it.totalMinutes, liftCount(it.liftCount))
    }
    // spec 11 ("דבר אל המפה"): the edit sheet's "ההצעות שלי" opens "התרומות שלי", and my own proposals that wait for a
    // decision are marked on the map. Both are provided here, over the map screen, to the sheet and to the map view.
    val site by MapSite.current.collectAsStateWithLifecycle()
    val openMyItems: () -> Unit = { state.go(Dest.MyItems) }
    CompositionLocalProvider(LocalEditMyItems provides openMyItems, LocalPendingOverlay provides pendingOverlay(site)) {
        MapScreen(state.map, drawn, title, MapActions(navigate = { state.go(Dest.NavPlan) }, clearRoute = { state.nav.clear() }), mode)
    }
}

/**
 * "מפת ההר" of [site] in "צפייה" mode (spec 10, rule 12), opened from the site's page and from the globe: the map
 * and the way to plan between two points, without my marker and without the friends. Back returns to the caller.
 */
@Composable
fun SiteMapRoute(state: ShellState, site: String) {
    remember(site) { MapSite.open(site) }
    MountainMapRoute(state, MapMode.VIEW)
}

/**
 * "מפת ההר" of [site] in "בחירת נקודה" mode for "איפה על ההר" of "הוספת מידע" (spec 07). "בחר נקודה זו" hands the
 * point under the cross to the form through [PointPick] and goes back; "בטל" and back return without a point.
 * The site the map showed before is shown again when this screen closes. When no map was opened in this process
 * yet, that is the site [MapSite.ensure] chooses (the one the phone is at), and not the flow's default: the entries
 * that only call ensure (the group's "הראה במפה", a question's notification) must not get the shipped site afterwards.
 */
@Composable
fun MapPickRoute(state: ShellState, site: String) {
    val context = LocalContext.current
    val before = remember(site) {
        MapSite.ensure(context)
        MapSite.current.value.also { MapSite.open(site) }
    }
    DisposableEffect(site) { onDispose { if (before != site && MapSite.current.value == site) MapSite.open(before) } }
    val shown by MapSite.current.collectAsStateWithLifecycle()
    // "בשטח האתר" as the server checks it: the catalogue's outline of the site and 2 km
    val area by produceState(Sites.cached()?.site(site), site) {
        if (value == null) value = withContext(Dispatchers.IO) { runCatching { Sites.catalog(context).site(site) }.getOrNull() }
    }
    if (shown != site) {
        // the map of the site is not on the phone (its pack was removed): a point of another map is never handed back
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(stringResource(R.string.w7_pick_no_map), 15f, color = Ink.Dim, align = TextAlign.Center)
                PillButton(stringResource(R.string.w7_pick_cancel), Ink.Chip, Ink.Text, onClick = { state.back() })
            }
        }
        return
    }
    MapScreen(
        state.map, null, null, MapActions(), MapMode.PICK,
        MapPick(
            inArea = { lat, lon -> area?.inArea(lat, lon) },
            choose = { lat, lon, near ->
                PointPick.choose(site, lat, lon, near)
                state.back()
            },
            cancel = { state.back() },
        ),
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
