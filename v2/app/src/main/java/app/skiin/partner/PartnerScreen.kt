package app.skiin.partner

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Card
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.TabHeader
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** A site to add information to: its catalogue id and its name as written. */
class PartnerSite(val id: String, val name: String)

/** What the partner tab shows. */
class PartnerView(
    /** Does the row "התרומות שלי" show: not for who never sent an item. */
    val mine: Boolean,
    /** My approved points as last heard from the server; null when the phone keeps no copy: the row has no number. */
    val points: Int?,
    /** "מה להוסיף עכשיו": the sites I skied at, the latest first; empty for the one general card. */
    val sites: List<PartnerSite>,
)

/** What the partner tab can ask for. */
class PartnerActions(
    /** "הוסף" on a site's card: "הוספת מידע" of that site. */
    val add: (String) -> Unit = {},
    /** "הוסף" on the general card: the list of sites, to pick the one to add to. */
    val pickSite: () -> Unit = {},
    /** "התרומות שלי". */
    val myItems: () -> Unit = {},
)

/**
 * The partner tab (spec 08) as far as it is built: what the programme is in one paragraph, the way to "התרומות שלי"
 * with my points, and "מה להוסיף עכשיו" leading to "הוספת מידע". The sign-up, the share and its worth are not
 * built: they need the server's partner state. The tab's root has no back button ([back] null, [tabs] given); opened
 * from "הוספת מידע" it is a screen with one.
 */
@Composable
fun PartnerScreen(view: PartnerView, act: PartnerActions, tabs: (@Composable () -> Unit)? = null, back: (() -> Unit)? = null) {
    Page(gap = 14.dp, tabs = tabs) {
        if (back != null) TopBar(stringResource(R.string.tab_partners), back) else TabHeader(stringResource(R.string.tab_partners))
        Card(Modifier.fillMaxWidth(), line = Ink.Amber, pad = PaddingValues(16.dp), gap = 8.dp) {
            Tag(stringResource(R.string.w8_partner_label), Ink.AmberSoft, Ink.Amber, lead = { LineIcon(Icons.Star, 14.dp, Ink.Amber) })
            Txt(stringResource(R.string.w8_partner_head), 22f, Modifier.semantics { heading() }, weight = 900, line = 28f)
            Txt(stringResource(R.string.w8_partner_text), 14f, line = 21f)
        }
        // spec 08: "שורה 'התרומות שלי · N נקודות'", "למי ששלח תרומה אחת לפחות"
        if (view.mine) {
            val row = view.points?.let { stringResource(R.string.w8_partner_mine, PartnerRules.points(it)) }
                ?: stringResource(R.string.w8_partner_mine_plain)
            Card(Modifier.fillMaxWidth()) {
                LinkRow(row, onClick = act.myItems, sub = stringResource(R.string.w8_partner_note))
            }
        }
        Txt(stringResource(R.string.w8_partner_what), 17f, Modifier.semantics { heading() }, weight = 800)
        if (view.sites.isEmpty()) {
            // spec 08: "אין הצעות: כרטיס אחד כללי 'הוסף מידע על אתר שגלשת בו', המוביל למסך הוספת המידע"
            Suggest(stringResource(R.string.w8_partner_any), stringResource(R.string.w8_partner_any_why), onAdd = act.pickSite)
        } else {
            for (s in view.sites) {
                Suggest(stringResource(R.string.w8_partner_site, s.name), stringResource(R.string.w8_partner_site_why), onAdd = { act.add(s.id) })
            }
        }
        if (view.mine) TextLink(stringResource(R.string.w8_partner_all), onClick = act.myItems)
    }
}

/** A suggestion card: what to add, why, and "הוסף". */
@Composable
private fun Suggest(title: String, why: String, onAdd: () -> Unit) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(title, 15.5f, weight = 700, line = 21f)
                Txt(why, 13f, color = Ink.Dim, line = 19f)
            }
            PillButton(stringResource(R.string.w8_partner_add), Ink.Primary, Ink.OnPrimary, onClick = onAdd)
        }
    }
}

/**
 * "הצטרף לתוכנית השותפים": the link under the points line of "הוספת מידע" (spec 07, "משתמש שאינו שותף רשום").
 * [onClick] opens the partner screen.
 */
@Composable
fun PartnerJoinLink(onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextLink(stringResource(R.string.w8_partner_join), onClick = onClick, modifier = modifier, color = Ink.Amber)
}
