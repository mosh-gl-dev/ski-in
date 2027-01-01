package app.skiin.history

import android.content.Context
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
    private val seen = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var read = false

    /** The recording is at [site] (a catalogue id). Cheap when it is known already. */
    fun saw(ctx: Context, site: String) {
        if (site.isEmpty()) return
        load(ctx)
        if (!seen.add(site)) return
        sp(ctx).edit().putStringSet(KEY, HashSet(seen)).apply()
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
