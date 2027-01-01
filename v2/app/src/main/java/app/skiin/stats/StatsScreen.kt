package app.skiin.stats

import app.skiin.core.units.Shown
import app.skiin.core.units.UnitSystem
import app.skiin.history.UnknownRunsLine
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.trips.PersonalRecords
import app.skiin.core.trips.Records
import app.skiin.core.trips.SeasonBar
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Stats
import app.skiin.core.trips.StatsRange
import app.skiin.history.AmberTag
import app.skiin.history.Amount
import app.skiin.history.GradeSplit
import app.skiin.history.HistoryIcons
import app.skiin.history.Loading
import app.skiin.history.NoteCard
import app.skiin.history.SectionTitle
import app.skiin.history.Skeleton
import app.skiin.history.StatsArt
import app.skiin.history.Words
import app.skiin.history.rememberWords
import app.skiin.ui.Card
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.RowLine
import app.skiin.ui.TabHeader
import app.skiin.ui.Txt
import java.time.LocalDate

/** Everything the statistics screen shows. */
class StatsView(
    val loading: Loading,
    /** The processed days, in any order. */
    val days: List<SkiDay>,
    val range: StatsRange,
    /** Today by the clock of the last site skied at: decides which season is "העונה". */
    val today: LocalDate,
)

/** What the statistics screen can ask the shell for. */
class StatsActions(val range: (StatsRange) -> Unit = {}, val retry: () -> Unit = {})

/**
 * "סטטיסטיקות" (spec 06): everything skied, for all time, this season or the last holiday. The range changes
 * the main card, the tiles and the split by colour; the personal records and the seasons are always of all time.
 * The only speed is "הירידה המהירה", the average of a whole continuous descent: the design's "מהירות שיא" is gone.
 */
@Composable
fun StatsScreen(v: StatsView, act: StatsActions, tabs: @Composable () -> Unit) {
    val words = rememberWords()
    val s = remember(v.days, v.range, v.today) { Stats.of(v.days, v.range, v.today) }
    val ready = v.loading == Loading.Ready
    Page(gap = 24.dp, tabs = tabs) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TabHeader(stringResource(R.string.tab_stats))
            RangePicker(v.range, lastEnabled = ready && s.lastTrip != null, act.range)
            when (v.loading) {
                Loading.Quiet -> {}
                Loading.Skeleton -> Skeleton(240.dp, radius = 26.dp)
                Loading.Failed -> NoteCard(stringResource(R.string.hs_failed), stringResource(R.string.splash_retry), act.retry)
                Loading.Ready -> Hero(s, words)
            }
        }
        if (v.loading == Loading.Skeleton) {
            for (i in 0 until 2) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Skeleton(116.dp, Modifier.weight(1f))
                Skeleton(116.dp, Modifier.weight(1f))
            }
        }
        if (!ready || s.empty) return@Page
        if (s.sum.days > 0) Tiles(s, words)
        PersonalCard(s.records, words)
        Seasons(s.seasons, words)
        if (s.sum.days > 0) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(stringResource(R.string.st_by_grade))
            GradeSplit(
                s.sum, words, listOf(stringResource(R.string.grade_blue), stringResource(R.string.grade_red), stringResource(R.string.grade_black)),
                namesFirst = true, barHeight = 18.dp, pad = PaddingValues(16.dp),
            )
        }
    }
}

@Composable
private fun RangePicker(range: StatsRange, lastEnabled: Boolean, onPick: (StatsRange) -> Unit) {
    val says = stringResource(R.string.st_range_says)
    Card(Modifier.fillMaxWidth().height(54.dp).semantics { contentDescription = says }, radius = 27.dp) {
        Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((r, label) in listOf(StatsRange.ALL to R.string.st_all, StatsRange.SEASON to R.string.st_season, StatsRange.LAST_TRIP to R.string.st_last)) {
                val on = r == range
                val enabled = r != StatsRange.LAST_TRIP || lastEnabled
                Box(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(if (on) Ink.PrimarySoft else Color.Transparent)
                        .clickable(enabled = enabled && !on, role = Role.RadioButton) { onPick(r) }.semantics { selected = on }.alpha(if (enabled) 1f else .45f),
                    contentAlignment = Alignment.Center,
                ) { Txt(stringResource(label), 13.5f, color = if (on) Ink.PrimaryText else Ink.Dim, weight = if (on) 700 else 500, maxLines = 1) }
            }
        }
    }
}

/** The main card: the kilometres on skis of the chosen range, big. */
@Composable
private fun Hero(s: Stats, words: Words) {
    val last = s.lastTrip
    val caption = when {
        s.empty -> stringResource(R.string.st_cap_all)
        s.range == StatsRange.SEASON -> stringResource(R.string.st_cap_season, s.season.label)
        s.range == StatsRange.LAST_TRIP && last != null ->
            stringResource(R.string.st_cap_last, last.site.nameHe.ifEmpty { last.site.nameEn }, words.span(last.first, last.last, plain = true))
        else -> stringResource(R.string.st_cap_all)
    }
    val sub = when {
        s.empty -> stringResource(R.string.st_empty)
        s.range == StatsRange.SEASON && s.sum.days == 0 -> stringResource(R.string.st_no_season)
        s.range == StatsRange.LAST_TRIP -> words.two(words.skiDays(s.sum.days), words.runs(s.sum.runs))
        else -> words.two(words.skiDays(s.sum.days), words.trips(s.trips))
    }
    Card(Modifier.fillMaxWidth().heightIn(min = 240.dp), radius = 26.dp) {
        StatsArt(Modifier.fillMaxWidth().height(84.dp))
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Txt(caption, 14f, color = Ink.Dim, weight = 500, line = 20f, maxLines = 1)
            Row(Modifier.height(68.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val km = words.dist(s.sum.skiM)
                Txt(km.number, 68f, Modifier.alignByBaseline(), weight = 900, line = 68f, spacing = -1.5f, maxLines = 1)
                Txt(words.unit(km.unit), 24f, Modifier.alignByBaseline(), color = Ink.Primary, weight = 800, maxLines = 1)
            }
            Txt(sub, 14f, weight = 500, line = 21f, maxLines = 1)
            if (s.sum.unknownRuns > 0) UnknownRunsLine(s.sum.unknownRuns)
        }
    }
}

/** One of the number tiles: an icon in a round field, a number and its name. */
private class Tile(val icon: IconDef, val amber: Boolean, val value: String, val unit: String?, val name: String)

@Composable
private fun Tiles(s: Stats, words: Words) {
    val sum = s.sum
    // a figure in the chosen units: the number, and the unit it came out in beside it
    fun tile(icon: IconDef, amber: Boolean, v: Shown, name: String) = Tile(icon, amber, v.number, words.unit(v.unit), name)
    val first = listOf(
        tile(HistoryIcons.Descent, false, words.drop(sum.descentM), stringResource(R.string.tile_descent)),
        Tile(HistoryIcons.Turns, false, words.count(sum.runs.toLong()), null, stringResource(R.string.tile_runs)),
    )
    val rest = ArrayList<Tile>()
    rest.add(Tile(HistoryIcons.Gondola, true, words.count(sum.lifts.toLong()), null, stringResource(R.string.tile_lifts)))
    rest.add(tile(HistoryIcons.LiftLine, true, words.dist(sum.liftM), stringResource(R.string.tile_lift_km)))
    // no qualifying descent in the range: the tile is left out and the others close the row
    s.fastest?.let { rest.add(tile(HistoryIcons.Gauge, false, words.speed(it.leg.avgKmh ?: 0), stringResource(R.string.tile_fastest))) }
    sum.topAltM?.let { rest.add(tile(HistoryIcons.Peak, false, words.altitude(it), stringResource(R.string.tile_top))) }
    rest.add(Tile(Icons.Clock, false, words.hours(sum.netSkiMs), stringResource(R.string.unit_hours), stringResource(R.string.tile_net)))
    s.longest?.let { rest.add(tile(HistoryIcons.Way, false, words.dist1(it.leg.lengthM), stringResource(R.string.tile_longest))) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(
            stringResource(
                when (s.range) {
                    StatsRange.ALL -> R.string.st_tiles_all
                    StatsRange.SEASON -> R.string.st_tiles_season
                    StatsRange.LAST_TRIP -> R.string.st_tiles_last
                },
            ),
        )
        TileRow(first)
        val n = s.everests
        if (n >= 1) Row(
            Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(12.dp)).background(Ink.SurfaceHi).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            LineIcon(HistoryIcons.Summit, 20.dp, Ink.Amber)
            Txt(if (n == 1) stringResource(R.string.st_everest_one) else stringResource(R.string.st_everest_n, n), 13f, weight = 500, line = 18f, maxLines = 1)
        }
        for (pair in rest.chunked(2)) TileRow(pair)
    }
}

@Composable
private fun TileRow(pair: List<Tile>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (t in pair) Card(Modifier.weight(1f).height(116.dp), pad = PaddingValues(horizontal = 13.dp, vertical = 10.dp), gap = 8.dp) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(if (t.amber) Ink.AmberSoft else Ink.PrimarySoft), contentAlignment = Alignment.Center) {
                LineIcon(t.icon, 18.dp, if (t.amber) Ink.Amber else Ink.Primary)
            }
            Column {
                Box(Modifier.height(34.dp), contentAlignment = Alignment.BottomStart) { Amount(t.value, t.unit, 30f, 34f, unitSize = 13f, unitWeight = 700, gap = 5.dp) }
                Txt(t.name, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
            }
        }
        if (pair.size == 1) Box(Modifier.weight(1f))
    }
}

/** "שיאים אישיים": each with the site and the whole date it was set on. */
@Composable
private fun PersonalCard(r: PersonalRecords, words: Words) {
    val rows = ArrayList<@Composable () -> Unit>()
    fun where(day: SkiDay) = words.two(day.site.nameHe.ifEmpty { day.site.nameEn }, words.date(day.date))
    r.fastest?.let { rows.add { RecordRow(stringResource(R.string.rec_fastest), where(it.day), words.speed(it.leg.avgKmh ?: 0), words) } }
    r.mostKm?.let { rows.add { RecordRow(stringResource(if (words.sys == UnitSystem.Imperial) R.string.st_most_mi else R.string.st_most_km), where(it), words.dayDist(it.sum.skiM), words) } }
    r.mostDescent?.let { rows.add { RecordRow(stringResource(R.string.st_most_descent), where(it), words.drop(it.sum.descentM), words) } }
    r.longest?.let {
        rows.add {
            RecordRow(
                stringResource(R.string.tile_longest), where(it.day), words.dist1(it.leg.lengthM), words,
                tag = if (Records.partEstimated(it)) stringResource(R.string.tag_part_estimated) else null,
            )
        }
    }
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(R.string.st_records))
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 16.dp)) {
            for ((i, row) in rows.withIndex()) {
                if (i > 0) RowLine()
                row()
            }
        }
    }
}

@Composable
private fun RecordRow(title: String, where: String, value: Shown, words: Words, tag: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AmberTag(stringResource(R.string.st_record), height = 24.dp, pad = 9.dp, weight = 800)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Txt(title, 15f, weight = 700, line = 20f, maxLines = 1)
            Txt(where, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
            if (tag != null) Box(Modifier.padding(top = 3.dp)) { AmberTag(tag) }
        }
        Amount(value.number, words.unit(value.unit), 20f, 24f, unitWeight = 700)
    }
}

/** "לפי עונה": a bar for every season with a ski day, oldest first; the tallest is the season with the most kilometres. */
@Composable
private fun Seasons(all: List<SeasonBar>, words: Words) {
    if (all.isEmpty()) return
    val max = all.maxOf { it.skiM }.coerceAtLeast(1.0)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(R.string.st_by_season))
        Card(Modifier.fillMaxWidth().height(186.dp), pad = PaddingValues(15.dp)) {
            // as in the design the oldest season is first (on the right); more seasons than fit scroll sideways and open at the newest
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                val scroll = rememberScrollState(Int.MAX_VALUE)
                val wide = all.size > Rules.SEASONS_SHOWN
                Row(
                    Modifier.fillMaxWidth().fillMaxHeight().then(if (wide) Modifier.horizontalScroll(scroll) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom,
                ) {
                    for (b in all) Bar(b, (b.skiM / max).toFloat(), words, if (wide) Modifier.width(64.dp) else Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RowScope.Bar(b: SeasonBar, share: Float, words: Words, modifier: Modifier) {
    val site = b.site.nameHe.ifEmpty { b.site.nameEn }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Txt(words.amount(words.dist(b.skiM)), 15f, color = if (b.current) Ink.Primary else Ink.Text, weight = 800, line = 20f, maxLines = 1)
        }
        Box(
            Modifier.width(56.dp).height((BAR_MAX_DP * share).coerceAtLeast(4f).dp)
                .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomStart = 4.dp, bottomEnd = 4.dp))
                .background(if (b.current) Ink.Primary else Ink.Rest),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(b.season.label, 12.5f, weight = 700, line = 18f, maxLines = 1)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Txt(if (b.otherSites > 0) stringResource(R.string.st_site_more, site, b.otherSites) else site, 11.5f, color = Ink.Dim, line = 16f, maxLines = 1)
            }
        }
    }
}

/** The height of the tallest bar, dp: what the card leaves between the number above a bar and the names under it. */
private const val BAR_MAX_DP = 88f
