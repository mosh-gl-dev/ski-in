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
 * The route planner keeps one marked place and not the site it is at. Until it marks through [mark], a place it
 * saved that is not known here yet is taken as the hotel of the site the map showed last ([all]).
 */
object HotelPoints {
    /** The file of Prefs. */
    private const val FILE = "skiin"
    private const val KEY = "navHotels"
    /** For each site, which day's copy in the backup carries its hotel (Hotels.carried), one "site=..." a line. */
    private const val KEY_SENT = "navHotelsSent"
    private val lock = Any()

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Every hotel the phone knows, one a site. */
    fun all(ctx: Context): List<HotelPoint> = synchronized(lock) {
        val sp = sp(ctx)
        val stored = Hotels.decode(sp.getString(KEY, ""))
        val prefs = Prefs(ctx)
        val place = prefs.navHotel
        val site = prefs.lastMapSite
        if (place.isEmpty() || site.isEmpty() || stored.any { it.place == place }) return@synchronized stored
        val now = Hotels.marked(stored, site, place, System.currentTimeMillis())
        if (now != stored) sp.edit().putString(KEY, Hotels.encode(now)).apply()
        now
    }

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
     * The hotels of an imported file or of the backup. For each site the later marking stays (Hotels.merge), and
     * nothing is taken away. The one place the route planner reads follows: a phone that had none gets the hotel
     * marked last, and a phone whose own hotel was replaced by a later marking gets that one. True when something
     * changed.
     */
    fun take(ctx: Context, incoming: List<HotelPoint>): Boolean {
        if (incoming.isEmpty()) return false
        val before = all(ctx)
        return synchronized(lock) {
            val after = Hotels.merge(before, incoming)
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
    fun wentUp(ctx: Context, hotels: List<HotelPoint>, day: ExportDay) {
        val h = Hotels.of(hotels, day.site) ?: return
        note(ctx, day.date, h)
    }

    private fun note(ctx: Context, date: LocalDate, h: HotelPoint) = synchronized(lock) { putSent(ctx, sent(ctx) + (h.site to Hotels.carried(date, h))) }

    /** The whole backup was deleted on the server: no hotel is in it any more. */
    fun forgetSent(ctx: Context) = synchronized(lock) { sp(ctx).edit().remove(KEY_SENT).apply() }

    /**
     * The hotels that came down with the days of a restore or a sync, each with the day that carried it. They are
     * taken like those of a file ([take]); one that is the phone's hotel afterwards is noted as being in the backup.
     */
    fun restored(ctx: Context, found: List<Pair<ExportDay, HotelPoint>>) {
        if (found.isEmpty()) return
        take(ctx, found.map { it.second })
        val now = all(ctx)
        for ((day, h) in found) if (Hotels.of(now, h.site) == h) note(ctx, day.date, h)
    }
}
