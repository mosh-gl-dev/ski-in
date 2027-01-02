package app.skiin.partner

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.community.ItemQueue
import app.skiin.community.MyItemsRepo
import app.skiin.community.MyItemsRules
import app.skiin.sitelist.SiteListFrom
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.ui.Dest
import app.skiin.ui.HistoryHub
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The partner tab (spec 08): the way to "התרומות שלי" and to "הוספת מידע". As the tab's root it gets [tabs]; opened
 * over another screen ("הצטרף לתוכנית השותפים" of "הוספת מידע") it gets [back].
 *
 * Nothing is asked of the server and no position is read (spec 08: "נשלח לשרת: דבר", "אינו מפעיל בדיקת מיקום"):
 * the points are those of the copy of my list kept on the phone by "התרומות שלי", and the sites are those of the
 * ski days in the phone's own history.
 */
@Composable
fun PartnerRoute(state: ShellState, tabs: (@Composable () -> Unit)? = null, back: (() -> Unit)? = null) {
    val context = LocalContext.current
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    // null: never sent an item. Else the approved points of the copy kept (0 before "התרומות שלי" was ever opened)
    val points by produceState<Int?>(null) {
        value = withContext(Dispatchers.IO) {
            if (!PartnerRules.showMine(ItemQueue.everSent(context), ItemQueue.any(context))) null
            else MyItemsRules.total(MyItemsRepo.kept(context)?.first ?: emptyList())
        }
    }
    val cat = catalog
    val sites = remember(history.days, cat) {
        if (cat == null) emptyList()
        else PartnerRules.suggested(history.days.filter { it.skiDay }.map { it.site.key to it.date }, known = { cat.site(it) != null })
            .mapNotNull { id -> cat.site(id)?.let { PartnerSite(id, SiteText.title(it)) } }
    }
    PartnerScreen(
        PartnerView(points = points, sites = sites),
        PartnerActions(
            // spec 08: "'הוסף' אל מסך הוספת המידע"; no kind given, so "מסעדה" is marked
            add = { site -> state.go(Dest.AddInfo(site)) },
            // no site of my own to offer: the list of sites, where a site's page has the add buttons
            pickSite = { state.go(Dest.SiteList(SiteListFrom.More)) },
            myItems = { state.go(Dest.MyItems) },
        ),
        tabs = tabs,
        back = back,
    )
}
