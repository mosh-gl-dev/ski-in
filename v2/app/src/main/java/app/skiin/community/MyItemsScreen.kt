package app.skiin.community

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.planner.ItemKind
import app.skiin.sites.SiteText
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Ink
import app.skiin.ui.LocalBars
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** One row: the item and the name of its site as the screen writes it (empty for a site the catalogue lost). */
class MyItemRow(val item: MyItem, val siteName: String)

/**
 * What "התרומות שלי" shows. [rows] is null while the first answer comes and nothing is kept; [problem] and
 * [copyAgeMs] as on the site page (the copy kept, or nothing to show).
 */
class MyItemsView(
    val rows: List<MyItemRow>?,
    /** "סך הנקודות המאושרות". */
    val total: Int,
    val loading: Boolean = false,
    val problem: LoadProblem? = null,
    val copyAgeMs: Long? = null,
    /** My map proposals ("דבר אל המפה"), newest first: rows of their own in the same list. */
    val proposals: List<MyProposalRow> = emptyList(),
)

/** What the screen can ask for. */
class MyItemsActions(
    val back: () -> Unit = {},
    /** "נסה שוב". */
    val retry: () -> Unit = {},
    /** The sender confirmed taking an item back. */
    val withdraw: (MyItem) -> Unit = {},
)

/** The word of a kind, as the add form names it. */
@Composable
private fun kindText(kind: ItemKind): String = stringResource(
    when (kind) {
        ItemKind.FOOD -> R.string.add_kind_food
        ItemKind.RENT -> R.string.add_kind_rent
        ItemKind.TIP -> R.string.add_kind_tip
        ItemKind.PARKING -> R.string.add_kind_parking
        ItemKind.FIX -> R.string.add_kind_fix
        ItemKind.PHOTO -> R.string.add_kind_photo
    },
)

/**
 * "התרומות שלי" (spec 08): the approved points, and every item I sent with its state, newest first, 20 rows a page
 * with the next page loaded when the end is reached. It reads no position and has no input fields; the only action
 * beside "חזרה" is taking back an item nobody decided on yet.
 */
@Composable
fun MyItemsScreen(view: MyItemsView, act: MyItemsActions) {
    val bars = LocalBars.current
    var pages by rememberSaveable { mutableIntStateOf(1) }
    var asking by remember { mutableStateOf<MyItem?>(null) }
    val rows = view.rows
    val all = remember(rows, view.proposals) { MyProposalsRules.merge(rows ?: emptyList(), view.proposals) }
    Column(Modifier.fillMaxSize().background(Ink.Bg).padding(top = bars.top + 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TopBar(stringResource(R.string.mine_title), act.back)
            // the total is the server's: not shown as 0 before anything is known
            if (rows != null) Txt(stringResource(R.string.mine_points, view.total), 24f, Modifier.padding(horizontal = 4.dp), weight = 900)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bars.bottom + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val problem = view.problem
            val age = view.copyAgeMs
            if (problem != null && age != null) {
                // "אין קליטה: הרשימה מוצגת מהעותק השמור, עם הפס"
                item("strip") {
                    val offline = problem == LoadProblem.OFFLINE
                    Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft, line = Ink.AmberSoft, pad = PaddingValues(horizontal = 16.dp, vertical = 10.dp), gap = 2.dp) {
                        Txt(stringResource(if (offline) R.string.cm_offline_copy else R.string.cm_error_copy), 14f, color = Ink.Amber, weight = 700)
                        Txt(stringResource(R.string.cm_updated, app.skiin.weather.ageText(age)), 12.5f, color = Ink.Amber)
                    }
                }
            } else if (problem != null) {
                // "בלי תשובה מוצג 'אין קליטה. נסה שוב כשתחזור קליטה' עם 'נסה שוב'"
                item("none") {
                    val offline = problem == LoadProblem.OFFLINE
                    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
                        Txt(stringResource(if (offline) R.string.mine_offline_none else R.string.cm_error_none), 14.5f, weight = 700)
                        TextLink(stringResource(R.string.cm_retry), act.retry)
                    }
                }
            }
            if (rows == null) {
                // "טעינה ראשונה בלי עותק שמור: שלדים"
                if (view.loading) items(3) { Card(Modifier.fillMaxWidth().height(84.dp), bg = Ink.SurfaceHi) {} }
                return@LazyColumn
            }
            if (all.isEmpty()) {
                if (problem == null && !view.loading) item("empty") {
                    Txt(stringResource(R.string.mine_empty), 14.5f, Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 4.dp), color = Ink.Dim, line = 21f)
                }
                return@LazyColumn
            }
            val shown = MyItemsRules.shown(all.size, pages)
            items(all.take(shown), key = { it.key }) { row ->
                when (row) {
                    is MyRow.Item -> ItemRow(row.row) { asking = row.row.item }
                    is MyRow.Proposal -> ProposalRow(row.row)
                }
            }
            if (MyItemsRules.more(all.size, pages)) {
                // "טעינת המשך בגלילה": this last row enters the screen only at the end of the list, and asks for the next page
                item("more") {
                    LaunchedEffect(pages) { pages += 1 }
                    Card(Modifier.fillMaxWidth().height(84.dp), bg = Ink.SurfaceHi) {}
                }
            }
            item("note") { Txt(stringResource(R.string.mine_note), 12.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 19f) }
        }
    }
    asking?.let { item ->
        val queued = item.state == MyItemState.QUEUED
        AskDialog(
            stringResource(R.string.mine_withdraw_title, item.name), stringResource(R.string.mine_withdraw),
            onConfirm = {
                asking = null
                act.withdraw(item)
            },
            dismiss = stringResource(R.string.mine_withdraw_keep), onDismiss = { asking = null },
        ) { DialogText(stringResource(if (queued) R.string.mine_withdraw_body_queued else R.string.mine_withdraw_body)) }
    }
}

/** "שורת תרומה: סוג ומקום, תאריך, תג, נקודות", and under it the rejection reason or the way to take it back. */
@Composable
private fun ItemRow(row: MyItemRow, onWithdraw: () -> Unit) {
    val it = row.item
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), gap = 6.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (it.name.isNotBlank()) Txt(it.name, 15.5f, weight = 700)
                val kind = kindText(it.kind)
                Txt(if (row.siteName.isEmpty()) kind else stringResource(R.string.mine_where, kind, row.siteName), 13f, color = Ink.Dim)
                val date = MyItemsRules.dateText(it.date)
                if (date.isNotEmpty()) Txt(SiteText.ltr(date), 12.5f, color = Ink.Dim)
            }
            // approved points in full colour; expected ones and the 0 of a rejected item dim; none while it waits to be sent
            MyItemsRules.pointsShown(it)?.let { n ->
                Txt(stringResource(R.string.mine_points_num, n), 18f, color = if (it.state == MyItemState.APPROVED) Ink.Text else Ink.Dim, weight = 800)
            }
        }
        // "סיבת הדחייה, משפט אחד"
        if (it.state == MyItemState.REJECTED && it.reason.isNotBlank()) Txt(it.reason, 13.5f, line = 20f)
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            StateTag(it.state)
            Spacer(Modifier.weight(1f))
            if (MyItemsRules.canWithdraw(it)) {
                Box(
                    Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onWithdraw).padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) { Txt(stringResource(R.string.mine_withdraw), 14.5f, color = Ink.Bad, weight = 700) }
            }
        }
    }
}

/** The tag "אושר" / "בבדיקה" / "נדחה" / "ממתין לשליחה". */
@Composable
private fun StateTag(state: MyItemState) {
    when (state) {
        MyItemState.APPROVED -> Tag(stringResource(R.string.mine_state_approved), Ink.GoodSoft, Ink.GoodText)
        MyItemState.REVIEW -> Tag(stringResource(R.string.cm_pending), Ink.AmberSoft, Ink.Amber)
        MyItemState.REJECTED -> Tag(stringResource(R.string.mine_state_rejected), Ink.BadSoft, Ink.Bad)
        MyItemState.QUEUED -> Tag(stringResource(R.string.mine_state_queued), Ink.Chip, Ink.Dim)
    }
}
