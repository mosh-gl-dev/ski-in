package app.skiin.sitepage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.globe.GlobeMemory
import app.skiin.globe.GlobeMine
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
fun SitePageRoute(state: ShellState, id: String) {
    val context = LocalContext.current
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    val cat = catalog
    val mine = remember(history.days, cat) { if (cat == null) GlobeMine.NONE else GlobeMine.of(history.days, cat) }
    val index = remember(cat, id) { cat?.sites?.indexOfFirst { it.id == id } ?: -1 }
    // "נשלח לשרת: מזהה האתר בלבד. צפייה בדף לא נרשמת כמיקום של המשתמש."
    val counts = rememberCounts(SiteCounts.siteKey(id)) { SiteCounts.site(it, id) }
    SitePageScreen(
        SitePageView(
            site = cat?.site(id),
            days = mine.days[index] ?: 0,
            trip = mine.trips[index],
            mapOnDevice = SiteMaps.mapOnDevice(id),
            // "מונה 0, מונה שגילו מעל 5 דקות או אין קליטה: כרטיס המונה לא מוצג"
            now = if (counts.offline) 0 else counts.of(id, System.currentTimeMillis()),
            community = SiteCommunity.EMPTY,
        ),
        SitePageActions(
            back = { state.back() },
            // the map screen has no "צפייה" mode yet: it opens as from the globe's card
            openMap = { state.go(Dest.DevMap) },
            plan = { state.go(Dest.Soon(R.string.more_planner)) },
            showOnGlobe = {
                GlobeMemory.focus = id
                // opened from the globe's card: back to that globe, not a second one over it
                if (!state.backTo(Dest.Globe)) state.go(Dest.Globe)
            },
            openTrip = { state.go(Dest.Trip(it)) },
            add = { state.go(Dest.Soon(R.string.site_page_add_info)) },
            onDownload = { /* the downloads by country will start here (spec 11, "מפות ואחסון") */ },
        ),
    )
}
