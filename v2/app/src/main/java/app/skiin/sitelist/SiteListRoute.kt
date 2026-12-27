package app.skiin.sitelist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.core.globe.GlobeSearch
import app.skiin.core.sites.SiteCatalog
import app.skiin.core.sites.SiteList
import app.skiin.core.sites.SiteListRules
import app.skiin.core.trips.SkiDay
import app.skiin.globe.GlobeMemory
import app.skiin.globe.GlobeMine
import app.skiin.sites.SiteCounts
import app.skiin.sites.SiteMaps
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.sites.rememberCounts
import app.skiin.ui.Dest
import app.skiin.ui.HistoryHub
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

/**
 * The site picked in "מצב בחירה", for "תכנון טיול" to take when it is shown again. The planner is not built yet:
 * this is where it will read the choice ("לחיצה על אתר חוזרת ל'תכנון טיול' עם האתר שנבחר") and set it back to null.
 */
object SitePick {
    @Volatile
    var chosen: String? = null
}

/**
 * The country of my last holiday: the site of the latest ski day the catalogue knows. By date, not by the order of
 * [days]; a day at a site the catalogue does not know is passed over rather than hiding the holidays before it.
 */
internal fun lastHolidayCountry(days: List<SkiDay>, catalog: SiteCatalog): String? =
    days.asSequence().filter { it.skiDay }.sortedByDescending { it.date }
        .firstNotNullOfOrNull { d -> catalog.site(d.site.key)?.countries?.firstOrNull() }

/** "רשימת אתרים": the catalogue, my ski days (my sites first, the first chip) and the counters behind the screen. */
@Composable
fun SiteListRoute(state: ShellState, from: SiteListFrom) {
    val context = LocalContext.current
    // the catalogue already read is there in the first frame: coming back from a site's page, an empty first
    // frame would reset the list's saved scroll position to the top
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    val cat = catalog
    // the search's folded names are made off the main thread, before the first key
    LaunchedEffect(cat) { cat?.let { withContext(Dispatchers.Default) { GlobeSearch.prepare(it.sites) } } }
    val mine = remember(history.days, cat) { if (cat == null) GlobeMine.NONE else GlobeMine.of(history.days, cat) }
    // the chip the user marked; until then the spec's default, which may still change while the ski days load
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val first = remember(history.days, cat) {
        if (cat == null) SiteListRules.FALLBACK_COUNTRY else SiteList.defaultCountry(lastHolidayCountry(history.days, cat), SiteMaps.countries(cat))
    }
    val country = chosen ?: first
    val countries = remember(cat) { cat?.let { SiteList.countries(it.sites) } ?: emptyList() }
    val names = remember(countries) { SiteText.countryNames(countries) }
    val collator = remember { Collator.getInstance(Locale("he")) }
    val rows = remember(cat, country, mine) {
        cat?.let { c -> SiteList.order(c.sites, SiteList.inCountry(c.sites, country), mine::has, SiteText::title, collator) } ?: emptyList()
    }
    val counts = rememberCounts(SiteCounts.countryKey(country)) { SiteCounts.country(it, country) }
    SiteListScreen(
        SiteListView(cat?.sites, country, countries, rows, counts, System.currentTimeMillis()),
        SiteListActions(
            back = { state.back() },
            country = { chosen = it },
            find = { q -> cat?.let { SiteList.search(it.sites, q, names) } ?: emptyList() },
            pick = { id ->
                when (from) {
                    SiteListFrom.More, SiteListFrom.Home -> state.go(Dest.SitePage(id))
                    // "בכניסה מהגלובוס לחיצה על אתר חוזרת לגלובוס, ממורכז על האתר"
                    SiteListFrom.Globe -> {
                        GlobeMemory.focus = id
                        state.back()
                    }
                    SiteListFrom.Pick -> {
                        SitePick.chosen = id
                        state.back()
                    }
                }
            },
        ),
    )
}
