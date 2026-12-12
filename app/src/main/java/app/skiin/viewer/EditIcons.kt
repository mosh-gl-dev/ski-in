package app.skiin.viewer

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser

/**
 * The drawn icons of the map editor: one line-art family (24 x 24 grid, round 2 px strokes, like
 * drawable/ic_*.xml) for the tool tiles, the quick menu, the action bar of a selected object and the
 * pins on the map - so a restaurant looks the same in the palette and on the mountain, on every
 * Android version (no emoji).
 *
 * An icon is a list of SVG path strings; one that starts with "f" is filled, the others are stroked.
 */
internal object EditIcons {

    private const val TRIANGLE = "M12 3.5 L21.5 20 H2.5 Z"
    private const val EYE = "M2.5 12 Q12 3.5 21.5 12 Q12 20.5 2.5 12 Z|M12 9 A3 3 0 1 0 12 15 A3 3 0 1 0 12 9"
    private const val NO_ENTRY = "M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3|M7.5 12 H16.5"
    private const val CONIFER = "M12 2.5 L7 9.5 H9.5 L5.5 16 H18.5 L14.5 9.5 H17 Z|M12 16 V21"

    private val DATA: Map<String, String> = mapOf(
        // ---- navigation and actions
        "hand" to "M6.5 3.5 L6.5 18 L10.3 14.6 L12.8 20.3 L15 19.3 L12.5 13.8 L17.5 13.5 Z",
        "undo" to "M8.5 6 L4 10.5 L8.5 15|M4 10.5 H14.5 A4.75 4.75 0 0 1 14.5 20 H10",
        "redo" to "M15.5 6 L20 10.5 L15.5 15|M20 10.5 H9.5 A4.75 4.75 0 0 0 9.5 20 H14",
        "list" to "M8.5 6.5 H20|M8.5 12 H20|M8.5 17.5 H20|M4 6.5 H4.6|M4 12 H4.6|M4 17.5 H4.6",
        "eye" to EYE,
        "trash" to "M4.5 7 H19.5|M9.5 7 V4.5 H14.5 V7|M6.5 7 L7.5 20 H16.5 L17.5 7|M10.3 11 V16.5|M13.7 11 V16.5",
        "copy" to "M9 9 H19.5 V20 H9 Z|M5 15 V4.5 H15",
        "pencil" to "M4.5 19.5 L5.5 15 L16 4.5 L19.5 8 L9 18.5 Z|M14 6.5 L17.5 10",
        "thumb_up" to "M3.5 10.5 H7 V20 H3.5 Z|M7 11 L11 4 Q13.5 4 13.2 7 L12.7 9.5 H18.5 Q20.5 9.5 20.2 11.8 L19 18 Q18.6 20 16.5 20 H7",
        "thumb_down" to "M3.5 13.5 H7 V4 H3.5 Z|M7 13 L11 20 Q13.5 20 13.2 17 L12.7 14.5 H18.5 Q20.5 14.5 20.2 12.2 L19 6 Q18.6 4 16.5 4 H7",
        "eraser" to "M4 15.5 L12.5 5.5 L19.5 11 L13.5 19 H8 Z|M9 10 L15.5 15.5|M13.5 19 H20.5",
        "brush" to "M14 4 L20 10 L11 17.5 L8 14.5 Z|M8 14.5 Q4 15 4.5 20 Q9 20.5 11 17.5",
        "polygon" to "M5 8 L13 4.5 L19.5 10 L16.5 19 L7 18 Z|fM5 6.4 A1.6 1.6 0 1 0 5 9.6 A1.6 1.6 0 1 0 5 6.4|fM13 2.9 A1.6 1.6 0 1 0 13 6.1 A1.6 1.6 0 1 0 13 2.9|fM19.5 8.4 A1.6 1.6 0 1 0 19.5 11.6 A1.6 1.6 0 1 0 19.5 8.4|fM16.5 17.4 A1.6 1.6 0 1 0 16.5 20.6 A1.6 1.6 0 1 0 16.5 17.4|fM7 16.4 A1.6 1.6 0 1 0 7 19.6 A1.6 1.6 0 1 0 7 16.4",
        "check" to "M5 12.5 L10 17.5 L19.5 7",
        "plus" to "M12 5 V19|M5 12 H19",
        "minus" to "M5 12 H19",
        "close" to "M6 6 L18 18|M18 6 L6 18",
        "back" to "M14.5 5 L8 12 L14.5 19",
        "back_rtl" to "M9.5 5 L16 12 L9.5 19",
        "swap" to "M4 7.5 H15|M12 4.5 L15 7.5 L12 10.5|M20 16.5 H9|M12 13.5 L9 16.5 L12 19.5",
        "move" to "M12 3 V21|M3 12 H21|M9.5 5.5 L12 3 L14.5 5.5|M9.5 18.5 L12 21 L14.5 18.5|M5.5 9.5 L3 12 L5.5 14.5|M18.5 9.5 L21 12 L18.5 14.5",
        "pin" to "M12 21 Q5 13.5 5 9.5 A7 7 0 0 1 19 9.5 Q19 13.5 12 21 Z|M12 7 A2.5 2.5 0 1 0 12 12 A2.5 2.5 0 1 0 12 7",
        "magnet" to "M6 4 V12 A6 6 0 0 0 18 12 V4 H14 V12 A2 2 0 0 1 10 12 V4 Z|M6 7.5 H10|M14 7.5 H18",
        "tools" to "M5 5 H10.5 V10.5 H5 Z|M13.5 5 H19 V10.5 H13.5 Z|M5 13.5 H10.5 V19 H5 Z|M16.25 13 V19.5|M13 16.25 H19.5",
        "people" to "M9 11 A3.2 3.2 0 1 0 9 4.6 A3.2 3.2 0 1 0 9 11|M3 19.5 Q3 14 9 14 Q15 14 15 19.5|M16 11 A2.8 2.8 0 1 0 16 5.4|M17.5 14.2 Q21 15 21 19.5",
        "person" to "M12 11 A3.4 3.4 0 1 0 12 4.2 A3.4 3.4 0 1 0 12 11|M5 20 Q5 14 12 14 Q19 14 19 20",
        // ---- nature
        "area:forest" to "M9 3 L4.5 10 H7 L3.5 16 H14.5 L11 10 H13.5 Z|M9 16 V20.5|M17.5 8.5 L21 15 H16|M18 15 V19.5",
        "TREE" to CONIFER,
        "area:stream" to "M3.5 8 C6.5 5 9 11 12 8 S17.5 5 20.5 8|M3.5 15.5 C6.5 12.5 9 18.5 12 15.5 S17.5 12.5 20.5 15.5",
        "area:cliff" to "M3 6.5 H11 L13 11.5 L11.5 15 L14 20 H21|M6 6.5 V10|M8.8 6.5 V11.5|M16 16 H18.5",
        "area:valley" to "M3 9 H7 L12 19.5 L17 9 H21|M12 2.5 V11|M9.5 8.5 L12 11 L14.5 8.5",
        "area:rock" to "M3 18.5 L5 12 L9.5 10.5 L13 13 L14 18.5 Z|M14 18.5 L15.5 13.5 L19 12.5 L21 15 L21.5 18.5 Z",
        "ROCK" to "M4 18.5 L6.5 10 L12 6 L17.5 9 L20 18.5 Z|M12 6 L11 12 L14 18.5",
        "area:snow" to "M12 3 V21|M4.2 7.5 L19.8 16.5|M19.8 7.5 L4.2 16.5|M9.5 4.5 L12 7 L14.5 4.5|M9.5 19.5 L12 17 L14.5 19.5",
        // ---- heights
        "HILL" to "M3 19.5 C7 19.5 8 11.5 12 11.5 S17 19.5 21 19.5|M12 8.5 V2.5|M9.5 5 L12 2.5 L14.5 5",
        "VALLEY" to "M3 8 C7 8 8 17 12 17 S17 8 21 8|M12 3 V11.5|M9.5 9 L12 11.5 L14.5 9",
        // ---- lifts
        "lift:chair" to "M3 7 L21 3|M12 5 V10|M9 10 H15|M9 10 V15.5 H15|M15 15.5 V18.5",
        "lift:gondola" to "M3 6 L21 3|M12 4.5 V8|M7 8 H17 Q19 8 19 10 V17 Q19 19 17 19 H7 Q5 19 5 17 V10 Q5 8 7 8 Z|M5 13 H19|M12 8 V13",
        "lift:tbar" to "M3 6 L21 3|M12 4.5 V16.5|M7 16.5 H17",
        "lift:carpet" to "M6 14 H18 A2.5 2.5 0 0 1 18 19 H6 A2.5 2.5 0 0 1 6 14 Z|M7 8.5 H16|M13 5.5 L16 8.5 L13 11.5",
        "STATION" to "M3 6 L21 3|M5 20 V11 L19 8.5 V20|M3.5 20 H20.5|M9 20 V14.5 H15 V20",
        // ---- buildings
        "build:house" to "M4 11 L12 4.5 L20 11|M6 10 V19.5 H18 V10|M10 19.5 V14 H14 V19.5",
        "build:hut" to "M2.5 13 L12 6.5 L21.5 13|M5 12 V19.5 H19 V12|M8.5 19.5 V15.5 H11.5 V19.5|M14.5 15.5 H16.5",
        "build:hotel" to "M6 20.5 V4.5 H18 V20.5|M3.5 20.5 H20.5|M9.5 8 H10|M14 8 H14.5|M9.5 12 H10|M14 12 H14.5|M10.5 20.5 V16.5 H13.5 V20.5",
        "build:station" to "M3 6 L21 3|M5 20 V11 L19 8.5 V20|M3.5 20 H20.5|M9 20 V14.5 H15 V20",
        "build:shed" to "M4 10.5 L20 6.5|M5.5 10 V19.5 H18.5 V7|M9 19.5 V13.5 H15 V19.5",
        "roof:gable" to "M3 17.5 L12 6.5 L21 17.5|M6 17.5 H18",
        "roof:hip" to "M3 17.5 L8 8 H16 L21 17.5 Z",
        "roof:flat" to "M3 11 H21 V15.5 H3 Z",
        "roof:shed" to "M3 17 L21 8 V17 Z",
        "floors" to "M5 20 V5 H19 V20|M5 10 H19|M5 15 H19|M3.5 20 H20.5",
        "rotate" to "M19 12 A7 7 0 1 1 16.6 6.7|M16.9 3 L16.6 6.9 L20.4 7.3",
        "help" to "M9.2 9.3 Q9.2 6.3 12 6.3 Q14.8 6.3 14.8 9.2 Q14.8 11 12 12.6 V14.4|M12 17.6 V17.9",
        "more" to "M6 12 H6.3|M12 12 H12.3|M18 12 H18.3",
        "finger" to "M9.5 12 V5.3 A1.6 1.6 0 0 1 12.7 5.3 V11 L17 12 Q19 12.6 18.7 14.6 L18 18.6 Q17.5 20.5 15.5 20.5 H11.8 Q10.3 20.5 9.3 19.2 L6 14.6 Q5.3 13.2 6.9 12.8 L9.5 13.8",
        "PYLON" to "M12 3 V21|M7 6 H17|M7 6 V8.5|M17 6 V8.5|M9 21 H15",
        // ---- places
        "poi:restaurant" to "M7 3 V21|M4.5 3 V8 Q4.5 10.5 7 10.5 Q9.5 10.5 9.5 8 V3|M16.5 21 V3 Q13 5 13 10 V13 H16.5",
        "poi:wc" to "M7.5 3.2 A1.8 1.8 0 1 0 7.5 6.8 A1.8 1.8 0 1 0 7.5 3.2|M7.5 9 V14.5|M5 10 H10|M7.5 14.5 L5.5 20.5|M7.5 14.5 L9.5 20.5|M16.5 3.2 A1.8 1.8 0 1 0 16.5 6.8 A1.8 1.8 0 1 0 16.5 3.2|M16.5 9 L13.5 16 H19.5 Z|M15.3 16 V20.5|M17.7 16 V20.5",
        "poi:aid" to "M9.5 4 H14.5 V9.5 H20 V14.5 H14.5 V20 H9.5 V14.5 H4 V9.5 H9.5 Z",
        "poi:parking" to "M8 21 V4 H13 A4.5 4.5 0 0 1 13 13 H8",
        "poi:school" to "M2.5 9 L12 4.5 L21.5 9 L12 13.5 Z|M6.5 11.5 V16 Q12 19.5 17.5 16 V11.5|M21.5 9 V15",
        "poi:meet" to "M7 21 V3.5|M7 4 L18.5 7.5 L7 11",
        "poi:rental" to "M5 20.5 L17 4.5 Q18.5 2.5 19.5 4.5|M19 20.5 L7 4.5 Q5.5 2.5 4.5 4.5",
        "poi:view" to EYE,
        "poi:park" to "M3 19.5 H21|M8 19.5 Q15 19 18.5 9 V19.5|M4.5 9.5 Q9 4 14 6.5|M11.5 4.5 L14 6.5 L12 9",
        "poi:webcam" to "M4 8 H14 Q15.5 8 15.5 9.5 V15.5 Q15.5 17 14 17 H4 Q2.5 17 2.5 15.5 V9.5 Q2.5 8 4 8 Z|M15.5 11 L21 8 V17 L15.5 14",
        "poi:hazard_rocks" to "$TRIANGLE|M12 9.5 V14.5|M12 17 V17.3",
        "poi:hazard_ice" to "$TRIANGLE|M12 10 V17.5|M9 11.9 L15 15.6|M15 11.9 L9 15.6",
        "poi:hazard_closed" to NO_ENTRY,
        "poi:hazard_avalanche" to "$TRIANGLE|M10 11 L15 16|M8.3 14.5 L12 18.2",
        "NOTE" to "M4 5 H20 V16 H11 L7 20 V16 H4 Z|M8 9 H16|M8 12.5 H13",
        "poi:" to "M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3|M9.5 9.5 Q9.5 7 12 7 Q14.5 7 14.5 9.5 Q14.5 11 12 12.5 V14|M12 16.8 V17.1",
        // ---- piste and conditions
        "PISTE" to "M8 3 C18 6 4 12 12 15 S17 19 15.5 21.5",
        "area:ice" to "M12 3 L19 9 L12 21 L5 9 Z|M5 9 H19|M9 9 L12 21 L15 9|M9 9 L12 3 L15 9",
        "area:moguls" to "M2.5 12 Q5.5 6 8.5 12 Q11.5 6 14.5 12 Q17.5 6 20.5 12|M5.5 19 Q8.5 13 11.5 19 Q14.5 13 17.5 19",
        "area:powder" to "M7 14 A4 4 0 0 1 7.5 6.2 A5 5 0 0 1 17 7.5 A3.5 3.5 0 0 1 17 14 Z|M8 18 V18.3|M12 20 V20.3|M16 18 V18.3",
        "area:closed" to NO_ENTRY,
        "area:slow" to "M3.5 17.5 A8.5 8.5 0 0 1 20.5 17.5|M12 17.5 L7 11.5|M12 17.2 V17.8",
    )

    private val cache = HashMap<String, List<Pair<Path, Boolean>>>()

    /** The catalogue key of a recommendation kind + sub type ("area:forest", "poi:wc", "TREE" ...). */
    fun key(kind: String, sub: String): String = when (kind) {
        EditKind.AREA -> "area:$sub"
        EditKind.LIFT -> "lift:$sub"
        EditKind.POI -> "poi:$sub"
        EditKind.BUILDING -> "build:" + (if (sub in BuildingType.ALL) sub else BuildingType.HOUSE)
        EditKind.HEIGHT -> EditKind.HILL
        else -> kind
    }

    fun has(key: String): Boolean = DATA.containsKey(key)

    private fun paths(key: String): List<Pair<Path, Boolean>> {
        cache[key]?.let { return it }
        val data = DATA[key] ?: DATA.getValue("poi:")
        val list = ArrayList<Pair<Path, Boolean>>()
        for (part in data.split('|')) {
            val fill = part.startsWith("f")
            try {
                list.add(PathParser.createPathFromPathData(if (fill) part.substring(1) else part) to fill)
            } catch (_: Throwable) {
            }
        }
        cache[key] = list
        return list
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val m = Matrix()
    private val tmp = Path()

    /** Draws the icon [key] centred on ([cx], [cy]) in a box of [size] pixels. UI thread or one GL-setup thread at a time. */
    @Synchronized
    fun draw(c: Canvas, key: String, cx: Float, cy: Float, size: Float, color: Int, weight: Float = 1f) {
        val s = size / 24f
        m.reset()
        m.setScale(s, s)
        m.postTranslate(cx - size / 2f, cy - size / 2f)
        stroke.color = color
        stroke.strokeWidth = 1.9f * s * weight
        fill.color = color
        for ((p, f) in paths(key)) {
            tmp.rewind()
            p.transform(m, tmp)
            c.drawPath(tmp, if (f) fill else stroke)
        }
    }

    fun drawable(key: String, color: Int, sizePx: Int): Drawable = IconDrawable(key, color, sizePx)

    private class IconDrawable(val key: String, var color: Int, val sizePx: Int) : Drawable() {
        private var alphaV = 255

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = minOf(b.width(), b.height()).toFloat()
            val c = (color and 0x00FFFFFF) or ((((color ushr 24) * alphaV) / 255) shl 24)
            EditIcons.draw(canvas, key, b.exactCenterX(), b.exactCenterY(), s, c)
        }

        override fun setAlpha(alpha: Int) {
            alphaV = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        override fun setTint(tintColor: Int) {
            color = tintColor
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = sizePx

        override fun getIntrinsicHeight(): Int = sizePx
    }
}
