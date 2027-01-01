package app.skiin.history

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import app.skiin.core.trips.DayLeg
import app.skiin.core.trips.LegType
import app.skiin.core.trips.RestName
import app.skiin.core.trips.Timeline
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.Txt
import java.time.ZoneId

// The rows of the time line of a day: the hour, the rail with a dot on it, and what happened.

/** The mark of a row on the rail. */
sealed interface RailDot {
    /** A filled dot in a colour: a lift ride, a descent, a rest. */
    data class Fill(val color: Color) : RailDot
    /** A black run: dark with a light ring. */
    data object Black : RailDot
    /** A small hollow ring: folded rows, an unexplained gap. */
    data object Small : RailDot
    /** The hollow ring that ends a day. */
    data object End : RailDot
    /** The pulse-coloured ring of the moment the screen was opened. */
    data object Now : RailDot
}

/**
 * One row of the time line. The rail runs through the whole height of the row; the [first] row has none above
 * its dot and the [last] none below.
 */
@Composable
fun RailRow(time: String, dot: RailDot, first: Boolean = false, last: Boolean = false, dimTime: Boolean = false, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(42.dp).height(44.dp), contentAlignment = Alignment.CenterStart) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Txt(time, 13f, Modifier.fillMaxWidth(), color = if (dimTime) Ink.Dim else Ink.Text, weight = if (dimTime) 500 else 700, maxLines = 1, align = TextAlign.End)
            }
        }
        Box(
            Modifier.width(24.dp).fillMaxHeight().drawBehind {
                val x = size.width / 2
                val mid = 22.dp.toPx()
                drawLine(Ink.LineHi, Offset(x, if (first) mid else 0f), Offset(x, if (last) mid else size.height), strokeWidth = 2.dp.toPx())
            },
        ) { Mark(dot) }
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun BoxScope.Mark(dot: RailDot) {
    // every mark is centred 22 dp down the row, the middle of its first line
    @Composable
    fun at(size: Int, modifier: Modifier) = Box(Modifier.align(Alignment.TopCenter).padding(top = (22 - size / 2).dp).size(size.dp).then(modifier))
    when (dot) {
        is RailDot.Fill -> at(16, Modifier.clip(CircleShape).background(Ink.Bg).padding(3.dp).clip(CircleShape).background(dot.color))
        RailDot.Black -> at(20, Modifier.clip(CircleShape).background(Ink.Bg).padding(3.dp).clip(CircleShape).background(Ink.PisteBlackCore).border(1.dp, Ink.Text, CircleShape))
        RailDot.Small -> at(10, Modifier.clip(CircleShape).background(Ink.Bg).border(2.dp, Ink.Dim, CircleShape))
        RailDot.End -> at(14, Modifier.clip(CircleShape).background(Ink.Bg).border(2.dp, Ink.Text, CircleShape))
        RailDot.Now -> at(14, Modifier.clip(CircleShape).background(Ink.Bg).border(2.dp, Ink.Primary, CircleShape))
    }
}

private fun gradeColor(g: Grade?): Color? = when (g) {
    Grade.BLUE -> Ink.PisteBlue
    Grade.RED -> Ink.PisteRed
    Grade.BLACK -> Ink.PisteBlackCore
    else -> null
}

/** The row of one lift ride, descent, rest or unexplained gap. [record] marks "הירידה המהירה בחופשה". */
@Composable
fun LegRow(leg: DayLeg, zone: ZoneId, first: Boolean, record: Boolean, words: Words) {
    val time = words.clock(leg.startMs, zone)
    when (leg.type) {
        LegType.LIFT -> RailRow(time, RailDot.Fill(Ink.Lift), first = first) {
            // a lift with no name is called "רכבל" itself, so the remark beside it does not say the word again
            val sub = when {
                leg.name == null -> stringResource(if (leg.down) R.string.tl_down_u else R.string.tl_up_u, words.amount(words.drop(leg.verticalM)))
                else -> stringResource(if (leg.down) R.string.tl_lift_down_u else R.string.tl_lift_up_u, words.amount(words.drop(leg.verticalM)))
            }
            Line(leg.name ?: stringResource(R.string.tl_lift), sub, latin = leg.name != null, tag = estimatedTag(leg.estimated))
        }
        LegType.DESCENT -> {
            val color = gradeColor(leg.grade)
            val dot = if (leg.routeUnknown || color == null) RailDot.Fill(Ink.Dim) else if (leg.grade == Grade.BLACK) RailDot.Black else RailDot.Fill(color)
            RailRow(time, dot, first = first) { RunCard(leg, color, record, words) }
        }
        LegType.REST -> RailRow(time, RailDot.Fill(Ink.Dim), first = first) {
            val minutes = words.minutes(leg.durationMs)
            val title = when (Timeline.restName(leg, zone)) {
                RestName.LUNCH -> stringResource(R.string.tl_lunch, minutes)
                RestName.COFFEE -> stringResource(R.string.tl_coffee, minutes)
                RestName.BREAK -> stringResource(R.string.tl_break, minutes)
            }
            Line(title, leg.name?.let { stringResource(R.string.tl_rest_at, it) } ?: stringResource(R.string.tl_rest), latin = false, tag = null)
        }
        LegType.NO_POSITION -> RailRow(time, RailDot.Small, first = first, dimTime = true) {
            Box(Modifier.height(48.dp).padding(bottom = 4.dp), contentAlignment = Alignment.CenterStart) {
                Txt(stringResource(if (leg.hasPoints) R.string.tl_no_position else R.string.tl_no_recording, words.minutes(leg.durationMs)), 14f, color = Ink.Dim, maxLines = 1)
            }
        }
    }
}

@Composable
private fun estimatedTag(e: Estimated): String? = when (e) {
    Estimated.ALL -> stringResource(R.string.tag_estimated)
    Estimated.PART -> stringResource(R.string.tag_part_estimated)
    Estimated.NONE -> null
}

/** A plain row: a bold name and a grey remark beside it. A lift's name is Latin, as it is written on the map. */
@Composable
private fun Line(title: String, sub: String, latin: Boolean, tag: String?) {
    // a long name wraps to a second line instead of being cut to its first letter by the remark beside it
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (latin) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Txt(title, 15f, Modifier.weight(1f, fill = false), weight = 700, maxLines = 2, line = 20f) }
        else Txt(title, 15f, Modifier.weight(1f, fill = false), weight = 700, maxLines = 2, line = 20f)
        Txt(sub, 12.5f, color = Ink.Dim, maxLines = 1)
        if (tag != null) GreyTag(tag)
    }
}

/** A quiet label for what was worked out and not measured. */
@Composable
private fun GreyTag(text: String) {
    Box(Modifier.height(20.dp).clip(RoundedCornerShape(10.dp)).background(Ink.Chip).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Txt(text, 11.5f, color = Ink.PrimaryText, weight = 500, maxLines = 1)
    }
}

/**
 * The card of a descent: the number and the colour of the run most of it was on, where it ended, its length, its
 * drop and, when it has one, its average speed. A descent whose way is not known shows its drop and how long it
 * took, and nothing else.
 */
@Composable
private fun RunCard(leg: DayLeg, color: Color?, record: Boolean, words: Words) {
    val unknown = leg.routeUnknown
    val grade = when (leg.grade) {
        Grade.BLUE -> stringResource(R.string.tl_run_blue)
        Grade.RED -> stringResource(R.string.tl_run_red)
        Grade.BLACK -> stringResource(R.string.tl_run_black)
        else -> stringResource(R.string.tl_run_plain)
    }
    val title = when {
        unknown -> stringResource(R.string.tl_run_unknown)
        leg.refId == null && leg.sign == null && leg.grade == null -> stringResource(R.string.tl_run_off)
        leg.name != null -> stringResource(R.string.tl_run_to, grade, leg.name!!)
        else -> grade
    }
    val parts = ArrayList<String>()
    if (!unknown && leg.lengthM > 0) parts.add(words.amount(words.dist1(leg.lengthM)))
    parts.add(stringResource(R.string.tl_down_u, words.amount(words.drop(leg.verticalM))))
    if (unknown) parts.add(stringResource(R.string.tl_minutes, words.minutes(leg.durationMs)))
    else leg.avgKmh?.let { parts.add(stringResource(R.string.tl_avg_u, words.amount(words.speed(it)))) }
    val tag = when {
        unknown -> null
        leg.estimated != Estimated.NONE -> estimatedTag(leg.estimated)
        leg.unknownVerticalM > 0 -> stringResource(R.string.tag_part_unknown)
        else -> null
    }
    Card(Modifier.padding(bottom = 8.dp).fillMaxWidth().heightIn(min = 66.dp)) {
        Column(Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
            Row(Modifier.heightIn(min = 26.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!unknown && leg.sign != null) Sign(leg.sign!!, color)
                Txt(title, 15f, Modifier.weight(1f), weight = 700, maxLines = 1)
            }
            Txt(parts.reduce { a, b -> words.two(a, b) }, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
            // the spec's words, "הירידה המהירה בחופשה", are too long to stand beside the name of the run, or beside another tag
            if (record || tag != null) Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (record) AmberTag(stringResource(R.string.tag_fastest))
                if (tag != null) GreyTag(tag)
            }
        }
    }
}

/** The number of a run on a field of its colour, as on the sign beside the run. */
@Composable
private fun Sign(text: String, color: Color?) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier.widthIn(min = 26.dp).height(22.dp).clip(shape).background(color ?: Ink.Chip)
            .then(if (color == Ink.PisteBlackCore) Modifier.border(1.dp, Ink.Text, shape) else Modifier).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Txt(text, 12.5f, color = Ink.SnowLight, weight = 800, maxLines = 1) }
    }
}
