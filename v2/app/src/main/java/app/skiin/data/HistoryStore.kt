package app.skiin.data

import android.content.Context
import app.skiin.core.Rules
import app.skiin.core.trips.DayBuilder
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.Sum
import app.skiin.core.trips.Trips
import app.skiin.history.HistorySites
import app.skiin.packs.PackStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** The processed days as the screens see them. */
data class History(
    /** False until the stored days were read for the first time. */
    val loaded: Boolean = false,
    /** Every stored day, oldest first; also those that are no ski day. */
    val days: List<SkiDay> = emptyList(),
    /** Recording files are being read right now. */
    val building: Boolean = false,
    /** The stored days could not be read. */
    val failed: Boolean = false,
)

/**
 * A stored day with no site ([SiteRef.NONE]) was computed when the phone had no map of the place it was at; it may
 * get its story once such a map comes. So the stamp of a day without a site also says which maps the phone could
 * read days with when it was computed, and the day is computed again when that changes: a country pack came or was
 * deleted, or the recording was seen at a new site. A day with a site keeps the plain stamp of its files: a new map
 * somewhere else does not change it. The one exception is a day with a site whose map is gone from the phone: it
 * keeps its story and is stored with the maps key as well ([kept]).
 *
 * The maps are named by a short digest and not by their ids, so the stamp column stays small and holds no list of
 * where the person skied. Nothing of it leaves the phone.
 */
internal object NoSiteDays {
    /** Between the stamp of the files and the maps key. No recording file name holds it. */
    const val MARK = '#'

    /** Not in the spec: hex digits of the digest kept; enough to tell two sets of maps apart. */
    const val KEY_HEX = 12

    /**
     * The maps a day can be read with, as a short text: the site packs on the phone ([packs]) and the sites the
     * recording was ever at ([seen], HistorySites). Both are needed: a day is read with the packs among the seen
     * sites, and the sites of imported recordings are only learned once a pack is on the phone. The order of the
     * ids does not matter, and a pack is never mistaken for a seen site.
     */
    fun key(packs: Collection<String>, seen: Collection<String>): String {
        val text = packs.toSortedSet().joinToString(",") + "|" + seen.toSortedSet().joinToString(",")
        val sha = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        return sha.joinToString("") { "%02x".format(it) }.take(KEY_HEX)
    }

    /** The stamp a day is stored with: of its files ([files]), and for a day with no site also of the maps ([key]). */
    fun stamp(files: String, noSite: Boolean, key: String): String = if (noSite) files + MARK + key else files

    /**
     * Must the day be computed again. [stored] is the stamp it was stored with. A day without a site stored before
     * this rule has the plain stamp of its files, so it is computed again once and gets the maps key then.
     */
    fun stale(stored: String, files: String, noSite: Boolean, key: String): Boolean = stored != stamp(files, noSite, key)

    /**
     * Is the stored story of a day kept though the day was just computed again. The day was stored at the site
     * [oldSite]; the maps the phone can read days with now are [maps], and with them it came out at [newSite]
     * (empty: at no site, or it could not be read). When the old site's map is no longer on the phone (its country
     * pack was deleted) the empty result says nothing about the day, only about the maps: stored in place of the
     * story it would take the day out of its holiday, the statistics, the records, the export and the backup,
     * though "הגלישות שלי" is to work without the map (spec 06). A day is computed again whenever a file beside it
     * changes (a neighbour deleted, imported or recorded) or the rules do, so this is no rare path.
     */
    fun kept(oldSite: String, newSite: String, maps: Collection<String>): Boolean =
        oldSite.isNotEmpty() && newSite.isEmpty() && oldSite !in maps

    /**
     * Was the day stored with the maps key ([stamp] with noSite). So is every day with no site, and a day whose
     * story was kept ([kept]): both are computed again when the maps change, the latter because the pack of its
     * site may be back and the day was last read without it.
     */
    fun keyed(stored: String): Boolean = MARK in stored
}

/**
 * Keeps the database of processed days equal to the raw recording files, and holds the days for the screens.
 * [refresh] reads every recording day that was not processed yet or whose files changed since, through the day
 * reader, and stores the result; it works on its own threads and never on the main one. The recording files are
 * only read here.
 */
class HistoryStore(
    context: Context,
    private val recDir: File,
    /** The sites the phone has maps of, read at the start of every pass that has a day to compute. */
    private val sites: () -> List<SiteMap>,
    /**
     * Which maps [sites] can give, as a short text ([NoSiteDays.key]). Cheap (a folder listing and a kept set), so
     * it is asked at every pass, where [sites] itself reads whole maps and is only asked when a day is computed.
     */
    private val mapsKey: () -> String = {
        val c = context.applicationContext
        NoSiteDays.key(PackStore.sites(c), HistorySites.all(c))
    },
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val asked = AtomicBoolean(false)
    private val flow = MutableStateFlow(History())
    private var db: HistoryDb? = null

    val state: StateFlow<History> get() = flow

    /** Brings the stored days up to date. Calls made while it works are joined into one more pass after it. */
    fun refresh() {
        if (asked.getAndSet(true)) return
        scope.launch {
            lock.withLock {
                while (asked.getAndSet(false)) pass()
            }
        }
    }

    /**
     * The recording files of [dates] were just deleted by the user (spec 10, rule 13: the day leaves the holiday
     * page at once). The days leave the screens here, before the pass: a pass reads the maps and computes the
     * neighbours of a deleted day again, which can take seconds. The stored rows go in that pass, as for any day
     * whose file is gone.
     */
    fun drop(dates: Set<LocalDate>) {
        if (dates.isEmpty()) return
        scope.launch {
            // under the lock: a pass that is running holds its own list of the days and would put them back
            lock.withLock {
                val now = flow.value
                flow.value = now.copy(days = now.days.filterNot { it.date in dates })
            }
            refresh()
        }
    }

    private suspend fun pass() {
        try {
            val base = db ?: HistoryDb.open(app).also { db = it }
            val dao = base.days()
            if (!flow.value.loaded || flow.value.failed) {
                // rows that cannot be read (a name this version no longer knows) are no loss: nothing is stored
                // that the recording files do not give again, so the tables are emptied and every day is read anew
                val days = try { Rows.days(dao.days(), dao.legs(), dao.pauses()) } catch (t: Exception) {
                    android.util.Log.e("SkiIn", "history: the stored days are built again (" + t.javaClass.simpleName + ")")
                    base.clearAllTables()
                    emptyList()
                }
                flow.value = History(loaded = true, days = days)
            }
            val files = RecFiles(recDir)
            val stored = dao.stamps().associateBy { it.date }
            val dates = files.dates()
            val gone = stored.keys - dates.map { it.toString() }.toSet()
            // the days stored with no site: computed again when the maps they could be read with changed
            val noSite = flow.value.days.filter { it.site.key.isEmpty() }.map { it.date }.toSet()
            fun staleWith(key: String) = dates.filter { d ->
                val s = stored[d.toString()]
                // a day whose story was kept without its map (NoSiteDays.kept) has a site and the maps key both
                s == null || s.rulesVersion != Rules.DAY_RULES_VERSION ||
                    NoSiteDays.stale(s.stamp, files.stamp(d), d in noSite || NoSiteDays.keyed(s.stamp), key)
            }
            var stale = staleWith(mapsKey())
            if (gone.isEmpty() && stale.isEmpty()) return
            flow.value = flow.value.copy(building = true)
            val days = flow.value.days.associateBy { it.date }.toSortedMap()
            for (date in gone) {
                dao.deleteDay(date)
                days.remove(LocalDate.parse(date))
            }
            // the maps are read once for the whole pass and not once for every day; a failure here ends the pass
            // with nothing stored, so no day is kept as empty because of a map that could not be read
            val maps = sites()
            // reading the maps may have learned the sites of recordings this phone did not record (a restore, an
            // import), so the key is asked again: the days are stored with the maps they were really read with,
            // and a day without a site that was current a moment ago is read again in this same pass
            val key = mapsKey()
            stale = staleWith(key)
            val builder = DayBuilder({ maps }, ZoneId.systemDefault(), files::lines)
            for (date in stale) {
                // the stamp is taken before the files are read: lines added meanwhile make the day stale again
                val stamp = files.stamp(date)
                // a day that cannot be read is stored as a day with nothing in it, and the other days are still read
                val day = try { builder.build(date) } catch (t: Exception) {
                    android.util.Log.e("SkiIn", "history: a day could not be read (" + t.javaClass.simpleName + ")")
                    SkiDay(date, SiteRef.NONE, Sum(), emptyList(), 0L)
                }
                val old = days[date]
                if (old != null && NoSiteDays.kept(old.site.key, day.site.key, maps.map { it.ref.key })) {
                    // The map of the day's site is not on the phone any more, so the day came out empty: its
                    // stored story stays. Only what it was computed from is brought up to date, with the maps
                    // key, so it is not read again in every pass but is once its map comes back.
                    dao.keepDay(date.toString(), NoSiteDays.stamp(stamp, noSite = true, key = key), Rules.DAY_RULES_VERSION)
                    continue
                }
                val rows = Rows.of(day, NoSiteDays.stamp(stamp, day.site.key.isEmpty(), key), System.currentTimeMillis())
                dao.replaceDay(rows.day, rows.legs, rows.pauses)
                days[date] = day
                flow.value = flow.value.copy(days = days.values.toList())
            }
            val trips = Trips.group(days.values.toList())
            dao.replaceHolidays(trips.map(Rows::holiday), trips.associate { t -> t.id to t.days.map { it.date.toString() } })
            flow.value = History(loaded = true, days = days.values.toList())
        } catch (t: Throwable) {
            // the reason is not logged with its text: a message of a reader may quote a line of a recording
            android.util.Log.e("SkiIn", "history: the processed days could not be brought up to date (" + t.javaClass.simpleName + ")")
            flow.value = flow.value.copy(loaded = true, building = false, failed = !flow.value.loaded || flow.value.days.isEmpty())
        }
    }
}
