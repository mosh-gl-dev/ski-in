package app.skiin.planner

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.community.CommunityRepo
import app.skiin.community.CommunityState
import app.skiin.community.ItemQueue
import app.skiin.core.planner.Area
import app.skiin.core.planner.Areas
import app.skiin.core.planner.Budget
import app.skiin.core.planner.CommunityPage
import app.skiin.core.planner.ItemKind
import app.skiin.core.planner.Lunch
import app.skiin.core.planner.Plan
import app.skiin.core.planner.PlanBuilder
import app.skiin.core.planner.PlanShelf
import app.skiin.core.planner.PlanText
import app.skiin.core.planner.PlanWire
import app.skiin.core.planner.PlannerRules
import app.skiin.core.planner.SavedPlan
import app.skiin.core.planner.Trip
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map.MapFiles
import app.skiin.packs.PackStore
import app.skiin.sitelist.SitePick
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
import app.skiin.ui.RowLine
import app.skiin.ui.ShellState
import app.skiin.ui.Txt
import app.skiin.weather.rememberForecast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Where the planner's buttons lead; the shell decides the screens. */
class PlannerExits(
    val back: () -> Unit,
    /** "החלף אתר" / "בחר אתר": the site list in its pick mode; the choice comes back through [SitePick]. */
    val chooseSite: () -> Unit,
    /** "לרשימה": the site page at its part "השכרת ציוד בזול". */
    val rentList: (site: String) -> Unit,
    /** "הוספת מידע" for the site, with [ItemKind] marked or none ("מסעדה"). */
    val add: (site: String, kind: ItemKind?) -> Unit,
)

/** A [Trip] kept through the screens over it, as the planner's text format. */
private val tripSaver = Saver<Trip, String>(
    save = { PlanText.write(SavedPlan(it)) },
    // a screen restored on a later day: its dates may have passed meanwhile
    restore = { PlanText.read(it)?.trip?.notBefore(LocalDate.now()) },
)

/** What a save or a share takes: the plan as the server gets it, and the cards and the budget it was made from. */
private class Shot(val saved: SavedPlan, val plan: Plan, val budget: Budget)

/** The map of a site for the plan's areas: the doc, and its areas made once. */
private class SiteMap(val doc: SiteDoc, val areas: List<Area>)

/**
 * "תכנון טיול" (spec 07). [site] is set when it was opened from a site's page ("האתר מוגדר. התאריכים ריקים");
 * otherwise it opens on the plan edited last, or empty the first time.
 *
 * The plan is built on the phone from the approved items of the site (the copy kept, when there is no signal) and
 * from its map when the map is on the phone; see [PlanBuilder] for why not on the server.
 */
@Composable
fun PlannerRoute(site: String?, exits: PlannerExits) {
    val context = LocalContext.current
    var trip by rememberSaveable(stateSaver = tripSaver) { mutableStateOf(firstTrip(context, site)) }
    // "לחיצה על אתר חוזרת ל'תכנון טיול' עם האתר שנבחר"
    LaunchedEffect(Unit) {
        SitePick.chosen?.let {
            SitePick.chosen = null
            trip = trip.withSite(it)
        }
    }
    // written on a change only, never for the value the screen opened with: see [DraftGate]
    val gate = remember { app.skiin.core.planner.DraftGate(trip) }
    LaunchedEffect(trip) {
        if (gate.keeps(trip)) withContext(Dispatchers.IO) { PlannerStore.keepDraft(context, SavedPlan(trip)) }
    }

    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val s = trip.site?.let { catalog?.site(it) }
    var reload by remember { mutableIntStateOf(0) }
    val community by produceState(CommunityState.LOADING, trip.site, reload) {
        val id = trip.site ?: return@produceState
        value = CommunityState.LOADING
        value = withContext(Dispatchers.IO) {
            ItemQueue.flush(context)
            CommunityRepo.load(context, id)
        }
    }
    val mapHere = remember(trip.site) { trip.site?.let { PackStore.onDevice(context, it) } ?: false }
    val map by produceState<SiteMap?>(null, trip.site, mapHere) {
        val id = trip.site
        value = null
        if (id == null || !mapHere) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching { MapFiles.docText(context, id)?.let { SiteDocParser.parse(it) }?.let { SiteMap(it, Areas.of(it)) } }.getOrNull()
        }
    }

    // "שינוי בשלבים 1 עד 3 בונה את התוכנית מחדש אחרי 500 אלפיות שנייה בלי שינוי נוסף"; people change only the budget
    var planned by rememberSaveable(stateSaver = tripSaver) { mutableStateOf(trip) }
    var waiting by remember { mutableStateOf(false) }
    LaunchedEffect(trip) {
        if (trip.needsRebuild(planned)) {
            waiting = true
            delay(PlannerRules.REBUILD_QUIET_MS)
        }
        planned = trip
        waiting = false
    }
    val page: CommunityPage? = community.page ?: if (community.loading) null else trip.site?.takeIf { community.problem == null }?.let { CommunityPage.empty(it) }
    fun build(t: Trip): Plan? =
        if (!t.ready || page == null) null
        else map?.let { m -> PlanBuilder.build(t, page, m.areas) { lat, lon -> m.doc.east(lon) to m.doc.north(lat) } }
            ?: PlanBuilder.build(t, page, emptyList(), null)
    val plan: Plan? = remember(planned, page, map) { build(planned) }
    val budget = plan?.let { Budget.of(it, planned.copy(adults = trip.adults, children = trip.children)) }

    var shelf by remember { mutableStateOf(emptyList<SavedPlan>()) }
    // read again when plans of the account came from the server (a new phone, a move): see [PlanSync]
    val synced by PlanSync.changed.collectAsState()
    LaunchedEffect(synced) { shelf = withContext(Dispatchers.IO) { PlannerStore.saved(context) } }
    // what waits for the server goes now; with no account on the phone nothing is sent and none is made
    LaunchedEffect(Unit) { PlanSync.resend(context) }
    val savedSame = shelf.firstOrNull { it.trip.saveKey != null && it.trip.saveKey == trip.saveKey }
    val news = savedSame != null && savedSame.rev.isNotEmpty() && community.problem == null && page != null && page.rev != savedSame.rev
    var confirmDrop by remember { mutableStateOf<SavedPlan?>(null) }
    // the question of the 10 plans was asked by "שתף את התוכנית": after "כן" the plan is saved and then shared
    var dropForShare by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var showMine by remember { mutableStateOf(false) }
    val forecast = rememberForecast(trip.site)
    val today = remember { LocalDate.now() }

    val scope = rememberCoroutineScope()
    val name = s?.let { SiteText.title(it) } ?: ""

    /**
     * The plan of the trip as the fields say it now, with what its page on the server shows ([PlanWire]). In the
     * 500 ms after a change of the fields the cards on the screen are still those of the trip before it: the plan
     * is built for the new fields here, so a save or a share in that moment never holds the days of other dates.
     * Null while the content of a site that was just chosen is not here yet: there is nothing of it to save.
     */
    fun snapshot(): Shot? {
        val stale = trip.needsRebuild(planned)
        if (stale && (trip.site != planned.site || page?.site != trip.site)) return null
        val shown = (if (stale) build(trip) else plan) ?: return null
        val cost = Budget.of(shown, trip)
        val now = System.currentTimeMillis()
        val rev = page?.rev ?: ""
        val body = PlanWire.body(
            trip, shown.days, shown.gear, cost, name, s?.let { SiteText.country(it) } ?: "", page?.currency, now, rev,
        )
        return Shot(SavedPlan(trip, now, rev, body), shown, cost)
    }

    fun doSave() {
        val p = snapshot()?.saved ?: return
        scope.launch {
            shelf = withContext(Dispatchers.IO) { PlannerStore.save(context, p) }
            // to the server now, or when reception returns ("השמירה מסתנכרנת כשהקליטה חוזרת")
            PlanSync.saved(context)
            Toast.makeText(context, R.string.plan_saved, Toast.LENGTH_SHORT).show()
        }
    }

    /** "שומר ופותח את חלון השיתוף של אנדרואיד עם קישור לתוכנית"; without reception nothing opens and the plan stays saved. */
    fun doShare() {
        if (sharing) return
        val shot = snapshot() ?: return
        val p = shot.saved
        val key = p.trip.saveKey ?: return
        sharing = true
        scope.launch {
            try {
                shelf = withContext(Dispatchers.IO) { PlannerStore.save(context, p) }
                when (val end = withContext(Dispatchers.IO) { PlanSync.share(context, key) }) {
                    is ShareEnd.Link -> share(context, shot.plan, name, shot.budget, page?.currency, end.url)
                    ShareEnd.Offline -> Toast.makeText(context, R.string.plan_share_offline, Toast.LENGTH_LONG).show()
                    is ShareEnd.Failed ->
                        Toast.makeText(context, end.he.ifEmpty { context.getString(R.string.plan_share_failed) }, Toast.LENGTH_LONG).show()
                }
            } finally {
                sharing = false
            }
        }
    }

    PlannerScreen(
        PlannerView(
            trip = trip,
            where = s?.let { context.getString(R.string.plan_site_country, name, SiteText.country(it)).trimEnd(',', ' ') },
            siteName = name,
            plan = plan,
            gear = page?.let { PlanBuilder.gear(it) },
            building = waiting || (community.loading && trip.site != null),
            budget = budget,
            currency = page?.currency,
            problem = community.problem,
            noCommunity = community.page == null && !community.loading,
            mapHere = mapHere,
            forecast = forecast,
            nowMs = System.currentTimeMillis(),
            saved = PlanShelf.isSaved(shelf, trip),
            news = news,
            hasSaved = shelf.isNotEmpty(),
        ),
        PlannerActions(
            back = exits.back,
            chooseSite = exits.chooseSite,
            pickFrom = { pickDate(context, trip.from ?: today, today, null) { trip = trip.withFrom(it, today) } },
            pickTo = {
                val from = trip.from ?: today
                pickDate(context, trip.to ?: from, from, from.plusDays(PlannerRules.MAX_RANGE_DAYS - 1L)) { trip = trip.withTo(it, today) }
            },
            skiDays = { trip = trip.withSkiDays(it) },
            adults = { trip = trip.withAdults(it) },
            children = { trip = trip.withChildren(it) },
            level = { trip = trip.copy(level = it) },
            save = {
                dropForShare = false
                confirmDrop = PlanShelf.wouldDrop(shelf, SavedPlan(trip)) ?: run { doSave(); null }
            },
            // "שומר ופותח את חלון השיתוף": saved first, after the question of the 10 plans when saving needs it
            share = {
                if (plan != null) {
                    val drop = PlanShelf.wouldDrop(shelf, SavedPlan(trip))
                    if (drop == null) doShare() else {
                        dropForShare = true
                        confirmDrop = drop
                    }
                }
            },
            add = { trip.site?.let { exits.add(it, null) } },
            addRent = { trip.site?.let { exits.add(it, ItemKind.RENT) } },
            rentList = { trip.site?.let(exits.rentList) },
            retry = { reload++ },
            // "עדכן תוכנית": the plan is built from the newest content already; saving again takes its version
            update = { doSave() },
            mine = { showMine = true },
        ),
    )
    confirmDrop?.let { old ->
        AskDialog(
            stringResource(R.string.plan_full_title), stringResource(R.string.plan_full_ok),
            {
                confirmDrop = null
                if (dropForShare) doShare() else doSave()
            },
            stringResource(R.string.plan_full_cancel), { confirmDrop = null },
        ) { DialogText(stringResource(R.string.plan_full_body, label(old, catalog?.site(old.trip.site ?: "")?.let { SiteText.title(it) }))) }
    }
    if (showMine) AskDialog(stringResource(R.string.plan_mine), stringResource(R.string.plan_mine_close), { showMine = false }, null, { showMine = false }) {
        if (shelf.isEmpty()) DialogText(stringResource(R.string.plan_mine_empty))
        Column {
            shelf.forEachIndexed { i, p ->
                if (i > 0) RowLine()
                Txt(
                    label(p, catalog?.site(p.trip.site ?: "")?.let { SiteText.title(it) }), 15f,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                        showMine = false
                        // "'מתאריך' לא לפני היום" also for a saved plan whose dates passed; the saved one stays
                        // on the shelf as it was, the moved one is a new plan (another "מתאריך", another key)
                        trip = p.trip.notBefore(LocalDate.now())
                    }.padding(vertical = 12.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The trip the screen opens with: the site of the page it came from, else the draft, else an empty one. A draft
 * whose dates passed opens by the rule of the date fields ("'מתאריך' לא לפני היום", [Trip.notBefore]); the file is
 * written again at the user's next change, as for any opened trip.
 */
private fun firstTrip(ctx: Context, site: String?): Trip {
    val draft = PlannerStore.draft(ctx)?.trip?.notBefore(LocalDate.now())
    if (site == null) return draft ?: Trip()
    // the draft of the same site keeps its dates; another site starts with empty dates and the same people
    if (draft?.site == site) return draft
    return Trip(site = site, adults = draft?.adults ?: PlannerRules.ADULTS_DEFAULT, children = draft?.children ?: PlannerRules.CHILDREN_DEFAULT,
        level = draft?.level ?: app.skiin.core.planner.Level.DEFAULT)
}

private val shortDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")

@Composable
private fun label(p: SavedPlan, siteName: String?): String =
    stringResource(R.string.plan_mine_row, siteName ?: p.trip.site ?: "", p.trip.from?.format(shortDate) ?: "")

/** The system's date picker ("תאריכים נבחרים רק בבורר"), limited to [min]..[max]. */
private fun pickDate(ctx: Context, at: LocalDate, min: LocalDate, max: LocalDate?, set: (LocalDate) -> Unit) {
    val d = DatePickerDialog(ctx, { _, y, m, day -> set(LocalDate.of(y, m + 1, day)) }, at.year, at.monthValue - 1, at.dayOfMonth)
    val zone = ZoneId.systemDefault()
    d.datePicker.minDate = min.atStartOfDay(zone).toInstant().toEpochMilli()
    max?.let { d.datePicker.maxDate = it.atStartOfDay(zone).toInstant().toEpochMilli() }
    d.show()
}

/**
 * "שתף את התוכנית": the Android share sheet with the plan in words (site, dates, people, days, budget) and the
 * address of its read-only page ([link], from the server). The text holds no position.
 */
private fun share(ctx: Context, plan: Plan, siteName: String, budget: Budget?, currency: String?, link: String) {
    val t = plan.trip
    val days = plan.days.joinToString("\n") { d ->
        val lunch = (d.lunch as? Lunch.At)?.item?.name
        val where = listOfNotNull(d.morning?.name, lunch, d.afternoon?.name).joinToString(" · ")
        ctx.getString(R.string.plan_share_day, d.index, where.ifEmpty { "—" })
    }
    val total = budget?.total?.let { n ->
        val num = java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)
        ctx.getString(R.string.plan_share_budget, if (currency == null) num else "$num $currency")
    }
    val range = "${t.from?.format(shortDate)}–${t.to?.format(shortDate)}"
    val text = ctx.getString(
        R.string.plan_share_text, siteName, range, t.skiDays.toString(), t.adults.toString(), t.children.toString(),
        listOfNotNull(days, total, ctx.getString(R.string.plan_share_link, link)).joinToString("\n"),
    )
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.plan_share_chooser)))
}
