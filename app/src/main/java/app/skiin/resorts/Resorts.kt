package app.skiin.resorts

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The public ski-resort data shipped with the app (assets written by tools/pack_resorts.py from
 * OpenSkiMap.org extracts, (c) OpenStreetMap contributors, ODbL):
 *  - `resorts_world.skibin`: every ski area of the world ([ResortIndex]);
 *  - `resorts_europe.skibin`: runs and lifts of the European areas ([ResortPack], stored
 *    uncompressed in the APK so that one resort can be read without touching the rest).
 *
 * Everything here is optional for the rest of the app: every accessor returns null instead of
 * throwing when an asset is missing or damaged, and nothing is loaded before somebody asks.
 */
object Resorts {
    private const val TAG = "SkiInResorts"
    const val ASSET_WORLD = "resorts_world.skibin"
    const val ASSET_EUROPE = "resorts_europe.skibin"
    const val ASSET_SITES = "resort_sites.json.gz"

    /** Intent extra of the 3D map: open on this resort (id of the world index) and show its official map. */
    const val EXTRA_RESORT_ID = "app.skiin.viewer.RESORT_ID"

    @Volatile
    private var index: ResortIndex? = null
    private val indexFailed = AtomicBoolean(false)
    private val warming = AtomicBoolean(false)
    private val indexLock = Any()

    private var pack: ResortPack? = null
    private var packFailed = false
    private val packLock = Any()

    // the last few resorts somebody looked at (detail + its matcher)
    private val cache = LinkedHashMap<String, ResortMatcher>(4, 0.75f, true)

    /** The index if it is already in memory; never blocks, never loads. */
    fun peekIndex(): ResortIndex? = index

    /** Starts loading the index on a background thread (once). Returns immediately. */
    fun warm(context: Context) {
        if (index != null || indexFailed.get()) return
        if (!warming.compareAndSet(false, true)) return
        val app = context.applicationContext
        try {
            Thread({
                try {
                    index(app)
                } finally {
                    warming.set(false)
                }
            }, "skiin-resorts").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 2 }.start()
        } catch (t: Throwable) {
            warming.set(false)
            Log.w(TAG, "cannot start the loader thread: $t")
        }
    }

    /** Blocking (a few hundred milliseconds the first time): call off the main thread. Null = not available. */
    fun index(context: Context): ResortIndex? {
        index?.let { return it }
        if (indexFailed.get()) return null
        synchronized(indexLock) {
            index?.let { return it }
            if (indexFailed.get()) return null
            val t0 = SystemClock.elapsedRealtime()
            return try {
                val idx = context.applicationContext.assets.open(ASSET_WORLD).use { ResortIndex.read(it) }
                index = idx
                Log.i(TAG, "index: ${idx.size} areas in ${SystemClock.elapsedRealtime() - t0} ms")
                idx
            } catch (t: Throwable) {
                indexFailed.set(true)
                Log.w(TAG, "resort index not available: $t")
                null
            }
        }
    }

    @Volatile
    private var sites: SiteCatalog? = null
    private val sitesFailed = AtomicBoolean(false)
    private val sitesLock = Any()

    /**
     * Sites, destinations and geographic groups ([SiteCatalog]). Blocking the first time (a few
     * hundred milliseconds): call off the main thread. Null = not available.
     */
    fun sites(context: Context): SiteCatalog? {
        sites?.let { return it }
        if (sitesFailed.get()) return null
        synchronized(sitesLock) {
            sites?.let { return it }
            if (sitesFailed.get()) return null
            val t0 = SystemClock.elapsedRealtime()
            return try {
                val am = context.applicationContext.assets
                // the packaging unpacks a .gz asset and stores it without the ending
                val stream = try {
                    am.open(ASSET_SITES.removeSuffix(".gz"))
                } catch (_: java.io.FileNotFoundException) {
                    am.open(ASSET_SITES)
                }
                val c = stream.use { SiteCatalog.read(it) }
                sites = c
                Log.i(TAG, "sites: ${c.sites.size} sites, ${c.dests.size} destinations, ${c.groups.size} groups in ${SystemClock.elapsedRealtime() - t0} ms")
                c
            } catch (t: Throwable) {
                sitesFailed.set(true)
                Log.w(TAG, "site catalog not available: $t")
                null
            }
        }
    }

    private fun pack(context: Context): ResortPack? {
        synchronized(packLock) {
            pack?.let { return it }
            if (packFailed) return null
            return try {
                val app = context.applicationContext
                val p = ResortPack { offset, length ->
                    app.assets.openFd(ASSET_EUROPE).use { fd ->
                        FileInputStream(fd.fileDescriptor).use { ins ->
                            val ch = ins.channel
                            val n = minOf(length.toLong(), fd.length - offset).coerceAtLeast(0L).toInt()
                            val buf = java.nio.ByteBuffer.allocate(n)
                            var pos = fd.startOffset + offset
                            while (buf.hasRemaining()) {
                                val r = ch.read(buf, pos)
                                if (r <= 0) break
                                pos += r
                            }
                            if (buf.hasRemaining()) buf.array().copyOf(buf.position()) else buf.array()
                        }
                    }
                }
                pack = p
                p
            } catch (t: Throwable) {
                packFailed = true
                Log.w(TAG, "resort pack not available: $t")
                null
            }
        }
    }

    /** Runs and lifts of one resort with their lookup; blocking, null when the pack does not cover it. */
    fun matcher(context: Context, id: String): ResortMatcher? {
        if (id.isEmpty()) return null
        synchronized(cache) { cache[id]?.let { return it } }
        val p = pack(context) ?: return null
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val d = p.load(id) ?: return null
            val m = ResortMatcher(d)
            Log.i(TAG, "detail $id: ${d.runs.size} runs, ${d.lifts.size} lifts in ${SystemClock.elapsedRealtime() - t0} ms")
            synchronized(cache) {
                cache[id] = m
                while (cache.size > 3) cache.remove(cache.keys.first())
            }
            m
        } catch (t: Throwable) {
            Log.w(TAG, "detail $id failed: $t")
            null
        }
    }

    fun detail(context: Context, id: String): ResortDetail? = matcher(context, id)?.detail

    /**
     * The resort whose official data describes the surroundings of a point: the one that contains
     * it (or lies within [maxM]) and has detail. Blocking.
     */
    fun detailedAt(context: Context, lat: Double, lon: Double, maxM: Double = 3000.0): Resort? {
        val idx = index(context) ?: return null
        return try {
            idx.around(lat, lon, maxM).firstOrNull { it.resort.hasDetail }?.resort
        } catch (t: Throwable) {
            Log.w(TAG, "locate failed: $t")
            null
        }
    }
}
