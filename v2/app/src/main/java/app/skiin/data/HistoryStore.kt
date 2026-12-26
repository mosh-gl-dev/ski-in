package app.skiin.data

import android.content.Context
import app.skiin.core.Rules
import app.skiin.core.trips.DayBuilder
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.Sum
import app.skiin.core.trips.Trips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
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
            val stale = dates.filter { d ->
                val s = stored[d.toString()]
                s == null || s.rulesVersion != Rules.DAY_RULES_VERSION || s.stamp != files.stamp(d)
            }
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
            val builder = DayBuilder({ maps }, ZoneId.systemDefault(), files::lines)
            for (date in stale) {
                // the stamp is taken before the files are read: lines added meanwhile make the day stale again
                val stamp = files.stamp(date)
                // a day that cannot be read is stored as a day with nothing in it, and the other days are still read
                val day = try { builder.build(date) } catch (t: Exception) {
                    android.util.Log.e("SkiIn", "history: a day could not be read (" + t.javaClass.simpleName + ")")
                    SkiDay(date, SiteRef.NONE, Sum(), emptyList(), 0L)
                }
                val rows = Rows.of(day, stamp, System.currentTimeMillis())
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
