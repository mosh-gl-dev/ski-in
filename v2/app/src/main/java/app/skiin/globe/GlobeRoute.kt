package app.skiin.globe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.core.globe.GlobeCamera
import app.skiin.core.globe.GlobeOpen
import app.skiin.core.globe.GlobeRules
import app.skiin.core.sites.Site
import app.skiin.core.sites.SiteCatalog
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trips
import app.skiin.rec.PlaceState
import app.skiin.rec.RecPlace
import app.skiin.sitelist.SiteListFrom
import app.skiin.core.packs.PackIndex
import app.skiin.core.packs.PackRules
import app.skiin.map.MapMode
import app.skiin.map.MapModes
import app.skiin.map.MapSite
import app.skiin.packs.PackDownloads
import app.skiin.packs.PackOffer
import app.skiin.packs.PackStore
import app.skiin.packs.PackSummary
import app.skiin.packs.rememberPackAsk
import app.skiin.sites.Sites
import app.skiin.ui.Dest
import app.skiin.ui.HistoryHub
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// The route of "הגלובוס" (spec 11): it joins the screen to the catalogue, the picture of the Earth, the ski days
// of "הגלישות שלי" and the place the recording knows. The screen itself knows none of these.

/**
 * "הגלובוס זוכר את הזווית והמרחק האחרונים רק עד סגירת האפליקציה": the last look, held by the process only.
 * Null until the globe was shown once in this process; then every opening (and every return from a screen
 * opened from the globe) starts where the last one ended.
 */
object GlobeMemory {
    /** lat, lon, zoom. */
    @Volatile
    var look: DoubleArray? = null

    /**
     * The site the globe is to turn to and open the card of when it is shown next: picked in "רשימת אתרים" opened
     * from the globe ("בחירת אתר שם מחזירה לגלובוס ממורכז על האתר, עם הכרטיס שלו פתוח"), or "הצג על הגלובוס" of a
     * site's page. Taken once.
     */
    @Volatile
    var focus: String? = null
}

/** The sites with ski days of mine, by catalogue index: how many ("גלשת כאן N ימים") and the latest holiday there. */
class GlobeMine(
    /** Ski days at the site of each index. */
    val days: Map<Int, Int>,
    /** The id of the latest holiday ([Dest.Trip]) with a ski day at the site of each index. */
    val trips: Map<Int, String>,
) {
    /** The indices, in catalogue order. */
    val indices: IntArray = days.keys.sorted().toIntArray()

    /** One flag per catalogue index: the marks ask it for every site every frame, which a boxed map lookup would not afford. */
    private val flags = BooleanArray((indices.lastOrNull() ?: -1) + 1).also { f -> for (i in indices) f[i] = true }

    /** Is there a ski day of mine at the site of index [i]. */
    fun has(i: Int): Boolean = i >= 0 && i < flags.size && flags[i]

    companion object {
        val NONE = GlobeMine(emptyMap(), emptyMap())

        /**
         * Counts every ski day (a day with at least one descent) by the site it was skied at, of every holiday.
         * A holiday that crossed to a second site counts as a holiday of both.
         */
        fun of(days: List<SkiDay>, catalog: SiteCatalog): GlobeMine {
            if (days.isEmpty() || catalog.sites.isEmpty()) return NONE
            val index = HashMap<String, Int>(catalog.sites.size * 2)
            catalog.sites.forEachIndexed { i, s -> index[s.id] = i }
            val count = HashMap<Int, Int>()
            for (d in days) {
                if (!d.skiDay) continue
                val i = index[d.site.key] ?: continue
                count[i] = (count[i] ?: 0) + 1
            }
            val trips = HashMap<Int, String>()
            // oldest first, so the latest holiday at a site is the one that stays
            for (t in Trips.group(days)) for (d in t.days) index[d.site.key]?.let { trips[it] = t.id }
            return GlobeMine(count, trips)
        }
    }
}

/** Where the globe flies when "האתרים שלי" is turned on: the middle of my sites, and far enough to see them all. */
object GlobeFit {
    /** lat, lon, zoom; null without sites. One site is shown as the opening shows a last site: its whole country. */
    fun of(sites: List<Site>, indices: IntArray, aspectHOverW: Double): DoubleArray? {
        if (indices.isEmpty()) return null
        if (indices.size == 1) return GlobeOpen.start(sites, sites[indices[0]].id, aspectHOverW)
        // the middle is the mean of the sites' directions from the centre of the Earth: right across the date line too
        var x = 0.0
        var y = 0.0
        var z = 0.0
        for (i in indices) {
            val la = Math.toRadians(sites[i].lat)
            val lo = Math.toRadians(sites[i].lon)
            x += cos(la) * cos(lo); y += cos(la) * sin(lo); z += sin(la)
        }
        val len = sqrt(x * x + y * y + z * z)
        if (len < 1e-9) return doubleArrayOf(0.0, 0.0, 1.0) // spread all round the Earth: the whole globe
        x /= len; y /= len; z /= len
        var reach = 0.0
        for (i in indices) {
            val la = Math.toRadians(sites[i].lat)
            val lo = Math.toRadians(sites[i].lon)
            val dot = (cos(la) * cos(lo) * x + cos(la) * sin(lo) * y + sin(la) * z).coerceIn(-1.0, 1.0)
            reach = maxOf(reach, Math.toDegrees(acos(dot)))
        }
        val lat = Math.toDegrees(kotlin.math.asin(z))
        val lon = Math.toDegrees(kotlin.math.atan2(y, x))
        return doubleArrayOf(lat, GlobeCamera.wrap(lon), GlobeOpen.fitZoom(reach * GlobeRules.COUNTRY_MARGIN, aspectHOverW))
    }
}

/** The equirectangular Earth of the asset, at its own size: the GL texture wants every pixel. Null when it cannot be read. */
private fun loadPicture(context: Context): Bitmap? = try {
    val o = BitmapFactory.Options().apply {
        inScaled = false
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    context.applicationContext.assets.open(GlobeUi.PICTURE_ASSET).use { BitmapFactory.decodeStream(it, null, o) }
} catch (t: Throwable) {
    Log.e("SkiIn", "cannot read the globe picture", t)
    null
}

/** "הגלובוס": what the screen needs, read off the main thread, and where each of its buttons leads. */
@Composable
fun GlobeRoute(state: ShellState) {
    val context = LocalContext.current
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    remember { RecPlace.publish(context) }
    val place by PlaceState.status.collectAsStateWithLifecycle()
    val catalog by produceState<SiteCatalog?>(null) { value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    // null while reading; a failed read is a picture of null inside a loaded state
    val picture by produceState<Loaded<Bitmap?>?>(null) { value = Loaded(withContext(Dispatchers.IO) { loadPicture(context) }) }
    // the last ski day decides the opening: wait for the stored days a moment, never longer than the spec's 2 seconds allow
    val historyReady by produceState(history.loaded || history.failed) {
        withTimeoutOrNull(GlobeUi.HISTORY_WAIT_MS) { store.state.first { it.loaded || it.failed } }
        value = true
    }
    val mainCountry = remember { app.skiin.Prefs(context).mainCountries.firstOrNull() }
    // the maps on the phone and the country packs, read again when a pack comes or goes
    val changes by PackStore.changes.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // "מהשרת: עדכון קטלוג האתרים וגודלי החבילות, פעם ביום לכל היותר"
        withContext(Dispatchers.IO) { PackDownloads.refreshIndex(context, PackRules.INDEX_EVERY_MS) }
    }
    // a first index (or a new one) brings the cards' "להורדה · [מדינה] · [X] MB"
    val indexTick by app.skiin.packs.PackLocal.indexTick.collectAsStateWithLifecycle()
    val packs by produceState<GlobePacks?>(null, changes, indexTick) { value = withContext(Dispatchers.IO) { GlobePacks.read(context) } }
    val ask = rememberPackAsk { state.go(Dest.Packs) }
    val cat = catalog
    val mine = remember(history.days, cat) { if (cat == null) GlobeMine.NONE else GlobeMine.of(history.days, cat) }
    // taken as the screen is shown, so a later return (from a holiday page) does not fly to it again
    val focusId = remember { GlobeMemory.focus.also { GlobeMemory.focus = null } }
    val focus = remember(cat, focusId) { if (cat == null || focusId == null) -1 else cat.sites.indexOfFirst { it.id == focusId } }
    val config = LocalConfiguration.current
    val aspect = config.screenHeightDp.toDouble() / config.screenWidthDp.coerceAtLeast(1)
    // decided once per showing of the screen: the remembered look of this process, or the spec's opening rule
    val start = remember(cat != null && historyReady) {
        if (cat == null || !historyReady) return@remember null
        GlobeMemory.look?.copyOf() ?: run {
            val lastDay = history.days.lastOrNull { it.skiDay }?.site?.key
            val last = lastDay?.takeIf { cat.site(it) != null }
            // "משתמש בלי ימי גלישה שבחר מדינה בשאלה 'איפה אתה גולש בעיקר': ממורכז על המדינה הראשונה שבחר"
            val main = if (last == null) mainCountry?.let { GlobeOpen.country(cat.sites, it, aspect) } else null
            main ?: GlobeOpen.start(cat.sites, last ?: place.mem.lastSite, aspect)
        }
    }
    val now = System.currentTimeMillis()
    val here = cat?.let { c -> place.mem.siteNow(now).takeIf { it.isNotEmpty() }?.let { id -> c.sites.indexOfFirst { it.id == id } } } ?: -1
    app.skiin.packs.PackAskDialogs(ask)
    GlobeScreen(
        GlobeView(
            sites = cat?.sites,
            picture = picture?.value,
            pictureFailed = picture != null && picture?.value == null,
            start = start,
            mine = mine,
            here = here,
            mapOnDevice = { id -> id == PackStore.SHIPPED || packs?.onPhone?.contains(id) == true },
            offer = { id -> packs?.offer(id) },
            aspect = aspect,
            focus = focus,
        ),
        GlobeActions(
            back = { state.back() },
            // spec 11: the "אתה כאן" card opens the map in "חי", every other site in "צפייה"
            openMap = { id ->
                if (MapModes.opens(id, place.mem.siteNow(System.currentTimeMillis())) == MapMode.LIVE) {
                    MapSite.open(id)
                    state.go(Dest.DevMap)
                } else state.go(Dest.SiteMap(id))
            },
            download = ask::site,
            packs = { state.go(Dest.Packs) },
            openTrip = { state.go(Dest.Trip(it)) },
            siteInfo = { state.go(Dest.SitePage(it)) },
            search = { state.go(Dest.SiteList(SiteListFrom.Globe)) },
            keep = { GlobeMemory.look = it },
        ),
    )
}

/** The maps on the phone and what each country pack takes, for the cards. Read off the main thread. */
private class GlobePacks(val onPhone: Set<String>, private val index: PackIndex?, private val fetch: Map<String, Long>) {
    fun offer(id: String): PackOffer? = index?.countryOf(id)?.let { cc -> PackOffer(cc, fetch[cc] ?: 0L) }

    companion object {
        fun read(context: Context): GlobePacks {
            val s = PackSummary.read(context)
            return GlobePacks(PackStore.sites(context).toSet(), s.index, s.plans.associate { it.cc to it.fetchBytes })
        }
    }
}

/** A value that finished loading, which may itself be null (a read that failed). */
private class Loaded<T>(val value: T)
