package app.skiin.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map.edit.EditFold
import app.skiin.site.MapUpdates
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
 * Where maps come from. The app ships a map per site; a file with the same name in the phone's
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

    private fun shipped(site: String): String =
        app.assets.open("maps/$site.doc.json").use { it.readBytes().toString(Charsets.UTF_8) }

    private fun published(site: String): String = MapUpdates.shownText(app, site) ?: shipped(site)

    /**
     * The site's height grid from the app's assets, or null when the app ships none or it cannot be read: the
     * map is then drawn flat and navigation does not know up from down.
     */
    fun heights(site: String): Heights? = try {
        Heights.parse(app.assets.open("maps/$site.heights.json").use { it.readBytes().toString(Charsets.UTF_8) })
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
    internal var stamp = Long.MIN_VALUE
    internal var heightsRead = false

    companion object {
        /** The one site shipped for now. The site catalogue replaces this constant. */
        const val SITE = "3e67d6a45d39"
    }
}

/**
 * Keeps [model] equal to what [MapStore] has, for as long as the calling screen is shown: reads the map once,
 * and again whenever the edited file changes. This is the phone's side of the quick edit loop.
 */
@Composable
fun KeepMapLoaded(model: MapModel) {
    val context = LocalContext.current
    val store = remember { MapStore(context) }
    LaunchedEffect(model) {
        if (!model.heightsRead) {
            model.heights = withContext(Dispatchers.IO) { store.heights(MapModel.SITE) }
            model.heightsRead = true
        }
        while (true) {
            val stamp = withContext(Dispatchers.IO) { store.stamp(MapModel.SITE) }
            if (stamp != model.stamp) {
                val last = model.loaded?.doc
                model.loaded = withContext(Dispatchers.IO) { store.load(MapModel.SITE, last) }
                model.stamp = stamp
            }
            delay(Rules.MAP_RELOAD_CHECK_MS)
        }
    }
}
