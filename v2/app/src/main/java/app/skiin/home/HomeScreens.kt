package app.skiin.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.ui.Card
import app.skiin.ui.Figure
import app.skiin.ui.GlobeArt
import app.skiin.ui.HeroButton
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.ResortArt
import app.skiin.ui.StatusStrip
import app.skiin.ui.StripState
import app.skiin.ui.Txt

/** What a home screen can ask the shell to open. */
class HomeActions(
    val avatar: () -> Unit = {},
    val group: () -> Unit = {},
    val map: () -> Unit = {},
    val globe: () -> Unit = {},
    val timeline: () -> Unit = {},
    val holiday: () -> Unit = {},
    val planner: () -> Unit = {},
    val sites: () -> Unit = {},
)

/**
 * The home screen inside a resort ("מסך ראשי, בתוך אתר סקי"): one tap to the mountain map, and at a glance
 * the recording, the group and today's figures. [here] is false when the phone was at the resort in the
 * last 24 hours but is outside it now. It shows no speed anywhere.
 */
@Composable
fun HomeResortScreen(data: HomeData, rec: StripState, here: Boolean, act: HomeActions, tabs: @Composable () -> Unit) {
    Page(tabs = tabs) {
        HomeHeader(act.avatar)
        data.group?.let { GroupStrip(it, iAmThere = here && !it.hidden, onClick = act.group) }
        StatusStrip(rec)
        Card(Modifier.fillMaxWidth(), radius = 26.dp) {
            ResortArt(Modifier.fillMaxWidth().height(120.dp))
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(stringResource(if (here) R.string.home_you_are_at else R.string.home_last_resort), 12.5f, color = Ink.Amber, weight = 500)
                    Txt(data.resort, 28f, weight = 900, line = 30.8f, maxLines = 1)
                }
                HeroButton(Icons.MountainRun, stringResource(R.string.home_to_map), act.map)
            }
        }
        WideRow(Icons.Globe, stringResource(R.string.home_globe), stringResource(R.string.home_globe_sub), act.globe)
        data.today?.let { TodayCard(it, act.timeline) }
    }
}

/**
 * The home screen far from the resorts ("מסך ראשי, לא באתר"): the globe is the way in, then the last holiday
 * and two tiles. It never sends a position and shows no speed.
 */
@Composable
fun HomeAwayScreen(data: HomeData, rec: StripState, act: HomeActions, tabs: @Composable () -> Unit) {
    Page(tabs = tabs) {
        HomeHeader(act.avatar)
        data.group?.let { GroupStrip(it, iAmThere = false, onClick = act.group) }
        StatusStrip(rec)
        Card(Modifier.fillMaxWidth(), radius = 26.dp) {
            GlobeArt(Modifier.fillMaxWidth().aspectRatio(358f / 196f))
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(stringResource(R.string.away_pick), 24f, weight = 900, line = 28.8f)
                    Txt(stringResource(R.string.away_pick_sub), 13f, color = Ink.Dim, line = 19.5f)
                }
                HeroButton(Icons.Globe, stringResource(R.string.away_to_globe), act.globe)
            }
        }
        val last = data.lastHoliday
        if (last != null) LastHolidayCard(last, act.holiday)
        else Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 16.dp, vertical = 14.dp), gap = 4.dp) {
            Txt(stringResource(R.string.away_no_holidays), 15f, weight = 700)
            Txt(stringResource(R.string.away_no_holidays_sub), 13f, color = Ink.Dim, line = 19.5f)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SmallTile(Icons.Calendar, stringResource(R.string.tile_planner), act.planner, Modifier.weight(1f))
            SmallTile(Icons.Info, stringResource(R.string.tile_sites), act.sites, Modifier.weight(1f))
        }
    }
}

/** "החופשה האחרונה": the resort, the dates and three figures. A tap opens that holiday. */
@Composable
private fun LastHolidayCard(h: LastHoliday, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth(), onClick = onClick, pad = PaddingValues(horizontal = 16.dp, vertical = 14.dp), gap = 8.dp) {
        Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.away_last_holiday), 12.5f, color = Ink.Dim, weight = 500)
            LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(h.resort, 22f, Modifier.alignByBaseline(), weight = 900, line = 25.3f, maxLines = 1)
            Txt(h.dates, 13f, Modifier.alignByBaseline(), color = Ink.Dim, maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Figure(h.days.toString(), stringResource(R.string.holiday_days), Modifier.weight(1f), size = 22f)
            // in the chosen units ("יחידות", spec 11): whole kilometres, or whole miles
            val units = rememberUnitText()
            val km = Units.total(h.skiM, units.sys)
            Figure(km.number, units.word(km.unit), Modifier.weight(1f), size = 22f)
            Figure(h.runs.toString(), stringResource(R.string.holiday_runs), Modifier.weight(1f), size = 22f)
        }
    }
}
