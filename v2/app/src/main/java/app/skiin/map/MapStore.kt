package app.skiin.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map.edit.EditFold
import app.skiin.packs.PackStore
import app.skiin.site.MapUpdates
import app.skiin.site.SiteChannel
import app.skiin.site.SiteClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** A loaded map and where it came from. */
class LoadedMap(
    val doc: SiteDoc,
    /** Last-modified time of the edited file, or 0 for the map shipped in the app. */
    val editedAtMs: Long,
    /** Why the edited file was refused; the shown map is then the last good one. */
    val error: String?,
)

/**
 * Where maps come from. The app ships a map per site, and a country download brings more (MapFiles); a file with the
 * same name in the phone's
 * `maps` folder replaces it, and is read again whenever it changes. That is the quick edit loop:
 * change the JSON on the PC, push the file, see the map change with the app still open.
 * Between the two, a map update from the server (app.skiin.site.MapUpdates) replaces the shipped map.
 */
class MapStore(context: Context) {
    private val app = context.applicationContext
    private val dir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "maps")

    fun editedFile(site: String): File = File(dir, "$site.doc.json")

    /**
     * The map as the server publishes it: the last map update kept on the phone (app.skiin.site.MapUpdates), else
     * the one shipped in the app. Without the phone's own edits; its `rev` is the server's map version.
     */
    fun builtIn(site: String): SiteDoc {
        // a kept update that this build cannot read (a newer format, a damaged file) never leaves the site without a
        // map: the shipped one is the last resort
        MapUpdates.shownText(app, site)?.let { t -> runCatching { return SiteDocParser.parse(t) } }
        return SiteDocParser.parse(shipped(site))
    }

    /**
     * The server's map version of [doc], as [builtIn] gave it for [site]: a downloaded pack is the version its meta
     * names, which its doc's `rev` does not say (MapFiles.packVersion); a kept update and the shipped doc carry it in
     * `rev` (README "Map versions"). Blocking.
     */
    fun version(site: String, doc: SiteDoc): Int {
        val pack = MapFiles.packVersion(app, site)
        return if (pack > 0 && MapUpdates.storedVersion(app, site) < pack) pack else maxOf(1, doc.rev)
    }

    /** The map as it came to the phone: a downloaded pack or the app's assets (MapFiles). Throws when neither has it. */
    private fun shipped(site: String): String =
        MapFiles.docText(app, site) ?: throw java.io.FileNotFoundException("no map of $site on the phone")

    private fun published(site: String): String = MapUpdates.shownText(app, site) ?: shipped(site)

    /**
     * The site's height grid from its downloaded pack or the app's assets, or null when there is none or it cannot
     * be read: the map is then drawn flat and navigation does not know up from down.
     */
    fun heights(site: String): Heights? = try {
        MapFiles.heightsText(app, site)?.let { Heights.parse(it) }
    } catch (_: Exception) {
        null
    }

    /**
     * [lastGood] is kept on screen when the edited file cannot be used. The person's own voice edits
     * (app.skiin.map.edit) are laid over whichever map is read, so a reload never drops them.
     */
    fun load(site: String, lastGood: SiteDoc?): LoadedMap {
        dir.mkdirs()
        val f = editedFile(site)
        val stamp = if (f.isFile) f.lastModified() else 0L
        return try {
            val text = if (f.isFile) f.readText(Charsets.UTF_8) else published(site)
            LoadedMap(SiteDocParser.parse(EditFold.apply(app, site, text) ?: text), stamp, null)
        } catch (e: SiteDocError) {
            LoadedMap(lastGood ?: builtIn(site), stamp, e.message)
        } catch (e: Exception) {
            LoadedMap(lastGood ?: builtIn(site), stamp, e.toString())
        }
    }

    /** A map that the voice edit just produced. Null when it cannot be used: the shown map then stays. */
    fun folded(json: String, shown: LoadedMap?): LoadedMap? = try {
        LoadedMap(SiteDocParser.parse(json), shown?.editedAtMs ?: 0L, null)
    } catch (_: Exception) {
        null
    }

    /**
     * Changes when the edited file appears, changes or goes away. It is a checksum of the content and
     * not the file time: a pushed file keeps the time it had on the PC, so two edits saved within the
     * same second would look the same.
     */
    fun stamp(site: String): Long {
        val f = editedFile(site)
        // a map update kept on the phone changes the stamp too (its version, read from memory)
        val v = MapUpdates.storedVersion(app, site).toLong()
        if (!f.isFile) return if (v == 0L) 0L else (v shl 1) or 1L
        return try {
            val crc = java.util.zip.CRC32()
            crc.update(f.readBytes())
            (crc.value shl 1) or 1L
        } catch (_: Exception) {
            f.lastModified() or 1L
        }
    }
}

/**
 * The map that is open: the document as [MapStore] last gave it, its heights and which view shows it. It lives
 * in the shell, so the map screen, the plan screen and the day screen all work on the same document object, and
 * coming back to the map does not read or build anything again.
 */
class MapModel {
    /** The site whose map [loaded] is; null before the first one was read. */
    var site by mutableStateOf<String?>(null)
        internal set
    var loaded by mutableStateOf<LoadedMap?>(null)
        internal set
    /** Null until they are read, and for a site that has none. */
    var heights by mutableStateOf<Heights?>(null)
        internal set
    /** True for the 3D view, false for the view from above. */
    var view3d by mutableStateOf(true)
    /**
     * "הראה את [שם] במפה" (spec 05): the member id of the friend the map is to open on. The map screen looks at
     * them and marks them once, then sets this back to null; a friend with no point at the site is let go.
     */
    var focusFriend by mutableStateOf<String?>(null)
    /**
     * Set to true by the caller that opens the development map (More > "פיתוח", the debug intent), right before it
     * goes to the map: that map stays "חי" wherever the phone is (rule 12's check is not made, [LiveEntry.DEV]).
     * It is a request, not a state: the map in "חי" that opens next, or the one already on the screen, takes it and
     * sets it back to false at once, and keeps the answer with its own screen. So nothing of it is left for a map
     * opened later, whatever happened to the stack in between.
     */
    var devEntry by mutableStateOf(false)
    /**
     * The request of a map in "צפייה" for a plan that only plans: the depth of the stack the "תכנון מסלול" it is
     * opening right now will stand at, -1 for none. The plan screen that opens takes it ([rememberPlanOnly]) and
     * keeps the answer with its own screen, so a second map, a closed map or a stack started again change nothing
     * for a plan that is already open, and leave nothing behind for a plan opened later at the same depth.
     */
    internal var viewPlanAsk = -1
    /**
     * The depth of the plan screen that is planning only and is on the screen now, or under the list it opened; -1
     * when that plan is not such a one. Written by the plan screen itself each time it is shown ([rememberPlanOnly]).
     */
    internal var viewPlanDepth by mutableStateOf(-1)

    /** Called by the map right before it opens "תכנון מסלול" at [depth]: [only] when the map is in "צפייה". */
    fun askViewPlan(depth: Int, only: Boolean) {
        viewPlanAsk = if (only) depth else -1
    }

    /**
     * For the list opened over the plan screen standing at [depth] of the stack (ShellState.depth): true when that
     * plan was opened from a map in "צפייה", and so plans between two points without my position and without
     * "התחל ניווט" (spec 04, rule 12). The plan screen itself uses what [rememberPlanOnly] returns.
     */
    fun planOnly(depth: Int): Boolean = LiveGate.planOnly(viewPlanDepth, depth)
    internal var stamp = Long.MIN_VALUE
    internal var heightsRead = false
    /** The pack of [site] the map was read from (MapFiles.signature): written again or removed since, it is read again. */
    internal var packs = Long.MIN_VALUE

    companion object {
        /**
         * The site whose map the app ships. Which site the map shows is [MapSite.current]; this stays only for the
         * code that still names the shipped site.
         */
        @Deprecated("The map shows MapSite.current; the shipped site is PackStore.SHIPPED", ReplaceWith("PackStore.SHIPPED", "app.skiin.packs.PackStore"))
        const val SITE = PackStore.SHIPPED
    }
}

/**
 * For "תכנון מסלול": whether this plan screen only plans, because the map that opened it was in "צפייה" (spec 04,
 * rule 12, decision 168). [depth] reads the depth of the stack (ShellState.depth). The answer is taken once, when
 * the screen opens, and kept with the screen itself (the shell keeps what a screen saves for as long as it is in the
 * stack, through the screens that cover it and through a rotation), so it belongs to this one plan screen and to
 * no other. While the screen is shown, and under the list it opens, [MapModel.planOnly] answers the same for its depth.
 */
@Composable
fun rememberPlanOnly(model: MapModel, depth: () -> Int): Boolean {
    val at = remember { depth() }
    val only = rememberSaveable { model.viewPlanAsk == at }
    DisposableEffect(model, only) {
        model.viewPlanAsk = -1
        model.viewPlanDepth = if (only) at else -1
        onDispose {
            // closed or replaced, and not covered by the list opened over it
            if (depth() <= at && model.viewPlanDepth == at) model.viewPlanDepth = -1
        }
    }
    return only
}

/**
 * Keeps [model] equal to what [MapStore] has for the site of [MapSite.current], for as long as the calling screen is
 * shown: reads the map once, again whenever the edited file changes (the phone's side of the quick edit loop), and
 * from the start when the shown site changes or a pack is written or removed ([PackStore.changes]).
 */
@Composable
fun KeepMapLoaded(model: MapModel) {
    val context = LocalContext.current
    val store = remember { MapStore(context) }
    remember { MapSite.ensure(context) }
    val site by MapSite.current.collectAsState()
    val packs by PackStore.changes.collectAsState()
    LaunchedEffect(model, site, packs) {
        // the closing hours are read with the site's clock, which needs the catalogue (app.skiin.site.SiteClock)
        SiteChannel.attach(context)
        val (there, sig) = withContext(Dispatchers.IO) {
            // the site's clock reads the catalogue once: here, not on the main thread where the planner asks for it
            SiteClock.zone(context, site)
            PackStore.onDevice(context, site) to MapFiles.signature(context, site)
        }
        if (!there) {
            // a pack removed while its map was chosen: the shipped map, which is always there
            MapSite.open(PackStore.SHIPPED)
            return@LaunchedEffect
        }
        if (model.site != site) {
            // another site: nothing of the last one is shown meanwhile, nor kept as its "last good" map
            model.loaded = null
            model.heights = null
            model.site = site
            model.heightsRead = false
            model.stamp = Long.MIN_VALUE
        } else if (model.packs != sig) {
            // its own pack changed (a country download ticks once per site: the others do not read the map again)
            model.heightsRead = false
            model.stamp = Long.MIN_VALUE
        }
        model.packs = sig
        if (!model.heightsRead) {
            model.heights = withContext(Dispatchers.IO) { store.heights(site) }
            model.heightsRead = true
        }
        while (true) {
            val stamp = withContext(Dispatchers.IO) { store.stamp(site) }
            if (stamp != model.stamp) {
                val last = model.loaded?.doc
                val next = withContext(Dispatchers.IO) { runCatching { store.load(site, last) }.getOrNull() }
                if (next == null) {
                    // neither the pack nor the assets could be read: the shipped map rather than an endless "loading"
                    if (site != PackStore.SHIPPED) MapSite.open(PackStore.SHIPPED)
                    return@LaunchedEffect
                }
                model.loaded = next
                model.stamp = stamp
                MapSite.shown(context, site)
            }
            delay(Rules.MAP_RELOAD_CHECK_MS)
        }
    }
}
