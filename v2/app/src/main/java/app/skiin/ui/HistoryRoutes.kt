package app.skiin.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.StatsRange
import app.skiin.core.trips.Trip
import app.skiin.core.trips.Trips
import app.skiin.core.transfer.DeletedDays
import app.skiin.data.History
import app.skiin.data.HistoryStore
import app.skiin.data.RecFiles
import app.skiin.data.RecImporter
import app.skiin.history.DayLineActions
import app.skiin.history.DayLineScreen
import app.skiin.history.DayLineView
import app.skiin.history.DayPhase
import app.skiin.history.DeleteFailed
import app.skiin.history.DeleteRules
import app.skiin.history.HistoryActions
import app.skiin.history.HistoryScreen
import app.skiin.history.HistoryView
import app.skiin.history.ImportScreen
import app.skiin.history.ImportState
import app.skiin.history.Loading
import app.skiin.history.TripActions
import app.skiin.history.TravelLine
import app.skiin.history.TripScreen
import app.skiin.history.TripTravel
import app.skiin.history.TripView
import app.skiin.history.rememberTravelWords
import app.skiin.history.rememberWords
import app.skiin.home.HomeHistory
import app.skiin.home.HomeRules
import app.skiin.home.LastHoliday
import app.skiin.home.TodayFigures
import app.skiin.history.HistorySites
import app.skiin.map.MapStore
import app.skiin.packs.PackStore
import app.skiin.site.SiteClock
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.onboard.Perm
import app.skiin.onboard.PermAndroid
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.stats.StatsActions
import app.skiin.stats.StatsScreen
import app.skiin.stats.StatsView
import app.skiin.transfer.DayDelete
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

// The routes of "הגלישות שלי": they join its four screens to the database of processed days, and that database
// to the recording folder, the map and the recording service. See Routes.kt for the others.

/**
 * The one store of processed days of the process, and what must outlive a screen: the chosen range of the
 * statistics (kept between tabs, forgotten when the app is closed, as the spec says).
 */
object HistoryHub {
    @Volatile
    private var made: HistoryStore? = null

    /** "בכל הפעלה של האפליקציה הבורר מתחיל ב'כל הזמן'". */
    var range by mutableStateOf(StatsRange.ALL)

    /**
     * The store, made on the first call. From then on the processed days are brought up to date when the app
     * starts and every time a recording stops, for as long as the process lives, on threads of its own.
     */
    fun store(context: Context): HistoryStore = made ?: synchronized(this) {
        made ?: run {
            val app = context.applicationContext
            val maps = MapStore(app)
            val store = HistoryStore(app, RecordingService.recDir(app), sites = {
                // the maps are read when a day is about to be computed, so a day is read with the maps of that moment
                HistoryMaps.sites(app, maps)
            })
            CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                // the first value is the state at the start of the app; every later "not running" is a recording that stopped
                RecState.status.map { it.running }.distinctUntilChanged().collect { running -> if (!running) store.refresh() }
            }
            made = store
            store
        }
    }
}

/**
 * The sites a day can be read at: every site whose map is on the phone (the shipped one, the downloaded packs) that
 * the recording was ever at (HistorySites), each with its catalogue name, country and clock (decision 71). A day at a
 * site without a map on the phone stays a day with no story, as before.
 *
 * Called by the store on its own thread, at the start of a pass that has a day to compute.
 */
object HistoryMaps {
    fun sites(app: Context, maps: MapStore): List<SiteMap> {
        val catalog = Sites.catalog(app)
        val packs = PackStore.sites(app).filter { it != PackStore.SHIPPED }
        // Days that were restored, transferred or imported were not recorded here, so nothing told HistorySites of
        // their sites: their files are looked at before the days are computed, or they would be stored with no
        // story for good. With no downloaded map there is nothing to choose, and no file is read.
        if (packs.isNotEmpty()) {
            try {
                HistorySites.learn(app, RecFiles(RecordingService.recDir(app))) { lat, lon -> catalog.siteAt(lat, lon)?.id }
            } catch (t: Exception) {
                android.util.Log.e("SkiIn", "history: the sites of the recordings were not looked up (" + t.javaClass.simpleName + ")")
            }
        }
        val seen = HistorySites.all(app)
        val ids = listOf(PackStore.SHIPPED) + packs.filter { it in seen }
        return ids.mapNotNull { id ->
            // one map that cannot be read does not keep the days of the others from being read
            val doc = try { maps.load(id, null).doc } catch (_: Exception) { return@mapNotNull null }
            val site = catalog.site(id)
            val zone = SiteClock.zone(app, id, doc.originLon).id
            val ref = SiteRef(
                id, doc.titleHe.ifEmpty { site?.he.orEmpty() }, doc.titleEn.ifEmpty { site?.en.orEmpty() }, site?.let { SiteText.country(it) }.orEmpty(),
                doc.originLat, doc.originLon, zone, doc.radiusKm,
            )
            SiteMap(ref, doc, maps.heights(id) ?: Heights.flat())
        }
    }
}

/**
 * Called by the tabs as soon as they are on the screen: new recordings are read at the start of the app, before
 * anyone opens "חופשות". The reading itself is on threads of the store, never on this one.
 */
@Composable
fun HistoryStart() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.Default) { HistoryHub.store(context) } }
}

/** The stored days, read again from the recording files whenever the calling screen is opened. */
@Composable
private fun rememberHistory(): Pair<History, HistoryStore> {
    val context = LocalContext.current
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(store) { store.refresh() }
    return history to store
}

/** What the home screens show of the processed days (spec 03), and where a tap on each leads. */
class HomeDays(
    val today: TodayFigures? = null,
    /** The date of [today], for "ציר הזמן של היום". */
    val todayDate: String? = null,
    val holiday: LastHoliday? = null,
    /** The id of [holiday], for its page. */
    val holidayId: String? = null,
)

/**
 * "היום על ההר" and "החופשה האחרונה" from the same store of days as the tab "חופשות". While the recording runs, the
 * day is read again every [HomeRules.TODAY_REFRESH_MS] (spec 03), as long as the calling screen is shown.
 */
@Composable
fun rememberHomeDays(): HomeDays {
    val (h, store) = rememberHistory()
    val words = rememberWords()
    val rec by RecState.status.collectAsStateWithLifecycle()
    LaunchedEffect(rec.running) {
        while (rec.running) {
            delay(HomeRules.TODAY_REFRESH_MS)
            store.refresh()
        }
    }
    // the minute changes "today" at midnight and moves the line's end
    var minute by remember { mutableStateOf(System.currentTimeMillis() / 60_000L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            minute = System.currentTimeMillis() / 60_000L
        }
    }
    return remember(h.days, words, minute) {
        val day = HomeHistory.today(h.days, System.currentTimeMillis())
        val last = HomeHistory.lastHoliday(h.days, { a, b -> words.span(a, b) }, { words.kmCount(it) })
        HomeDays(day?.let { HomeHistory.figures(it) }, day?.date?.toString(), last?.second, last?.first)
    }
}

/** Grey skeletons stand in only when the reading takes longer than [Rules.SKELETON_AFTER_MS]. */
@Composable
private fun loadingOf(h: History): Loading {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(Rules.SKELETON_AFTER_MS)
        slow = true
    }
    return when {
        h.failed -> Loading.Failed
        h.loaded -> Loading.Ready
        slow -> Loading.Skeleton
        else -> Loading.Quiet
    }
}

/** Today by the clock of the site that was skied at last; by the phone's clock while there is none. */
private fun today(days: List<SkiDay>): LocalDate {
    val zone = days.lastOrNull { it.skiDay }?.site?.zone
    return try { LocalDate.now(if (zone == null) ZoneId.systemDefault() else ZoneId.of(zone)) } catch (_: Exception) { LocalDate.now() }
}

/** The tab "חופשות". */
@Composable
fun HolidaysRoute(state: ShellState, tabs: @Composable () -> Unit) {
    val context = LocalContext.current
    val (h, store) = rememberHistory()
    val missingAlways = remember(h.days.size) { Perm.Always !in PermAndroid.granted(context) }
    HistoryScreen(
        HistoryView(loadingOf(h), h.days, today(h.days), missingAlways, h.building),
        HistoryActions(
            open = { state.go(Dest.Trip(it.id)) },
            // the replay of a holiday on the map is not built yet
            play = { state.go(Dest.Soon(R.string.hs_play_on_map)) },
            permissions = { state.go(Dest.PermissionsAgain) },
            retry = { store.refresh() },
            restore = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Restore)) },
        ),
        tabs,
    )
}

/** The tab "סטטיסטיקות". */
@Composable
fun StatsRoute(tabs: @Composable () -> Unit) {
    val (h, store) = rememberHistory()
    StatsScreen(StatsView(loadingOf(h), h.days, HistoryHub.range, today(h.days)), StatsActions(range = { HistoryHub.range = it }, retry = { store.refresh() }), tabs)
}

/** The page of the holiday whose first ski day is [id]. */
@Composable
fun TripRoute(state: ShellState, id: String) {
    val (h, store) = rememberHistory()
    val trip = remember(h.days, id) { Trips.group(h.days).firstOrNull { it.id == id } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rec by RecState.status.collectAsStateWithLifecycle()
    var deleteFailed by remember { mutableStateOf(false) }
    // a holiday that holds the day being recorded is not deleted: the recording still writes that day's file. Asked
    // of every day from its first to its last ski day, as the recordings of all of them go (DeleteRules.tripDates).
    val blocked = trip != null && DeletedDays.blocked(DeleteRules.tripSpan(trip.days.map { it.date }), rec.running, LocalDate.now())
    val travelWords = rememberTravelWords()
    // The recordings around the holiday and the places asset are read off the main thread, once for the holiday
    // as it is now (a day read again every half minute while recording does not start it anew). Until it is ready,
    // and when the recordings hold no travel, the page shows nothing about it.
    val travel by produceState(emptyList<TravelLine>(), trip?.id, trip?.last, travelWords) {
        val t = trip
        value = if (t == null) emptyList<TravelLine>() else withContext(Dispatchers.IO) {
            try {
                travelWords.lines(TripTravel.summary(context, t))
            } catch (e: Throwable) {
                // the reason is not logged with its text: it may quote a line of a recording
                android.util.Log.e("SkiIn", "history: the travel of a holiday was not read (" + e.javaClass.simpleName + ")")
                emptyList<TravelLine>()
            }
        }
    }
    TripScreen(
        TripView(loadingOf(h), trip, travel, blocked),
        TripActions(
            back = { state.back() },
            play = { state.go(Dest.Soon(R.string.trip_play)) },
            day = { state.go(Dest.DayLine(it.date.toString())) },
            retry = { store.refresh() },
            delete = { t ->
                // spec 10, rule 13: every ski day of the holiday goes from the phone at once, and with them the
                // recordings of the days without a descent between its first and its last ski day, which no screen
                // shows and nothing else could delete; the question says so. Files, so off this thread.
                scope.launch {
                    val out = withContext(Dispatchers.IO) {
                        val recorded = RecFiles(RecordingService.recDir(context)).dates()
                        DayDelete.delete(context, DeleteRules.tripDates(t.days.map { it.date }, recorded))
                    }
                    // back to where the page was opened from: the list of holidays no longer holds it
                    if (out != DayDelete.Outcome.Done) deleteFailed = true
                    if (out == DayDelete.Outcome.Done) state.back()
                }
            },
        ),
    )
    if (deleteFailed) DeleteFailed(onClose = { deleteFailed = false })
}

/**
 * Leaves the time line of a day that was just deleted. Back leads to where the screen was opened from; when that
 * is the page of the day's holiday, the page is opened for the holiday as it is now: a holiday is named by its
 * first ski day, so without that day it has another name, and without its only day it is gone.
 */
private fun leaveDeletedDay(state: ShellState, trip: Trip?, date: LocalDate) {
    if (trip == null) {
        state.back()
        return
    }
    val page = Dest.Trip(trip.id)
    if (!state.backTo(page)) {
        state.back()
        return
    }
    val next = DeleteRules.tripAfter(trip.days.map { it.date }, date)
    if (next == page.id) return
    state.back()
    if (next != null) state.go(Dest.Trip(next))
}

/**
 * The time line of the day [date]. Going to the day before or after changes the day inside this screen, so
 * back still leads to where the screen was opened from.
 */
@Composable
fun DayLineRoute(state: ShellState, prefs: Prefs, date: String) {
    val (h, store) = rememberHistory()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deleteFailed by remember { mutableStateOf(false) }
    val rec by RecState.status.collectAsStateWithLifecycle()
    var shown by rememberSaveable { mutableStateOf(date) }
    val found = remember(h.days, shown) {
        val trip = Trips.group(h.days).firstOrNull { t -> t.days.any { it.date.toString() == shown } }
        trip to (trip?.days?.firstOrNull { it.date.toString() == shown } ?: h.days.firstOrNull { it.date.toString() == shown })
    }
    val day = found.second
    val now = today(listOfNotNull(day))
    val phase = when {
        day == null || day.date != now -> DayPhase.Closed
        rec.running -> DayPhase.Live
        prefs.recStoppedByUser -> DayPhase.Stopped
        else -> DayPhase.Closed
    }
    DayLineScreen(
        // the file of the phone's own calendar day is the one the recording writes, whatever the site's clock says
        DayLineView(loadingOf(h), found.first, day, phase, now, day != null && DeletedDays.blocked(listOf(day.date), rec.running, LocalDate.now())),
        DayLineActions(
            back = { state.back() },
            play = { state.go(Dest.Soon(R.string.tl_play)) },
            show = { shown = it.date.toString() },
            retry = { store.refresh() },
            delete = { d ->
                val trip = found.first
                // spec 10, rule 13: the day goes from the phone at once; files, so off this thread
                scope.launch {
                    val out = withContext(Dispatchers.IO) { DayDelete.delete(context, listOf(d.date)) }
                    if (out != DayDelete.Outcome.Done) deleteFailed = true
                    if (out == DayDelete.Outcome.Done) leaveDeletedDay(state, trip, d.date)
                }
            },
        ),
    )
    if (deleteFailed) DeleteFailed(onClose = { deleteFailed = false })
}

/** More > "פיתוח" > the import of a recording file of the first app. The file is copied off the main thread. */
@Composable
fun ImportRoute(state: ShellState) {
    val context = LocalContext.current
    val (h, store) = rememberHistory()
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<ImportState>(ImportState.Idle) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        result = ImportState.Working
        scope.launch {
            result = withContext(Dispatchers.IO) {
                try {
                    val input = context.contentResolver.openInputStream(uri) ?: return@withContext ImportState.Failed
                    // day files are cut by the phone's clock, exactly as the recording service cuts them
                    val r = input.use { RecImporter(RecordingService.recDir(context), ZoneId.systemDefault()).import(it) }
                    ImportState.Done(r.daysAdded, r.daysKept, r.lines, reading = true)
                } catch (_: Throwable) {
                    ImportState.Failed
                } finally {
                    // asked for here and not after the copy: leaving the screen in the middle ends this coroutine,
                    // and the days that were copied must still be read
                    store.refresh()
                }
            }
        }
    }
    val shown = (result as? ImportState.Done)?.copy(reading = h.building) ?: result
    ImportScreen(shown, onBack = { state.back() }, onPick = { picker.launch(arrayOf("*/*")) })
}
