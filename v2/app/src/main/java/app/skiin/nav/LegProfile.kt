package app.skiin.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.Leg
import app.skiin.core.nav.LegWindow
import app.skiin.core.sitedoc.Grade
import app.skiin.ui.Ink

/**
 * The height profile of the legs the strip shows, a column exactly under each cell: a run goes down in the
 * colour of its grade with a light edge, a lift goes up as a straight amber line, and between two legs stands
 * a point. With [current] set the legs before it are grey and the skier's marker stands on the current one,
 * [fraction] of the way along. Only the shape is drawn: the height grid knows differences, not metres above
 * the sea. Without heights nothing is drawn.
 */
@Composable
fun LegProfile(legs: List<Leg>, window: LegWindow, height: Dp, modifier: Modifier = Modifier, current: Int? = null, fraction: Float = 0f) {
    val shown = legs.subList(window.first, window.first + window.count)
    if (shown.isEmpty() || shown.any { it.startH.isNaN() || it.endH.isNaN() }) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val said = stringResource(R.string.nav_profile_said)
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = said }) {
        val gap = STRIP_GAP.toPx()
        val more = STRIP_MORE.toPx()
        val before = if (window.hiddenBefore > 0) more + gap else 0f
        val after = if (window.hiddenAfter > 0) more + gap else 0f
        val cells = maxOf(shown.size, STRIP_MIN_CELLS)
        val cell = (size.width - before - after - gap * (cells - 1)) / cells
        val lo = shown.minOf { minOf(it.startH, it.endH) }
        val hi = shown.maxOf { maxOf(it.startH, it.endH) }
        val pad = 9.dp.toPx()
        fun y(h: Float) = if (hi - lo < 1f) size.height / 2 else pad + (hi - h) / (hi - lo) * (size.height - 2 * pad)
        /** The x of the start of column [i]; the first leg starts at the right edge in Hebrew. */
        fun x(i: Int, t: Float): Float {
            // the two ends keep the room of their dots inside the card
            val from = (before + i * (cell + gap) + cell * t).coerceIn(pad, size.width - pad)
            return if (rtl) size.width - from else from
        }

        // the ground under the line
        val fill = Path().apply {
            moveTo(x(0, 0f), size.height)
            for ((i, leg) in shown.withIndex()) {
                lineTo(x(i, 0f), y(leg.startH)); lineTo(x(i, 1f), y(leg.endH))
            }
            lineTo(x(shown.size - 1, 1f), size.height)
            close()
        }
        drawPath(fill, Ink.SurfaceHi)

        for ((i, leg) in shown.withIndex()) {
            val a = Offset(x(i, 0f), y(leg.startH))
            val b = Offset(x(i, 1f), y(leg.endH))
            val done = current != null && window.first + i < current
            when {
                done -> drawLine(Ink.Dim, a, b, 4.dp.toPx(), StrokeCap.Round)
                leg.isLift -> drawLine(Ink.Lift, a, b, 4.dp.toPx(), StrokeCap.Round)
                else -> {
                    drawLine(if (leg.grade == Grade.BLACK) Ink.PisteBlack else Ink.SnowLight, a, b, 6.5.dp.toPx(), StrokeCap.Round)
                    drawLine(NavDraw.colour(leg.grade), a, b, 3.5.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        // a point between every two legs, the start and the destination
        for (i in 1 until shown.size) joint(Offset(x(i, 0f), y(shown[i].startH)))
        if (current == null) me(Offset(x(0, 0f), y(shown[0].startH)))
        else if (current >= window.first && current < window.first + shown.size) {
            val leg = shown[current - window.first]
            me(Offset(x(current - window.first, fraction), y(leg.startH + (leg.endH - leg.startH) * fraction)))
        }
        val end = Offset(x(shown.size - 1, 1f), y(shown.last().endH))
        if (window.hiddenAfter == 0) {
            drawCircle(Ink.Bg, 7.dp.toPx(), end)
            drawCircle(Ink.Amber, 5.5.dp.toPx(), end)
        } else joint(end)
    }
}

private fun DrawScope.joint(at: Offset) {
    drawCircle(Ink.Bg, 5.dp.toPx(), at)
    drawCircle(Ink.SnowLight, 3.5.dp.toPx(), at)
}

private fun DrawScope.me(at: Offset) {
    drawCircle(Ink.Primary.copy(alpha = .35f), 10.dp.toPx(), at)
    drawCircle(Ink.SnowLight, 6.5.dp.toPx(), at)
    drawCircle(Ink.Primary, 5.dp.toPx(), at)
}
