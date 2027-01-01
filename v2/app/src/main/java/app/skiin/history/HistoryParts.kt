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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.trips.StripKind
import app.skiin.core.trips.StripSeg
import app.skiin.core.trips.Sum
import app.skiin.core.units.Shown
import app.skiin.ui.Card
import app.skiin.ui.Dot
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Txt

// The parts that the four screens of "הגלישות שלי" share.

/** The wide blue button that plays a holiday or a day on the map: a dark disc with the play mark, then the words. */
@Composable
fun PlayButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 56.dp, disc: Dp = 40.dp, textSize: Float = 16f, weight: Int = 800) {
    Row(
        modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(20.dp)).background(Ink.Primary)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(disc).clip(CircleShape).background(Ink.OnPrimary), contentAlignment = Alignment.Center) {
            LineIcon(HistoryIcons.Play, disc / 2, Ink.Primary)
        }
        Txt(text, textSize, Modifier.weight(1f), color = Ink.OnPrimary, weight = weight, maxLines = 1)
    }
}

/** The name of a part of a screen. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Txt(text, 17f, modifier.semantics { heading() }, weight = 800, line = 22f)
}

/** A number with its unit beside it, on one base line. */
@Composable
fun Amount(value: String, unit: String?, size: Float, line: Float, unitSize: Float = 12.5f, unitColor: Color = Ink.Dim, unitWeight: Int = 400, gap: Dp = 4.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
        Txt(value, size, Modifier.alignByBaseline(), weight = 900, line = line, maxLines = 1)
        Txt(unit ?: "", unitSize, Modifier.alignByBaseline(), color = unitColor, weight = unitWeight, maxLines = 1)
    }
}

private fun stripColor(kind: StripKind): Color = when (kind) {
    StripKind.RUN -> Ink.Primary
    StripKind.LIFT -> Ink.Amber
    StripKind.REST -> Ink.Rest
    StripKind.GAP -> Color.Transparent
}

/** Paints a field as an estimated stretch: the colour thinned, with slanted bars of the full colour over it. */
fun Modifier.striped(color: Color): Modifier = drawBehind {
    drawRect(color, alpha = .3f)
    val step = 5.dp.toPx()
    clipRect {
        var x = -size.height
        while (x < size.width) {
            drawLine(color, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = step * .45f)
            x += step
        }
    }
}

/**
 * The strip of a day: descents, lift rides and rests, each as wide as it lasted. An estimated stretch is striped
 * in its colour and a gap is an empty space. Time runs left to right in every language.
 */
@Composable
fun DayStrip(segs: List<StripSeg>, says: String, height: Dp, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height / 2)).semantics { contentDescription = says },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (s in segs) {
                if (!(s.weight > 0f)) continue
                val c = stripColor(s.kind)
                when {
                    s.kind == StripKind.GAP -> Spacer(Modifier.weight(s.weight))
                    s.striped -> Box(Modifier.weight(s.weight).fillMaxHeight().striped(c))
                    else -> Box(Modifier.weight(s.weight).fillMaxHeight().background(c))
                }
            }
        }
    }
}

/** The legend of the strip. [estimated] adds the striped sample, only where a day has an estimated stretch. */
@Composable
fun StripLegend(dot: Dp, gap: Dp, between: Dp, size: Float, estimated: Boolean = false, restRing: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(between), verticalAlignment = Alignment.CenterVertically) {
        LegendItem(stringResource(R.string.legend_run), size, gap) { Dot(Ink.Primary, dot) }
        LegendItem(stringResource(R.string.legend_lift), size, gap) { Dot(Ink.Amber, dot) }
        LegendItem(stringResource(R.string.legend_rest), size, gap) {
            Dot(Ink.Rest, dot, if (restRing) Modifier.border(1.dp, Ink.Dim, CircleShape) else Modifier)
        }
        if (estimated) LegendItem(stringResource(R.string.legend_estimated), size, gap) {
            Box(Modifier.size(dot * 1.6f, dot).clip(RoundedCornerShape(dot / 2)).striped(Ink.Primary))
        }
    }
}

@Composable
private fun LegendItem(text: String, size: Float, gap: Dp, mark: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        mark()
        Txt(text, size, color = Ink.Dim, maxLines = 1)
    }
}

/** A dot in the colour of a grade; the black one is dark with a light ring, as on the map. */
@Composable
fun GradeDot(color: Color, size: Dp, modifier: Modifier = Modifier) {
    val black = color == Ink.PisteBlackCore
    Dot(color, size, modifier.then(if (black) Modifier.border(1.dp, Ink.Text, CircleShape) else Modifier))
}

/**
 * "על אילו מסלולים" / "לפי צבע מסלול": the kilometres on skis by the colour of the run, as a bar and three
 * numbers. A colour with no kilometres is written 0 and has no piece of the bar.
 */
@Composable
fun GradeSplit(sum: Sum, words: Words, names: List<String>, namesFirst: Boolean, barHeight: Dp, pad: PaddingValues) {
    val parts = listOf(Triple(sum.blueM, Ink.PisteBlue, names[0]), Triple(sum.redM, Ink.PisteRed, names[1]), Triple(sum.blackM, Ink.PisteBlackCore, names[2]))
    val says = stringResource(R.string.grades_says_u, words.amount(words.dist(sum.blueM)), words.amount(words.dist(sum.redM)), words.amount(words.dist(sum.blackM)))
    Card(Modifier.fillMaxWidth(), pad = pad, gap = 14.dp) {
        // a colour whose kilometres are written 0 has no piece of the bar
        val shown = parts.filter { words.dist(it.first).number != "0" }
        if (shown.isNotEmpty()) Row(Modifier.fillMaxWidth().height(barHeight).semantics { contentDescription = says }, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for ((i, p) in shown.withIndex()) {
                val shape: Shape = if (namesFirst) RoundedCornerShape(5.dp) else RoundedCornerShape(
                    topStart = if (i == 0) 8.dp else 3.dp, bottomStart = if (i == 0) 8.dp else 3.dp,
                    topEnd = if (i == shown.lastIndex) 8.dp else 3.dp, bottomEnd = if (i == shown.lastIndex) 8.dp else 3.dp,
                )
                Box(
                    Modifier.weight(p.first.toFloat()).fillMaxHeight().clip(shape).background(p.second)
                        .then(if (p.second == Ink.PisteBlackCore) Modifier.border(1.dp, Ink.Text, shape) else Modifier),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in parts) GradeFigure(words.dist(p.first), words, p.third, p.second, namesFirst)
        }
    }
}

@Composable
private fun RowScope.GradeFigure(km: Shown, words: Words, name: String, color: Color, nameFirst: Boolean) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val label: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                GradeDot(color, 10.dp)
                Txt(name, if (nameFirst) 13f else 12.5f, color = Ink.Dim, line = if (nameFirst) 20f else 18f, maxLines = 1)
            }
        }
        if (nameFirst) label()
        if (nameFirst) Amount(km.number, words.unit(km.unit), 20f, 24f, unitWeight = 700) else Amount(km.number, words.unit(km.unit), 22f, 26f)
        if (!nameFirst) label()
    }
}

/** A grey field in the place of something that is still being read from the phone. */
@Composable
fun Skeleton(height: Dp, modifier: Modifier = Modifier, radius: Dp = 18.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(radius)).background(Ink.Surface))
}

/** A line of text that stands for a whole screen's content: a failure with its way out. */
@Composable
fun NoteCard(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 10.dp) {
        Txt(text, 14.5f, color = Ink.Dim, line = 21f)
        if (action != null) Txt(
            action, 14f, Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onAction).padding(vertical = 6.dp),
            color = Ink.Primary, weight = 700,
        )
    }
}

/** A small amber label: "היום הגדול", "שיא", "בתהליך". */
@Composable
fun AmberTag(text: String, height: Dp = 20.dp, pad: Dp = 8.dp, weight: Int = 700) {
    Box(Modifier.height(height).clip(RoundedCornerShape(height / 2)).background(Ink.AmberSoft).padding(horizontal = pad), contentAlignment = Alignment.Center) {
        Txt(text, 11.5f, color = Ink.Amber, weight = weight, maxLines = 1)
    }
}
