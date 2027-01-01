package app.skiin.map.edit

import android.content.Context
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map.MapFiles
import app.skiin.packs.PackStore
import app.skiin.site.MapUpdates
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.DocRules
import app.skiin.core.sitedoc.ops.HeightsGrid
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.renderText
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Where the AI edit reads and writes. An interface, so the model runs in a PC unit test with plain files. */
interface EditFiles {
    /** The text of an app asset, or null when the app ships none. */
    fun asset(path: String): String?

    /** The edited map file MapStore reads instead of the asset when it exists. */
    fun editedDoc(site: String): File

    /** Folder of the personal layers. */
    val personalDir: File

    /**
     * The map version the server published and the phone kept (app.skiin.site.MapUpdates), which MapStore shows
     * instead of the asset; null where there is none.
     */
    fun publishedDoc(site: String): File? = null

    /**
     * The site's map as it came to the phone, before the published update and the user's edits: the app's asset, or on
     * the phone a downloaded country pack (app.skiin.map.MapFiles). Null when the phone has no map of the site.
     */
    fun shippedDoc(site: String): String? = asset(EditConst.assetDoc(site))

    /** The height grid that came with [shippedDoc], or null. */
    fun shippedHeights(site: String): String? = asset(EditConst.assetHeights(site))

    /** Changes when [shippedDoc] of the site is another file (a pack downloaded again); empty for the app's asset. */
    fun shippedStamp(site: String): String = ""
}

/** The phone: app assets, <external files>/maps (as MapStore), filesDir/edits. Call off the main thread. */
class AndroidEditFiles(context: Context) : EditFiles {
    private val app = context.applicationContext

    override fun asset(path: String): String? = try {
        app.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (_: IOException) {
        null
    }

    // MapStore: File(app.getExternalFilesDir(null) ?: app.filesDir, "maps")
    override fun editedDoc(site: String): File =
        File(File(app.getExternalFilesDir(null) ?: app.filesDir, EditConst.MAPS_DIR), EditConst.docFileName(site))

    override val personalDir: File get() = File(app.filesDir, EditConst.PERSONAL_DIR)

    override fun publishedDoc(site: String): File = MapUpdates.file(app, site)

    // as MapStore reads them: a downloaded pack before the asset. Without this the edit knew only the shipped site.
    override fun shippedDoc(site: String): String? = MapFiles.docText(app, site)

    override fun shippedHeights(site: String): String? = MapFiles.heightsText(app, site)

    override fun shippedStamp(site: String): String =
        if (PackStore.downloaded(app, site)) java.lang.Long.toHexString(MapFiles.signature(app, site)) else ""
}

/** The edit engine, or why there is none. */
sealed class EngineSetup {
    class Ready(val ops: DocOps) : EngineSetup()
    class Off(val reasonHe: String, val detail: String = "") : EngineSetup()
}

/** The base doc the map shows: its tree and a content hash ("a:" the map that came to the phone, "u:<sha1>" a published update, "f:<sha1>" the edited file). */
class BaseDoc(val tree: JMap, val hash: String)

/** Reading the rules, the base doc and the heights. Blocking: call off the main thread. */
object EditSetup {

    /** DocOps from assets/edit. rules.json is required; the schemas and model names are used when present. */
    fun engine(files: EditFiles): EngineSetup {
        val rulesText = files.asset(EditConst.ASSET_RULES) ?: return EngineSetup.Off(EditTexts.NO_RULES)
        return try {
            val rules = DocRules.parse(rulesText)
            val names = files.asset(EditConst.ASSET_MODELS)?.let { modelNames(it) } ?: emptyList()
            val opsSchema = files.asset(EditConst.ASSET_OPS_SCHEMA)?.let { DocJson.parseObj(it) }
            val batchSchema = files.asset(EditConst.ASSET_BATCH_SCHEMA)?.let { DocJson.parseObj(it) }
            EngineSetup.Ready(DocOps(rules, names, opsSchema, batchSchema))
        } catch (e: Exception) {
            EngineSetup.Off(EditTexts.BAD_RULES, e.toString())
        }
    }

    /** models.json: {"names": [...]}, a list, or an object whose keys are the names. */
    fun modelNames(text: String): List<String> = when (val j = DocJson.parse(text)) {
        is Map<*, *> -> (j["names"] as? List<*>)?.filterIsInstance<String>() ?: j.keys.filterIsInstance<String>()
        is List<*> -> j.filterIsInstance<String>()
        else -> emptyList()
    }

    /** What [base] would read now, as a hash only (cheap enough to poll, as MapStore polls its stamp). */
    fun baseHash(files: EditFiles, site: String): String {
        val f = files.editedDoc(site)
        if (f.isFile) return try { "f:" + sha1(f.readBytes()) } catch (_: IOException) { "a:" }
        val u = files.publishedDoc(site)
        if (u != null && u.isFile) {
            // polled every WATCH_MS: hash the published map again only when its size or time changed
            val key = Triple(u.path, u.length(), u.lastModified())
            hashCache?.let { (k, h) -> if (k == key) return h }
            return try { ("u:" + sha1(u.readBytes())).also { hashCache = key to it } } catch (_: IOException) { "a:" }
        }
        return "a:" + files.shippedStamp(site)
    }

    @Volatile private var hashCache: Pair<Triple<String, Long, Long>, String>? = null

    /**
     * The doc MapStore shows: the edited file when it exists and SiteDocParser reads it, else [lastGood] (MapStore
     * keeps the last good doc on screen); else the published map update when it reads (MapStore.published: a newer
     * version than the asset, the one the server's edit works on); else the asset. Null when there is no asset either.
     */
    fun base(files: EditFiles, site: String, lastGood: BaseDoc?): BaseDoc? {
        val f = files.editedDoc(site)
        if (f.isFile) {
            try {
                val bytes = f.readBytes()
                val text = bytes.toString(Charsets.UTF_8)
                SiteDocParser.parse(text)                      // the same gate as MapStore.load
                return BaseDoc(DocJson.parseObj(text), "f:" + sha1(bytes))
            } catch (_: Exception) {
                if (lastGood != null) return lastGood
            }
        }
        files.publishedDoc(site)?.takeIf { it.isFile }?.let { u ->
            try {
                val bytes = u.readBytes()
                val raw = DocJson.parseObj(bytes.toString(Charsets.UTF_8))
                SiteDocParser.parse(renderText(raw))           // the gate of MapUpdates.shownText + MapStore.builtIn
                return BaseDoc(raw, "u:" + sha1(bytes))
            } catch (_: Exception) {
                // as MapStore.builtIn: an update this build cannot read leaves the shipped map
            }
        }
        val stamp = files.shippedStamp(site)               // before the read: a pack that changes meanwhile is read again
        val text = files.shippedDoc(site) ?: return null
        return try { BaseDoc(DocJson.parseObj(text), "a:$stamp") } catch (_: Exception) { null }
    }

    /** The site's heights grid, or null (then folding treats the ground as unknown, as context.py without heights). */
    fun heights(files: EditFiles, site: String): DocHeights? =
        files.shippedHeights(site)?.let { try { HeightsGrid.parse(it) } catch (_: Exception) { null } }

    fun personalFile(files: EditFiles, site: String) = File(files.personalDir, EditConst.personalFileName(site))

    /** The file of the site's proposals that wait for a decision (core PendingStore). */
    fun sentFile(files: EditFiles, site: String) = File(files.personalDir, EditConst.sentFileName(site))

    private fun sha1(b: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }
}
