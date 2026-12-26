package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.Leg
import app.skiin.core.nav.LegWindow
import app.skiin.core.sitedoc.Grade
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Txt

/** The word for a grade: "כחול", "אדום", "שחור". */
@Composable
fun gradeWord(grade: Grade?): String = stringResource(gradeWordRes(grade))

/** The room between two cells of the leg strip, and the width of its narrow "+N" cell. The profile under it uses the same. */
internal val STRIP_GAP = 3.dp
internal val STRIP_MORE = 26.dp
/** The strip and the profile are laid out for at least this many legs. */
internal const val STRIP_MIN_CELLS = 4

/**
 * The sign of a leg, the same shape on every screen: a run is a disc in the colour of its grade with a light
 * edge and its number, a lift an amber rounded square with its code. A leg that is [done] is grey. [label] is
 * what is written on it, when not the leg's own sign.
 */
@Composable
fun LegSign(leg: Leg, size: Dp, modifier: Modifier = Modifier, done: Boolean = false, edge: Dp = 2.dp, label: String = leg.sign) {
    val letters = label.length
    val text = size.value * (if (letters > 2) .31f else .41f)
    if (leg.isLift) {
        Box(
            modifier.size(size).clip(RoundedCornerShape(size * .26f)).background(if (done) Ink.Chip else Ink.Lift),
            contentAlignment = Alignment.Center,
        ) { Txt(label, text, color = if (done) Ink.Dim else Ink.OnWarn, weight = 900, maxLines = 1) }
    } else {
        val black = leg.grade == Grade.BLACK
        Box(
            modifier.size(size).clip(CircleShape).background(if (done) Ink.Chip else NavDraw.colour(leg.grade))
                .border(edge, if (done) Ink.Dim else if (black) Ink.PisteBlack else Ink.SnowLight, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Txt(label, text, color = if (done) Ink.Dim else Ink.SnowLight, weight = 900, maxLines = 1) }
    }
}

/**
 * The legs of a route in the order they are travelled, the first on the right: under each sign an arrow (down
 * for a run, up over the sign for a lift), the leg's minutes, and its grade in a word, "רכבל", or the queue
 * that is counted. At most six legs are shown ([window]); the others are summed in a narrow "+N" cell.
 * Fewer than [STRIP_MIN_CELLS] legs do not grow to fill the row.
 * With [current] set it is the strip of guidance: every cell carries its number, the legs before the current
 * one are grey with a tick, and the current one is framed.
 */
@Composable
fun LegStrip(legs: List<Leg>, window: LegWindow, modifier: Modifier = Modifier, current: Int? = null) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(STRIP_GAP)) {
        if (window.hiddenBefore > 0) MoreCell(window.hiddenBefore, current != null)
        for (i in window.first until window.first + window.count) {
            val leg = legs[i]
            if (current == null) PlanCell(i + 1, leg, Modifier.weight(1f)) else GoCell(i + 1, leg, i < current, i == current, Modifier.weight(1f))
        }
        // a short way keeps the cells of a longer one: the room of the missing legs stays empty at the end
        repeat(STRIP_MIN_CELLS - window.count) { Spacer(Modifier.weight(1f)) }
        if (window.hiddenAfter > 0) MoreCell(window.hiddenAfter, current != null)
    }
}

/** "+N": so many legs are not shown on this side. */
@Composable
private fun MoreCell(n: Int, tall: Boolean) {
    val said = stringResource(R.string.nav_more_legs_said, n)
    Box(
        Modifier.width(STRIP_MORE).height(if (tall) 146.dp else 90.dp).clip(RoundedCornerShape(10.dp)).background(Ink.Chip)
            .semantics { contentDescription = said },
        contentAlignment = Alignment.Center,
    ) { Txt(stringResource(R.string.nav_more_legs, n), 12.5f, color = Ink.Text, weight = 800, maxLines = 1) }
}

@Composable
private fun legSaid(number: Int, leg: Leg): String = stringResource(
    R.string.nav_leg_said, number, if (leg.isLift) stringResource(R.string.nav_lift) else gradeWord(leg.grade), leg.sign,
    stringResource(R.string.nav_minutes, leg.minutes),
)

/** The sign with its arrow: over the sign for a lift, under it for a run; a tick in its place when the leg is done. */
@Composable
private fun SignAndArrow(leg: Leg, sign: Dp, height: Dp, done: Boolean) {
    Column(
        Modifier.height(height), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        val arrow: @Composable () -> Unit = {
            if (done) LineIcon(Icons.Check, 18.dp, Ink.Dim)
            else LineIcon(if (leg.isLift && !leg.down) Icons.Up else Icons.Down, 18.dp, if (leg.isLift) Ink.Lift else Ink.Text)
        }
        if (leg.isLift && !done) arrow()
        LegSign(leg, sign, done = done)
        if (!leg.isLift || done) arrow()
    }
}

/** The second line under a leg: the queue of a busy lift, "רכבל", or the grade in a word. Never a colour alone. */
@Composable
private fun LegWord(leg: Leg, done: Boolean) {
    when {
        leg.isLift && leg.busy && !done -> Txt(stringResource(R.string.nav_queue, leg.waitMinutes), 12.5f, color = Ink.Amber, weight = 700, maxLines = 1)
        leg.isLift -> Txt(stringResource(R.string.nav_lift), 12.5f, color = Ink.Dim, weight = 700, maxLines = 1)
        else -> Txt(gradeWord(leg.grade), 12.5f, color = if (leg.grade == Grade.RED && !done) Ink.Bad else if (done) Ink.Dim else Ink.PrimaryText, weight = 700, maxLines = 1)
    }
}

@Composable
private fun PlanCell(number: Int, leg: Leg, modifier: Modifier) {
    val said = legSaid(number, leg)
    Column(modifier.height(90.dp).semantics(mergeDescendants = true) { contentDescription = said }, horizontalAlignment = Alignment.CenterHorizontally) {
        SignAndArrow(leg, 38.dp, 58.dp, false)
        Txt(stringResource(R.string.nav_minutes, leg.minutes), 13.5f, weight = 800, line = 16f, maxLines = 1, align = TextAlign.Center)
        LegWord(leg, false)
    }
}

@Composable
private fun GoCell(number: Int, leg: Leg, done: Boolean, now: Boolean, modifier: Modifier) {
    val said = legSaid(number, leg)
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.height(146.dp).clip(shape).background(if (now) Ink.SurfaceHi else Color.Transparent)
            .border(2.dp, if (now) Ink.Primary else Color.Transparent, shape).padding(top = 6.dp, bottom = 5.dp)
            .semantics(mergeDescendants = true) { contentDescription = said },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box {
            OrderBadge(number, if (done) Ink.Dim else Ink.Text)
            // a busy lift ahead: a warning triangle beside its number
            if (leg.busy && !done) LineIcon(Icons.Warning, 14.dp, Ink.Warn, Modifier.align(Alignment.CenterEnd).offset(x = 17.dp))
        }
        SignAndArrow(leg, 40.dp, 62.dp, done)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(stringResource(R.string.nav_minutes, leg.minutes), 14f, color = if (done) Ink.Dim else Ink.Text, weight = 800, line = 18f, maxLines = 1)
            LegWord(leg, done)
        }
    }
}

/** The small dark circle with a leg's number: the same number on the route map and in the strip. */
@Composable
fun OrderBadge(number: Int, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.size(24.dp).clip(CircleShape).background(Ink.Bg).border(1.5.dp, color, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Txt(number.toString(), if (number > 9) 11.5f else 14f, color = color, weight = 900, maxLines = 1) }
}
