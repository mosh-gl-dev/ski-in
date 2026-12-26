package app.skiin.globe

import android.graphics.Bitmap
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.skiin.R
import app.skiin.core.globe.GlobeCamera
import app.skiin.core.globe.GlobeMark
import app.skiin.core.globe.GlobeMarks
import app.skiin.core.globe.GlobeRules
import app.skiin.core.globe.GlobeSearch
import app.skiin.core.sites.Site
import app.skiin.map3d.globe.GlobeGlView
import app.skiin.ui.Card
import app.skiin.ui.ChoiceChip
import app.skiin.ui.IconBubble
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LocalBars
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RoundButton
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TextInput
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import app.skiin.ui.inkStyle
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The numbers of the globe screen that only the screen uses: how the marks and names are drawn and how long the
 * opening may wait. What moves the globe and how marks group is in [GlobeRules] (core).
 */
object GlobeUi {
    /** The Earth's picture: 4096 x 2048, equirectangular, lon -180 at x = 0, lat 90 at y = 0 (as the first app's). */
    const val PICTURE_ASSET = "globe/globe.webp"

    /**
     * The opening waits this long at most for the stored ski days (the last one decides where the globe opens),
     * ms. The spec wants the globe within 2 seconds; the picture is read meanwhile.
     */
    const val HISTORY_WAIT_MS = 1200L

    /** "סמן אתר": the radius of the dot and of its dark edge, dp. The touch target is [GlobeRules.TAP_DP]. */
    const val DOT_DP = 4.5f
    const val DOT_EDGE_DP = 1.5f

    /** "סמן קבוצה": the smallest radius of the round badge, and the room around its number, dp. */
    const val BADGE_DP = 13f
    const val BADGE_PAD_DP = 6f

    /** Names appear only from this zoom on ("שמות נראים רק במבט קרוב"). */
    const val NAMES_MIN_ZOOM = 4.0

    /** "כשיש מקום ל-12 תווים לפחות בלי חפיפה": a name is drawn only where this many characters would fit. */
    const val NAME_ROOM_CHARS = 12

    /** Between a dot and its name, dp. */
    const val NAME_GAP_DP = 5f

    /** At most this many names a frame: past it the screen is full anyway, and every name costs a measure. */
    const val MAX_NAMES = 60

    /** The ring round the site whose card is open, dp. */
    const val PIN_DP = 10f

    /** "סמן האתר הזה פועם": one beat of the ring round the site the phone is at, and how far it grows, dp. */
    const val PULSE_MS = 1400
    const val PULSE_DP = 20f

    /** The list of a group mark that stays together even at the closest look is at most this high, dp. */
    const val GROUP_LIST_MAX_DP = 300

    /**
     * The site whose card opens is brought to this share of the screen's height from the top: between the top bar
     * (search and chip, about a quarter) and the card (the lower half), not under the card.
     */
    const val CARD_SITE_Y = 0.36f

    /** The shade behind the top bar and the system bars, so marks passing under them do not mix with the text, dp. */
    const val TOP_SHADE_DP = 150

    /** Names stay below the title, the search and the chip: this far below the status bar, dp. */
    const val NAMES_TOP_DP = 165
    const val BOTTOM_SHADE_DP = 28
}

/** What the globe screen shows. [sites] is null until the catalogue is read; [start] is null until the opening is decided. */
class GlobeView(
    val sites: List<Site>?,
    /** The Earth; null while it is read or when it could not be. */
    val picture: Bitmap?,
    val pictureFailed: Boolean,
    /** lat, lon, zoom. */
    val start: DoubleArray?,
    val mine: GlobeMine,
    /** The index of the site the phone is at now ("אתה כאן"), -1 for none. */
    val here: Int,
    /** The id of the one site whose map the app has. */
    val mapSite: String,
    /** The screen's height over its width. */
    val aspect: Double,
)

/** What the globe screen can ask the shell to do. */
class GlobeActions(
    val back: () -> Unit = {},
    /** "פתח את המפה" of the site whose map the app has. */
    val openMap: () -> Unit = {},
    /** "גלשת כאן N ימים": the holiday page of this id. */
    val openTrip: (String) -> Unit = {},
    val siteInfo: () -> Unit = {},
    /** The look (lat, lon, zoom) when the screen goes, kept for the next opening in this process. */
    val keep: (DoubleArray) -> Unit = {},
)

/** A card over the globe takes its own touches: a tap on its empty part must not reach the globe under it. */
private fun Modifier.ownTouches(): Modifier = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/** A small magnifier, drawn like the icons of [Icons]. */
private val SearchIcon = app.skiin.ui.IconDef("M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13zM15.3 15.3L20 20")

/**
 * "הגלובוס" (spec 11): the Earth in 3D with a mark for every ski site, amber where I skied, a search, the chip
 * "האתרים שלי" and the card of one site. The dark space and the top bar show at once; the globe comes when its
 * picture is read. When the 3D drawing fails the search still opens the cards.
 */
@Composable
fun GlobeScreen(view: GlobeView, act: GlobeActions) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val bars = LocalBars.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val sites = view.sites
    val mine = view.mine

    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var mineOnly by rememberSaveable { mutableStateOf(false) }
    var group by remember { mutableStateOf<IntArray?>(null) }
    var glFailed by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val frame = remember { mutableIntStateOf(0) }
    val globe = remember { GlobeGlView(context) }
    val measurer = rememberTextMeasurer()
    val painter = remember(measurer, density) { MarkPainter(measurer, density) }
    val taps = remember { LastTap() }
    val searchFocus = remember { FocusRequester() }
    val keepNow by rememberUpdatedState(act.keep)

    val failed = view.pictureFailed || glFailed
    val live = shown && !failed
    val only = if (mineOnly && mine.indices.isNotEmpty()) mine.indices else null

    fun closeSearch() {
        focus.clearFocus()
        keyboard?.hide()
        searching = false
    }

    /** Opens the card of site [i] and brings it to the middle, at least [zoom] close. */
    fun open(i: Int, zoom: Double) {
        selected = i
        group = null
        val s = sites?.getOrNull(i) ?: return
        if (live) {
            val to = aboveCard(globe.cam, s.lat, s.lon, max(globe.cam.zoom, zoom))
            globe.flyTo(to[0], to[1], to[2])
        }
    }

    fun tapAt(x: Float, y: Float) {
        val all = sites ?: return
        if (searching) closeSearch()
        val m = painter.hit(painter.marks(globe.cam, all, only, frame.intValue, selected), x, y)
        if (m == null) {
            if (selected >= 0 || group != null) {
                selected = -1
                group = null
            } else if (taps.double(x, y, GlobeRules.TAP_DP * density)) {
                // "לחיצה כפולה מקרבת בשלב אחד"
                val at = DoubleArray(2)
                if (globe.cam.pick(x, y, at)) globe.flyTo(at[0], at[1], globe.cam.zoom * GlobeRules.CLUSTER_ZOOM_STEP)
            }
            return
        }
        if (m.count == 1) {
            open(m.lead, 1.0)
        } else if (globe.cam.zoom >= GlobeRules.MAX_ZOOM * ZOOM_EPS) {
            // already as close as the globe goes and still together: the sites are listed to pick from
            selected = -1
            group = m.members
        } else {
            val s = all[m.lead]
            globe.flyTo(s.lat, s.lon, globe.cam.zoom * GlobeRules.CLUSTER_ZOOM_STEP)
        }
    }

    SideEffect {
        globe.onTap = { x, y -> tapAt(x, y) }
        globe.onFailed = { glFailed = true }
    }
    DisposableEffect(globe) {
        globe.onMoved = { frame.intValue++ }
        onDispose {
            // "חזרה מכל אחד מהם מחזירה לגלובוס באותה זווית ובאותו מרחק"
            if (shown) keepNow(doubleArrayOf(globe.cam.lat, globe.cam.lon, globe.cam.zoom))
            globe.onMoved = null
            globe.onTap = null
            globe.onFailed = null
        }
    }
    LifecycleResumeEffect(globe) {
        globe.onResume()
        onPauseOrDispose { globe.onPause() }
    }
    val picture = view.picture
    val start = view.start
    LaunchedEffect(picture, start, sites, failed) {
        if (shown || failed || picture == null || start == null || sites == null) return@LaunchedEffect
        globe.jump(start[0], start[1], start[2])
        globe.start(picture)
        shown = true
    }
    val pulse: State<Float>? = if (view.here >= 0 && live) {
        rememberInfiniteTransition(label = "here").animateFloat(
            0f, 1f, infiniteRepeatable(tween(GlobeUi.PULSE_MS), RepeatMode.Restart), label = "beat",
        )
    } else {
        null
    }

    // the search counts only while it shows something: an empty field left focused after the keyboard went down
    // (the first back hides the keyboard by itself) must not eat a back press that changes nothing on the screen
    BackHandler(enabled = selected >= 0 || group != null || (searching && query.isNotEmpty())) {
        when {
            selected >= 0 || group != null -> {
                selected = -1
                group = null
            }
            else -> {
                closeSearch()
                query = ""
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        if (live) {
            AndroidView({ globe }, Modifier.fillMaxSize())
            if (sites != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val f = frame.intValue // every move of the camera draws the marks again
                    painter.topClear = (bars.top + GlobeUi.NAMES_TOP_DP.dp).toPx()
                    with(painter) { draw(globe.cam, sites, only, f, mine, selected, view.here, pulse?.value ?: -1f) }
                }
            }
            // the space behind the title, the search and the system bars darkens, so marks passing under them stay
            // apart from the text
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(bars.top + GlobeUi.TOP_SHADE_DP.dp)
                    .background(Brush.verticalGradient(0f to Ink.Bg.copy(alpha = .92f), .6f to Ink.Bg.copy(alpha = .55f), 1f to Color.Transparent)),
            )
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bars.bottom + GlobeUi.BOTTOM_SHADE_DP.dp)
                    .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Ink.Bg.copy(alpha = .85f))),
            )
        }
        if (failed) {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IconBubble(Icons.Globe, size = 56.dp, iconSize = 30.dp)
                Txt(stringResource(R.string.globe_failed), 18f, weight = 700, align = TextAlign.Center)
                Txt(stringResource(R.string.globe_failed_hint), 14f, color = Ink.Dim, align = TextAlign.Center)
                // spec 11: "וכפתור שפותח את 'רשימת אתרים'": the list is the search field here
                PrimaryButton(stringResource(R.string.globe_failed_search), {
                    searching = true
                    searchFocus.requestFocus()
                    keyboard?.show()
                }, height = 52.dp, textSize = 17f, arrow = false)
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(top = bars.top + 8.dp, start = 16.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TopBar(stringResource(R.string.globe_title), act.back)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextInput(
                        query, {
                            query = it
                            searching = true
                        },
                        stringResource(R.string.globe_search_hint),
                        Modifier.focusRequester(searchFocus).onFocusChanged { if (it.isFocused) searching = true },
                    )
                    if (query.isEmpty()) LineIcon(SearchIcon, 20.dp, Ink.Dim, Modifier.align(Alignment.CenterEnd).padding(end = 14.dp))
                }
                if (query.isNotEmpty()) {
                    RoundButton(Icons.Close, stringResource(R.string.globe_search_clear), {
                        query = ""
                        searching = true
                    }, iconSize = 20.dp)
                }
            }
            val found = remember(query, sites) { if (sites == null) emptyList() else GlobeSearch.find(sites, query) }
            if (searching && query.trim().length >= GlobeRules.SEARCH_MIN && sites != null) {
                Results(found, sites) { i ->
                    closeSearch()
                    query = ""
                    open(i, GlobeRules.FOUND_ZOOM)
                }
            } else if (mine.indices.isNotEmpty() && sites != null) {
                ChoiceChip(stringResource(R.string.globe_mine), mineOnly, {
                    mineOnly = !mineOnly
                    // "האתרים שלי" דולק: מוצגים רק סמני הענבר, והגלובוס מתרחק עד שכולם נראים
                    if (mineOnly && live) GlobeFit.of(sites, mine.indices, view.aspect)?.let { globe.flyTo(it[0], it[1], it[2]) }
                }, Modifier.widthIn(min = 132.dp))
            }
        }

        val cardMod = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = bars.bottom + 12.dp).ownTouches()
        val site = sites?.getOrNull(selected)
        val members = group
        if (site != null) {
            SiteCard(
                site, mine.days[selected] ?: 0, mine.trips[selected], here = selected == view.here,
                openable = site.id == view.mapSite, act = act, onClose = { selected = -1 }, modifier = cardMod,
            )
        } else if (members != null && sites != null) {
            GroupCard(members, sites, onPick = { open(it, 1.0) }, onClose = { group = null }, modifier = cardMod)
        }
    }
}

/**
 * Where to turn the globe so that the place [lat], [lon] stands at [GlobeUi.CARD_SITE_Y] of the screen's height,
 * in the open space between the top bar and the site card, rather than in the middle where the card hides it.
 * Returns lat, lon, zoom.
 */
private fun aboveCard(cam: GlobeCamera, lat: Double, lon: Double, zoom: Double): DoubleArray {
    val there = GlobeCamera().also {
        it.w = cam.w
        it.h = cam.h
        it.lat = lat
        it.lon = lon
        it.zoom = zoom
    }
    val at = DoubleArray(2)
    val below = cam.h * (0.5f - GlobeUi.CARD_SITE_Y)
    return if (there.pick(cam.w / 2f, cam.h / 2f + below, at)) doubleArrayOf(at[0], at[1], zoom) else doubleArrayOf(lat, lon, zoom)
}

/** A zoom this share of [GlobeRules.MAX_ZOOM] counts as the closest look (a pinch rarely lands on it exactly). */
private const val ZOOM_EPS = 0.98

/** Two taps on nothing, close in time and place, are a double tap. */
private class LastTap {
    private var ms = 0L
    private var x = 0f
    private var y = 0f

    fun double(x: Float, y: Float, near: Float): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val hit = now - ms <= ViewConfiguration.getDoubleTapTimeout() && hypot(x - this.x, y - this.y) <= near
        ms = if (hit) 0L else now
        this.x = x
        this.y = y
        return hit
    }
}

/** The name of a site as the spec shows it: Hebrew when there is one, else the Latin. */
private fun title(s: Site): String = s.name(hebrew = true)

/** The Latin name under the Hebrew one; null when they are the same. */
private fun latin(s: Site): String? = s.en.takeIf { s.he.isNotEmpty() && it.isNotEmpty() && it != s.he }

/** The main country of a site in Hebrew ("אוסטריה"). */
private fun country(s: Site): String {
    val cc = s.countries.firstOrNull() ?: return ""
    return try {
        Locale("", cc).getDisplayCountry(Locale("he")).ifEmpty { cc }
    } catch (_: Throwable) {
        cc
    }
}

/** Kilometres of piste as the card writes them: whole above 10, one decimal below. */
private fun kmText(km: Double): String =
    if (km >= 10 || km == floor(km)) km.roundToInt().toString() else String.format(Locale.US, "%.1f", km)

/** The rows found by the search; a tap picks one. */
@Composable
private fun Results(found: List<Int>, sites: List<Site>, onPick: (Int) -> Unit) {
    Card(Modifier.fillMaxWidth().ownTouches()) {
        if (found.isEmpty()) {
            Txt(stringResource(R.string.globe_search_none), 14f, Modifier.padding(16.dp), color = Ink.Dim)
        }
        found.forEachIndexed { n, i ->
            if (n > 0) RowLine()
            val s = sites[i]
            Column(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onPick(i) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Txt(title(s), 15.5f, weight = 700, maxLines = 1)
                Txt(listOfNotNull(latin(s), country(s).ifEmpty { null }).joinToString(" · "), 12.5f, color = Ink.Dim, maxLines = 1)
            }
        }
    }
}

/**
 * "כרטיס אתר": its name, country, piste and top, my ski days there and the map. Spec 11 also has "המפה במכשיר"
 * or a download line: only one site's map exists, so the others say it is not ready instead of a download.
 */
@Composable
private fun SiteCard(
    site: Site, days: Int, trip: String?, here: Boolean, openable: Boolean, act: GlobeActions, onClose: () -> Unit,
    modifier: Modifier,
) {
    Card(modifier, radius = 24.dp, pad = PaddingValues(16.dp), gap = 12.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (here) Tag(stringResource(R.string.globe_here), Ink.AmberSoft, Ink.Amber, Modifier.padding(bottom = 4.dp))
                Txt(title(site), 21f, weight = 800, maxLines = 2)
                latin(site)?.let { Txt(it, 14f, color = Ink.Dim, maxLines = 1) }
                Txt(country(site), 13.5f, color = Ink.Dim, maxLines = 1)
            }
            RoundButton(Icons.Close, stringResource(R.string.globe_close), onClose, iconSize = 20.dp)
        }
        val facts = buildList {
            if (site.km > 0) add(stringResource(R.string.globe_km, kmText(site.km)))
            if (site.top > 0) add(stringResource(R.string.globe_top, NumberFormat.getIntegerInstance(Locale.US).format(site.top)))
            if (site.lifts > 0) add(pluralStringResource(R.plurals.globe_lifts, site.lifts, site.lifts))
        }
        if (facts.isNotEmpty()) Txt(facts.joinToString(" · "), 14.5f, weight = 500)
        if (days > 0) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.SurfaceHi)
                    .then(if (trip != null) Modifier.clickable(role = Role.Button) { act.openTrip(trip) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBubble(Icons.History, size = 36.dp, iconSize = 20.dp, bg = Ink.AmberSoft, tint = Ink.Amber)
                Txt(pluralStringResource(R.plurals.globe_days, days, days), 15f, Modifier.weight(1f), weight = 700)
                if (trip != null) LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
            }
        }
        if (openable) {
            Txt(stringResource(R.string.globe_map_on_phone), 13f, color = Ink.Good)
            PrimaryButton(stringResource(R.string.globe_open_map), act.openMap, height = 52.dp, textSize = 17f)
        } else {
            Txt(stringResource(R.string.globe_map_not_ready), 14f, color = Ink.Dim)
        }
        TextLink(stringResource(R.string.globe_site_info), act.siteInfo)
    }
}

/** The sites of a group mark that stays together at the closest look, to pick one. */
@Composable
private fun GroupCard(members: IntArray, sites: List<Site>, onPick: (Int) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    Card(modifier, radius = 24.dp, pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), gap = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(pluralStringResource(R.plurals.globe_group_title, members.size, members.size), 17f, Modifier.weight(1f), weight = 800)
            RoundButton(Icons.Close, stringResource(R.string.globe_close), onClose, iconSize = 20.dp)
        }
        Column(Modifier.heightIn(max = GlobeUi.GROUP_LIST_MAX_DP.dp).verticalScroll(rememberScrollState())) {
            members.forEachIndexed { n, i ->
                if (n > 0) RowLine()
                val s = sites[i]
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { onPick(i) }.padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Txt(title(s), 15.5f, weight = 700, maxLines = 1)
                    val sub = listOfNotNull(latin(s), if (s.km > 0) stringResource(R.string.globe_km, kmText(s.km)) else null)
                    if (sub.isNotEmpty()) Txt(sub.joinToString(" · "), 12.5f, color = Ink.Dim, maxLines = 1)
                }
            }
        }
    }
}

/**
 * Draws the marks of one frame over the GL globe and answers which mark a tap hit. The marks are worked out once
 * per camera change ([GlobeGlView.onMoved] bumps the frame number) and kept, so a tap and the "אתה כאן" beat
 * do not group the whole catalogue again. Names are measured once per site, only when one may fit, and kept.
 */
private class MarkPainter(private val measurer: TextMeasurer, private val density: Float) {
    private var frame = -1
    private var only: IntArray? = null
    private var selected = -1
    private var w = 0
    private var h = 0
    private var marks: List<GlobeMark> = emptyList()
    // the sites to group: [only] (or all) without the open card's site, made again only when one of the two changes
    private var groupedFor: IntArray? = null
    private var groupedSel = -2
    private var groupedSize = -1
    private var grouped: IntArray? = null
    private val names = HashMap<Int, TextLayoutResult>()
    private val latins = HashMap<Int, TextLayoutResult>()
    private val counts = HashMap<Int, TextLayoutResult>()
    private var room: Float = -1f
    /** No name starts above this line, px: above it are the title, the search and the chip. */
    var topClear: Float = 0f
    private val nameStyle = inkStyle(12.5f, 700, Ink.Text).copy(shadow = Shadow(Color(0xE6000000), Offset.Zero, 6f))
    private val latinStyle = inkStyle(10.5f, 500, Ink.SnowShade).copy(shadow = Shadow(Color(0xE6000000), Offset.Zero, 5f))
    private val countStyle = inkStyle(12f, 800, Ink.PrimaryText)
    private val dark = Color(0xFF0B1428)
    private val p = FloatArray(2)
    /** The height of one line of a name, measured with [room]. */
    private var lineH: Float = 0f
    // per frame, kept between frames so that drawing at 90 Hz allocates nothing: the marks on the screen (indices
    // into the frame's marks), their boxes (left, top, right, bottom) and the boxes of the names placed so far
    private var vis = IntArray(0)
    private var rects = FloatArray(0)
    private var taken = FloatArray(GlobeUi.MAX_NAMES * 4)
    private var nTaken = 0
    private val badgeFill = Ink.PrimarySoft.copy(alpha = .94f)
    private val badgeRing = Stroke(1.5f * density)
    private val pinEdge = Stroke(4.5f * density)
    private val pinRing = Stroke(2.5f * density)
    private val pulseRing = Stroke(2f * density)

    /**
     * The marks of this frame. The open card's site ([selected]) never hides inside a group: it is left out of the
     * grouping and gets a mark of its own, so the site the user just picked is always seen where it is.
     */
    fun marks(cam: GlobeCamera, sites: List<Site>, only: IntArray?, frame: Int, selected: Int): List<GlobeMark> {
        if (frame != this.frame || only !== this.only || selected != this.selected || cam.w != w || cam.h != h) {
            val sel = selected.takeIf { it >= 0 && it < sites.size } ?: -1
            val pool = if (sel < 0) only else grouping(sites.size, only, sel)
            val list = GlobeMarks.cluster(cam, sites, pool, GlobeRules.CLUSTER_DP * density)
            marks = if (sel >= 0 && cam.project(sites[sel].lat, sites[sel].lon, p)) {
                // first, so that its name is placed before any other
                ArrayList<GlobeMark>(list.size + 1).apply {
                    add(GlobeMark(p[0], p[1], intArrayOf(sel)))
                    addAll(list)
                }
            } else {
                list
            }
            this.frame = frame
            this.only = only
            this.selected = selected
            w = cam.w
            h = cam.h
        }
        return marks
    }

    private fun grouping(n: Int, only: IntArray?, sel: Int): IntArray {
        if (only === groupedFor && sel == groupedSel && n == groupedSize) grouped?.let { return it }
        val from = only ?: IntArray(n) { it }
        val out = from.filter { it != sel }.toIntArray()
        groupedFor = only
        groupedSel = sel
        groupedSize = n
        grouped = out
        return out
    }

    /** The nearest mark within [GlobeRules.TAP_DP] (a badge: within its own radius too), null for none. */
    fun hit(marks: List<GlobeMark>, x: Float, y: Float): GlobeMark? {
        var best: GlobeMark? = null
        var bestD = Float.MAX_VALUE
        for (m in marks) {
            val reach = max(GlobeRules.TAP_DP * density, if (m.count > 1) badgeRadius(m.count) else 0f)
            val d = hypot(m.x - x, m.y - y)
            if (d <= reach && d < bestD) {
                best = m
                bestD = d
            }
        }
        return best
    }

    private fun countText(n: Int): TextLayoutResult = counts.getOrPut(n) { measurer.measure(n.toString(), countStyle) }

    private fun badgeRadius(n: Int): Float = max(GlobeUi.BADGE_DP * density, countText(n).size.width / 2f + GlobeUi.BADGE_PAD_DP * density)

    fun DrawScope.draw(cam: GlobeCamera, sites: List<Site>, only: IntArray?, frame: Int, mine: GlobeMine, selected: Int, here: Int, pulse: Float) {
        val list = marks(cam, sites, only, frame, selected)
        val dot = GlobeUi.DOT_DP * density
        if (vis.size < list.size) {
            vis = IntArray(list.size + 64)
            rects = FloatArray(vis.size * 4)
        }
        // the marks cover the whole near side of the globe; only those on the screen are drawn, named and in the way
        // of a name (at a close look most of the near side is off the screen, and the name test is marks x names)
        var nv = 0
        for ((k, m) in list.withIndex()) {
            val r = if (m.count == 1) dot + GlobeUi.DOT_EDGE_DP * density else badgeRadius(m.count)
            if (m.x + r < 0f || m.x - r > size.width || m.y + r < 0f || m.y - r > size.height) continue
            if (m.count == 1) {
                val c = if (mine.has(m.lead)) Ink.Amber else Ink.PrimaryText
                drawCircle(dark, r, Offset(m.x, m.y))
                drawCircle(c, dot, Offset(m.x, m.y))
            } else {
                var anyMine = false
                for (i in m.members) if (mine.has(i)) { anyMine = true; break }
                drawCircle(badgeFill, r, Offset(m.x, m.y))
                drawCircle(if (anyMine) Ink.Amber else Ink.Primary, r, Offset(m.x, m.y), style = badgeRing)
                val t = countText(m.count)
                drawText(t, topLeft = Offset(m.x - t.size.width / 2f, m.y - t.size.height / 2f))
            }
            vis[nv] = k
            rects[nv * 4] = m.x - r; rects[nv * 4 + 1] = m.y - r; rects[nv * 4 + 2] = m.x + r; rects[nv * 4 + 3] = m.y + r
            nv++
        }
        // the names: the open card's site first, then the biggest (the marks' own order); a group is named after its
        // biggest site, so a crowded place still says where it is. A name that does not fit waits for a closer look
        if (cam.zoom >= GlobeUi.NAMES_MIN_ZOOM) {
            if (room < 0f) {
                val probe = measurer.measure("א".repeat(GlobeUi.NAME_ROOM_CHARS), nameStyle)
                room = probe.size.width.toFloat()
                lineH = probe.size.height.toFloat()
            }
            nTaken = 0
            var placed = 0
            for (pass in 0..1) {
                for (v in 0 until nv) {
                    if (placed >= GlobeUi.MAX_NAMES) break
                    val m = list[vis[v]]
                    if ((m.count == 1 && m.lead == selected) != (pass == 0)) continue
                    if (name(m, v, nv, sites)) placed++
                }
            }
        }
        // the open card's site and the site the phone is at, wherever their marks went
        if (selected >= 0 && selected < sites.size && cam.project(sites[selected].lat, sites[selected].lon, p)) {
            drawCircle(dark, GlobeUi.PIN_DP * density, Offset(p[0], p[1]), style = pinEdge)
            drawCircle(Ink.Primary, GlobeUi.PIN_DP * density, Offset(p[0], p[1]), style = pinRing)
        }
        if (here >= 0 && here < sites.size && pulse >= 0f && cam.project(sites[here].lat, sites[here].lon, p)) {
            val r = dot + pulse * GlobeUi.PULSE_DP * density
            drawCircle(Ink.Amber.copy(alpha = 1f - pulse), r, Offset(p[0], p[1]), style = pulseRing)
        }
    }

    /**
     * Places and draws the name of the one-site mark [m] (visible mark [v] of [nv]) beside its dot; false when it does
     * not fit. The smallest box a name can take (room for 12 characters, one line) is tried first, so a crowded
     * place costs no text measuring.
     */
    private fun DrawScope.name(m: GlobeMark, v: Int, nv: Int, sites: List<Site>): Boolean {
        // beside the mark's own circle: a dot's, or a group badge's
        val gap = (rects[v * 4 + 2] - rects[v * 4]) / 2f + GlobeUi.NAME_GAP_DP * density
        val minTop = m.y - lineH / 2f
        if (!fits(m.x - gap - room, minTop, m.x - gap, minTop + lineH, v, nv) &&
            !fits(m.x + gap, minTop, m.x + gap + room, minTop + lineH, v, nv)
        ) return false
        val s = sites[m.lead]
        val name = names.getOrPut(m.lead) { measurer.measure(title(s), nameStyle) }
        // a group's name is one line: the second line would only crowd the badges around it
        val lat = if (m.count > 1) null else latin(s)?.let { l -> latins.getOrPut(m.lead) { measurer.measure(l, latinStyle) } }
        val tw = max(name.size.width, lat?.size?.width ?: 0).toFloat()
        val th = (name.size.height + (lat?.size?.height ?: 0)).toFloat()
        val boxW = max(tw, room)
        val top = m.y - th / 2f
        // Hebrew reads from the right: the name starts beside the dot on its left; else on its right
        val textRight = when {
            fits(m.x - gap - boxW, top, m.x - gap, top + th, v, nv) -> {
                take(m.x - gap - boxW, top, m.x - gap, top + th)
                m.x - gap
            }
            fits(m.x + gap, top, m.x + gap + boxW, top + th, v, nv) -> {
                take(m.x + gap, top, m.x + gap + boxW, top + th)
                m.x + gap + tw
            }
            else -> return false
        }
        drawText(name, topLeft = Offset(textRight - name.size.width, top))
        lat?.let { drawText(it, topLeft = Offset(textRight - it.size.width, top + name.size.height)) }
        return true
    }

    private fun take(l: Float, t: Float, r: Float, b: Float) {
        if (taken.size < (nTaken + 1) * 4) taken = taken.copyOf(taken.size * 2)
        taken[nTaken * 4] = l; taken[nTaken * 4 + 1] = t; taken[nTaken * 4 + 2] = r; taken[nTaken * 4 + 3] = b
        nTaken++
    }

    /** Inside the screen, clear of every name drawn so far and of every mark on the screen but its own ([own]). */
    private fun DrawScope.fits(l: Float, t: Float, r: Float, b: Float, own: Int, nv: Int): Boolean {
        if (l < 0f || t < topClear || r > size.width || b > size.height) return false
        for (k in 0 until nTaken) {
            if (l < taken[k * 4 + 2] && taken[k * 4] < r && t < taken[k * 4 + 3] && taken[k * 4 + 1] < b) return false
        }
        for (k in 0 until nv) {
            if (k == own) continue
            if (l < rects[k * 4 + 2] && rects[k * 4] < r && t < rects[k * 4 + 3] && rects[k * 4 + 1] < b) return false
        }
        return true
    }
}
