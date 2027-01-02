package app.skiin.packs

import android.content.Context
import android.util.Log
import app.skiin.core.packs.CatalogCountry
import app.skiin.core.packs.PackCatalog
import app.skiin.core.packs.PackIndex
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackMeta
import app.skiin.core.packs.PackQueue
import app.skiin.core.packs.PackRules
import app.skiin.core.packs.QueueItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * What the downloads keep on the phone beside the packs themselves: the queue, the countries the user downloaded,
 * and the last index the server sent (its body as it came, an HTTP answer, so the sizes show without reception).
 * Nothing of it is sent anywhere: "המדינות שנבחרו אינן נשמרות בשרת כמידע על המשתמש".
 */
object PackLocal {
    private const val SP = "skiin.packs"
    private const val QUEUE = "queue"
    private const val COUNTRIES = "countries"
    private const val INDEX_ETAG = "indexEtag"
    private const val INDEX_AT = "indexAtMs"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    // ---- the queue

    @Synchronized
    fun queue(ctx: Context): List<QueueItem> = PackQueue.decode(sp(ctx).getString(QUEUE, null))

    @Synchronized
    fun editQueue(ctx: Context, change: (List<QueueItem>) -> List<QueueItem>): List<QueueItem> {
        val next = change(queue(ctx))
        sp(ctx).edit().putString(QUEUE, PackQueue.encode(next)).apply()
        return next
    }

    // ---- the countries the user downloaded ("במכשיר")

    fun countries(ctx: Context): Set<String> = sp(ctx).getStringSet(COUNTRIES, emptySet())?.toSet() ?: emptySet()

    @Synchronized
    fun setCountry(ctx: Context, cc: String, on: Boolean) {
        val now = countries(ctx)
        sp(ctx).edit().putStringSet(COUNTRIES, if (on) now + cc else now - cc).apply()
    }

    // ---- the detail levels (spec 10, rule 11: "נקבעת לכל מדינה בנפרד")

    private const val LEVEL = "level."
    private const val FRESH = "levelNew"

    /** The level the user chose for each country: at its download, or by "עבור לרמה ...". */
    fun levels(ctx: Context): Map<String, PackLevel> {
        val out = HashMap<String, PackLevel>()
        for ((k, v) in sp(ctx).all) {
            if (k.startsWith(LEVEL)) PackLevel.of(v as? String)?.let { out[k.removePrefix(LEVEL)] = it }
        }
        return out
    }

    fun level(ctx: Context, cc: String): PackLevel? = PackLevel.of(sp(ctx).getString(LEVEL + cc, null))

    /** Keeps [level] for country [cc]; null forgets it (the country was deleted). */
    fun setLevel(ctx: Context, cc: String, level: PackLevel?) {
        val e = sp(ctx).edit()
        if (level == null) e.remove(LEVEL + cc) else e.putString(LEVEL + cc, level.code)
        e.apply()
    }

    /** "רמת פירוט להורדות חדשות": the picker of both screens. "קלה" until the user picks. */
    fun freshLevel(ctx: Context): PackLevel = PackLevel.of(sp(ctx).getString(FRESH, null)) ?: PackRules.DEFAULT_LEVEL

    fun setFreshLevel(ctx: Context, level: PackLevel) = sp(ctx).edit().putString(FRESH, level.code).apply()

    // ---- the index

    /** Not in [PackStore.dir]: its size would count in "המפות תופסות". */
    private fun indexFile(ctx: Context) = File(ctx.applicationContext.filesDir, "pack-index.json")

    @Volatile
    private var cached: PackIndex? = null

    private val indexBump = MutableStateFlow(0)

    /**
     * Ticks each time a new index is kept, so a screen that showed no sizes (the globe's card, the site page, before
     * the first index) reads them again. Not [PackStore.changes]: no pack came or went, the map need not reload.
     */
    val indexTick: StateFlow<Int> = indexBump

    /** The last index the server sent, null when it never answered. Blocking on its first read. */
    fun index(ctx: Context): PackIndex? {
        cached?.let { return it }
        val f = indexFile(ctx)
        if (!f.isFile) return null
        return try {
            PackIndex.parse(f.readText(Charsets.UTF_8)).also { cached = it }
        } catch (e: Exception) {
            Log.w("SkiIn", "packs: kept index unreadable (${e.javaClass.simpleName})")
            null
        }
    }

    /** The index read already, without touching the disk (for a frame of a screen). */
    fun indexCached(): PackIndex? = cached

    fun indexEtag(ctx: Context): String = sp(ctx).getString(INDEX_ETAG, "") ?: ""

    /** When the server last answered for the index (200 or 304); 0 when never. */
    fun indexAtMs(ctx: Context): Long = sp(ctx).getLong(INDEX_AT, 0L)

    @Synchronized
    fun keepIndex(ctx: Context, text: String, index: PackIndex, etag: String, atMs: Long) {
        val f = indexFile(ctx)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        cached = index
        sp(ctx).edit().putString(INDEX_ETAG, etag).putLong(INDEX_AT, atMs).apply()
        indexBump.value = indexBump.value + 1
    }

    // ---- the catalogue that comes with the app

    /** Written by v2/tools/build_map_packs.py from the server's pack index. */
    private const val CATALOG_ASSET = "packs/index.json"

    @Volatile
    private var catalogCached: List<CatalogCountry>? = null

    /**
     * The countries with a map pack as the APK knows them (spec 11: "אין קליטה: רשימת המדינות מוצגת מהקטלוג
     * שבהתקנה, עם הגדלים שנשמרו בו"). Shown only until the server's index was fetched once ([index]). Empty when
     * the asset cannot be read. Blocking on its first read; nothing is asked of the network.
     */
    fun catalog(ctx: Context): List<CatalogCountry> {
        catalogCached?.let { return it }
        val read = try {
            PackCatalog.parse(ctx.applicationContext.assets.open(CATALOG_ASSET).use { it.readBytes().toString(Charsets.UTF_8) })
        } catch (e: Exception) {
            Log.w("SkiIn", "packs: bundled catalogue unreadable (${e.javaClass.simpleName})")
            emptyList()
        }
        catalogCached = read
        return read
    }

    fun touchIndex(ctx: Context, atMs: Long) = sp(ctx).edit().putLong(INDEX_AT, atMs).apply()

    // ---- the packs on the phone

    /** The meta line of every downloaded site (null for a line that cannot be read). */
    fun metas(ctx: Context): Map<String, PackMeta?> = PackStore.sites(ctx).associateWith { meta(ctx, it) }

    fun meta(ctx: Context, site: String): PackMeta? = try {
        PackStore.metaFile(ctx, site).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.let { PackMeta.parse(it) }
    } catch (_: Exception) {
        null
    }

    /** What each downloaded site takes on the phone: its two unpacked files and its meta line. */
    fun disk(ctx: Context): Map<String, Long> = PackStore.sites(ctx).associateWith { s ->
        PackStore.docFile(ctx, s).length() + PackStore.heightsFile(ctx, s).length() + PackStore.metaFile(ctx, s).length()
    }

    /** When site [s] was last written ("תאריך העדכון"), 0 when it is not on the phone. */
    fun writtenMs(ctx: Context, s: String): Long = PackStore.metaFile(ctx, s).takeIf { it.isFile }?.lastModified()
        ?: PackStore.docFile(ctx, s).takeIf { it.isFile }?.lastModified() ?: 0L
}
