package app.skiin.ui

import android.content.Context
import android.location.Location
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.R
import app.skiin.community.PointPick
import app.skiin.core.Rules
import app.skiin.core.day.DayReader
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sites.Site
import app.skiin.dev.DayRead
import app.skiin.dev.DayRows
import app.skiin.dev.DayScreen
import app.skiin.dev.DayView
import app.skiin.map.EntryRead
import app.skiin.map.LiveEntry
import app.skiin.map.KeepMapLoaded
import app.skiin.map.LiveGate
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
import app.skiin.nav.NavGuidance
import app.skiin.nav.liftCount
import app.skiin.onboard.Perm
import app.skiin.onboard.PermAndroid
import app.skiin.rec.LightCheck
import app.skiin.rec.PlaceState
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.sites.Sites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

// The routes of the map: they join the map screen, the plan screen and the day screen to the one loaded map
// document (ShellState.map) and to the way planned on it (ShellState.nav). The screens of navigation itself are
// in nav/NavRoutes.kt; see Routes.kt for the others.

/**
 * "מפת ההר" with the planned way on it, in "חי" mode or, for a site opened to look at, in "צפייה" ([mode]).
 *
 * A map asked for in "חי" switches by itself to "צפייה" (spec 10, rule 12) when there is no location permission, or
 * when the one position read at the entry is outside the site. Which entries that check applies to is [LiveGate.entry]:
 * not the development map ([app.skiin.map.MapModel.devEntry], "כאילו אני באתר"), not "הראה במפה" of a friend, and not
 * while guidance runs. "ניווט" on a map in "צפייה" opens a plan that only plans ([app.skiin.map.rememberPlanOnly]).
 *
 * How the map was opened and what the position at the entry said are kept with the screen itself (rememberSaveable:
 * the shell keeps it for as long as the screen is in the stack, under the screens that cover it and through a
 * rotation, and drops it when the screen is closed). So each map screen of the stack has its own, and a second map
 * opened over this one, or a stack started again, neither changes it nor inherits it.
 */
@Composable
fun MountainMapRoute(state: ShellState, mode: MapMode = MapMode.LIVE) {
    KeepNavSite(state)
    val context = LocalContext.current
    val model = state.map
    val site by MapSite.current.collectAsStateWithLifecycle()
    // How this map was opened. Kept for as long as its screen is in the stack: "הראה במפה" is still that after the
    // plan screen covered the map and went away, when the friend asked for is no longer waiting in the model.
    // Guidance is not part of what is kept: it is looked at as it is now (below).
    var opened by rememberSaveable {
        mutableStateOf(LiveGate.entry(dev = model.devEntry || Prefs(context).devInResort, friend = model.focusFriend != null, guiding = false))
    }
    // The request for the development map is taken by the map in "חי" it was made for: the one opening now, or this
    // one when it is already on the screen (the debug intent then opens no second map). Taken, it is gone.
    val devAsked = model.devEntry
    LaunchedEffect(devAsked) {
        if (devAsked && mode == MapMode.LIVE) {
            opened = LiveEntry.DEV
            model.devEntry = false
        }
    }
    // a map under running guidance stays "חי" (decision 168), also one that was opened before guidance began
    val guiding by remember { NavGuidance.ui.map { it != null }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(NavGuidance.active)
    val entry = LiveGate.now(opened, guiding)
    var permission by remember { mutableStateOf(hasLocation(context)) }
    LifecycleResumeEffect(Unit) {
        permission = hasLocation(context)
        onPauseOrDispose { }
    }
    // rule 12: "בכניסה נקרא מיקום אחד". Once per opening of the map of a site, and only where the answer matters.
    // The answer stays with the screen: coming back from a screen that covered the map reads nothing again.
    var read by rememberSaveable(site) { mutableStateOf(EntryRead.WAIT) }
    val reads = LiveGate.reads(mode, entry, permission)
    val ready = model.loaded != null && model.site == site
    LaunchedEffect(site, reads, ready) {
        val doc = model.loaded?.doc
        if (!reads || !ready || doc == null || read != EntryRead.WAIT) return@LaunchedEffect
        // "באתר" as the recording already knows it: nothing more to read
        if (PlaceState.status.value.mem.siteNow(System.currentTimeMillis()) == site) {
            read = EntryRead.INSIDE
            return@LaunchedEffect
        }
        // "שטח האתר" by the catalogue (the outline and 2 km); the lines of the map and the same margin without it
        val area = siteArea(context, site)
        // a position that is outside by less than its own accuracy does not say "מחוץ לאתר"
        fun judge(lat: Double, lon: Double, accuracyM: Float?): EntryRead =
            LiveGate.read(area?.borderDistM(lat, lon), doc.bounds, doc.east(lon), doc.north(lat), accuracyM)
        fun judgeOf(l: Location): EntryRead = judge(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null)
        val rec = RecState.status.value
        val fix = rec.lastFix?.takeIf { rec.running && it.usable }
        read = if (fix != null) judge(fix.lat, fix.lon, fix.hAcc) else {
            // One position, used for this answer and dropped (LightCheck: a fresh one the phone has, else a coarse
            // one). The satellites are asked only when the coarse one is vague and the site may be within it, as in
            // the light check of the recording.
            val at = suspendCancellableCoroutine<Location?> { wait ->
                LightCheck.run(
                    context,
                    sharper = { l -> LiveGate.sharper(judgeOf(l), if (l.hasAccuracy()) l.accuracy else null) },
                    done = { if (wait.isActive) wait.resume(it) },
                )
            }
            if (at == null) EntryRead.NONE else judgeOf(at)
        }
    }
    // "מחוץ לאתר" is taken back when the recording learns that the phone is at this site, or gets a usable position
    // in its area: the map of someone who is on the mountain does not stay in "צפייה" because of one bad position.
    LaunchedEffect(site, reads, ready, read) {
        val doc = model.loaded?.doc
        if (!reads || !ready || doc == null || read != EntryRead.OUTSIDE) return@LaunchedEffect
        val area = siteArea(context, site)
        combine(PlaceState.status, RecState.status) { place, rec ->
            val fix = rec.lastFix?.takeIf { rec.running && it.usable }
            LiveGate.lifted(
                EntryRead.OUTSIDE,
                atSite = place.mem.siteNow(System.currentTimeMillis()) == site,
                fix = fix?.let { LiveGate.read(area?.borderDistM(it.lat, it.lon), doc.bounds, doc.east(it.lon), doc.north(it.lat), it.hAcc) },
            )
        }.first { it != EntryRead.OUTSIDE }
        read = EntryRead.INSIDE
    }
    val shownMode = LiveGate.mode(mode, entry, permission, read)
    val shown = state.nav.shown
    val drawn = remember(shown) { shown?.let { NavDraw.of(it) } }
    val title = shown?.let {
        stringResource(R.string.map_route_title, it.to.nameHe ?: it.to.name, it.totalMinutes, liftCount(it.liftCount))
    }
    // spec 11 ("דבר אל המפה"): the edit sheet's "ההצעות שלי" opens "התרומות שלי", and my own proposals that wait for a
    // decision are marked on the map. Both are provided here, over the map screen, to the sheet and to the map view.
    val openMyItems: () -> Unit = { state.go(Dest.MyItems) }
    CompositionLocalProvider(LocalEditMyItems provides openMyItems, LocalPendingOverlay provides pendingOverlay(site)) {
        MapScreen(
            model, drawn, title,
            MapActions(
                navigate = {
                    // from "צפייה" the plan only plans between two points: no position, no "התחל ניווט" (spec 04)
                    model.askViewPlan(state.depth + 1, only = shownMode == MapMode.VIEW)
                    state.go(Dest.NavPlan)
                },
                clearRoute = { state.nav.clear() },
                permissions = { state.go(Dest.PermissionsAgain) },
            ),
            shownMode,
            noPermission = LiveGate.permissionLine(mode, entry, permission),
        )
    }
}

/** The site of the catalogue whose outline and 2 km are "שטח האתר" of [site]; null when the catalogue does not know it. */
private suspend fun siteArea(context: Context, site: String): Site? =
    Sites.cached()?.site(site) ?: withContext(Dispatchers.IO) { runCatching { Sites.catalog(context).site(site) }.getOrNull() }

/** Is any location permission given, precise or approximate (spec 04: "אין הרשאת מיקום" is none at all). */
private fun hasLocation(context: Context): Boolean = Perm.Fine in PermAndroid.granted(context) || PermAndroid.coarseOnly(context)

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
