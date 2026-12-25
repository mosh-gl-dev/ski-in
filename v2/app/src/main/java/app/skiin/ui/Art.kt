package app.skiin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import kotlin.math.max

// The illustrations of the design canvas, redrawn from its SVG sources. Vector only: nothing here is a picture file.

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private fun DrawScope.line(p: Path, color: Color, width: Float) =
    drawPath(p, color, style = Stroke(width, cap = StrokeCap.Round))

/** Draws in the coordinates of an SVG view box, filling the canvas and cropping the overflow (xMidYMid slice). */
private inline fun DrawScope.viewBox(w: Float, h: Float, block: DrawScope.() -> Unit) {
    val s = max(size.width / w, size.height / h)
    withTransform({
        translate((size.width - w * s) / 2f, (size.height - h * s) / 2f)
        scale(s, s, pivot = Offset.Zero)
    }, block)
}

private fun DrawScope.sky(w: Float, h: Float) = drawRect(
    Brush.linearGradient(
        0f to Ink.SkyTop, .55f to Ink.SkyMid, 1f to Ink.SkyLow,
        start = Offset.Zero, end = Offset(w, h),
    ),
    size = Size(w, h),
)

private fun DrawScope.stars(alpha: Float, vararg xyr: Float) {
    var i = 0
    while (i + 2 < xyr.size) {
        drawCircle(Ink.Star, xyr[i + 2], Offset(xyr[i], xyr[i + 1]), alpha)
        i += 3
    }
}

private object Mountain {
    val ridge = path("M-10,148 L48,92 L78,112 L118,70 L168,118 L205,96 L262,148 Z")
    val snow = path("M-6,148 L92,30 L122,60 L150,40 L236,148 Z")
    val shadeA = path("M92,30 L122,60 L112,96 L134,148 L60,148 L84,86 Z")
    val shadeB = path("M150,40 L236,148 L176,148 L160,100 Z")
    val red = path("M95,40 C82,62 60,74 52,98 C46,116 30,126 22,146")
    val blueA = path("M150,48 C150,70 176,82 170,104 C166,122 184,132 190,148")
    val blueB = path("M52,98 C76,104 98,110 118,146")
    val lift = path("M138,146 L98,36")
}

private fun DrawScope.mountain() {
    drawPath(Mountain.ridge, Ink.Ridge)
    drawPath(Mountain.snow, Brush.linearGradient(listOf(Ink.SnowLight, Ink.SnowShade), Offset(60f, 30f), Offset(150f, 148f)))
    drawPath(Mountain.shadeA, Ink.RockShade, alpha = .24f)
    drawPath(Mountain.shadeB, Ink.RockShade, alpha = .2f)
    line(Mountain.red, Ink.PisteRed, 4.5f)
    line(Mountain.blueA, Ink.PisteBlue, 4.5f)
    line(Mountain.blueB, Ink.PisteBlue, 4.5f)
    line(Mountain.lift, Ink.Lift, 2f)
    drawCircle(Ink.Lift, 3f, Offset(96f, 34f))
    drawCircle(Ink.Lift, 3f, Offset(138f, 146f))
}

private fun DrawScope.dot(c: Offset, r: Float, fill: Color, ring: Float) {
    drawCircle(fill, r, c)
    drawCircle(Ink.Star, r, c, style = Stroke(ring))
}

private fun DrawScope.me() {
    drawCircle(Ink.Primary, 9f, Offset(170f, 104f), alpha = .3f)
    dot(Offset(170f, 104f), 4.5f, Ink.Primary, 1.5f)
}

/** The strip of mountain at the top of the resort card of the home screen: pistes, a lift and me on a blue run. */
@Composable
fun ResortArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        viewBox(360f, 148f) {
            sky(360f, 148f)
            drawOval(
                Brush.radialGradient(listOf(Ink.Glow.copy(alpha = .4f), Ink.Glow.copy(alpha = 0f)), Offset(118f, 80f), 150f),
                topLeft = Offset(-30f, -36f), size = Size(300f, 220f),
            )
            mountain()
            stars(.55f, 250f, 14f, 1.1f, 214f, 22f, .9f, 334f, 18f, 1.2f, 300f, 10f, .8f, 282f, 40f, .9f)
            me()
        }
    }
}

/** The big picture of the welcome screen: the mountain, the group on it and me. */
@Composable
fun WelcomeArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        viewBox(360f, 292f) {
            sky(360f, 292f)
            stars(
                .6f, 252f, 26f, 1.4f, 214f, 48f, 1.1f, 332f, 38f, 1.5f, 298f, 20f, 1f, 284f, 72f, 1.1f, 40f, 30f, 1.2f,
                78f, 56f, 1f, 176f, 24f, 1.1f, 24f, 84f, 1f, 338f, 96f, 1f, 120f, 92f, 1.1f, 246f, 112f, 1f,
                52f, 128f, 1f, 306f, 140f, 1.2f,
            )
            withTransform({
                translate(-4f, 85f)
                scale(1.4f, 1.4f, pivot = Offset.Zero)
            }) {
                mountain()
                dot(Offset(52f, 98f), 3.6f, Ink.FriendViolet, 1.3f)
                dot(Offset(84f, 107f), 3.6f, Ink.FriendGreen, 1.3f)
                me()
            }
        }
    }
}

private object Mark {
    val peak = path("M5.5,22 L12.5,9.5 L15.6,14.6 L18,11.4 L24.5,22 Z")
    val run = path("M12.6,12.2 C11.4,15 14.6,16.6 13.2,19 C12.7,20 12.9,21 13.6,22")
}

private fun DrawScope.mark() {
    drawCircle(Ink.PrimarySoft, 15f, Offset(15f, 15f))
    drawPath(Mark.peak, Ink.Text)
    line(Mark.run, Ink.Primary, 1.8f)
}

/** The small round mark beside the name of the app. */
@Composable
fun LogoMark(size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { viewBox(30f, 30f) { mark() } }
}

private object Icon108 {
    val far = path("M4,78 L30,52 L37,59 L42,54 L62,78 Z M64,78 L84,59 L106,78 Z")
    val snow = path("M0,78 L22,78 L49,35 L58,47 L66,39 L88,78 L108,78 L108,108 L0,108 Z")
    val shade = path("M49,35 L58,47 L55,60 L62,78 L40,78 L46,56 Z")
    val red = path("M47.2,44 C44.5,50 40,53 38.5,60 C37.2,66 34.2,70 33.5,75.8")
    val blue = path("M66,45 C66,52.5 72.5,56 71.5,63.5 C70.7,69 74.8,71.5 76,75.8")
    val lift = path("M59.5,77 L50.2,38.8")
}

/**
 * The app icon as it stands on the splash screen. [cabin] is where the cabin is on the lift line:
 * -1 at the valley station, 0 in the middle (where it rests when motion is reduced), 1 at the top.
 */
@Composable
fun SplashMark(cabin: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        val whole = Path().apply { addOval(Rect(Offset.Zero, size)) }
        clipPath(whole) {
            val s = size.width / 72f
            withTransform({
                scale(s, s, pivot = Offset.Zero)
                translate(-18f, -18f)
            }) {
                drawRect(
                    Brush.verticalGradient(0f to Ink.IconSkyTop, .6f to Ink.IconSkyMid, 1f to Ink.IconSkyLow, startY = 18f, endY = 80f),
                    size = Size(108f, 108f),
                )
                stars(.6f, 72f, 28f, .8f, 82f, 38f, .7f, 30f, 30f, .7f, 62f, 25f, .6f)
                drawPath(Icon108.far, Ink.IconRidge)
                drawPath(Icon108.snow, Brush.linearGradient(listOf(Ink.SnowLight, Ink.IconSnowShade), Offset(42f, 35f), Offset(62f, 92f)))
                drawPath(Icon108.shade, Ink.RockShade, alpha = .22f)
                line(Icon108.red, Ink.PisteRed, 3.2f)
                line(Icon108.blue, Ink.PisteBlue, 3.2f)
                line(Icon108.lift, Ink.Lift, 1.5f)
                drawCircle(Ink.Lift, 1.8f, Offset(50.2f, 38.8f))
                drawCircle(Ink.Lift, 1.8f, Offset(59.5f, 77f))
                val at = Offset(54.85f - 4.6f * cabin, 57.9f - 19f * cabin)
                val edge = 1f - kotlin.math.abs(cabin)
                val alpha = (edge / .28f).coerceIn(0f, 1f) // fades in and out near the two stations
                drawCircle(Ink.Amber, 2.3f, at, alpha)
                drawCircle(Ink.OnWarn, 2.3f, at, alpha, style = Stroke(.7f))
            }
        }
        drawCircle(Ink.LineHi, size.width / 2f - density / 2f, style = Stroke(density))
    }
}

/** The night sky behind the splash screen. */
@Composable
fun SplashSky(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        drawRect(Brush.verticalGradient(0f to Ink.SkyTop, .55f to Ink.SkyMid, 1f to Ink.SkyLow))
        val k = size.width / 390f
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            stars(
                .55f, 48f, 86f, 1.2f, 112f, 58f, .9f, 170f, 118f, 1f, 236f, 72f, 1.3f, 302f, 104f, .9f, 348f, 64f, 1.1f,
                30f, 212f, .9f, 70f, 150f, 1f, 330f, 176f, 1.2f, 362f, 268f, .9f, 24f, 330f, 1f, 356f, 392f, .8f, 44f, 448f, .8f,
            )
        }
    }
}

/** The privacy diagram: a resort in the middle of its recording ring. Its labels are texts laid over it by the screen. */
@Composable
fun RingArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        viewBox(356f, 190f) {
            sky(356f, 190f)
            stars(
                .5f, 24f, 26f, 1.2f, 70f, 150f, 1f, 88f, 40f, 1f, 30f, 166f, 1.1f, 318f, 30f, 1.2f, 276f, 158f, 1f,
                336f, 150f, 1.1f, 270f, 22f, 1f,
            )
            drawCircle(Ink.GoodSoft, 74f, Offset(178f, 100f))
            drawCircle(Ink.Good, 74f, Offset(178f, 100f), style = Stroke(2f))
            drawLine(
                Ink.Good, Offset(178f, 40f), Offset(178f, 74f), 2f, StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 6f)),
            )
            withTransform({
                translate(154f, 76f)
                scale(1.6f, 1.6f, pivot = Offset.Zero)
            }) { mark() }
        }
    }
}

private object GlobeShapes {
    val land = listOf(
        path("M150,40 C170,34 196,40 206,54 C214,66 200,76 186,74 C176,86 158,84 152,72 C140,66 138,48 150,40 Z"),
        path("M168,100 C186,94 206,102 208,120 C210,140 196,160 184,170 C172,160 160,134 162,116 C162,108 164,103 168,100 Z"),
        path("M98,82 C114,78 128,90 126,104 C124,118 114,128 104,126 C96,114 92,94 98,82 Z"),
        path("M222,70 C238,66 256,78 260,98 C252,110 234,106 226,96 C218,88 216,76 222,70 Z"),
    )
    val parallels = listOf(path("M101,104 Q179,116 257,104"), path("M113,62 Q179,72 245,62"), path("M113,146 Q179,158 245,146"))
    val pin = path("M0,0 C-8,-9 -9,-14 -9,-18 A9,9 0 1 1 9,-18 C9,-14 8,-9 0,0 Z")
    val pinPeak = path("M-5.5,-14.5 L-1.5,-21.5 L0.5,-18.5 L2,-20.5 L5.5,-14.5 Z")
    val disc = Path().apply { addOval(Rect(Offset(179f, 104f), 78f)) }
}

private fun DrawScope.pin(x: Float, y: Float, k: Float) = withTransform({
    translate(x, y)
    scale(k, k, pivot = Offset.Zero)
}) {
    drawPath(GlobeShapes.pin, Ink.Star)
    drawPath(GlobeShapes.pinPeak, Ink.PrimarySoft)
}

/** The globe with ski regions pinned on it, at the top of the home screen far from the resorts. */
@Composable
fun GlobeArt(modifier: Modifier = Modifier) {
    Canvas(modifier.clipToBounds()) {
        viewBox(358f, 196f) {
            sky(358f, 196f)
            stars(
                .55f, 30f, 26f, 1.1f, 62f, 58f, .9f, 44f, 132f, 1f, 78f, 168f, .8f, 296f, 22f, 1.2f, 326f, 64f, .9f,
                302f, 120f, 1f, 334f, 160f, 1.1f, 276f, 176f, .8f, 92f, 18f, .8f,
            )
            val c = Offset(179f, 104f)
            drawCircle(Ink.Primary, 90f, c, alpha = .18f, style = Stroke(1f))
            drawCircle(Ink.PrimarySoft, 78f, c)
            clipPath(GlobeShapes.disc) {
                GlobeShapes.land.forEach { drawPath(it, Ink.Ridge) }
                val grid = Stroke(1.2f)
                drawOval(Ink.Primary, Offset(151f, 26f), Size(56f, 156f), alpha = .3f, style = grid)
                drawOval(Ink.Primary, Offset(123f, 26f), Size(112f, 156f), alpha = .3f, style = grid)
                GlobeShapes.parallels.forEach { drawPath(it, Ink.Primary, alpha = .3f, style = grid) }
            }
            drawCircle(Ink.Primary, 78f, c, style = Stroke(2f))
            pin(114f, 104f, .8f)
            pin(240f, 90f, .8f)
            pin(188f, 142f, .8f)
            pin(160f, 70f, .8f)
            pin(186f, 66f, 1.15f)
        }
    }
}

private val helmetShape = path("M8.5 17a10.5 10.5 0 0 1 21 0z")

/** The colours of one skier figure. They are the person's own choice, so they are data and not theme colours. */
data class FaceColors(val jacket: Color, val helmet: Color, val skin: Color, val lens: Color)

/** A group member's face: jacket, helmet and goggles in the colours they chose. */
@Composable
fun Face(colors: FaceColors, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        viewBox(38f, 38f) {
            drawCircle(Ink.Bg, 19f, Offset(19f, 19f))
            drawCircle(colors.jacket, 17f, Offset(19f, 19f))
            drawCircle(colors.skin, 10f, Offset(19f, 18f))
            drawPath(helmetShape, colors.helmet)
            drawRoundRect(Ink.Bg, Offset(10f, 15.5f), Size(18f, 6f), androidx.compose.ui.geometry.CornerRadius(3f))
            drawRoundRect(colors.lens, Offset(12f, 17f), Size(14f, 3f), androidx.compose.ui.geometry.CornerRadius(1.5f))
        }
    }
}
