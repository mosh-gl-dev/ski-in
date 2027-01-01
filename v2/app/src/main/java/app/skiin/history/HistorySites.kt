package app.skiin.history

import android.content.Context
import app.skiin.data.RecFiles
import java.util.concurrent.ConcurrentHashMap

/**
 * The catalogue sites the recording was ever at, by id only (no time, no position): which downloaded maps the days
 * are read with. Reading a day loads the map of every site it may be at, and a country download holds dozens of
 * sites; only those the phone recorded at can hold a day. The shipped site is always read, so imported days of the
 * first app (all at Ischgl) need no entry. Kept in the app's private storage; any thread.
 */
object HistorySites {
    private const val SP = "skiin.history.sites"
    private const val KEY = "seen"
    /** The recording files [learn] looked at already, each as name:size:time. No position and no site in it. */
    private const val KEY_FILES = "files"
    private val learning = Any()
    private val seen = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var read = false

    /** The recording is at [site] (a catalogue id). Cheap when it is known already. */
    fun saw(ctx: Context, site: String) {
        if (site.isEmpty()) return
        load(ctx)
        if (!seen.add(site)) return
        sp(ctx).edit().putStringSet(KEY, HashSet(seen)).apply()
    }

    /**
     * Tells [saw] of the sites of every recording file that was not looked at yet, or that changed since: days that
     * were restored, transferred or imported were not recorded by this phone, so nothing told of their sites, and
     * they would be read without their map and stay days with no story. [siteAt] gives the catalogue id of the site
     * a place is in. Reads files: never on the main thread.
     */
    fun learn(ctx: Context, files: RecFiles, siteAt: (Double, Double) -> String?) {
        synchronized(learning) {
            val sp = sp(ctx)
            val known = sp.getStringSet(KEY_FILES, null) ?: emptySet<String>()
            val now = HashSet<String>()
            for (date in files.dates()) {
                val f = files.file(date) ?: continue
                val stamp = f.name + ":" + f.length() + ":" + f.lastModified()
                if (stamp in known) {
                    now.add(stamp)
                    continue
                }
                // a file that could not be read is not noted, so it is looked at again the next time
                try {
                    val lines = files.lines(date) ?: continue
                    for (id in RecSites.of(lines, siteAt)) saw(ctx, id)
                    now.add(stamp)
                } catch (_: Exception) {
                }
            }
            if (now != known) sp.edit().putStringSet(KEY_FILES, now).apply()
        }
    }

    /** Every site [saw] was told of. */
    fun all(ctx: Context): Set<String> {
        load(ctx)
        return HashSet(seen)
    }

    /** Forgets every site: the person's data left the phone (spec 11, "מחיקת החשבון והנתונים"). */
    fun clear(ctx: Context) {
        synchronized(this) {
            seen.clear()
            read = true
            sp(ctx).edit().clear().commit()
        }
    }

    private fun load(ctx: Context) {
        if (read) return
        synchronized(this) {
            if (read) return
            sp(ctx).getStringSet(KEY, null)?.let { seen.addAll(it) }
            read = true
        }
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)
}
