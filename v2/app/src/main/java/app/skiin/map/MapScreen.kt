package app.skiin.map

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.map.edit.EditMic
import app.skiin.map.edit.EditView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.planner.SpotKind
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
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
import app.skiin.ui.PrimaryButton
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
    /** The link of "אין הרשאת מיקום": open "רשימת בדיקות והרשאות". */
    val permissions: () -> Unit = {},
    /** A destination shortcut of the map in "חי": open "תכנון מסלול" with its category or its destination (spec 04). */
    val shortcut: (MapShortcut) -> Unit = {},
)

/** What "בחירת נקודה" needs from the screen that opened the map ([MapMode.PICK]). */
class MapPick(
    /** Is the place in the area of the site, by the catalogue; null when the catalogue does not know the site. */
    val inArea: (lat: Double, lon: Double) -> Boolean? = { _, _ -> null },
    /** "בחר נקודה זו": the point under the cross, and what the card named it by ([PickRules.label]; never empty). */
    val choose: (lat: Double, lon: Double, near: String) -> Unit = { _, _, _ -> },
    /** "בטל". */
    val cancel: () -> Unit = {},
    /**
     * Set when the point is a start or a destination of a route: whether a way can lead to the point (site metres),
     * null while that cannot be said yet. A point no way leads to cannot be chosen ([PickState.OFF_WAYS]).
     */
    val routable: ((e: Double, n: Double) -> Boolean?)? = null,
)

/**
 * The mountain map: the site's JSON document in 3D on its height grid, or seen from above, by the switch on the
 * screen. Both views draw the document object that [KeepMapLoaded] keeps in [model], so a saved edit of the file
 * shows in whichever is open. [route] is the planned way drawn on both, and [routeTitle] the line that names it.
 * The friends of the group stand on both with their names; [MapModel.focusFriend] opens the map on one of them.
 * [mode] decides what is shown over the map ([MapModes.shows], spec 10 rule 12); [pick] serves [MapMode.PICK].
 * [noPermission] puts "אין הרשאת מיקום" and its link under the title (spec 04), in place of the data line.
 * In "חי" the screen also has the data line, "מרכז את המפה עליי", the destination shortcuts and the visibility strip
 * ([MapLive]); a map in "צפייה" has none of them.
 */
@Composable
fun MapScreen(
    model: MapModel, route: MapRoute?, routeTitle: String?, act: MapActions, mode: MapMode = MapMode.LIVE, pick: MapPick? = null,
    noPermission: Boolean = false,
) {
    KeepMapLoaded(model)
    val shows = MapModes.shows(mode)
    // the user's choice of view, in every mode
    val view3d = MapModes.view3d(mode, model.view3d)
    // a way planned elsewhere is not drawn under the cross of "בחירת נקודה"
    @Suppress("NAME_SHADOWING") val route = route?.takeIf { shows.route }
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
    val me = rec.lastFix?.takeIf { shows.me }?.let { f ->
        // spec 10, decision 63: the marker stands still while only fixes worse than the usable accuracy arrive
        MePosition(doc.east(f.lon), doc.north(f.lat), pulse = (f.hAcc ?: Float.MAX_VALUE) <= Rules.USABLE_ACCURACY_M)
    }
    val top = remember { TopMapState() }
    val camera = remember { Map3DController() }
    val flat = remember { Heights.flat() }

    if (shows.friends) KeepGroupLive()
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
    val friends = remember(group, doc, now, marked, noName, shows.friends) {
        if (!shows.friends) emptyList() else FriendMarks.of(group, doc, now, marked, noName) { context.getString(R.string.friends_age, it) }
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
    LaunchedEffect(route, view3d, top.size) {
        if (view3d) {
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
    LaunchedEffect(focus, focusAt, view3d, top.size) {
        if (focus == null) return@LaunchedEffect
        if (focusAt == null) {
            model.focusFriend = null
            return@LaunchedEffect
        }
        if (view3d) camera.centreOn(focusAt.e, focusAt.n, FriendRules.VIEW_M)
        else if (top.size.width > 0) {
            val m = FriendRules.TOP_MARGIN_M
            top.show(focusAt.e - m, focusAt.n - m, focusAt.e + m, focusAt.n + m)
        } else return@LaunchedEffect
        marked = focus
        model.focusFriend = null
    }
    // the question card opens the map on its run or lift, once per question (spec 11)
    val card = siteUi.card?.takeIf { shows.question }
    LaunchedEffect(card?.id, view3d, top.size) {
        val at = card?.let { SiteRefs.focus(doc, it) } ?: return@LaunchedEffect
        if (view3d) camera.centreOn(at[0], at[1], FriendRules.VIEW_M)
        else if (top.size.width > 0) {
            val m = FriendRules.TOP_MARGIN_M
            top.show(at[0] - m, at[1] - m, at[0] + m, at[1] + m)
        }
    }
    // The data line (spec 04): the run I am on and the height, never a speed. The run is held off the main thread,
    // once for every position of the recording (one a second).
    val lineFix = rec.lastFix?.takeIf { shows.dataLine }
    val runHold = remember(site) { RunHold() }
    val whereNow by produceState<WhereNow?>(null, lineFix, doc) {
        value = if (lineFix == null) null else withContext(Dispatchers.Default) {
            WhereNow(runHold.next(doc, doc.east(lineFix.lon), doc.north(lineFix.lat), lineFix.timeMs, lineFix.alt, lineFix.hAcc), MapLive.altM(lineFix.alt))
        }
    }
    // "מרכז את המפה עליי" centres on my position and brings the follow back; moving the map by hand ends it (spec 04)
    val mePt = me?.let { PickAt(it.e, it.n) }
    val canCentre = MapLive.centre(shows, doc.bounds, mePt)
    var following by remember { mutableStateOf(false) }
    val follow = remember { FollowHold() }
    fun viewAt(): PickAt? =
        if (view3d) camera.look()?.let { PickAt(it.e, it.n) }
        else if (top.scale > 0f) PickAt(top.centre.x.toDouble(), -top.centre.y.toDouble()) else null
    // [near]: the button also comes near from a view of the whole site; the follow keeps the zoom the user chose
    fun centreMe(near: Boolean) {
        val p = mePt ?: return
        if (view3d) {
            val far = near && (camera.look()?.distanceM ?: 0.0) > FriendRules.VIEW_M
            camera.centreOn(p.e, p.n, if (far) FriendRules.VIEW_M else null)
        } else if (top.scale > 0f) {
            val m = FriendRules.TOP_MARGIN_M
            if (near && top.size.width / top.scale > 4 * m) top.show(p.e - m, p.n - m, p.e + m, p.n + m)
            else top.centre = Offset(p.e.toFloat(), -p.n.toFloat())
        } else return
        follow.at = viewAt()
        follow.view3d = view3d
    }
    LaunchedEffect(following, mePt, view3d) {
        if (!following) return@LaunchedEffect
        if (!canCentre || (follow.view3d == view3d && MapLive.movedByHand(follow.at, viewAt()))) {
            following = false
            return@LaunchedEffect
        }
        centreMe(near = false)
    }
    val scope = rememberCoroutineScope()

    // a request the map could not honour while it was open is not kept for the next time it opens
    DisposableEffect(model) { onDispose { model.focusFriend = null } }

    // "בחירת נקודה": the point under the cross is the middle of the screen in both views. In 3D that is the ground the
    // sight line through the middle meets, not the point the camera turns about; the map follows the line only when
    // the camera moved since the last reading.
    fun crossAt(): PickAt? =
        if (view3d) camera.centreGround()?.let { PickAt(it.first, it.second) }
        else if (top.scale > 0f) PickAt(top.centre.x.toDouble(), -top.centre.y.toDouble()) else null
    // Where the view is to be put at the opening: on my place (spec 07), from near.
    var carry by remember {
        val s = RecState.status.value
        val mine = s.lastFix?.takeIf { shows.pick }?.let { PickAt(doc.east(it.lon), doc.north(it.lat)) }
        mutableStateOf(PickRules.start(doc.bounds, s.running, mine))
    }
    LaunchedEffect(carry, view3d, top.size) {
        val c = carry ?: return@LaunchedEffect
        if (view3d) camera.centreOn(c.e, c.n, FriendRules.VIEW_M)
        else if (top.size.width > 0) {
            val m = FriendRules.TOP_MARGIN_M
            top.show(c.e - m, c.n - m, c.e + m, c.n + m)
        } else return@LaunchedEffect
        carry = null
    }
    var cross by remember { mutableStateOf<PickAt?>(null) }
    if (shows.pick) LaunchedEffect(view3d) {
        while (true) {
            cross = crossAt()
            delay(PickRules.POLL_MS)
        }
    }

    Box(Modifier.fillMaxSize().background(Ink.Snow)) {
        if (view3d) {
            Map3D(
                shownDoc, model.heights ?: flat, me, Modifier.fillMaxSize(), camera, route, friends,
                // a point up to "שולי שטח האתר" outside the lines can be chosen: the camera may go that far
                reachM = if (shows.pick) FriendRules.SITE_MARGIN_M else 0,
            )
            // right over the map and under the cards: the figure on the marker the map itself draws
            MeFace3D(camera, me, meFace, Modifier.fillMaxSize())
        } else TopMap(shownDoc, top, me, route, Modifier.fillMaxSize(), friends, meFace)
        if (shows.pick) PickCross(Modifier.align(Alignment.Center))

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp)
                .clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f)).padding(12.dp),
        ) {
            Txt(doc.titleHe, 18f, weight = 700)
            if (shows.pick) Txt(stringResource(R.string.w7_pick_hint), 13f, color = Ink.Dim)
            if (noPermission) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.w8_map_no_permission), 13f, color = Ink.Warn, weight = 700)
                Txt(
                    stringResource(R.string.w8_map_permissions_link), 13f,
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = act.permissions).padding(vertical = 10.dp),
                    color = Ink.Primary, weight = 700, underline = true,
                )
            }
            val dataLine = MapLive.line(whereNow).takeIf { shows.dataLine && !noPermission }
            if (dataLine != null) Txt(dataLineText(dataLine), 13.5f, color = Ink.Dim, weight = 700, maxLines = 1)
            if (shows.dev) Txt(stringResource(R.string.map_counts, doc.runs.size, doc.lifts.size, doc.places.size, doc.rev), 13f, color = Ink.Dim)
            if (shows.dev) Txt(
                if (map.editedAtMs == 0L) stringResource(R.string.map_source_built_in)
                else stringResource(R.string.map_source_edited, SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(map.editedAtMs))),
                13f, color = if (map.editedAtMs == 0L) Ink.Dim else Ink.Good,
            )
            if (shows.dev && view3d && model.heights == null) Txt(stringResource(R.string.map_no_heights), 13f, color = Ink.Warn)
            if (shows.siteLines) SiteMapLines(site, now)
            if (shows.dev && map.error != null) {
                Txt(stringResource(R.string.map_error), 13f, color = Ink.Bad, weight = 700)
                Txt(map.error, 13f, color = Ink.Bad)
            }
            if (MapLive.strip(shows, group.group != null)) {
                val hidden = group.group?.members?.firstOrNull { it.id == group.me }?.hidden ?: false
                VisibilityStrip(
                    hidden, later = hidden && group.offline,
                    // one tap, no question (spec 04); the phone stops at once and the server is told now or later
                    toggle = { scope.launch { runCatching { GroupRepo.setHidden(context, !hidden) } } },
                )
            }
            val shortcuts = MapLive.shortcuts(shows, group.group != null)
            if (shortcuts.isNotEmpty()) Row(
                Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (s in shortcuts) PillButton(
                    stringResource(
                        when (s) {
                            MapShortcut.FRIENDS -> R.string.w9_map_to_friends
                            MapShortcut.FOOD -> R.string.w9_map_to_food
                            MapShortcut.LIFT -> R.string.w9_map_to_lift
                            MapShortcut.HOTEL -> R.string.w9_map_to_hotel
                        },
                    ),
                    Ink.Chip, Ink.Text, onClick = { act.shortcut(s) }, pad = 14.dp,
                )
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (shows.question) SiteQuestionCard(site)
            if (shows.pick) PickBar(doc, cross, pick ?: MapPick(), at = { crossAt() })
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
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (shows.plan) PillButton(stringResource(R.string.w9_map_where), Ink.Primary, Ink.OnPrimary, act.navigate)
                if (canCentre) PillButton(
                    stringResource(R.string.w9_map_centre),
                    if (following) Ink.PrimarySoft else Ink.Surface.copy(alpha = 0.92f), if (following) Ink.PrimaryText else Ink.Primary,
                    onClick = {
                        centreMe(near = true)
                        following = true
                    },
                    pad = 14.dp,
                )
                PillButton(
                    stringResource(if (view3d) R.string.map_view_top else R.string.map_view_3d),
                    Ink.Surface.copy(alpha = 0.92f), Ink.Primary,
                    {
                        // "בחירת נקודה": the other view opens on the point the cross stands on
                        if (shows.pick) carry = crossAt()
                        model.view3d = !model.view3d
                    },
                    pad = 14.dp,
                )
                PillButton(
                    stringResource(R.string.map_fit), Ink.Surface.copy(alpha = 0.92f), Ink.Primary,
                    { if (view3d) camera.fit() else top.fit(doc) }, pad = 14.dp,
                )
            }
        }
        // last child: the voice edit covers the map and lets touches through wherever it draws nothing
        if (shows.mic) EditMic(
            site,
            // "here" is the middle of the screen in 3D; in the view from above, where I stand, else the middle of the site
            focus = {
                camera.look()?.takeIf { view3d }?.let { Pt(it.e, it.n) }
                    ?: me?.let { Pt(it.e, it.n) } ?: doc.bounds.let { b -> Pt((b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0) }
            },
            // spec 10, rule 18: "where I stand" only from a recording that runs now, a fix of the last 30 minutes and
            // within the usable accuracy; anything older or vaguer is not a place to weigh a report by
            // "צפייה" reads no position (spec 04, spec 11): the sheet works, and a subject must be marked on the map
            me = {
                val s = RecState.status.value
                s.lastFix?.takeIf { f ->
                    shows.me && s.running && System.currentTimeMillis() - f.timeMs <= app.skiin.core.sitedoc.ops.edit.EditConst.WEIGHT_WINDOW_MS &&
                        (f.hAcc ?: Float.MAX_VALUE) <= Rules.USABLE_ACCURACY_M
                }?.let { f -> Pt(doc.east(f.lon), doc.north(f.lat)) }
            },
            // today's track is of the site the phone is at: it weighs nothing on a map that is only looked at
            track = { if (shows.me) app.skiin.segments.AnonSegments.todayTrack() else emptyList() },
            onDoc = { json ->
                scope.launch {
                    val next = withContext(Dispatchers.Default) { MapStore(context).folded(json, model.loaded) }
                    if (next != null) model.loaded = next
                }
            },
            // "קצת / הרבה" follow the zoom and "שמאלה / ימינה" the camera; the view from above has neither
            view = { camera.look()?.takeIf { view3d }?.let { EditView.fromCamera(it.distanceM, it.headingDeg) } },
        )
    }
}

/** The cross of "בחירת נקודה" in the middle of the map. It takes no touch: the map under it is dragged as always. */
@Composable
private fun PickCross(modifier: Modifier = Modifier) {
    Canvas(modifier.size(PICK_CROSS_DP.dp)) {
        val c = center
        val arm = size.minDimension / 2f
        val gap = arm * 0.28f
        // a light edge under the colour, so the cross shows on snow and on a run alike
        for ((colour, w) in listOf(Ink.Bg to 5.dp.toPx(), Ink.Amber to 2.5.dp.toPx())) {
            drawLine(colour, Offset(c.x - arm, c.y), Offset(c.x - gap, c.y), w, StrokeCap.Round)
            drawLine(colour, Offset(c.x + gap, c.y), Offset(c.x + arm, c.y), w, StrokeCap.Round)
            drawLine(colour, Offset(c.x, c.y - arm), Offset(c.x, c.y - gap), w, StrokeCap.Round)
            drawLine(colour, Offset(c.x, c.y + gap), Offset(c.x, c.y + arm), w, StrokeCap.Round)
        }
        drawCircle(Ink.Bg, 3.5.dp.toPx(), c)
        drawCircle(Ink.Amber, 2.dp.toPx(), c)
    }
}

/** Not in the spec: the width of the cross, dp. */
private const val PICK_CROSS_DP = 44

/**
 * The card of "בחירת נקודה" (spec 10, rule 12): the name of what is nearest the cross, "בחר נקודה זו" and "בטל".
 * [cross] is the point as the screen last read it, for the name; [at] reads it at the moment of the tap.
 */
@Composable
private fun PickBar(doc: SiteDoc, cross: PickAt?, pick: MapPick, at: () -> PickAt?) {
    val near = remember(doc, cross) { cross?.let { PickRules.near(doc, it.e, it.n) } }
    val context = LocalContext.current
    // the name with its kind, as the card shows it and as the form's button gets it
    fun label(n: PickNear?): String = PickRules.label(n, context.getString(R.string.w7_pick_no_name), of = { kind, name ->
        context.getString(
            when (kind) {
                SpotKind.LIFT_BOTTOM -> R.string.spot_lift_bottom
                SpotKind.LIFT_TOP -> R.string.spot_lift_top
                SpotKind.RUN -> R.string.spot_run
                SpotKind.PLACE -> R.string.spot_place
            },
            name,
        )
    })
    // for a point of a route: whether a way can lead there
    fun routable(p: PickAt): Boolean? {
        val ask = pick.routable ?: return true
        return ask(p.e, p.n)
    }
    val state = PickRules.state(
        cross, cross?.let { c -> PickRules.latLon(doc, c.e, c.n).let { pick.inArea(it.first, it.second) } }, doc.bounds,
        if (cross == null) true else routable(cross),
    )
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state == PickState.OUTSIDE) Txt(stringResource(R.string.w7_pick_outside), 14.5f, color = Ink.Bad, weight = 700)
        else if (state == PickState.OFF_WAYS) Txt(stringResource(R.string.w9_pick_off_ways), 14.5f, color = Ink.Bad, weight = 700)
        else Txt(label(near), 15.5f, weight = 700, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(
                stringResource(R.string.w7_pick_choose),
                onClick = {
                    // the point of this moment, not of the last reading: the map may have moved since
                    val p = at() ?: cross
                    if (p != null) {
                        val (lat, lon) = PickRules.latLon(doc, p.e, p.n)
                        if (PickRules.state(p, pick.inArea(lat, lon), doc.bounds, routable(p)) == PickState.OK) {
                            pick.choose(lat, lon, label(PickRules.near(doc, p.e, p.n)))
                        }
                    }
                },
                modifier = Modifier.weight(1f), enabled = state == PickState.OK, height = 52.dp, textSize = 16.5f, arrow = false,
            )
            PillButton(stringResource(R.string.w7_pick_cancel), Ink.Chip, Ink.Text, onClick = pick.cancel, height = 52.dp)
        }
    }
}

/** Where the follow of my position last put the view, and in which of the two views: what tells a move by hand. */
private class FollowHold {
    var at: PickAt? = null
    var view3d = true
}

/** The data line as it is written (spec 04): "מסלול 4 כחול · 2,320 מ׳", "מסלול 4 · 2,320 מ׳", or the height alone. */
@Composable
private fun dataLineText(line: DataLine): String {
    val grade = when (line.grade) {
        Grade.GREEN -> stringResource(R.string.grade_green)
        Grade.BLUE -> stringResource(R.string.grade_blue)
        Grade.RED -> stringResource(R.string.grade_red)
        Grade.BLACK -> stringResource(R.string.grade_black)
        else -> null
    }
    val run = line.run
    val alt = line.alt
    return when {
        run != null && grade != null && alt != null -> stringResource(R.string.w9_map_line_run_grade, run, grade, alt)
        run != null && grade != null -> stringResource(R.string.w9_map_line_run_grade_no_alt, run, grade)
        run != null && alt != null -> stringResource(R.string.w9_map_line_run, run, alt)
        run != null -> stringResource(R.string.w9_map_line_run_no_alt, run)
        else -> stringResource(R.string.w9_map_line_alt, alt.orEmpty())
    }
}

/**
 * The visibility strip (spec 04): "הקבוצה רואה אותך" with "הסתר אותי", or, in the warning colour, "הקבוצה לא רואה
 * אותך" with "הצג אותי". [later]: hidden without signal, so the note that the server still has the last position.
 */
@Composable
private fun VisibilityStrip(hidden: Boolean, later: Boolean, toggle: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp))
            .background(if (hidden) Ink.AmberSoft else Ink.GoodSoft).padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(
                stringResource(if (hidden) R.string.w9_map_unseen else R.string.w9_map_seen), 14f, Modifier.weight(1f),
                color = if (hidden) Ink.Warn else Ink.GoodText, weight = 700, maxLines = 1,
            )
            PillButton(
                stringResource(if (hidden) R.string.w9_map_show else R.string.w9_map_hide),
                if (hidden) Ink.Warn else Ink.Chip, if (hidden) Ink.OnWarn else Ink.Text, onClick = toggle, pad = 14.dp,
            )
        }
        if (later) Txt(stringResource(R.string.w9_map_hide_later), 12.5f, Modifier.padding(bottom = 4.dp), color = Ink.Amber, line = 18f)
    }
}
