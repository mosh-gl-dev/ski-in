package app.skiin.history

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.TimeRow
import app.skiin.core.trips.Timeline
import app.skiin.core.trips.Trip
import app.skiin.ui.Card
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.Txt
import java.time.LocalDate

/** Whether the day on the screen is over. */
enum class DayPhase {
    /** A day that ended: the line closes with "סוף יום הגלישה". */
    Closed,
    /** Today, and the recording is running: the line ends at "עכשיו". */
    Live,
    /** Today, and the recording was stopped: the line says when. */
    Stopped,
}

/** Everything the time line of a day shows. [day] is null when it is not among the stored days. */
class DayLineView(
    val loading: Loading,
    /** The holiday the day belongs to: its name ("היום השני"), its neighbours and its record. */
    val trip: Trip?,
    val day: SkiDay?,
    val phase: DayPhase = DayPhase.Closed,
    val today: LocalDate = LocalDate.MIN,
    /** The day is being recorded right now: the menu explains instead of asking (the file is still written). */
    val deleteBlocked: Boolean = false,
)

/** What the time line of a day can ask the shell for. */
class DayLineActions(
    val back: () -> Unit = {},
    val play: () -> Unit = {},
    /** Shows another day of the same holiday in this screen. */
    val show: (SkiDay) -> Unit = {},
    val retry: () -> Unit = {},
    /** "מחק את היום", after the question was confirmed. */
    val delete: (SkiDay) -> Unit = {},
)

/**
 * "ציר זמן של יום" (spec 06): one ski day by the clock of the site, every lift ride, descent and rest. A descent
 * shows an average speed only, and only when a wholly measured continuous stretch of it qualifies; the design's
 * "עד 61 קמ״ש" is gone.
 */
@Composable
fun DayLineScreen(v: DayLineView, act: DayLineActions) {
    val words = rememberWords()
    val day = v.day
    val trip = v.trip
    val number = if (day != null && trip != null) trip.dayNumber(day.date) else 0
    // the menu of the page (spec 06: "תפריט בראש המסך ... מציע מחיקה של היום"): only over a day that is shown
    val canDelete = day != null && v.loading == Loading.Ready
    var ask by rememberSaveable { mutableStateOf(false) }
    Page(gap = 20.dp) {
        val title = if (day == null) stringResource(R.string.today_timeline)
        // a day that is in no holiday (no descent yet) has no number: its date alone names it
        else if (number < 1) words.dateShort(day.date, v.today)
        else stringResource(R.string.tl_title, words.dayName(number), words.dateShort(day.date, v.today))
        MenuBar(title, onBack = act.back, item = if (canDelete) stringResource(R.string.hdel_day) else null, onItem = { ask = true })
        when {
            v.loading == Loading.Quiet -> return@Page
            v.loading == Loading.Skeleton -> {
                Skeleton(150.dp)
                Skeleton(56.dp, radius = 20.dp)
                Skeleton(400.dp)
                return@Page
            }
            v.loading == Loading.Failed -> {
                NoteCard(stringResource(R.string.hs_failed), stringResource(R.string.splash_retry), act.retry)
                return@Page
            }
            day == null -> {
                NoteCard(stringResource(R.string.hs_day_missing), stringResource(R.string.back), act.back)
                return@Page
            }
        }
        day!!
        val line = remember(day) { Timeline(day) }
        Numbers(day, line, v.phase, words)
        PlayButton(stringResource(R.string.tl_play), act.play, textSize = 17f)
        Rows(day, line, trip, v.phase, words)
        if (trip != null && trip.days.size > 1) {
            val before = trip.days.getOrNull(number - 2)
            val after = trip.days.getOrNull(number)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (before != null) Neighbour(words.dayName(number - 1), HistoryIcons.ChevronBack, true) { act.show(before) } else Box(Modifier.weight(1f))
                if (after != null) Neighbour(words.dayName(number + 1), Icons.Chevron, false) { act.show(after) } else Box(Modifier.weight(1f))
            }
        }
    }
    if (ask && day != null && canDelete) {
        DeleteAsk(
            stringResource(R.string.hdel_day_title, words.dateShort(day.date, v.today)), stringResource(R.string.hdel_day_text),
            stringResource(R.string.hdel_day), v.deleteBlocked,
            onConfirm = {
                ask = false
                act.delete(day)
            },
            onClose = { ask = false },
        )
    }
}

@Composable
private fun RowScope.Neighbour(name: String, icon: IconDef, iconFirst: Boolean, onClick: () -> Unit) {
    Card(Modifier.weight(1f).height(48.dp), line = Ink.LineHi, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (iconFirst) LineIcon(icon, 18.dp, Ink.Text)
            Txt(name, 14f, weight = 700, maxLines = 1)
            if (!iconFirst) LineIcon(icon, 18.dp, Ink.Text)
        }
    }
}

/** The four numbers of the day, its strip with four hours under it, and the legend. */
@Composable
private fun Numbers(day: SkiDay, line: Timeline, phase: DayPhase, words: Words) {
    var explain by rememberSaveable { mutableStateOf(false) }
    val zone = words.zone(day)
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), gap = 14.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Number(words.count(day.sum.runs.toLong()), stringResource(R.string.today_runs))
            val km = words.dayDist(day.sum.skiM)
            val drop = words.drop(day.sum.descentM)
            Number(km.number, words.unit(km.unit))
            Number(drop.number, stringResource(R.string.today_drop_u, words.unit(drop.unit)))
            Number(words.count(day.sum.lifts.toLong()), stringResource(R.string.day_lifts))
        }
        if (day.sum.estimatedM >= Rules.ESTIMATED_SHOWN_FROM_M) EstimatedLine(words.amount(words.dayDist(day.sum.estimatedM))) { explain = true }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DayStrip(line.strip(), stringResource(R.string.today_line_says), 14.dp)
            if (line.legs.isNotEmpty()) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val hours = line.hours()
                    for ((i, h) in hours.withIndex()) {
                        val text = if (i == hours.lastIndex && phase == DayPhase.Live) stringResource(R.string.tl_now) else words.clock(h, zone)
                        Txt(text, 11.5f, color = Ink.Dim, line = 16f, maxLines = 1)
                    }
                }
            }
        }
        StripLegend(dot = 10.dp, gap = 6.dp, between = 16.dp, size = 12.5f, estimated = line.hasEstimated, restRing = true)
    }
    if (explain) EstimatedDialog { explain = false }
}

@Composable
private fun RowScope.Number(value: String, name: String) {
    Column(Modifier.weight(1f)) {
        Txt(value, 24f, weight = 900, line = 28f, maxLines = 1)
        Txt(name, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
    }
}

/** The rows of the day in order, the folded ones behind "הצג" until they are opened; they then stay open. */
@Composable
private fun Rows(day: SkiDay, line: Timeline, trip: Trip?, phase: DayPhase, words: Words) {
    val zone = words.zone(day)
    val record = trip?.records?.fastest?.takeIf { it.day.date == day.date }?.leg
    val rows = remember(line, record) { line.rows(record) }
    val opened = remember(day.date) { mutableStateListOf<Long>() }
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().height(22.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            SectionTitle(stringResource(R.string.tl_heading), Modifier.alignByBaseline())
            if (line.legs.isNotEmpty()) {
                Txt(stringResource(R.string.tl_on_mountain, words.duration(line.clockDurationMs)), 12.5f, Modifier.alignByBaseline(), color = Ink.Dim, maxLines = 1)
            }
        }
        if (line.legs.isEmpty()) {
            NoteCard(stringResource(R.string.tl_nothing))
            return@Column
        }
        Column {
            var first = true
            for (row in rows) {
                when {
                    row is TimeRow.Of -> LegRow(row.leg, zone, first, record != null && row.leg.startMs == record.startMs, words)
                    row is TimeRow.Folded && row.startMs in opened -> for (l in row.rows) LegRow(l, zone, false, false, words)
                    row is TimeRow.Folded -> FoldedRow(row, zone, words) { opened.add(row.startMs) }
                }
                first = false
            }
            when (phase) {
                DayPhase.Closed -> EndRow(words.clock(line.endMs, zone), stringResource(R.string.tl_end))
                DayPhase.Live -> EndRow(stringResource(R.string.tl_now), "", now = true)
                DayPhase.Stopped -> {
                    val at = maxOf(day.lastPointMs, line.endMs)
                    EndRow(words.clock(at, zone), stringResource(R.string.tl_stopped, words.clock(at, zone)))
                }
            }
        }
    }
}

/** "עוד 6 ירידות ו-6 עליות": the pill that opens the hidden rows in its place. */
@Composable
private fun FoldedRow(row: TimeRow.Folded, zone: java.time.ZoneId, words: Words, onShow: () -> Unit) {
    val what = when {
        row.runs > 0 && row.lifts > 0 -> stringResource(R.string.tl_and, words.runs(row.runs), words.rides(row.lifts))
        row.runs > 0 -> words.runs(row.runs)
        else -> words.rides(row.lifts)
    }
    RailRow(words.clock(row.startMs, zone), RailDot.Small, dimTime = true) {
        Row(
            Modifier.padding(bottom = 8.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(Ink.Bg)
                .border(1.dp, Ink.LineHi, RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = onShow).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(stringResource(R.string.tl_more, what), 13.5f, Modifier.weight(1f), weight = 500, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.tl_show), 13.5f, color = Ink.Primary, weight = 700)
                LineIcon(HistoryIcons.ChevronDown, 16.dp, Ink.Primary)
            }
        }
    }
}

@Composable
private fun EndRow(time: String, text: String, now: Boolean = false) {
    RailRow(time, if (now) RailDot.Now else RailDot.End, last = true) {
        Box(Modifier.height(44.dp), contentAlignment = Alignment.CenterStart) {
            Txt(text, 14f, color = Ink.Dim, maxLines = 1)
        }
    }
}
