package app.skiin.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.day.DayTotals
import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.ui.Card
import app.skiin.ui.Figure
import app.skiin.ui.Icons
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A recorded day that was read: its numbers and its lines. */
class DayRead(val totals: DayTotals, val rows: List<DayRow>, val points: Int, val usable: Int, val readMs: Long)

/** Everything the day screen shows. */
class DayView(
    /** The recorded days on the phone, newest first, by file name. */
    val files: List<String>,
    /** The one that is open, or null while the list is shown. */
    val file: String?,
    val reading: Boolean,
    val day: DayRead?,
    /** Why the open file could not be read. */
    val error: String?,
)

/**
 * A development screen: the recorded days of this app, and for the one that is opened what the day reader
 * (core/day) makes of it: the day's numbers, then every lift ride and every counted descent in order. It shows
 * the reader's output as it is, so that a recorded day can be checked against what was really skied.
 */
@Composable
fun DayScreen(v: DayView, onBack: () -> Unit, onOpen: (String) -> Unit) {
    Page(gap = 16.dp) {
        TopBar(v.file?.removeSuffix(".csv") ?: stringResource(R.string.dev_day), onBack)
        when {
            v.file == null && v.files.isEmpty() -> Note(stringResource(R.string.day_no_files))
            v.file == null -> RowGroup(stringResource(R.string.day_files)) {
                for ((i, f) in v.files.withIndex()) {
                    if (i > 0) RowLine()
                    LinkRow(f.removeSuffix(".csv"), { onOpen(f) })
                }
            }
            v.reading -> Note(stringResource(R.string.day_reading))
            v.error != null -> Note(stringResource(R.string.day_error, v.error))
            v.day != null -> Day(v.day)
        }
    }
}

@Composable
private fun Note(text: String) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp)) { Txt(text, 14.5f, color = Ink.Dim, line = 21f) }
}

@Composable
private fun Day(d: DayRead) {
    val t = d.totals
    // in the chosen units ("יחידות", spec 11); metric writes what DayText does: one decimal, the drop rounded
    val units = rememberUnitText()
    val km = Units.km(t.skiM.toDouble(), units.sys, 1)
    val drop = Units.height(t.descentM.toDouble(), units.sys, Rules.DROP_ROUND_M)
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 12.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Figure(t.runs.toString(), stringResource(R.string.today_runs), Modifier.weight(1f))
            Figure(t.lifts.toString(), stringResource(R.string.day_lifts), Modifier.weight(1f))
            Figure(km.number, stringResource(R.string.today_km_u, units.word(km.unit)), Modifier.weight(1f))
            Figure(drop.number, stringResource(R.string.today_drop_u, units.word(drop.unit)), Modifier.weight(1f))
        }
        Txt(
            stringResource(R.string.day_times_u, minutes(t.netSkiMs), minutes(t.restMs), units.text(Units.km(t.skiEstimatedM.toDouble(), units.sys, 1))),
            13f, color = Ink.Dim, line = 19f,
        )
        Txt(stringResource(R.string.day_points, d.points, d.usable, d.readMs), 13f, color = Ink.Dim, line = 19f)
    }
    if (d.rows.isEmpty()) {
        Note(stringResource(R.string.day_nothing))
        return
    }
    RowGroup(stringResource(R.string.day_rows)) {
        for ((i, r) in d.rows.withIndex()) {
            if (i > 0) RowLine()
            Line(r)
        }
    }
}

@Composable
private fun Line(r: DayRow) {
    val title = when {
        r.lift && r.signs.isEmpty() && r.name == null -> stringResource(R.string.day_lift_unnamed)
        r.lift -> stringResource(R.string.day_lift, listOfNotNull(r.signs.firstOrNull(), r.name).joinToString(" · "))
        r.routeUnknown || r.signs.isEmpty() -> stringResource(R.string.day_run_unknown)
        else -> stringResource(R.string.day_run, r.signs.joinToString(", "))
    }
    val time = stringResource(R.string.day_span, clock(r.startMs), clock(r.endMs))
    val units = rememberUnitText()
    val vertical = stringResource(
        if (r.lift && !r.down) R.string.day_up_u else R.string.day_down_u,
        units.text(Units.height(r.verticalM.toDouble(), units.sys, Rules.DROP_ROUND_M)),
    )
    val parts = ArrayList<String>()
    parts.add(time)
    if (!r.routeUnknown && r.lengthM > 0) parts.add(units.text(Units.km(r.lengthM.toDouble(), units.sys, 1)))
    parts.add(vertical)
    when (r.estimated) {
        Estimated.ALL -> parts.add(stringResource(R.string.day_estimated))
        Estimated.PART -> parts.add(stringResource(R.string.day_part_estimated))
        Estimated.NONE -> {}
    }
    InfoRow(
        title, sub = parts.joinToString(" · "), bold = true,
        lead = {
            if (r.lift) Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(Ink.Lift), contentAlignment = Alignment.Center) {
                LineIcon(if (r.down) Icons.Down else Icons.Up, 18.dp, Ink.OnWarn)
            } else Box(
                Modifier.size(34.dp).clip(CircleShape).background(
                    when (r.grade) {
                        Grade.BLUE -> Ink.PisteBlue
                        Grade.RED -> Ink.PisteRed
                        Grade.BLACK -> Ink.PisteBlackCore
                        else -> Ink.Chip
                    },
                ).then(if (r.grade == Grade.BLACK) Modifier.border(2.dp, Ink.PisteBlack, CircleShape) else Modifier),
                contentAlignment = Alignment.Center,
            ) { LineIcon(Icons.Down, 18.dp, Ink.SnowLight) }
        },
    )
}

private fun minutes(ms: Long): Int = (ms / 60_000L).toInt()

private fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
