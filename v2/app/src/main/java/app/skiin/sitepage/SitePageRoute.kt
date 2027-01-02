package app.skiin.sitepage

import app.skiin.core.planner.ItemKind
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import app.skiin.avatar.MyAvatar
import app.skiin.group.GroupRepo
import app.skiin.group.NameFirst
import app.skiin.group.QueueNameStep
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.community.CommunityRepo
import app.skiin.community.CommunityState
import app.skiin.community.ItemQueue
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sites.PisteSplit
import app.skiin.map.MapFiles
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.skiin.weather.rememberForecast
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.skiin.globe.GlobeMemory
import app.skiin.globe.GlobeMine
import app.skiin.packs.PackAskDialogs
import app.skiin.packs.PackOffer
import app.skiin.packs.PackStore
import app.skiin.packs.PackSummary
import app.skiin.packs.rememberPackAsk
import app.skiin.sites.SiteCounts
import app.skiin.sites.SiteMaps
import app.skiin.sites.Sites
import app.skiin.sites.rememberCounts
import app.skiin.ui.Dest
import app.skiin.ui.HistoryHub
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "מידע על אתר" of the catalogue site [id]: the catalogue, my ski days there, its counter, and where its buttons lead. */
@Composable
fun SitePageRoute(state: ShellState, id: String, part: String? = null) {
    val context = LocalContext.current
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    val cat = catalog
    val mine = remember(history.days, cat) { if (cat == null) GlobeMine.NONE else GlobeMine.of(history.days, cat) }
    val index = remember(cat, id) { cat?.sites?.indexOfFirst { it.id == id } ?: -1 }
    // "נשלח לשרת: מזהה האתר בלבד. צפייה בדף לא נרשמת כמיקום של המשתמש."
    val counts = rememberCounts(SiteCounts.siteKey(id)) { SiteCounts.site(it, id) }
    // is the map on the phone, and else the country pack it comes in; read again when a pack comes or goes
    val changes by PackStore.changes.collectAsStateWithLifecycle()
    val indexTick by app.skiin.packs.PackLocal.indexTick.collectAsStateWithLifecycle()
    val pack by produceState<Pair<Boolean, PackOffer?>?>(null, id, changes, indexTick) {
        value = withContext(Dispatchers.IO) {
            if (SiteMaps.mapOnDevice(context, id)) true to null
            else false to PackSummary.read(context).let { s -> s.index?.countryOf(id)?.let { cc -> PackOffer(cc, s.plan(cc)?.fetchBytes ?: 0L) } }
        }
    }
    // no index kept yet: ask for it once, so that the download line can show (a new one ticks indexTick)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { app.skiin.packs.PackDownloads.refreshIndex(context, app.skiin.core.packs.PackRules.INDEX_EVERY_MS) }
    }
    // the one download question of the app; a download that starts shows its progress in "מפות ואחסון"
    val ask = rememberPackAsk { state.go(Dest.Packs) }
    PackAskDialogs(ask)
    // what skiers added: the server's approved items and my pending ones, else the copy kept (spec 07)
    var reload by remember { mutableIntStateOf(0) }
    remember { MyAvatar.load(context) }
    // Asked once for each time the page is opened: coming back from "הדמות שלי" without a name is not answered by
    // the same screen a moment later. Saved, because the page leaves the composition while that screen covers it.
    var nameAsked by rememberSaveable { mutableStateOf(false) }
    // the phone's name handed to the server once for each showing of the page: a refusal after it is not tried again
    var namePushed by remember { mutableStateOf(false) }
    val community by produceState(CommunityState.LOADING, id, reload) {
        value = withContext(Dispatchers.IO) {
            ItemQueue.flush(context)
            CommunityRepo.load(context, id)
        }
        // an item of the queue the server would not take is gone: said once
        if (ItemQueue.refused > 0) {
            Toast.makeText(context, R.string.add_queue_refused, Toast.LENGTH_LONG).show()
            ItemQueue.seenRefused()
        }
        // An item queued without signal waits only for a display name (spec 10, rule 2), the question it never met.
        // As everywhere else the name is given in "הדמות שלי", on the field "השם שלי"; back here the page is composed
        // anew, finds the name on the phone and hands it over.
        val known = GroupRepo.state.value.myName.ifEmpty { MyAvatar.name }
        when (NameFirst.forQueue(ItemQueue.waitsName, known, pushed = namePushed, asked = nameAsked)) {
            QueueNameStep.PUSH -> {
                namePushed = true
                // the name set: load again, which sends the queue first. Not set (no signal): the item goes on waiting
                if (runCatching { GroupRepo.setName(context, known) }.isSuccess) reload++
            }
            QueueNameStep.ASK -> {
                nameAsked = true
                state.go(Dest.Avatar(nameFirst = true, nameNeeded = true))
            }
            QueueNameStep.NONE -> {}
        }
    }
    val forecast = rememberForecast(id)
    // did this phone send an item, or does it hold one to send: then the way to "התרומות שלי" shows. Read from the
    // phone only, after each load (the load sends the queue, which sets the mark)
    val sentAny by produceState(false, community) {
        value = withContext(Dispatchers.IO) { ItemQueue.everSent(context) || ItemQueue.any(context) }
    }
    val units = app.skiin.settings.rememberUnits()
    // "המסלולים לפי צבע": measured on the site's map when it is on the phone (the catalogue has no split, and the
    // server sends none yet); read again when a pack comes or goes
    val split by produceState<PisteSplit?>(null, id, changes) {
        value = withContext(Dispatchers.IO) { MapSplit.of(context, id) }
    }
    val scope = rememberCoroutineScope()
    // prices in the site's money, as the items' prices are written
    val money: (Int) -> String = { n ->
        community.page?.currency?.let { context.getString(R.string.cm_price, n, it) } ?: context.getString(R.string.cm_price_bare, n)
    }
    SitePageScreen(
        SitePageView(
            site = cat?.site(id),
            photos = community.page?.photos ?: emptyList(),
            days = mine.days[index] ?: 0,
            trip = mine.trips[index],
            mapOnDevice = pack?.first ?: (id == PackStore.SHIPPED),
            offer = pack?.second,
            loading = community.loading,
            problem = community.problem,
            copyAgeMs = community.copyAgeMs,
            forecast = forecast,
            nowMs = System.currentTimeMillis(),
            part = part,
            units = units,
            // from the server's answer or the copy kept: a price changed by the admin shows when the page is opened again
            pass = SitePass.of(community.page?.pass, money),
            mine = sentAny,
            split = split,
            // "מונה 0, מונה שגילו מעל 5 דקות או אין קליטה: כרטיס המונה לא מוצג"
            now = if (counts.offline) 0 else counts.of(id, System.currentTimeMillis()),
            community = community.page?.let { p ->
                SiteCommunity.of(p) { n ->
                    p.currency?.let { context.getString(R.string.cm_price, n, it) } ?: context.getString(R.string.cm_price_bare, n)
                }
            } ?: SiteCommunity.EMPTY,
        ),
        SitePageActions(
            back = { state.back() },
            addPhoto = { state.go(Dest.AddInfo(id, ItemKind.PHOTO.key)) },
            // spec 07: "פותח את מפת ההר של האתר במצב צפייה"
            openMap = { state.go(Dest.SiteMap(id)) },
            plan = { state.go(Dest.Planner(id)) },
            showOnGlobe = {
                GlobeMemory.focus = id
                // opened from the globe's card: back to that globe, not a second one over it
                if (!state.backTo(Dest.Globe)) state.go(Dest.Globe)
            },
            openTrip = { state.go(Dest.Trip(it)) },
            add = { kind -> state.go(Dest.AddInfo(id, kind.item.key)) },
            retry = { reload++ },
            myItems = { state.go(Dest.MyItems) },
            onDownload = ask::site,
            report = { item, reason ->
                scope.launch {
                    val r = withContext(Dispatchers.IO) { ItemReports.send(context, id, item, reason) }
                    val text = when (r) {
                        ReportResult.DONE -> R.string.w8_report_done
                        ReportResult.AGAIN -> R.string.w8_report_again
                        ReportResult.OFFLINE -> R.string.w8_report_offline
                        ReportResult.FAILED -> R.string.w8_report_failed
                        ReportResult.NO_ACCOUNT -> R.string.w8_report_no_account
                        // the same item's report is on its way: its own answer is the one said
                        ReportResult.BUSY -> return@launch
                    }
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                }
            },
        ),
    )
}

/**
 * The split of a site's pistes by colour as measured on its map on the phone; null without the map, when it cannot
 * be read, or when it has no graded run. The last site's answer is kept while its map files do not change, so going
 * back to the page does not read the map again.
 */
internal object MapSplit {
    private var key: Pair<String, Long>? = null
    private var kept: PisteSplit? = null

    /** Blocking: call off the main thread. */
    fun of(ctx: android.content.Context, site: String): PisteSplit? {
        if (site.isEmpty()) return null
        val now = site to MapFiles.signature(ctx, site)
        synchronized(this) { if (key == now) return kept }
        val split = runCatching { MapFiles.docText(ctx, site)?.let { PisteSplit.of(SiteDocParser.parse(it)) } }.getOrNull()
        synchronized(this) {
            key = now
            kept = split
        }
        return split
    }
}
