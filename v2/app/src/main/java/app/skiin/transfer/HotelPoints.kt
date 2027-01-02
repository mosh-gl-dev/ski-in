package app.skiin.transfer

import android.content.Context
import app.skiin.Prefs
import app.skiin.core.transfer.ExportDay
import app.skiin.core.transfer.HotelPoint
import app.skiin.core.transfer.Hotels
import java.time.LocalDate

/**
 * The hotel of each holiday on this phone, one a site, as export, import, backup and restore carry it (spec 11:
 * "ונקודת המלון של כל חופשה"). Kept in the settings file of [Prefs] beside the hotel the route planner reads
 * (Prefs.navHotel), so deleting the account empties it with the rest (Prefs.clearAll). Any thread.
 *
 * The route planner keeps one marked place and not the site it is at. A place it saved before the hotels had a site
 * is filed under a site only once the planner found it on that site's map ([adopt]); nothing is guessed from the
 * map that was shown last, which may be of another site.
 *
 * "מחק הכול" must not get the erased person's hotels back from a restore that was still running: what a flow
 * writes ([take], [restored], [wentUp]) is dropped when the storage was emptied since the flow began ([era]).
 */
object HotelPoints {
    /** The file of Prefs. */
    private const val FILE = "skiin"
    private const val KEY = "navHotels"
    /** For each site, which day's copy in the backup carries its hotel (Hotels.carried), one "site=..." a line. */
    private const val KEY_SENT = "navHotelsSent"
    /** Written once into the file; emptied with it by Prefs.clearAll, which is how a flow sees the deletion. */
    private const val KEY_ERA = "navHotelsEra"
    private val lock = Any()
    /** Goes up on [reset]: the deletion of the account, for a flow that began before it. */
    @Volatile private var epoch = 0

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * What a flow (import, restore, sync) takes when it begins and gives back with what it writes: the writing is
     * dropped when everything of the person was deleted in between. Two signs, as either may be the one that is
     * seen: [reset], and a mark in the file that Prefs.clearAll empties with the rest.
     */
    fun era(ctx: Context): String = synchronized(lock) {
        val sp = sp(ctx)
        var mark = sp.getString(KEY_ERA, "").orEmpty()
        if (mark.isEmpty()) {
            mark = System.currentTimeMillis().toString(36) + "-" + System.nanoTime().toString(36)
            sp.edit().putString(KEY_ERA, mark).apply()
        }
        "$epoch:$mark"
    }

    /** Call under [lock]. True when [era] is still the phone's: null is a writing that belongs to no flow. */
    private fun live(ctx: Context, era: String?): Boolean =
        era == null || era == "$epoch:" + sp(ctx).getString(KEY_ERA, "").orEmpty()

    /**
     * Everything of the person is being deleted (AccountData.wipe, before the storage is emptied): what a flow
     * that began before writes from now on is dropped.
     */
    fun reset() = synchronized(lock) { epoch++ }

    /** Every hotel the phone knows, one a site. */
    fun all(ctx: Context): List<HotelPoint> = synchronized(lock) { Hotels.decode(sp(ctx).getString(KEY, "")) }

    /** The id of the place marked as the hotel at [site]; empty when none was. */
    fun of(ctx: Context, site: String): String = Hotels.of(all(ctx), site)?.place.orEmpty()

    /** [place] of [site]'s map was marked as the hotel now. */
    fun mark(ctx: Context, site: String, place: String, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        val sp = sp(ctx)
        val stored = Hotels.decode(sp.getString(KEY, ""))
        val now = Hotels.marked(stored, site, place, nowMs)
        if (now != stored) sp.edit().putString(KEY, Hotels.encode(now)).apply()
        Prefs(ctx).navHotel = place
    }

    /**
     * [place], the hotel the route planner kept from before the hotels had a site (Prefs.navHotel alone), is on
     * the map of [site]: the caller found it there. It becomes that site's hotel with "time not known", so any
     * real marking, here or in a file or the backup, is the later one. Nothing changes when the site has a hotel
     * or the place is the hotel of another site. True when it was filed.
     */
    fun adopt(ctx: Context, site: String, place: String): Boolean = synchronized(lock) {
        val sp = sp(ctx)
        val stored = Hotels.decode(sp.getString(KEY, ""))
        val now = Hotels.adopted(stored, site, place)
        if (now == stored) return@synchronized false
        sp.edit().putString(KEY, Hotels.encode(now)).apply()
        true
    }

    /**
     * The hotels of an imported file or of the backup. For each site the later marking stays (Hotels.merge), and
     * nothing is taken away. The one place the route planner reads follows: a phone that had none gets the hotel
     * marked last, and a phone whose own hotel was replaced by a later marking gets that one. True when something
     * changed. No more than Hotels.MAX_HOTELS are kept, the phone's own sites first. [era] is the flow's ([era]):
     * nothing is written when the person's data was deleted since.
     */
    fun take(ctx: Context, incoming: List<HotelPoint>, era: String? = null): Boolean {
        if (incoming.isEmpty()) return false
        return synchronized(lock) {
            if (!live(ctx, era)) return@synchronized false
            val before = Hotels.decode(sp(ctx).getString(KEY, ""))
            val after = Hotels.bound(Hotels.merge(before, incoming), keep = before.mapTo(HashSet()) { it.site })
            if (after == before) return@synchronized false
            sp(ctx).edit().putString(KEY, Hotels.encode(after)).apply()
            val prefs = Prefs(ctx)
            val cur = prefs.navHotel
            val next = if (cur.isEmpty()) after.maxByOrNull { it.savedMs }?.place
            else before.firstOrNull { it.place == cur }?.let { Hotels.of(after, it.site)?.place }
            if (next != null && next != cur) prefs.navHotel = next
            true
        }
    }

    /** The line that goes first in the backup's copy of a day at [site]; null when the site has no hotel. */
    fun dayLine(hotels: List<HotelPoint>, site: String): String? = Hotels.of(hotels, site)?.let { Hotels.dayLine(it) }

    private fun sent(ctx: Context): Map<String, String> =
        (sp(ctx).getString(KEY_SENT, "") ?: "").lineSequence().mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq <= 0) null else line.substring(0, eq) to line.substring(eq + 1)
        }.toMap()

    private fun putSent(ctx: Context, m: Map<String, String>) =
        sp(ctx).edit().putString(KEY_SENT, m.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }).apply()

    /**
     * The days to send again only for their hotel line (Hotels.resend): [phone] are the ski days, [uploading] the
     * days that go up anyway, [mine] the days the backup holds as this phone sent them.
     */
    fun resend(ctx: Context, hotels: List<HotelPoint>, phone: List<ExportDay>, uploading: Set<LocalDate>, mine: Set<LocalDate>): List<LocalDate> =
        Hotels.resend(hotels, sent(ctx), phone, uploading, mine)

    /** The copy of [day] is in the backup with the hotel of its site in it: sent now, or just restored. */
    fun wentUp(ctx: Context, hotels: List<HotelPoint>, day: ExportDay, era: String? = null) {
        val h = Hotels.of(hotels, day.site) ?: return
        note(ctx, day.date, h, era)
    }

    private fun note(ctx: Context, date: LocalDate, h: HotelPoint, era: String?) = synchronized(lock) {
        if (live(ctx, era)) putSent(ctx, sent(ctx) + (h.site to Hotels.carried(date, h)))
    }

    /** The whole backup was deleted on the server: no hotel is in it any more. */
    fun forgetSent(ctx: Context) = synchronized(lock) { sp(ctx).edit().remove(KEY_SENT).apply() }

    /**
     * The hotels that came down with the days of a restore or a sync, each with the day that carried it. They are
     * taken like those of a file ([take]); one that is the phone's hotel afterwards is noted as being in the backup.
     * Called as each day comes down, so a restore that is cut later keeps the hotels of the days it wrote. [era]
     * as in [take].
     */
    fun restored(ctx: Context, found: List<Pair<ExportDay, HotelPoint>>, era: String? = null) {
        if (found.isEmpty()) return
        take(ctx, found.map { it.second }, era)
        val now = all(ctx)
        for ((day, h) in found) if (Hotels.of(now, h.site) == h) note(ctx, day.date, h, era)
    }
}
