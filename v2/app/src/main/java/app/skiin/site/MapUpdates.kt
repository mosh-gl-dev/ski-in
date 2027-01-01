package app.skiin.site

import android.content.Context
import android.util.Log
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.HeightsGrid
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.map.MapFiles
import app.skiin.net.Api
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** "המפה עודכנה: [N] שינויים", to be shown once on the map of [site]; [count] null when the server sent the whole map. */
data class MapNote(val site: String, val count: Int?)

/**
 * Map updates from the server (spec 12, "מתי שינוי מתפרסם לכל המשתמשים"): asked for at every opening of the site's
 * map and at least every 24 hours with signal, as `GET /v1/site/<site>/map?version=N` without the account. The
 * changes are applied with the core ops engine ([MapUpdate]); the result is kept in the app's private storage
 * (`files/site-maps/<site>.doc.json`) and wins over the map shipped in the app (MapStore reads it). Without signal
 * the map stays at the version the phone has, with no message (spec 12, "כשהשרת לא זמין").
 */
object MapUpdates {
    private const val DIR = "site-maps"
    private const val SP = "skiin.site.map"
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-map-update").apply { isDaemon = true } }
    private val versions = ConcurrentHashMap<String, Int>()
    @Volatile private var engine: DocOps? = null

    private val noteFlow = MutableStateFlow<MapNote?>(null)
    /** The note the map shows once; [noteSeen] takes it away. */
    val note: StateFlow<MapNote?> get() = noteFlow

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun file(ctx: Context, site: String): File = File(File(ctx.applicationContext.filesDir, DIR), "$site.doc.json")

    /** The version of the kept update, 0 when there is none (cheap: MapStore polls it). */
    fun storedVersion(ctx: Context, site: String): Int =
        versions.getOrPut(site) { if (file(ctx, site).isFile) sp(ctx).getInt("v.$site", 0) else 0 }

    /** The JSON the map is drawn from when an update is kept, else null. Blocking. */
    fun shownText(ctx: Context, site: String): String? {
        val f = file(ctx, site)
        if (!f.isFile || !keptCounts(ctx, site)) return null
        return try {
            MapUpdate.shownText(DocJson.parseObj(f.readText(Charsets.UTF_8)))
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The kept update is at least as new as the downloaded pack of the site. A pack that came later (a newer
     * published version, packed by the server) wins over an older kept update. Blocking.
     */
    private fun keptCounts(ctx: Context, site: String): Boolean = storedVersion(ctx, site) >= MapFiles.packVersion(ctx, site)

    /** Asks whether a new map version is out. [opening]: the map was just opened; else only when 24 h passed. */
    fun check(ctx: Context, site: String, opening: Boolean) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        val last = sp(app).getLong("asked.$site", 0L)
        // from the recording, a check that failed (no signal) is tried again after MAP_CHECK_RETRY_MS, not every minute
        val due = if (opening) now - last >= SiteRules.MAP_CHECK_MIN_GAP_MS else now - sp(app).getLong("ok.$site", 0L) >= SiteRules.MAP_CHECK_EVERY_MS &&
            now - last >= SiteRules.MAP_CHECK_RETRY_MS
        if (!due) return
        sp(app).edit().putLong("asked.$site", now).apply()
        pool.execute { run(app, site) }
    }

    /**
     * The site channel told the version the server has published. A newer one than the phone's is fetched now, not at
     * the next opening of the map: the phones at the site see a published change at once (spec 12, "פרסם עכשיו";
     * the server's test "the phones at the site see it at once"). Asked once per version: a version that could not be
     * fetched or applied waits for the next opening or the 24 hours check, without a request on every state event.
     */
    fun announced(ctx: Context, site: String, version: Int) {
        val app = ctx.applicationContext
        if (version <= 0 || announcedAsked[site] == version) return
        announcedAsked[site] = version
        pool.execute {
            val have = base(app, site)?.second ?: return@execute
            if (version > have) {
                sp(app).edit().putLong("asked.$site", System.currentTimeMillis()).apply()
                run(app, site)
            }
        }
    }

    private val announcedAsked = ConcurrentHashMap<String, Int>()

    /** The map showed the note. */
    fun noteSeen(ctx: Context, site: String) {
        if (noteFlow.value?.site == site) noteFlow.value = null
        sp(ctx).edit().remove("note.$site").apply()
    }

    /** A note that was not shown yet (the update came while the map was closed) comes back when the map opens. */
    fun pendingNote(ctx: Context, site: String) {
        val p = sp(ctx)
        if (!p.contains("note.$site") || noteFlow.value != null) return
        val n = p.getInt("note.$site", -1)
        noteFlow.value = MapNote(site, n.takeIf { it >= 0 })
    }

    private fun asset(ctx: Context, path: String): String? = try {
        ctx.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (_: IOException) {
        null
    }

    /**
     * The raw document updates apply to, and its version: the kept update, else the pack or the map shipped in the app. The
     * version is always the one of the document returned: a kept file that cannot be read falls back to the shipped
     * map with the shipped map's version, so changes are never laid on a document they do not follow.
     */
    private fun base(ctx: Context, site: String): Pair<JMap, Int>? {
        val f = file(ctx, site)
        if (f.isFile && keptCounts(ctx, site)) try {
            val doc = DocJson.parseObj(f.readText(Charsets.UTF_8))
            val v = storedVersion(ctx, site).takeIf { it > 0 } ?: (doc["rev"] as? Number)?.toInt()
            if (v != null && v > 0) return doc to v
        } catch (_: Exception) {
        }
        // the map as it came to the phone: a downloaded pack, else the one shipped in the app. A pack is the version its
        // meta names (it may be a published one whose doc keeps its old rev); the shipped doc is version 1 (README)
        val doc = MapFiles.docText(ctx, site)?.let { runCatching { DocJson.parseObj(it) }.getOrNull() } ?: return null
        val v = MapFiles.packVersion(ctx, site).takeIf { it > 0 } ?: (doc["rev"] as? Number)?.toInt()?.takeIf { it > 0 } ?: 1
        return doc to v
    }

    private fun run(ctx: Context, site: String) {
        try {
            val (base, have) = base(ctx, site) ?: return
            val answer = MapUpdate.parse(SiteHttp.getText(ctx, "/v1/site/$site/map?version=$have"))
            val done: UpdatedDoc? = when (answer) {
                is MapAnswer.Same -> null
                // the whole map (a long list of changes): every version since the phone's is one change
                is MapAnswer.Full -> UpdatedDoc(MapUpdate.full(answer.doc, answer.version), answer.version, (answer.version - have).takeIf { it > 0 })
                is MapAnswer.Changes -> try {
                    val ops = engine ?: MapUpdate.engine { asset(ctx, it) }?.also { engine = it } ?: throw IllegalStateException("no edit rules")
                    val h = MapFiles.heightsText(ctx, site)?.let { runCatching { HeightsGrid.parse(it) }.getOrNull() }
                    UpdatedDoc(MapUpdate.apply(ops, base, answer.changes, answer.version, h), answer.version, answer.count)
                } catch (e: Exception) {
                    // a change that does not apply here: the whole map instead (version 0 is unknown to the server)
                    Log.w("SkiIn", "map update: ${e.message}; asking for the whole map")
                    val whole = MapUpdate.parse(SiteHttp.getText(ctx, "/v1/site/$site/map?version=0"))
                    if (whole is MapAnswer.Full) UpdatedDoc(MapUpdate.full(whole.doc, whole.version), whole.version, answer.count) else null
                }
            }
            if (done != null && done.version != have) keep(ctx, site, done)
            sp(ctx).edit().putLong("ok.$site", System.currentTimeMillis()).apply()
        } catch (f: Api.Fail) {
            if (f.status != 0) Log.w("SkiIn", "map update: ${f.status} ${f.code}")
        } catch (e: Exception) {
            Log.w("SkiIn", "map update: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun keep(ctx: Context, site: String, u: UpdatedDoc) {
        val f = file(ctx, site)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(DocJson.stringify(u.raw), Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        sp(ctx).edit().putInt("v.$site", u.version).putInt("note.$site", u.count ?: -1).apply()
        versions[site] = u.version
        noteFlow.value = MapNote(site, u.count)
    }
}
