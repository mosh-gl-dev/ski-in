package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.Leg
import app.skiin.core.sitedoc.Grade
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Txt

/** The word for a grade: "כחול", "אדום", "שחור". */
@Composable
fun gradeWord(grade: Grade?): String = stringResource(
    when (grade) {
        Grade.BLUE -> R.string.grade_blue
        Grade.RED -> R.string.grade_red
        Grade.BLACK -> R.string.grade_black
        Grade.LINK -> R.string.grade_link
        Grade.OTHER, null -> R.string.grade_other
    },
)

/**
 * The legs of a route in the order they are travelled, as on the design of "תכנון מסלול": a run is a disc in the
 * colour of its grade with an arrow down under it, a lift an amber square with an arrow up over it; under each
 * its minutes, and its grade, "רכבל" or the queue that is counted. Every leg is there: a route longer than the
 * width of the card is scrolled sideways.
 */
@Composable
fun LegStrip(legs: List<Leg>, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for ((i, leg) in legs.withIndex()) LegCell(i + 1, leg)
    }
}

@Composable
private fun LegCell(number: Int, leg: Leg) {
    val word = if (leg.isLift) stringResource(R.string.nav_lift) else gradeWord(leg.grade)
    val minutes = stringResource(R.string.nav_minutes, leg.minutes)
    val said = stringResource(R.string.nav_leg_said, number, word, leg.sign, minutes)
    Column(
        Modifier.width(54.dp).semantics(mergeDescendants = true) { contentDescription = said },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(58.dp), contentAlignment = if (leg.isLift) Alignment.BottomCenter else Alignment.TopCenter) {
            if (leg.isLift) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LineIcon(if (leg.down) Icons.Down else Icons.Up, 16.dp, Ink.Lift)
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Ink.Lift),
                        contentAlignment = Alignment.Center,
                    ) { Txt(leg.sign, if (leg.sign.length > 2) 12f else 14.5f, color = Ink.OnWarn, weight = 900, maxLines = 1) }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val black = leg.grade == Grade.BLACK
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).background(NavDraw.colour(leg.grade))
                            .border(2.dp, if (black) Ink.PisteBlack else Ink.SnowLight, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Txt(leg.sign, if (leg.sign.length > 2) 12f else 15.5f, color = Ink.SnowLight, weight = 900, maxLines = 1) }
                    LineIcon(Icons.Down, 16.dp, Ink.Text)
                }
            }
        }
        Txt(minutes, 13f, Modifier.padding(top = 3.dp), weight = 700, maxLines = 1, align = TextAlign.Center)
        when {
            leg.isLift && leg.busy -> Txt(stringResource(R.string.nav_queue, leg.waitMinutes), 12f, color = Ink.Amber, weight = 700, maxLines = 1)
            leg.isLift -> Txt(word, 12f, color = Ink.Dim, maxLines = 1)
            else -> Txt(word, 12f, color = if (leg.grade == Grade.RED) Ink.Bad else Ink.Dim, maxLines = 1)
        }
    }
}
