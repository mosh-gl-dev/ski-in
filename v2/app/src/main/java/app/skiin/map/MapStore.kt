package app.skiin.map

import android.content.Context
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser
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
 */
class MapStore(context: Context) {
    private val app = context.applicationContext
    private val dir: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "maps")

    fun editedFile(site: String): File = File(dir, "$site.doc.json")

    fun builtIn(site: String): SiteDoc =
        SiteDocParser.parse(app.assets.open("maps/$site.doc.json").use { it.readBytes().toString(Charsets.UTF_8) })

    /** [lastGood] is kept on screen when the edited file cannot be used. */
    fun load(site: String, lastGood: SiteDoc?): LoadedMap {
        dir.mkdirs()
        val f = editedFile(site)
        if (!f.isFile) return LoadedMap(builtIn(site), 0, null)
        val stamp = f.lastModified()
        return try {
            LoadedMap(SiteDocParser.parse(f.readText(Charsets.UTF_8)), stamp, null)
        } catch (e: SiteDocError) {
            LoadedMap(lastGood ?: builtIn(site), stamp, e.message)
        } catch (e: Exception) {
            LoadedMap(lastGood ?: builtIn(site), stamp, e.toString())
        }
    }

    /** Changes when the edited file appears, changes or goes away. */
    fun stamp(site: String): Long {
        val f = editedFile(site)
        return if (f.isFile) f.lastModified() xor (f.length() shl 20) else 0L
    }
}
