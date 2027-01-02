package app.skiin.history

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trip
import app.skiin.core.trips.Trips
import app.skiin.ui.Card
import app.skiin.ui.Icons
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.TabHeader
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import java.time.LocalDate

/** How far the reading of the stored days has come. */
enum class Loading {
    /** Still reading, for less than the time after which skeletons are shown. */
    Quiet,
    /** Still reading: grey skeletons stand in the place of the content. */
    Skeleton,
    Ready,
    /** The stored days could not be read. */
    Failed,
}

/** Everything "החופשות שלי" shows. */
class HistoryView(
    val loading: Loading,
    /** The processed days, in any order. */
    val days: List<SkiDay>,
    /** Today by the clock of the last site skied at: decides "בתהליך". */
    val today: LocalDate,
    /** The permission "מיקום כל הזמן" is missing: said under the empty state. */
    val missingAlways: Boolean = false,
    /** New recordings are being read right now. */
    val building: Boolean = false,
)

/** What "החופשות שלי" can ask the shell for. */
class HistoryActions(
    val open: (Trip) -> Unit = {},
    val play: (Trip) -> Unit = {},
    val permissions: () -> Unit = {},
    val retry: () -> Unit = {},
    /** The link "שחזור מגיבוי" of the empty screen (spec 06; spec 10, rule 4); not shown without it. */
    val restore: (() -> Unit)? = null,
)

/**
 * "החופשות שלי" (spec 06): every recorded holiday, the last one as a big card and the others as rows, newest
 * first. It shows no speed at all.
 */
@Composable
fun HistoryScreen(v: HistoryView, act: HistoryActions, tabs: @Composable () -> Unit) {
    val words = rememberWords()
    val trips = remember(v.days) { Trips.group(v.days) }
    Page(tabs = tabs) {
        TabHeader(stringResource(R.string.hs_title)) {
            if (v.loading == Loading.Ready && trips.isNotEmpty()) {
                Txt(stringResource(R.string.hs_summary, words.trips(trips.size), words.skiDays(trips.sumOf { it.sum.days })), 13f, color = Ink.Dim, maxLines = 1)
            }
        }
        when {
            v.loading == Loading.Quiet -> {}
            v.loading == Loading.Skeleton -> {
                Skeleton(20.dp, radius = 6.dp)
                Skeleton(330.dp, radius = 26.dp)
                Skeleton(96.dp)
                Skeleton(96.dp)
            }
            v.loading == Loading.Failed -> NoteCard(stringResource(R.string.hs_failed), stringResource(R.string.splash_retry), act.retry)
            trips.isEmpty() -> Empty(v, act)
            else -> {
                val last = trips.last()
                val older = trips.dropLast(1).reversed()
                Divider(stringResource(R.string.hs_season, last.season.label))
                BigCard(last, Trips.inProgress(last, trips, v.today), words, act)
                val (same, before) = older.partition { it.season == last.season }
                for ((i, t) in same.withIndex()) TripRow(t, i, words, act)
                if (before.isNotEmpty()) {
                    Divider(stringResource(R.string.hs_older))
                    for ((i, t) in before.withIndex()) TripRow(t, same.size + i, words, act)
                }
                if (v.building) Txt(stringResource(R.string.hs_building), 12.5f, Modifier.fillMaxWidth(), color = Ink.Dim, align = TextAlign.Center)
            }
        }
    }
}

/** A small grey name with a hairline to the end of the row: the season, "חורפים קודמים". */
@Composable
private fun Divider(text: String) {
    Row(Modifier.fillMaxWidth().height(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(text, 13f, Modifier.semantics { heading() }, color = Ink.Dim, weight = 700, maxLines = 1)
        Box(Modifier.weight(1f).height(1.dp).background(Ink.Line))
    }
}

@Composable
private fun BigCard(t: Trip, inProgress: Boolean, words: Words, act: HistoryActions) {
    Card(Modifier.fillMaxWidth(), radius = 26.dp) {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { act.open(t) }) {
            HolidayArt(Modifier.fillMaxWidth().height(132.dp))
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Txt(words.span(t.first, t.last), 12.5f, color = Ink.Amber, weight = 500, line = 19f, maxLines = 1)
                            if (inProgress) AmberTag(stringResource(R.string.hs_in_progress), height = 19.dp)
                        }
                        Txt(words.tripName(t), 24f, weight = 900, line = 30f, maxLines = 1)
                    }
                    Row(Modifier.height(30.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(stringResource(R.string.hs_details), 13f, color = Ink.Primary, weight = 500, maxLines = 1)
                        LineIcon(Icons.Chevron, 16.dp, Ink.Primary)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigFigure(t.sum.days.toString(), stringResource(R.string.hs_ski_days))
                    val km = words.dist(t.sum.skiM)
                    BigFigure(km.number, words.unit(km.unit))
                    BigFigure(words.count(t.sum.runs.toLong()), stringResource(R.string.holiday_runs))
                }
            }
            Box(Modifier.height(14.dp))
        }
        PlayButton(stringResource(R.string.hs_play_on_map), { act.play(t) }, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.BigFigure(value: String, name: String) {
    Column(Modifier.weight(1f)) {
        Txt(value, 26f, weight = 900, line = 29f, maxLines = 1)
        Txt(name, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
    }
}

@Composable
private fun TripRow(t: Trip, index: Int, words: Words, act: HistoryActions) {
    val name = words.tripName(t)
    Card(Modifier.fillMaxWidth().height(96.dp)) {
        Row(Modifier.fillMaxHeight().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { act.open(t) },
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                HolidayThumb(index, Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Txt(name, 16f, weight = 700, line = 22f, maxLines = 1)
                    Txt(words.two(words.monthSpan(t.first, t.last), words.skiDays(t.sum.days)), 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
                    Txt(words.two(words.amount(words.dist(t.sum.skiM)), words.runs(t.sum.runs)), 13f, weight = 500, line = 19f, maxLines = 1)
                }
            }
            val says = stringResource(R.string.hs_play_says, name)
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Ink.SurfaceHi).border(1.dp, Ink.LineHi, CircleShape)
                    .clickable(role = Role.Button) { act.play(t) }.semantics { contentDescription = says },
                contentAlignment = Alignment.Center,
            ) { LineIcon(HistoryIcons.Play, 18.dp, Ink.Primary) }
        }
    }
}

/** No ski day was ever recorded: the mountain, one sentence, and what is missing for a recording to start by itself. */
@Composable
private fun Empty(v: HistoryView, act: HistoryActions) {
    Card(Modifier.fillMaxWidth(), radius = 26.dp) {
        HolidayArt(Modifier.fillMaxWidth().height(132.dp))
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(stringResource(R.string.hs_empty_title), 20f, weight = 800, line = 26f)
            Txt(stringResource(R.string.hs_empty_text), 14f, color = Ink.Dim, line = 21f)
            if (v.building) Txt(stringResource(R.string.hs_building), 13f, Modifier.padding(top = 6.dp), color = Ink.Primary, weight = 500)
        }
    }
    // after a new install the days are in the backup of the account: the same action as the row in the settings
    act.restore?.let { TextLink(stringResource(R.string.set_restore), it) }
    if (v.missingAlways) Card(Modifier.fillMaxWidth(), line = Ink.Warn, onClick = act.permissions) {
        InfoRow(stringResource(R.string.hs_empty_perm), sub = stringResource(R.string.hs_empty_perm_sub), bold = true) {
            LineIcon(Icons.Chevron, 18.dp, Ink.Dim)
        }
    }
}
