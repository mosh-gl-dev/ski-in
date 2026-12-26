package app.skiin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * One line icon of the design: SVG path data in a 24 by 24 box.
 * [directional] icons (arrows) are drawn for right-to-left and are mirrored in a left-to-right language.
 */
class IconDef(val d: String, val stroke: Float = 2f, val filled: Boolean = false, val directional: Boolean = false)

private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

private fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
    "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}" +
        "a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

/** The icons of the design canvas, copied from its sources. Screens use these and draw none of their own. */
object Icons {
    val Mountain = IconDef("M3 20 L9.5 8 L13 13.5 L15.5 10 L21 20 Z")
    val MountainRun = IconDef("M3 20 L9.5 8 L13 13.5 L15.5 10 L21 20 Z M9.6 11.5c-.8 2 1.6 3 .7 5")
    val Group = IconDef(
        circle(9f, 8f, 3.5f) + "M2.5 20c0-3.6 2.9-6 6.5-6s6.5 2.4 6.5 6M16 4.8a3.5 3.5 0 0 1 0 6.4M18 14.4c2.1.8 3.5 2.8 3.5 5.6",
    )
    val History = IconDef("M3.5 12a8.5 8.5 0 1 0 2.6-6.1M3.5 4.5v4h4M12 7.5V12l3 2")
    val Route = IconDef(circle(6f, 18f, 2.5f) + circle(18f, 6f, 2.5f) + "M8.5 18H14a3.5 3.5 0 0 0 0-7h-4a3.5 3.5 0 0 1 0-7h5.5")
    val Forward = IconDef("M19 12H5M11 6l-6 6 6 6", stroke = 2.4f, directional = true)
    val Back = IconDef("M5 12h14M13 6l6 6-6 6", directional = true)
    val Chevron = IconDef("M15 6l-6 6 6 6", directional = true)
    val Moon = IconDef("M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z")
    val StopCircle = IconDef(circle(12f, 12f, 9f) + box(9f, 9f, 6f, 6f, 1f))
    val EyeOff = IconDef(
        "M3 3l18 18M10.6 6.2A9.8 9.8 0 0 1 12 6c5 0 8.5 4.5 9.5 6-.4.7-1.2 1.8-2.4 2.9M6.2 7.6C4.3 9 3 10.9 2.5 12" +
            "c1 1.5 4.5 6 9.5 6 1.4 0 2.7-.3 3.8-.9M9.9 10a3 3 0 0 0 4.1 4.1",
    )
    val Pin = IconDef("M12 21s-6.5-5.6-6.5-11a6.5 6.5 0 0 1 13 0c0 5.4-6.5 11-6.5 11z" + circle(12f, 10f, 2.5f))
    val PhonePin = IconDef(
        box(6.5f, 2.5f, 11f, 19f, 2.5f) + "M12 8.5c-1.5 0-2.7 1.2-2.7 2.6 0 2 2.7 4.4 2.7 4.4s2.7-2.4 2.7-4.4c0-1.4-1.2-2.6-2.7-2.6z",
    )
    val Bell = IconDef("M6 16v-5a6 6 0 0 1 12 0v5l1.5 2.5h-15zM10 21.5h4")
    val Battery = IconDef(box(2.5f, 7.5f, 16.5f, 9f, 2.5f) + "M22 10.5v3M6.5 12h5")
    val Check = IconDef("M5 12.5l4.5 4.5L19 7.5", stroke = 2.6f)
    val Info = IconDef(circle(12f, 12f, 9f) + "M12 11v5M12 7.6v.2")
    val Person = IconDef(circle(12f, 8f, 4f) + "M4 21c0-4.4 3.6-7 8-7s8 2.6 8 7")
    val Globe = IconDef(circle(12f, 12f, 9f) + "M3 12h18M12 3c-2.7 2.6-4 5.6-4 9s1.3 6.4 4 9c2.7-2.6 4-5.6 4-9s-1.3-6.4-4-9")
    val Bars = IconDef("M5 20v-7M12 20V5M19 20v-10")
    val Star = IconDef("M12 3l2.6 5.6 6 .7-4.5 4.1 1.3 6L12 16.4 6.6 19.4l1.3-6L3.4 9.3l6-.7z")
    val Dots = IconDef(circle(5f, 12f, 1.8f) + circle(12f, 12f, 1.8f) + circle(19f, 12f, 1.8f), filled = true)
    val Calendar = IconDef(box(3.5f, 5f, 17f, 15.5f, 3f) + "M3.5 10h17M8 3v4M16 3v4")
    val Pencil = IconDef("M4 20l1-4.5L16.5 4a2.1 2.1 0 0 1 3 3L8 18.5zM14.5 6l3 3")
    val Navigate = IconDef("M20 4L4 10.5l7 2.5 2.5 7z")
    val Transfer = IconDef("M8 20V5M4 9l4-4 4 4M16 4v15M12 15l4 4 4-4")
    val Up = IconDef("M12 19V5M6 11l6-6 6 6", stroke = 2.4f)
    val Down = IconDef("M12 5v14M6 13l6 6 6-6", stroke = 2.4f)
    val Warning = IconDef("M12 4L2.8 20h18.4zM12 10v4.5M12 17.4v.2")
    val Clock = IconDef(circle(12f, 12f, 9f) + "M12 7.5V12l3 2")
    val Sliders = IconDef("M4 7h9M17 7h3M4 17h3M11 17h9" + circle(15f, 7f, 2f) + circle(9f, 17f, 2f))

    // navigation (designs NavPlan and NavGo)
    val NavArrow = IconDef("M12 3l7 17-7-4-7 4z")
    val Food = IconDef("M7 3v18M4 3v5a3 3 0 0 0 6 0V3M17 3c-2 1.5-3 4-3 7h3zM17 10v11")
    val LiftCabin = IconDef("M3 6l18-3M12 4.5V9" + box(6f, 9f, 12f, 10f, 2.5f) + "M6 14h12")
    val Toilets = IconDef(circle(7.5f, 5f, 2f) + "M7.5 9v12M4.5 13l3-4 3 4" + circle(16.5f, 5f, 2f) + "M14 9h5l1 7h-7zM15.3 16v5M17.7 16v5")
    val Bed = IconDef("M3 19V6M3 15h18v4M21 15v-3a3 3 0 0 0-3-3h-7v6" + circle(7f, 11f, 2f))
    val Headphones = IconDef("M4 14v-2a8 8 0 0 1 16 0v2" + box(3f, 13.5f, 4.5f, 7f, 2f) + box(16.5f, 13.5f, 4.5f, 7f, 2f))
    val Speaker = IconDef("M4 9.5v5h3.5L12 19V5L7.5 9.5zM15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11")
    val SpeakerOff = IconDef("M4 9.5v5h3.5L12 19V5L7.5 9.5zM16 9.5l5 5M21 9.5l-5 5")
    val Close = IconDef("M6 6l12 12M18 6L6 18")
    val Reroute = IconDef("M4 12a8 8 0 0 1 13.7-5.6L20 8.5M20 4v4.5h-4.5M20 12a8 8 0 0 1-13.7 5.6L4 15.5M4 20v-4.5h4.5")
}

/** Draws one icon of [Icons] at a size and in a colour. */
@Composable
fun LineIcon(icon: IconDef, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    val path = remember(icon) { PathParser().parsePathString(icon.d).toPath() }
    val flip = icon.directional && LocalLayoutDirection.current == LayoutDirection.Ltr
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        withTransform({
            if (flip) scale(-1f, 1f)
            scale(k, k, pivot = Offset.Zero)
        }) {
            drawPath(path, tint, style = if (icon.filled) Fill else Stroke(icon.stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
