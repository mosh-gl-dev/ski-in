package app.skiin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import app.skiin.core.sitedoc.Heights
import app.skiin.dev.DayRead
import app.skiin.dev.DayRows
import app.skiin.dev.DayScreen
import app.skiin.dev.DayView
import app.skiin.map.KeepMapLoaded
import app.skiin.map.MapActions
import app.skiin.map.MapScreen
import app.skiin.map.MapSite
import app.skiin.map.edit.LocalEditMyItems
import app.skiin.map.edit.pendingOverlay
import app.skiin.map3d.LocalPendingOverlay
import app.skiin.nav.KeepNavSite
import app.skiin.nav.NavDraw
import app.skiin.nav.liftCount
import app.skiin.rec.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// The routes of the map: they join the map screen, the plan screen and the day screen to the one loaded map
// document (ShellState.map) and to the way planned on it (ShellState.nav). The screens of navigation itself are
// in nav/NavRoutes.kt; see Routes.kt for the others.

/** "מפת ההר" with the planned way on it. */
@Composable
fun MountainMapRoute(state: ShellState) {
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
        MapScreen(state.map, drawn, title, MapActions(navigate = { state.go(Dest.NavPlan) }, clearRoute = { state.nav.clear() }))
    }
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
