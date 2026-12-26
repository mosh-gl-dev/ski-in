package app.skiin.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Card
import app.skiin.ui.IconBubble
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.SwitchRow
import app.skiin.ui.TabHeader
import app.skiin.ui.Txt

/** What "עוד" can ask the shell to open. */
class MoreActions(
    val group: () -> Unit = {},
    val avatar: () -> Unit = {},
    val sites: () -> Unit = {},
    val planner: () -> Unit = {},
    val editMap: () -> Unit = {},
    val navigate: () -> Unit = {},
    val transfer: () -> Unit = {},
    val settings: () -> Unit = {},
    val partner: () -> Unit = {},
    val devRecord: () -> Unit = {},
    val devMap: () -> Unit = {},
    val devDay: () -> Unit = {},
    val devImport: () -> Unit = {},
    val devNavSim: () -> Unit = {},
)

/** The development switches under "פיתוח". They exist only until the real things do. */
class DevSwitches(
    val inResort: Boolean = false,
    val sampleData: Boolean = false,
    val onInResort: (Boolean) -> Unit = {},
    val onSampleData: (Boolean) -> Unit = {},
)

/**
 * "עוד": every tool that has no tab of its own, as eight fixed tiles in a fixed order, and the partner card.
 * Under them, for now, "פיתוח": the three development screens and two switches for looking at the home screens.
 */
@Composable
fun MoreScreen(partner: Boolean, act: MoreActions, dev: DevSwitches, tabs: @Composable () -> Unit) {
    Page(tabs = tabs) {
        TabHeader(stringResource(R.string.tab_more))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow(
                { Tile(Icons.Group, R.string.more_group, R.string.more_group_sub, act.group, it) },
                { Tile(Icons.Person, R.string.more_avatar, R.string.more_avatar_sub, act.avatar, it) },
            )
            TileRow(
                { Tile(Icons.Info, R.string.more_sites, R.string.more_sites_sub, act.sites, it) },
                { Tile(Icons.Calendar, R.string.more_planner, R.string.more_planner_sub, act.planner, it) },
            )
            TileRow(
                { Tile(Icons.Pencil, R.string.more_edit, R.string.more_edit_sub, act.editMap, it) },
                { Tile(Icons.Navigate, R.string.more_nav, R.string.more_nav_sub, act.navigate, it) },
            )
            TileRow(
                { Tile(Icons.Transfer, R.string.more_transfer, R.string.more_transfer_sub, act.transfer, it) },
                { Tile(Icons.Sliders, R.string.more_settings, R.string.more_settings_sub, act.settings, it) },
            )
        }
        Card(Modifier.fillMaxWidth().height(88.dp), line = Ink.Amber, onClick = act.partner) {
            Row(
                Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBubble(Icons.Star, size = 48.dp, iconSize = 26.dp, bg = Ink.AmberSoft, tint = Ink.Amber)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(stringResource(if (partner) R.string.more_partner_board else R.string.more_partner), 17f, color = Ink.Amber, weight = 800, line = 21.25f)
                    Txt(stringResource(R.string.more_partner_sub), 13.5f, line = 18.9f)
                }
                LineIcon(Icons.Chevron, 20.dp, Ink.Amber)
            }
        }
        RowGroup(stringResource(R.string.dev_title)) {
            LinkRow(stringResource(R.string.rec_title), act.devRecord)
            RowLine()
            LinkRow(stringResource(R.string.dev_map), act.devMap)
            RowLine()
            LinkRow(stringResource(R.string.dev_day), act.devDay)
            RowLine()
            LinkRow(stringResource(R.string.dev_import), act.devImport)
            RowLine()
            LinkRow(stringResource(R.string.nav_sim_title), act.devNavSim)
            RowLine()
            SwitchRow(stringResource(R.string.dev_in_resort), dev.inResort, dev.onInResort, sub = stringResource(R.string.dev_in_resort_sub))
            RowLine()
            SwitchRow(stringResource(R.string.dev_sample), dev.sampleData, dev.onSampleData, sub = stringResource(R.string.dev_sample_sub))
        }
    }
}

@Composable
private fun TileRow(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        first(Modifier.weight(1f))
        second(Modifier.weight(1f))
    }
}

@Composable
private fun Tile(icon: IconDef, title: Int, sub: Int, onClick: () -> Unit, modifier: Modifier) {
    Card(modifier.height(124.dp), onClick = onClick, pad = PaddingValues(14.dp)) {
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            IconBubble(icon)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(stringResource(title), 16f, weight = 700, line = 20f)
                Txt(stringResource(sub), 12.5f, color = Ink.Dim, line = 17.5f, maxLines = 1)
            }
        }
    }
}
