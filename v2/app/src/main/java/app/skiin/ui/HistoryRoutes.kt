package app.skiin.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import app.skiin.core.trips.Trips
import app.skiin.data.History
import app.skiin.data.HistoryStore
import app.skiin.data.RecImporter
import app.skiin.history.DayLineActions
import app.skiin.history.DayLineScreen
import app.skiin.history.DayLineView
import app.skiin.history.DayPhase
import app.skiin.history.HistoryActions
import app.skiin.history.HistoryScreen
import app.skiin.history.HistoryView
import app.skiin.history.ImportScreen
import app.skiin.history.ImportState
import app.skiin.history.Loading
import app.skiin.history.TripActions
import app.skiin.history.TripScreen
import app.skiin.history.TripView
import app.skiin.map.MapModel
import app.skiin.map.MapStore
import app.skiin.onboard.Perm
import app.skiin.onboard.PermAndroid
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.stats.StatsActions
import app.skiin.stats.StatsScreen
import app.skiin.stats.StatsView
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

    /** The clock and the country of the one site shipped for now. The site catalogue replaces these two constants. */
    private const val SITE_ZONE = "Europe/Vienna"
    private val SITE_COUNTRY = R.string.country_austria

    /**
     * The store, made on the first call. From then on the processed days are brought up to date when the app
     * starts and every time a recording stops, for as long as the process lives, on threads of its own.
     */
    fun store(context: Context): HistoryStore = made ?: synchronized(this) {
        made ?: run {
            val app = context.applicationContext
            val maps = MapStore(app)
            val store = HistoryStore(app, RecordingService.recDir(app)) {
                // the map is read when a day is about to be computed, so a day is read with the map of that moment
                val doc = maps.load(MapModel.SITE, null).doc
                val ref = SiteRef(MapModel.SITE, doc.titleHe, doc.titleEn, app.getString(SITE_COUNTRY), doc.originLat, doc.originLon, SITE_ZONE, doc.radiusKm)
                listOf(SiteMap(ref, doc, maps.heights(MapModel.SITE) ?: Heights.flat()))
            }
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
    TripScreen(
        TripView(loadingOf(h), trip),
        TripActions(
            back = { state.back() },
            play = { state.go(Dest.Soon(R.string.trip_play)) },
            day = { state.go(Dest.DayLine(it.date.toString())) },
            retry = { store.refresh() },
        ),
    )
}

/**
 * The time line of the day [date]. Going to the day before or after changes the day inside this screen, so
 * back still leads to where the screen was opened from.
 */
@Composable
fun DayLineRoute(state: ShellState, prefs: Prefs, date: String) {
    val (h, store) = rememberHistory()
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
        DayLineView(loadingOf(h), found.first, day, phase, now),
        DayLineActions(
            back = { state.back() },
            play = { state.go(Dest.Soon(R.string.tl_play)) },
            show = { shown = it.date.toString() },
            retry = { store.refresh() },
        ),
    )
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
