package app.skiin.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.trips.Records
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Timeline
import app.skiin.core.trips.Trip
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitSystem
import app.skiin.settings.rememberUnits
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.RowLine
import app.skiin.ui.Txt

/** Everything the page of a holiday shows. [trip] is null when it is not among the stored days (it was deleted). */
class TripView(
    val loading: Loading,
    val trip: Trip?,
    /** "הדרך לשם ובחזרה": the flights and the city nights of the holiday; empty when the recordings hold none. */
    val travel: List<TravelLine> = emptyList(),
    /** One of its days is being recorded right now: the menu explains instead of asking. */
    val deleteBlocked: Boolean = false,
)

/** What the page of a holiday can ask the shell for. */
class TripActions(
    val back: () -> Unit = {},
    val play: () -> Unit = {},
    val day: (SkiDay) -> Unit = {},
    val retry: () -> Unit = {},
    /** "מחק את החופשה", after the question was confirmed. */
    val delete: (Trip) -> Unit = {},
)

/**
 * "עמוד חופשה" (spec 06): one holiday whole, with its numbers, its records, every day and the runs by colour.
 * The only speed on it is the average of a whole continuous descent ("הירידה המהירה"); the design's
 * "המהירות המרבית" and "הכי מהר" are replaced by it, and there is no share button in the first version.
 */
@Composable
fun TripScreen(v: TripView, act: TripActions) {
    val words = rememberWords()
    val t = v.trip
    // the menu of the page (spec 06: "תפריט בראש העמוד ... מציע מחיקה של החופשה"): only over a holiday that is shown
    val canDelete = t != null && v.loading == Loading.Ready
    var ask by rememberSaveable { mutableStateOf(false) }
    Page(gap = 24.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            MenuBar(
                if (t != null) words.tripName(t) else stringResource(R.string.hs_title), onBack = act.back,
                item = if (canDelete) stringResource(R.string.hdel_trip) else null, onItem = { ask = true },
            )
            when {
                v.loading == Loading.Quiet -> {}
                v.loading == Loading.Skeleton -> Skeleton(250.dp, radius = 26.dp)
                v.loading == Loading.Failed -> NoteCard(stringResource(R.string.hs_failed), stringResource(R.string.splash_retry), act.retry)
                t == null -> NoteCard(stringResource(R.string.hs_missing), stringResource(R.string.hs_missing_back), act.back)
                else -> Hero(t, words, act)
            }
        }
        if (v.loading == Loading.Skeleton) {
            for (i in 0 until 3) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Skeleton(80.dp, Modifier.weight(1f))
                Skeleton(80.dp, Modifier.weight(1f))
            }
            Skeleton(190.dp)
        }
        if (v.loading != Loading.Ready || t == null) return@Page
        Tiles(t, words)
        RecordsCard(t, words)
        DaysList(t, words, act)
        TravelCard(v.travel)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle(stringResource(R.string.trip_grades))
            GradeSplit(
                t.sum, words, listOf(stringResource(R.string.grades_blue), stringResource(R.string.grades_red), stringResource(R.string.grades_black)),
                namesFirst = false, barHeight = 16.dp, pad = PaddingValues(horizontal = 14.dp, vertical = 16.dp),
            )
        }
    }
    if (ask && t != null && canDelete) {
        DeleteAsk(
            stringResource(R.string.hdel_trip_title),
            stringResource(R.string.hdel_trip_text, words.skiDays(t.days.size), words.span(t.first, t.last)),
            stringResource(R.string.hdel_trip), v.deleteBlocked,
            onConfirm = {
                ask = false
                act.delete(t)
            },
            onClose = { ask = false },
        )
    }
}

@Composable
private fun Hero(t: Trip, words: Words, act: TripActions) {
    Card(Modifier.fillMaxWidth(), radius = 26.dp) {
        HolidayArt(Modifier.fillMaxWidth().height(132.dp))
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val site = t.site.nameHe.ifEmpty { t.site.nameEn }
                val place = if (t.site.country.isEmpty()) site else stringResource(R.string.trip_site_country, site, t.site.country)
                Txt(stringResource(R.string.trip_where, words.span(t.first, t.last), place), 12.5f, color = Ink.Amber, weight = 500, line = 19f, maxLines = 1)
                Txt(words.daysOnMountain(t.sum.days), 26f, weight = 900, line = 32f, maxLines = 1)
            }
            PlayButton(stringResource(R.string.trip_play), act.play, height = 60.dp, disc = 44.dp, textSize = 20f, weight = 900)
        }
    }
}

/** One of the number tiles. */
private class Tile(val value: String, val unit: String?, val name: String)

@Composable
private fun Tiles(t: Trip, words: Words) {
    val s = t.sum
    val tiles = ArrayList<Tile>()
    // a figure in the chosen units: the number, and the unit it came out in beside it
    fun tile(v: Shown, name: String) = Tile(v.number, words.unit(v.unit), name)
    tiles.add(tile(words.dist(s.skiM), stringResource(R.string.tile_ski)))
    tiles.add(tile(words.drop(s.descentM), stringResource(R.string.tile_descent)))
    tiles.add(Tile(words.count(s.runs.toLong()), null, stringResource(R.string.tile_runs)))
    tiles.add(Tile(words.count(s.lifts.toLong()), null, stringResource(R.string.tile_lifts)))
    // no qualifying descent: the tile is left out and the others close the row
    t.records.fastest?.let { tiles.add(tile(words.speed(it.leg.avgKmh ?: 0), stringResource(R.string.tile_fastest))) }
    s.topAltM?.let { tiles.add(tile(words.altitude(it), stringResource(R.string.tile_top))) }
    tiles.add(Tile(words.hours(s.netSkiMs), stringResource(R.string.unit_hours), stringResource(R.string.tile_net)))
    tiles.add(tile(words.dist(s.liftM), stringResource(R.string.tile_lift_km)))

    var explain by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (pair in tiles.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (tile in pair) Card(Modifier.weight(1f).height(80.dp)) {
                Column(Modifier.fillMaxHeight().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                    Amount(tile.value, tile.unit, 28f, 32f, unitSize = 14f, unitColor = Ink.Text, unitWeight = 700, gap = 5.dp)
                    Txt(tile.name, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
                }
            }
            if (pair.size == 1) Box(Modifier.weight(1f))
        }
        if (s.estimatedM >= Rules.ESTIMATED_SHOWN_FROM_M) EstimatedLine(words.amount(words.estimated(s.estimatedM))) { explain = true }
        if (s.unknownRuns > 0) UnknownRunsLine(s.unknownRuns)
    }
    if (explain) EstimatedDialog { explain = false }
}

/** "מתוכם X ק״מ משוערים לפי המפה": a tap explains what an estimated stretch is. [km] is the amount with its unit. */
@Composable
fun EstimatedLine(km: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 28.dp).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Icons.Info, 16.dp, Ink.Dim)
        Txt(stringResource(R.string.est_line_u, km), 12.5f, color = Ink.Dim, line = 18f)
    }
}

/** Why "על המגלשיים" is small when the phone lost its position on many descents. */
@Composable
fun UnknownRunsLine(count: Int) {
    Row(Modifier.heightIn(min = 28.dp).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        LineIcon(Icons.Info, 16.dp, Ink.Dim)
        // the line names the unit of the figure it explains
        val text = if (rememberUnits() == UnitSystem.Imperial) R.plurals.unknown_runs_line_mi else R.plurals.unknown_runs_line
        Txt(pluralStringResource(text, count, count), 12.5f, color = Ink.Dim, line = 18f)
    }
}

@Composable
fun EstimatedDialog(onClose: () -> Unit) {
    AskDialog(stringResource(R.string.est_title), stringResource(R.string.close), onClose, dismiss = null, onDismiss = onClose) {
        DialogText(stringResource(R.string.est_text))
    }
}

@Composable
private fun RecordsCard(t: Trip, words: Words) {
    val r = t.records
    val rows = ArrayList<@Composable () -> Unit>()
    r.fastest?.let { f ->
        rows.add {
            RecordRow(
                HistoryIcons.Bolt, stringResource(R.string.rec_fastest), where(words.dayName(t.dayNumber(f.day.date)), f.leg.sign),
                words.speed(f.leg.avgKmh ?: 0), words, note = stringResource(R.string.rec_fastest_note),
            )
        }
    }
    r.longest?.let { l ->
        rows.add {
            RecordRow(
                HistoryIcons.LongRun, stringResource(R.string.rec_longest), where(words.dayName(t.dayNumber(l.day.date)), l.leg.sign),
                words.dist1(l.leg.lengthM), words, tag = if (Records.partEstimated(l)) stringResource(R.string.tag_part_estimated) else null,
            )
        }
    }
    r.bigDay?.let { d ->
        rows.add {
            RecordRow(
                HistoryIcons.Trophy, stringResource(R.string.rec_big_day), words.two(words.dayName(t.dayNumber(d.date)), words.runs(d.sum.runs)),
                words.dayDist(d.sum.skiM), words,
            )
        }
    }
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(stringResource(R.string.trip_records))
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 14.dp)) {
            for ((i, row) in rows.withIndex()) {
                if (i > 0) RowLine()
                row()
            }
        }
    }
}

@Composable
private fun where(day: String, sign: String?): String =
    if (sign == null) day else stringResource(R.string.hs_two, day, stringResource(R.string.rec_run, sign))

@Composable
private fun RecordRow(icon: IconDef, title: String, sub: String, value: Shown, words: Words, note: String? = null, tag: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Ink.AmberSoft), contentAlignment = Alignment.Center) { LineIcon(icon, 22.dp, Ink.Amber) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Txt(title, 15f, weight = 700, line = 21f, maxLines = 1)
            Txt(sub, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
            if (note != null) Txt(note, 11.5f, color = Ink.Dim, line = 16f)
            if (tag != null) Box(Modifier.padding(top = 3.dp)) { AmberTag(tag) }
        }
        Amount(value.number, words.unit(value.unit), 22f, 26f)
    }
}

/**
 * "הדרך לשם ובחזרה": how the skier got to the holiday and home, as far as the recordings tell. With nothing to
 * tell there is no title and no box: most people record only near ski sites.
 */
@Composable
private fun TravelCard(lines: List<TravelLine>) {
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(stringResource(R.string.trip_travel))
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 14.dp)) {
            for ((i, l) in lines.withIndex()) {
                if (i > 0) RowLine()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(Ink.AmberSoft), contentAlignment = Alignment.Center) {
                        LineIcon(if (l.kind == TravelKind.FLIGHT) HistoryIcons.Plane else Icons.Bed, 22.dp, Ink.Amber)
                    }
                    Txt(l.text, 15f, Modifier.weight(1f), weight = 700, line = 21f)
                }
            }
        }
    }
}

@Composable
private fun DaysList(t: Trip, words: Words, act: TripActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().height(22.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(stringResource(R.string.trip_days))
            StripLegend(dot = 8.dp, gap = 5.dp, between = 10.dp, size = 12f)
        }
        val big = t.records.bigDay
        for ((i, d) in t.days.withIndex()) {
            val name = words.dayName(i + 1)
            Card(Modifier.fillMaxWidth().height(92.dp), onClick = { act.day(d) }) {
                Column(Modifier.fillMaxHeight().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Txt(name, 16f, weight = 700, line = 22f, maxLines = 1)
                                if (big != null && big.date == d.date) AmberTag(stringResource(R.string.rec_big_day))
                            }
                            Txt(
                                stringResource(
                                    R.string.trip_day_sub_u, words.weekday(d.date), stringResource(R.string.hs_date_short, d.date.dayOfMonth, words.month(d.date)),
                                    words.runs(d.sum.runs), words.amount(words.dayDist(d.sum.skiM)),
                                ),
                                12.5f, color = Ink.Dim, line = 18f, maxLines = 1,
                            )
                        }
                        LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
                    }
                    DayStrip(Timeline(d).strip(), stringResource(R.string.strip_says, name), 10.dp)
                }
            }
        }
    }
}
