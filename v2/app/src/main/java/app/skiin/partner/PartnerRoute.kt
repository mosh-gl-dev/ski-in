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
 * the points are those of the copy of my list kept on the phone by "התרומות שלי" (no copy: the row shows without a
 * number, not with a 0 that may be wrong), and the sites are those of the ski days in the phone's own history.
 *
 * "הוסף" never opens a second "הוספת מידע" of a site over one already open under this screen: both would write the
 * one draft of the site, and leaving the upper one would empty the lower. It goes back to the open one instead.
 */
@Composable
fun PartnerRoute(state: ShellState, tabs: (@Composable () -> Unit)? = null, back: (() -> Unit)? = null) {
    val context = LocalContext.current
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val store = remember { HistoryHub.store(context) }
    val history by store.state.collectAsStateWithLifecycle()
    // does the row "התרומות שלי" show, and the approved points of the copy kept for this account (null: no copy)
    val mine by produceState<Pair<Boolean, Int?>>(false to null) {
        value = withContext(Dispatchers.IO) {
            val kept = MyItemsRepo.kept(context)?.first
            PartnerRules.showMine(ItemQueue.everSent(context), ItemQueue.any(context), kept?.size ?: 0) to
                kept?.let { MyItemsRules.total(it) }
        }
    }
    val cat = catalog
    val sites = remember(history.days, cat) {
        if (cat == null) emptyList()
        else PartnerRules.suggested(history.days.filter { it.skiDay }.map { it.site.key to it.date }, known = { cat.site(it) != null })
            .mapNotNull { id -> cat.site(id)?.let { PartnerSite(id, SiteText.title(it)) } }
    }
    PartnerScreen(
        PartnerView(mine = mine.first, points = mine.second, sites = sites),
        PartnerActions(
            // spec 08: "'הוסף' אל מסך הוספת המידע"; no kind given, so "מסעדה" is marked. Opened over that site's
            // form: back to it, as it was left
            add = { site ->
                if (!state.backWhere(match = { it is Dest.AddInfo && it.site == site })) state.go(Dest.AddInfo(site))
            },
            // no site of my own to offer: the form this screen was opened from, else the list of sites, where a
            // site's page has the add buttons
            pickSite = {
                if (!state.backWhere(match = { it is Dest.AddInfo })) state.go(Dest.SiteList(SiteListFrom.More))
            },
            myItems = { state.go(Dest.MyItems) },
        ),
        tabs = tabs,
        back = back,
    )
}
