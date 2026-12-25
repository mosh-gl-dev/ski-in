package app.skiin.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** The one text style builder: Heebo, a size and a weight from the design, an optional line height in sp. */
fun inkStyle(
    size: Float, weight: Int = 400, color: Color = Ink.Text, line: Float = 0f, spacing: Float = 0f,
    align: TextAlign = TextAlign.Start, underline: Boolean = false,
) = TextStyle(
    fontFamily = Heebo, fontWeight = FontWeight(weight), fontSize = size.sp, color = color,
    lineHeight = if (line > 0f) line.sp else TextUnit.Unspecified,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    letterSpacing = spacing.sp, textAlign = align,
    textDecoration = if (underline) TextDecoration.Underline else null,
)

/** Heebo's own line height as a share of the font size (its ascent plus descent over its em). A fact of the font file. */
private const val HEEBO_LINE = 1.46875f

/**
 * Compose never makes the first and the last line of a text shorter than the font's own height, so a line height
 * below it (the big titles and figures of the design) would leave the block too tall. This takes the surplus off,
 * half above and half below, so that a block of n lines is n line heights tall, as on the design canvas.
 */
private fun Modifier.tightLines(size: Float, line: Float): Modifier =
    if (line <= 0f || line >= size * HEEBO_LINE) this
    else layout { measurable, constraints ->
        val text = measurable.measure(constraints)
        val cut = (size * HEEBO_LINE - line).sp.roundToPx()
        layout(text.width, (text.height - cut).coerceAtLeast(0)) { text.place(0, -cut / 2) }
    }

/** Every text on a designed screen goes through here, so no screen picks a font by itself. */
@Composable
fun Txt(
    text: String, size: Float, modifier: Modifier = Modifier, color: Color = Ink.Text, weight: Int = 400,
    line: Float = 0f, maxLines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, spacing: Float = 0f,
    underline: Boolean = false,
) {
    BasicText(
        text, modifier.tightLines(size, line), inkStyle(size, weight, color, line, spacing, align, underline),
        maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}

/** The same for a text with differently styled parts. */
@Composable
fun Txt(
    text: AnnotatedString, size: Float, modifier: Modifier = Modifier, color: Color = Ink.Text, weight: Int = 400,
    line: Float = 0f, maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(text, modifier.tightLines(size, line), inkStyle(size, weight, color, line), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}
