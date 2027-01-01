package app.skiin.map

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.map.edit.EditMic
import app.skiin.map.edit.EditView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.avatar.MyAvatar
import app.skiin.group.GroupRepo
import app.skiin.group.friendFaceOf
import app.skiin.map3d.Map3D
import app.skiin.map3d.Map3DController
import app.skiin.map3d.MapRoute
import app.skiin.map3d.MeFace3D
import app.skiin.map3d.MePosition
import app.skiin.rec.RecState
import app.skiin.site.HoldSiteChannel
import app.skiin.site.SiteChannel
import app.skiin.site.SiteMapLines
import app.skiin.site.SiteQuestionCard
import app.skiin.site.SiteRefs
import app.skiin.ui.Ink
import app.skiin.ui.PillButton
import app.skiin.ui.Txt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/** What the map screen can ask the shell for. */
class MapActions(
    /** "ניווט": open the plan screen. */
    val navigate: () -> Unit = {},
    /** Take the shown route off the map. */
    val clearRoute: () -> Unit = {},
)

/**
 * The mountain map: the site's JSON document in 3D on its height grid, or seen from above, by the switch on the
 * screen. Both views draw the document object that [KeepMapLoaded] keeps in [model], so a saved edit of the file
 * shows in whichever is open. [route] is the planned way drawn on both, and [routeTitle] the line that names it.
 * The friends of the group stand on both with their names; [MapModel.focusFriend] opens the map on one of them.
 */
@Composable
fun MapScreen(model: MapModel, route: MapRoute?, routeTitle: String?, act: MapActions) {
    KeepMapLoaded(model)
    // the site whose map is loaded; the channel follows the shown site (MapSite.current)
    val site by MapSite.current.collectAsStateWithLifecycle()
    // the site channel: the state of runs and lifts, questions, map updates (app.skiin.site)
    HoldSiteChannel(site)
    val map = model.loaded?.takeIf { model.site == site }
    if (map == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Txt(stringResource(R.string.map_loading), 15f, color = Ink.Dim)
        }
        return
    }
    val doc = map.doc
    val rec by RecState.status.collectAsStateWithLifecycle()
    val me = rec.lastFix?.let { f ->
        // spec 10, decision 63: the marker stands still while only fixes worse than the usable accuracy arrive
        MePosition(doc.east(f.lon), doc.north(f.lat), pulse = (f.hAcc ?: Float.MAX_VALUE) <= Rules.USABLE_ACCURACY_M)
    }
    val top = remember { TopMapState() }
    val camera = remember { Map3DController() }
    val flat = remember { Heights.flat() }

    KeepGroupLive()
    val group by GroupRepo.state.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(FriendRules.CLOCK_MS)
            now = System.currentTimeMillis()
        }
    }
    // the friend "הראה במפה" opened the map on stays marked for as long as the map is open
    var marked by remember { mutableStateOf<String?>(null) }
    val noName = stringResource(R.string.friends_no_name)
    val context = LocalContext.current
    val friends = remember(group, doc, now, marked, noName) {
        FriendMarks.of(group, doc, now, marked, noName) { context.getString(R.string.friends_age, it) }
    }
    // My own marker carries my figure (spec 05: the figure stands for the user on the map, and a save shows there at
    // once): the saved one, or the default figure until one is chosen. MyAvatar is screen state, so "שמור" redraws it.
    remember { MyAvatar.load(context) }
    val myFigure = MyAvatar.avatar
    val meFace = remember(myFigure) { friendFaceOf(myFigure) }
    // runs and lifts that are not open are drawn as closed on both views (spec 04, spec 12)
    val siteUi by SiteChannel.ui.collectAsStateWithLifecycle()
    LaunchedEffect(doc, model.heights) { SiteChannel.useDoc(doc, model.heights) }
    val closed = remember(doc, siteUi.state, now / 60_000L) { SiteChannel.closedIds(doc) }
    val shownDoc = remember(doc, closed) { SiteRefs.withClosed(doc, closed) }

    // a route that was just planned is what the map opens on; afterwards the user moves the map freely
    LaunchedEffect(route, model.view3d, top.size) {
        if (model.view3d) {
            if (route != null) camera.show(route, Rules.MAP_ROUTE_VIEW_MIN_M)
        } else if (top.size.width > 0) {
            val b = route?.bounds
            val m = Rules.MAP_TOP_ROUTE_MARGIN_M
            if (b != null) top.show(b[0] - m, b[1] - m, b[2] + m, b[3] + m)
            else if (top.scale == 0f) top.fit(doc)
        }
    }
    // after the route, so that a friend asked for wins: looked at once, as soon as the view can show them
    val focus = model.focusFriend
    val focusAt = focus?.let { id -> friends.firstOrNull { it.id == id } }
    LaunchedEffect(focus, focusAt, model.view3d, top.size) {
        if (focus == null) return@LaunchedEffect
        if (focusAt == null) {
            model.focusFriend = null
            return@LaunchedEffect
        }
        if (model.view3d) camera.centreOn(focusAt.e, focusAt.n, FriendRules.VIEW_M)
        else if (top.size.width > 0) {
            val m = FriendRules.TOP_MARGIN_M
            top.show(focusAt.e - m, focusAt.n - m, focusAt.e + m, focusAt.n + m)
        } else return@LaunchedEffect
        marked = focus
        model.focusFriend = null
    }
    // the question card opens the map on its run or lift, once per question (spec 11)
    val card = siteUi.card
    LaunchedEffect(card?.id, model.view3d, top.size) {
        val at = card?.let { SiteRefs.focus(doc, it) } ?: return@LaunchedEffect
        if (model.view3d) camera.centreOn(at[0], at[1], FriendRules.VIEW_M)
        else if (top.size.width > 0) {
            val m = FriendRules.TOP_MARGIN_M
            top.show(at[0] - m, at[1] - m, at[0] + m, at[1] + m)
        }
    }
    // a request the map could not honour while it was open is not kept for the next time it opens
    DisposableEffect(model) { onDispose { model.focusFriend = null } }

    Box(Modifier.fillMaxSize().background(Ink.Snow)) {
        if (model.view3d) {
            Map3D(shownDoc, model.heights ?: flat, me, Modifier.fillMaxSize(), camera, route, friends)
            // right over the map and under the cards: the figure on the marker the map itself draws
            MeFace3D(camera, me, meFace, Modifier.fillMaxSize())
        } else TopMap(shownDoc, top, me, route, Modifier.fillMaxSize(), friends, meFace)

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp)
                .clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f)).padding(12.dp),
        ) {
            Txt(doc.titleHe, 18f, weight = 700)
            Txt(stringResource(R.string.map_counts, doc.runs.size, doc.lifts.size, doc.places.size, doc.rev), 13f, color = Ink.Dim)
            Txt(
                if (map.editedAtMs == 0L) stringResource(R.string.map_source_built_in)
                else stringResource(R.string.map_source_edited, SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(map.editedAtMs))),
                13f, color = if (map.editedAtMs == 0L) Ink.Dim else Ink.Good,
            )
            if (model.view3d && model.heights == null) Txt(stringResource(R.string.map_no_heights), 13f, color = Ink.Warn)
            SiteMapLines(site, now)
            if (map.error != null) {
                Txt(stringResource(R.string.map_error), 13f, color = Ink.Bad, weight = 700)
                Txt(map.error, 13f, color = Ink.Bad)
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SiteQuestionCard(site)
            if (route != null && routeTitle != null) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f))
                        .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(routeTitle, 14.5f, Modifier.weight(1f), weight = 700, maxLines = 2)
                    PillButton(stringResource(R.string.map_route_clear), Ink.Chip, Ink.Text, act.clearRoute, pad = 14.dp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.map_nav), Ink.Primary, Ink.OnPrimary, act.navigate)
                PillButton(
                    stringResource(if (model.view3d) R.string.map_view_top else R.string.map_view_3d),
                    Ink.Surface.copy(alpha = 0.92f), Ink.Primary, { model.view3d = !model.view3d }, pad = 14.dp,
                )
                PillButton(
                    stringResource(R.string.map_fit), Ink.Surface.copy(alpha = 0.92f), Ink.Primary,
                    { if (model.view3d) camera.fit() else top.fit(doc) }, pad = 14.dp,
                )
            }
        }
        // last child: the voice edit covers the map and lets touches through wherever it draws nothing
        val scope = rememberCoroutineScope()
        EditMic(
            site,
            // "here" is the middle of the screen in 3D; in the view from above, where I stand, else the middle of the site
            focus = {
                camera.look()?.takeIf { model.view3d }?.let { Pt(it.e, it.n) }
                    ?: me?.let { Pt(it.e, it.n) } ?: doc.bounds.let { b -> Pt((b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0) }
            },
            // spec 10, rule 18: "where I stand" only from a recording that runs now, a fix of the last 30 minutes and
            // within the usable accuracy; anything older or vaguer is not a place to weigh a report by
            me = {
                val s = RecState.status.value
                s.lastFix?.takeIf { f ->
                    s.running && System.currentTimeMillis() - f.timeMs <= app.skiin.core.sitedoc.ops.edit.EditConst.WEIGHT_WINDOW_MS &&
                        (f.hAcc ?: Float.MAX_VALUE) <= Rules.USABLE_ACCURACY_M
                }?.let { f -> Pt(doc.east(f.lon), doc.north(f.lat)) }
            },
            track = { app.skiin.segments.AnonSegments.todayTrack() },
            onDoc = { json ->
                scope.launch {
                    val next = withContext(Dispatchers.Default) { MapStore(context).folded(json, model.loaded) }
                    if (next != null) model.loaded = next
                }
            },
            // "קצת / הרבה" follow the zoom and "שמאלה / ימינה" the camera; the view from above has neither
            view = { camera.look()?.takeIf { model.view3d }?.let { EditView.fromCamera(it.distanceM, it.headingDeg) } },
        )
    }
}
