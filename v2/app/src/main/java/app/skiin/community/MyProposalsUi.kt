package app.skiin.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.sites.SiteText
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.Tag
import app.skiin.ui.Txt

/**
 * The row of a map proposal in "התרומות שלי" (spec 11: "פותח את 'התרומות שלי', עם מצב כל הצעה"): what I said, the
 * site, the day, under them the reason of what was rejected, and the tag. A proposal brings no points and is not
 * taken back here (the server has no such call).
 */
@Composable
internal fun ProposalRow(row: MyProposalRow) {
    val p = row.proposal
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), gap = 6.dp) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (p.say.isNotBlank()) Txt(p.say, 15.5f, weight = 700, maxLines = 3)
            val kind = stringResource(R.string.props_kind)
            Txt(if (row.siteName.isEmpty()) kind else stringResource(R.string.mine_where, kind, row.siteName), 13f, color = Ink.Dim)
            val date = MyItemsRules.dateText(row.day)
            if (date.isNotEmpty()) Txt(SiteText.ltr(date), 12.5f, color = Ink.Dim)
        }
        // "הסיבה מוצגת במשפט אחד"
        val reason = MyProposalsRules.reasonShown(p)
        if (reason.isNotEmpty()) {
            Txt(if (p.state == MyProposalState.PARTIAL) stringResource(R.string.props_partial_reason, reason) else reason, 13.5f, line = 20f)
        }
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            when (p.state) {
                MyProposalState.REVIEW -> Tag(stringResource(R.string.cm_pending), Ink.AmberSoft, Ink.Amber)
                MyProposalState.APPROVED -> Tag(stringResource(R.string.mine_state_approved), Ink.GoodSoft, Ink.GoodText)
                MyProposalState.REJECTED -> Tag(stringResource(R.string.mine_state_rejected), Ink.BadSoft, Ink.Bad)
                MyProposalState.PARTIAL -> Tag(stringResource(R.string.props_state_partial), Ink.GoodSoft, Ink.GoodText)
            }
        }
    }
}
