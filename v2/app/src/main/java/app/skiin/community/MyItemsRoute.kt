package app.skiin.community

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.skiin.R
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.ui.ShellState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "התרומות שלי" (spec 08): the copy kept at once, then the server's list; what waits in the send queue on top. Only
 * the account goes to the server, and only when the phone already has one. "חזרה" returns to the screen it came from.
 */
@Composable
fun MyItemsRoute(state: ShellState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    // items taken back in this visit: gone from the list at once, before the server's new answer
    var gone by remember { mutableStateOf(emptySet<String>()) }
    val catalog by produceState(Sites.cached()) { if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context) } }
    val mine by produceState(MyItemsState.LOADING, reload) {
        // nothing on the screen yet (the first time, or "נסה שוב" after no answer): the copy kept, else the skeletons
        if (value.items == null || (value.problem != null && value.copyAgeMs == null)) {
            value = withContext(Dispatchers.IO) { MyItemsRepo.start(context) }
        }
        val job = async(Dispatchers.IO) {
            // what waited for reception goes first, so it shows as "בבדיקה" and not as waiting
            runCatching { ItemQueue.flush(context) }
            MyItemsRepo.load(context)
        }
        // "שלדים עד 5 שניות; בלי תשובה מוצג 'אין קליטה. נסה שוב כשתחזור קליטה'"; the answer still shows if it comes later
        val first = withTimeoutOrNull(MyItemsRules.FIRST_WAIT_MS) { job.await() }
        if (first == null && value.items == null) value = MyItemsState(emptyList(), false, LoadProblem.OFFLINE, null)
        value = first ?: job.await()
    }
    // my map proposals ("דבר אל המפה"): the copy kept at once, then the server's list (asked at most once in 10 minutes)
    val props by produceState(MyProposalsState.NONE, reload) {
        if (value.list.isEmpty()) value = withContext(Dispatchers.IO) { MyProposalsRepo.start(context) }
        value = withContext(Dispatchers.IO) { MyProposalsRepo.load(context) }
    }
    val zone = remember { java.time.ZoneId.systemDefault() }
    // one strip for the screen: the items' own problem first; else the proposals shown from their kept copy
    val itemsProblem = mine.problem != null
    val cat = catalog
    val rows = mine.items?.filter { it.id !in gone }
    MyItemsScreen(
        MyItemsView(
            rows = rows?.map { item -> MyItemRow(item, cat?.site(item.site)?.let { SiteText.title(it) } ?: "") },
            total = MyItemsRules.total(rows ?: emptyList()),
            loading = mine.loading,
            problem = if (itemsProblem) mine.problem else props.problem,
            copyAgeMs = if (itemsProblem) mine.copyAgeMs else props.copyAgeMs,
            proposals = props.list.map { p ->
                MyProposalRow(p, cat?.site(p.site)?.let { SiteText.title(it) } ?: "", MyProposalsRules.day(p.createdMs, zone))
            },
        ),
        MyItemsActions(
            back = { state.back() },
            retry = { reload++ },
            withdraw = { item ->
                scope.launch {
                    when (withContext(Dispatchers.IO) { MyItemsRepo.withdraw(context, item) }) {
                        WithdrawResult.DONE -> {
                            gone = gone + item.id
                            reload++
                        }
                        // "בלי קליטה: ... שינוי מצב תרומות אינו עובד": it is not queued, the item stays as it is
                        WithdrawResult.OFFLINE -> Toast.makeText(context, R.string.mine_withdraw_offline, Toast.LENGTH_LONG).show()
                        WithdrawResult.FAILED -> {
                            // most likely decided a moment ago: the new list says what became of it
                            Toast.makeText(context, R.string.mine_withdraw_failed, Toast.LENGTH_LONG).show()
                            reload++
                        }
                    }
                }
            },
        ),
    )
}
