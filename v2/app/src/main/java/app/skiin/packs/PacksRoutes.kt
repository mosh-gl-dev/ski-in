package app.skiin.packs

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.core.packs.CatalogCountry
import app.skiin.core.packs.PackCatalog
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackPlan
import app.skiin.core.packs.QueueItem
import app.skiin.core.packs.QueueState
import app.skiin.onboard.MainCountriesActions
import app.skiin.onboard.MainCountriesScreen
import app.skiin.onboard.MainCountriesView
import app.skiin.onboard.MainRowView
import app.skiin.rec.PlaceState
import app.skiin.rec.RecPlace
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.ui.Dest
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The routes of the downloads: they join "מפות ואחסון" and "איפה אתה גולש בעיקר" to the downloader, the packs on the
// phone and the saved choice. The screens themselves know none of these.

/** The packs as the screens see them, read again whenever a pack, the queue or the network changes. */
@Composable
private fun rememberSummary(ctx: Context, reload: Int): PackSummary? {
    remember { PackDownloads.start(ctx) }
    val now by PackDownloads.now.collectAsStateWithLifecycle()
    val changes by PackStore.changes.collectAsStateWithLifecycle()
    // a screen that shows sizes asks the server for them when the kept ones are old (an unchanged index is a 304)
    var fresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        if (withContext(Dispatchers.IO) { PackDownloads.refreshIndex(ctx) }) fresh++
    }
    val indexTick by PackLocal.indexTick.collectAsStateWithLifecycle()
    val summary by produceState<PackSummary?>(null, changes, reload, fresh, indexTick, now.queue.size, now.net) {
        value = withContext(Dispatchers.IO) { PackSummary.read(ctx) }
    }
    return summary
}

/** "מפות ואחסון" (spec 11). */
@Composable
fun PacksRoute(state: ShellState, prefs: Prefs) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val summary = rememberSummary(ctx, reload)
    val now by PackDownloads.now.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(prefs.autoMapUpdates) }
    // "רמת פירוט להורדות חדשות": the sizes under "אפשר להוריד" follow it at once
    var fresh by remember { mutableStateOf(PackLocal.freshLevel(ctx)) }
    remember { RecPlace.publish(ctx) }
    val place by PlaceState.status.collectAsStateWithLifecycle()
    // the download question of this screen: it stays here, where the row shows the progress
    val ask = rememberPackAsk { reload++ }
    val s = summary
    val anchor = place.mem.anchor
    val view = PacksView(
        usedMb = s?.usedMb ?: 0L,
        freeBytes = s?.freeBytes ?: 0L,
        onPhone = s?.onPhone.orEmpty().map { p ->
            PackRowView(
                p.cc, SiteText.country(p.cc), p.sites, p.diskBytes, date(s?.writtenMs?.get(p.cc) ?: 0L),
                if (p.hasUpdate) p.fetchBytes else 0L, p.cc in s?.main.orEmpty(), load(now, p.cc),
                level = p.level.takeIf { p.hasLevels }, upBytes = p.upBytes,
            )
        },
        available = s?.available.orEmpty().map { p ->
            // a country whose download waits in the queue keeps the level it was asked for at
            val bytes = if (now.item(QueueItem.ofCountry(p.cc)) != null) p.fetchBytes else p.fetchBytesAt(fresh)
            PackRowView(p.cc, SiteText.country(p.cc), p.sites, bytes, null, 0L, p.cc in s?.main.orEmpty(), load(now, p.cc))
        },
        offline = s != null && s.net == app.skiin.core.packs.PackNet.None,
        noIndex = s != null && s.index == null,
        auto = auto,
        main = s?.main?.takeIf { it.isNotEmpty() }?.joinToString(", ") { SiteText.country(it) },
        // "חופשה בתהליך": the stay's anchor site; its pack's deletion asks the mid-holiday question
        tripCc = anchor.takeIf { it.isNotEmpty() }?.let { s?.index?.countryOf(it) },
        tripSite = anchor.takeIf { it.isNotEmpty() }?.let { Sites.cached()?.site(it)?.let(SiteText::title) },
        fresh = fresh,
    )
    PacksScreen(
        view,
        PacksActions(
            back = { state.back() },
            download = ask::country,
            update = ask::country,
            pause = { PackDownloads.pause(ctx, QueueItem.ofCountry(it)) },
            resume = { PackDownloads.resume(ctx, QueueItem.ofCountry(it)) },
            cellular = { cc, _ -> ask.cellular(cc, s?.plan(cc)?.fetchBytes ?: 0L) },
            delete = { cc ->
                scope.launch {
                    withContext(Dispatchers.IO) { PackDownloads.deleteCountry(ctx, cc) }
                    reload++
                }
            },
            auto = {
                auto = it
                prefs.autoMapUpdates = it
            },
            main = { state.go(Dest.MainCountries(firstRun = false)) },
            level = { cc, to ->
                if (to == PackLevel.Full) ask.levelFull(cc)
                else scope.launch {
                    withContext(Dispatchers.IO) { PackDownloads.levelLight(ctx, cc) }
                    reload++
                }
            },
            fresh = {
                fresh = it
                PackLocal.setFreshLevel(ctx, it)
                reload++
            },
        ),
    )
    PackAskDialogs(ask)
}

/** Where the download of country [cc] stands, null when none is queued. */
private fun load(now: PacksNow, cc: String): RowLoad? {
    val target = QueueItem.ofCountry(cc)
    val st = now.state(target) ?: return null
    val pct = now.progress[target]?.percent ?: 0
    if (target in now.running) return RowLoad.Running(pct)
    return when (st) {
        QueueState.Paused -> RowLoad.Paused(pct)
        QueueState.Failed -> RowLoad.Failed
        QueueState.WaitingWifi -> RowLoad.WaitingWifi
        QueueState.NoSignal, QueueState.Backoff -> RowLoad.Stopped(pct)
        QueueState.Ready -> if (pct > 0) RowLoad.Stopped(pct) else RowLoad.Queued
    }
}

/** "עודכן 27.12.2026", left to right inside the Hebrew line. */
private fun date(ms: Long): String =
    if (ms <= 0L) "" else SiteText.ltr(SimpleDateFormat("d.M.yyyy", Locale.US).format(Date(ms)))

/**
 * "איפה אתה גולש בעיקר" (spec 11): the fourth step of the first run ([firstRun], ending with [done]), or opened again
 * from "מפות ואחסון". The choice is kept on the phone only (Prefs.mainCountries).
 */
@Composable
fun MainCountriesRoute(state: ShellState, prefs: Prefs, firstRun: Boolean, done: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val summary = rememberSummary(ctx, 0)
    remember { RecPlace.publish(ctx) }
    val place by PlaceState.status.collectAsStateWithLifecycle()
    val s = summary
    val index = s?.index
    // "אין קליטה: רשימת המדינות מוצגת מהקטלוג שבהתקנה, עם הגדלים שנשמרו בו": the catalogue of the APK fills the
    // list until the server's index was fetched once; from then on the server's numbers are the ones shown
    val bundled by produceState<List<CatalogCountry>?>(null) {
        value = withContext(Dispatchers.IO) { PackLocal.catalog(ctx) }
    }
    // not before the summary was read: a phone that has the server's index must not show the APK's numbers first
    val catalog: List<CatalogCountry> = if (s == null) emptyList() else PackCatalog.rows(index, bundled.orEmpty(), PackStore.SHIPPED)
    // "המכשיר נמצא עכשיו באתר סקי: המדינה של האתר מסומנת מראש ומוצגת ראשונה". Without the server's index the
    // site's country is the main one of the site catalogue in the APK, which is what the packs are grouped by.
    val hereCc = place.mem.siteNow(System.currentTimeMillis()).takeIf { it.isNotEmpty() }?.let { id ->
        if (index != null) index.countryOf(id)
        else Sites.cached()?.site(id)?.countries?.firstOrNull()?.takeIf { cc -> catalog.any { it.cc == cc } }
    }
    val chosen = remember { mutableStateListOf<String>() }
    var seeded by remember { mutableStateOf(false) }
    if (!seeded && s != null) {
        seeded = true
        if (!firstRun) chosen.addAll(prefs.mainCountries)
    }
    // The first run's pre-check waits for the country to be known: the index or the first position often comes after
    // the list first shows. Marked once, and not after the user touched a row.
    var seededHere by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    val preCheck = PackPlan.preCheck(firstRun, hereCc, seededHere, touched)
    if (preCheck != null) {
        seededHere = true
        if (preCheck !in chosen) chosen.add(preCheck)
    }
    // what is saved, counted and downloaded: never a country whose row the list no longer has (MainChoice)
    val picked = MainChoice.picked(chosen, catalog)
    var askCell by remember { mutableStateOf(false) }
    // "בורר רמת פירוט ... קובע את הרמה לכל המדינות שסומנו; הגדלים בשורות מתעדכנים". It is the level of new downloads,
    // the same one "מפות ואחסון" shows.
    var level by remember { mutableStateOf(PackLocal.freshLevel(ctx)) }
    // the number of the country (the server's, or the APK's until it comes), without the map the app ships
    val rows = PackCatalog.firstRunOrder(catalog, hereCc).map { c ->
        MainRowView(c.cc, SiteText.country(c.cc), c.sites, c.bytes(level), c.cc == hereCc)
    }
    // the room check and the mobile-data question count the catalogue's size while no plan can be made
    val fetch = picked.sumOf { cc -> PackCatalog.fetchBytes(cc, s?.plan(cc)?.fetchBytesAt(level), catalog, level) }
    val view = MainCountriesView(
        firstRun = firstRun,
        rows = rows,
        chosen = picked.toSet(),
        mb = rows.filter { it.cc in picked }.sumOf { PackPlan.mb(it.bytes) },
        shortMb = PackPlan.shortMb(fetch, s?.freeBytes ?: Long.MAX_VALUE),
        net = s?.net ?: app.skiin.core.packs.PackNet.None,
        // only when the catalogue of the APK was read and gave nothing either
        noIndex = s != null && index == null && bundled != null && catalog.isEmpty(),
        level = level,
    )

    fun finish(download: Boolean, cellular: Boolean) {
        prefs.mainCountries = picked
        // on mobile data without the confirmation the queue waits for the next Wi-Fi ("ההורדה מתחילה לבד")
        if (download) for (cc in picked) PackDownloads.downloadCountry(ctx, cc, cellular, level)
        if (firstRun) done() else state.back()
    }
    MainCountriesScreen(
        view,
        MainCountriesActions(
            back = { state.back() },
            toggle = { cc ->
                touched = true
                if (!chosen.remove(cc)) chosen.add(cc)
            },
            go = { finish(download = true, cellular = false) },
            cellular = { askCell = true },
            level = {
                level = it
                PackLocal.setFreshLevel(ctx, it)
            },
            // "אבחר אחר כך" leaves without keeping anything, except without reception, where the spec lets one choose
            // ("בלי קליטה: אפשר לבחור") and the choice is kept as the preference; opened again, "שמור בלי להוריד"
            later = {
                val offline = view.net == app.skiin.core.packs.PackNet.None
                if (firstRun && !(offline && picked.isNotEmpty())) done() else finish(download = false, cellular = false)
            },
        ),
    )
    if (askCell) {
        CellularDialog(
            fetch,
            onNow = {
                askCell = false
                finish(download = true, cellular = true)
            },
            // "'חכה ל-Wi-Fi' אינו מוריד דבר"
            onWait = { askCell = false },
            onOutside = { askCell = false },
        )
    }
}

/** Which of the marked countries count on "איפה אתה גולש בעיקר". */
object MainChoice {
    /**
     * The marked countries that still have a row. The list can change under the marks: the catalogue of the APK is
     * replaced by the server's index when it arrives, and a country the server dropped loses its row, so it could
     * neither be unmarked nor downloaded, yet it was saved and queued. With no list at all (nothing read yet, or no
     * index and no catalogue) the marks stay whole: "שמור בלי להוריד" must not wipe the saved choice.
     */
    fun picked(chosen: List<String>, catalog: List<CatalogCountry>): List<String> =
        if (catalog.isEmpty()) chosen.toList() else chosen.filter { cc -> catalog.any { it.cc == cc } }
}

/**
 * The downloads' part of the shell, once it has routed: the downloader runs (a cut download goes on), it knows when
 * the app is on the screen ("המפה ירדה" is only sent when it is not), and a tap on one of its notifications opens
 * "מפות ואחסון" over home ("בכניסה מהתראה היא מובילה למסך הבית").
 */
@Composable
fun PackWatch(state: ShellState, onboardDone: Boolean) {
    val context = LocalContext.current
    val ctx = context.applicationContext
    remember { PackDownloads.start(ctx) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        PackDownloads.onScreen = true
        PackDownloads.poke()
        onPauseOrDispose { PackDownloads.onScreen = false }
    }
    LaunchedEffect(Unit) {
        val intent = (context as? android.app.Activity)?.intent
        if (PackNotes.opensPacks(intent)) {
            intent?.removeExtra(PackNotes.EXTRA_OPEN)
            if (onboardDone) {
                state.tab = app.skiin.ui.Tab.Home
                state.start(Dest.Tabs, Dest.Packs)
            }
        }
    }
    // the countries whose map is on the phone, for the screens that ask without a Context (spec 07's default chip)
    val changes by PackStore.changes.collectAsStateWithLifecycle()
    LaunchedEffect(changes) {
        withContext(Dispatchers.IO) { app.skiin.sites.SiteMaps.countries(ctx, Sites.catalog(ctx)) }
    }
}

/**
 * The value of the settings row "מפות שהורדו": "אוסטריה · 62 MB", or "2 מדינות · 120 MB"; the MB are the summary of
 * "מפות ואחסון" (spec 11: the two are equal). Null when no country is on the phone.
 */
@Composable
fun rememberPacksLine(): String? {
    val ctx = LocalContext.current.applicationContext
    val changes by PackStore.changes.collectAsStateWithLifecycle()
    val summary by produceState<PackSummary?>(null, changes) { value = withContext(Dispatchers.IO) { PackSummary.read(ctx) } }
    val s = summary ?: return null
    val on = s.onPhone.filter { it.onPhone > 0 }
    if (on.isEmpty()) return null
    val mb = PackText.mbWhole(s.usedMb)
    return if (on.size == 1) androidx.compose.ui.res.stringResource(app.skiin.R.string.pack_settings_one, SiteText.country(on[0].cc), mb)
    else androidx.compose.ui.res.pluralStringResource(app.skiin.R.plurals.pack_settings_many, on.size, on.size, mb)
}
