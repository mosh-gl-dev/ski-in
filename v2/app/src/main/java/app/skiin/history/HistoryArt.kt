package app.skiin.history

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import app.skiin.ui.Ink
import kotlin.math.max

// The mountain pictures of "הגלישות שלי", redrawn from the SVG sources of the design canvas. They are the app's
// own fixed drawings: never a photograph and never a picture of the site's map.

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private fun DrawScope.sky(x: Float, y: Float, w: Float, h: Float) = drawRect(
    Brush.linearGradient(0f to Ink.SkyTop, .55f to Ink.SkyMid, 1f to Ink.SkyLow, start = Offset(x, y), end = Offset(x + w, y + h)),
    topLeft = Offset(x, y), size = Size(w, h),
)

private fun DrawScope.stars(vararg xyr: Float) {
    var i = 0
    while (i + 2 < xyr.size) {
        drawCircle(Ink.Star, xyr[i + 2], Offset(xyr[i], xyr[i + 1]), .55f)
        i += 3
    }
}

private fun DrawScope.piste(p: Path, blue: Boolean, width: Float) =
    drawPath(p, if (blue) Ink.PisteBlue else Ink.PisteRed, style = Stroke(width, cap = StrokeCap.Round))

private object Big {
    val ridge = path("M-10,148 L48,92 L78,112 L118,70 L168,118 L205,96 L262,148 Z")
    val snow = path("M-6,148 L92,30 L122,60 L150,40 L236,148 Z")
    val shadeA = path("M92,30 L122,60 L112,96 L134,148 L60,148 L84,86 Z")
    val shadeB = path("M150,40 L236,148 L176,148 L160,100 Z")
    val red = path("M95,40 C82,62 60,74 52,98 C46,116 30,126 22,146")
    val blueA = path("M150,48 C150,70 176,82 170,104 C166,122 184,132 190,148")
    val blueB = path("M52,98 C76,104 98,110 118,146")
    val lift = path("M138,146 L98,36")
}

private fun DrawScope.bigMountain(valleyStation: Boolean) {
    drawPath(Big.ridge, Ink.Ridge)
    drawPath(Big.snow, Brush.linearGradient(listOf(Ink.SnowLight, Ink.SnowShade), Offset(60f, 30f), Offset(150f, 148f)))
    drawPath(Big.shadeA, Ink.RockShade, alpha = .24f)
    drawPath(Big.shadeB, Ink.RockShade, alpha = .2f)
    piste(Big.red, false, 4.5f)
    piste(Big.blueA, true, 4.5f)
    piste(Big.blueB, true, 4.5f)
    drawPath(Big.lift, Ink.Lift, style = Stroke(2f, cap = StrokeCap.Round))
    drawCircle(Ink.Lift, 3f, Offset(96f, 34f))
    if (valleyStation) drawCircle(Ink.Lift, 3f, Offset(138f, 146f))
}

/** The mountain at the top of the last holiday's card and of the holiday page. In the mirrored layout it stands on the left, as designed. */
@Composable
fun HolidayArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        val s = max(size.width / 360f, size.height / 148f)
        withTransform({
            translate((size.width - 360f * s) / 2f, (size.height - 148f * s) / 2f)
            scale(s, s, pivot = Offset.Zero)
        }) {
            sky(0f, 0f, 360f, 148f)
            bigMountain(true)
            stars(250f, 14f, 1.1f, 214f, 22f, .9f, 334f, 18f, 1.2f, 300f, 10f, .8f, 282f, 40f, .9f, 318f, 52f, .8f)
        }
    }
}

/** The lower strip of the same mountain at the top of the statistics card: the picture is cut from its top. */
@Composable
fun StatsArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        val s = max(size.width / 360f, size.height / 104f)
        withTransform({
            translate((size.width - 360f * s) / 2f, 0f)
            scale(s, s, pivot = Offset.Zero)
        }) {
            sky(0f, 0f, 360f, 104f)
            withTransform({ translate(0f, -22f) }) {
                bigMountain(false)
                stars(250f, 36f, 1.1f, 214f, 44f, .9f, 334f, 40f, 1.2f, 300f, 32f, .8f, 282f, 62f, .9f)
            }
        }
    }
}

private class Small(
    val x: Float, snow: String, shade: String, val first: String, val firstBlue: Boolean, val second: String,
    val g: FloatArray, val stars: FloatArray,
) {
    val snow = path(snow)
    val shade = path(shade)
    val a = path(first)
    val b = path(second)
}

private val smalls = listOf(
    Small(
        34f, "M-6,148 L92,44 L122,70 L150,54 L236,148 Z", "M92,44 L122,70 L112,100 L134,148 L60,148 L84,92 Z",
        "M95,54 C84,72 66,82 58,102 C52,118 48,132 44,146", false, "M148,62 C146,82 128,92 132,112 C134,126 126,136 122,148",
        floatArrayOf(60f, 30f, 150f, 148f), floatArrayOf(140f, 34f, 1.3f, 52f, 40f, 1.1f, 116f, 32f, 1f),
    ),
    Small(
        80f, "M60,148 L104,84 L122,100 L150,48 L172,78 L186,66 L226,148 Z", "M150,48 L172,78 L164,110 L182,148 L128,148 L142,96 Z",
        "M150,58 C140,80 122,92 116,112 C112,126 104,136 98,148", true, "M184,76 C182,96 166,108 168,126 C169,136 164,142 160,148",
        floatArrayOf(90f, 40f, 190f, 148f), floatArrayOf(96f, 38f, 1.3f, 188f, 36f, 1.1f, 120f, 52f, 1f),
    ),
)

/** The small square mountain of a holiday's row. The design has two; [variant] picks one, so neighbouring rows differ. */
@Composable
fun HolidayThumb(variant: Int, modifier: Modifier = Modifier) {
    val m = smalls[((variant % smalls.size) + smalls.size) % smalls.size]
    Canvas(modifier.clipToBounds()) {
        val s = size.width / 124f
        withTransform({
            scale(s, s, pivot = Offset.Zero)
            translate(-m.x, -24f)
        }) {
            sky(m.x, 24f, 124f, 124f)
            drawPath(m.snow, Brush.linearGradient(listOf(Ink.SnowLight, Ink.SnowShade), Offset(m.g[0], m.g[1]), Offset(m.g[2], m.g[3])))
            drawPath(m.shade, Ink.RockShade, alpha = .24f)
            piste(m.a, m.firstBlue, 5f)
            piste(m.b, !m.firstBlue, 5f)
            stars(*m.stars)
        }
    }
}
