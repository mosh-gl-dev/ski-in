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
 * The little coloured pictures on the big tiles of the map editor's picker: a tree looks like a tree
 * with snow on it, a house like a chalet. Drawn from path data on a 48 x 48 grid (every entry is
 * "#RRGGBB path", filled), so they are sharp at any size and look the same on every Android version.
 * A key without a picture falls back to the line icon of [EditIcons] in the given tint.
 */
internal object EditArt {

    private const val SNOW = "#F4F8FF"
    private const val SHADE = "#D6E4F7"
    private const val PINE = "#1E7F52"
    private const val PINE2 = "#2B9B63"
    private const val TRUNK = "#7A5236"
    private const val WOOD = "#9A6A45"
    private const val DARK = "#5A4033"
    private const val STONE = "#B9B4AA"
    private const val LIT = "#FFD98A"
    private const val AMBER = "#FFC14D"
    private const val WATER = "#3D8BFF"
    private const val ROCK = "#8E99A8"
    private const val ROCK2 = "#667082"

    private val DATA: Map<String, List<String>> = mapOf(
        "TREE" to listOf(
            "$TRUNK M22 36 H26 V44 H22 Z", "$PINE M24 16 L38 37 H10 Z", "$PINE2 M24 7 L35 27 H13 Z",
            "$SNOW M24 7 L29.2 16 L24 14 L18.8 16 Z", "$SNOW M17 27 L20 22.5 L24 24.5 L28 22.5 L31 27 L24 25.6 Z",
        ),
        "area:forest" to listOf(
            "$TRUNK M14 37 H17 V44 H14 Z", "$PINE M15.5 12 L26 38 H5 Z", "$SNOW M15.5 12 L19.3 21.4 L15.5 19.6 L11.7 21.4 Z",
            "$TRUNK M32 38 H35 V44 H32 Z", "$PINE2 M33.5 18 L43.5 39 H23.5 Z", "$SNOW M33.5 18 L36.8 25 L33.5 23.6 L30.2 25 Z",
        ),
        "build:house" to listOf(
            "$WOOD M11 25 H37 V34 H11 Z", "$STONE M11 34 H37 V43 H11 Z", "$DARK M5 27 L24 9 L43 27 L39.5 27 L24 13.5 L8.5 27 Z",
            "$WOOD M24 13.5 L37 25.5 H11 Z", "$SNOW M24 8 L36 19.4 L33.4 20.4 L24 11.6 L14.6 20.4 L12 19.4 Z",
            "$DARK M21.5 35.5 H26.5 V43 H21.5 Z", "$LIT M14.5 27.5 H19 V31.5 H14.5 Z", "$LIT M29 27.5 H33.5 V31.5 H29 Z",
            "$LIT M22 19 H26 V22.6 H22 Z",
        ),
        "build:hut" to listOf(
            "$WOOD M7 28 H41 V38 H7 Z", "$STONE M7 38 H41 V43 H7 Z", "$DARK M2 30 L24 15 L46 30 L42 30 L24 19 L6 30 Z",
            "$WOOD M24 19 L40 29 H8 Z", "$SNOW M24 14 L38 23.6 L35.4 24.6 L24 17.4 L12.6 24.6 L10 23.6 Z",
            "$DARK M12 33 H16.5 V43 H12 Z", "$LIT M21 31.5 H26 V35.5 H21 Z", "$LIT M30 31.5 H35 V35.5 H30 Z",
            "$STONE M33 12 H36.5 V19 H33 Z", "$SNOW M32.4 11 H37.1 V13 H32.4 Z",
        ),
        "build:hotel" to listOf(
            "#EFE6D2 M10 16 H38 V43 H10 Z", "#7A4334 M6 18 L13 8 H35 L42 18 Z", "$SNOW M13 8 H35 L38.2 12.6 H9.8 Z",
            "$LIT M14 21 H18.5 V25 H14 Z", "#6E8FB3 M21.8 21 H26.2 V25 H21.8 Z", "$LIT M29.5 21 H34 V25 H29.5 Z",
            "#6E8FB3 M14 28 H18.5 V32 H14 Z", "$LIT M21.8 28 H26.2 V32 H21.8 Z", "#6E8FB3 M29.5 28 H34 V32 H29.5 Z",
            "$LIT M14 35 H18.5 V39 H14 Z", "$DARK M21.5 35.5 H26.5 V43 H21.5 Z", "$LIT M29.5 35 H34 V39 H29.5 Z",
            "$DARK M12 26 H36 V27.2 H12 Z", "$DARK M12 33 H36 V34.2 H12 Z",
        ),
        "build:station" to listOf(
            "$AMBER M2 9.5 L46 3.5 V5.6 L2 11.6 Z", "#D9573F M27.5 8.5 H36.5 V16 H27.5 Z", "$SNOW M29 10 H35 V12.6 H29 Z",
            "#C9CED6 M7 25 H35 V43 H7 Z", "#3A4250 M4 26 L38 18 V22 L4 30 Z", "$SNOW M4 24.4 L38 16.4 V19 L4 27 Z",
            "#232936 M12 32 H30 V43 H12 Z", "$AMBER M7 29.6 H12 V31.6 H7 Z", "$AMBER M30 28 H35 V30 H30 Z",
        ),
        "build:shed" to listOf(
            "#8C7862 M11 25 H37 V43 H11 Z", "#4A4A4E M8 25.5 L40 17 V21 L8 29.5 Z", "$SNOW M8 24 L40 15.5 V18 L8 26.5 Z",
            "$DARK M18 32 H30 V43 H18 Z", "#8C7862 M23.4 32 H24.6 V43 H23.4 Z",
        ),
        "ROCK" to listOf(
            "$ROCK M7 41 L12 23 L25 13 L37 20 L42 41 Z", "$ROCK2 M25 13 L37 20 L42 41 H29 L23 27 Z",
            "$SNOW M12 23 L25 13 L33.5 18 L25.5 20.5 L19.5 26 Z",
        ),
        "area:rock" to listOf(
            "$ROCK M4 41 L8 28 L16 22 L24 27 L26 41 Z", "$ROCK2 M16 22 L24 27 L26 41 H19 L15 30 Z", "$SNOW M8 28 L16 22 L20.5 25 L15 27 Z",
            "$ROCK M26 41 L29 31 L36 27 L43 31 L45 41 Z", "$ROCK2 M36 27 L43 31 L45 41 H38 Z", "$SNOW M29 31 L36 27 L40 29.4 L35 30.6 Z",
        ),
        "area:cliff" to listOf(
            "$SNOW M3 13 H25 L27 18 H3 Z", "$ROCK2 M3 18 H27 L30 30 L26 43 H3 Z", "$ROCK M3 23 H28.2 L29.2 27 H3 Z",
            "$ROCK M3 33 H29 L27.8 37 H3 Z", "$SNOW M26 43 L29.4 36 H45 V43 Z",
        ),
        "area:valley" to listOf(
            "$SNOW M2 13 H15 L24 39 H2 Z", "$SHADE M46 13 H33 L24 39 H46 Z", "$SNOW M2 39 H46 V44 H2 Z",
            "#6EA8FF M22.6 8 V20 H19 L24 26.5 L29 20 H25.4 V8 Z",
        ),
        "area:stream" to listOf(
            "$SNOW M4 9 H44 V41 H4 Z",
            "$WATER M18 9 C31 16 12 25 24 31.5 C30 34.6 28.4 38 30 41 H21.5 C21.6 38 20 36 16 33 C6 25.6 22 17 9.5 9 Z",
            "#9CC6FF M16 11 C24 16 13 23 19 29 C13 23 22 16 13.5 11 Z",
        ),
        "PISTE" to listOf(
            "$SNOW M5 43 L24 7 L43 43 Z", "$SHADE M24 7 L43 43 H31 Z",
            "$WATER M23 12 C34 18 14 26 24.4 32 C28.4 34.6 27.4 39 28.4 43 H22 C22 39.4 21 37 18 34.4 C8 27 26 19.4 20.6 14 Z",
        ),
        "lift:chair" to listOf(
            "$AMBER M3 13 L45 5 V7.4 L3 15.4 Z", "#C9CED6 M23 10.5 H25 V22 H23 Z", "#D9573F M15 22 H33 V26 H15 Z",
            "#D9573F M15 26 H18.4 V33 H33 V36.4 H15 Z", "$ROCK M38.4 6.5 H41.4 V43 H38.4 Z", "$ROCK M34 7 H45.8 V9.4 H34 Z",
        ),
        "lift:gondola" to listOf(
            "$AMBER M3 11 L45 5 V7.4 L3 13.4 Z", "#C9CED6 M23 9 H25 V17 H23 Z",
            "#D9573F M13 17 H35 Q38 17 38 20 V36 Q38 39 35 39 H13 Q10 39 10 36 V20 Q10 17 13 17 Z",
            "#CFE6FF M13.5 21 H22.5 V29 H13.5 Z", "#CFE6FF M25.5 21 H34.5 V29 H25.5 Z",
        ),
        "HILL" to listOf(
            "$SNOW M3 42 C14 42 16 23 24 23 C32 23 34 42 45 42 Z", "$SHADE M24 23 C32 23 34 42 45 42 H30 C29 34 27 26 24 23 Z",
            "#FFB84D M22.4 19 V10.5 H18.6 L24 4 L29.4 10.5 H25.6 V19 Z",
        ),
        "VALLEY" to listOf(
            "$SNOW M3 19 C14 19 16 38 24 38 C32 38 34 19 45 19 V43 H3 Z", "$SHADE M24 38 C32 38 34 19 45 19 V43 H24 Z",
            "#6EA8FF M22.4 6 V15.5 H18.6 L24 22 L29.4 15.5 H25.6 V6 Z",
        ),
        "pin" to listOf(
            "#FF8A5C M24 45 C12 31 9.5 25 9.5 18.5 A14.5 14.5 0 0 1 38.5 18.5 C38.5 25 36 31 24 45 Z",
            "#FFFFFF M24 12 A6.4 6.4 0 1 0 24 24.8 A6.4 6.4 0 1 0 24 12 Z",
        ),
        "hand" to listOf("#E8EEF8 M14 6 L14 37 L21.6 30.4 L26.6 42 L31.4 39.8 L26.4 28.6 L36.6 28 Z"),
    )

    private val cache = HashMap<String, List<Pair<Path, Int>>>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val m = Matrix()
    private val tmp = Path()

    fun has(key: String): Boolean = DATA.containsKey(key)

    private fun paths(key: String): List<Pair<Path, Int>>? {
        cache[key]?.let { return it }
        val data = DATA[key] ?: return null
        val list = ArrayList<Pair<Path, Int>>()
        for (part in data) {
            try {
                val sp = part.indexOf(' ')
                val color = android.graphics.Color.parseColor(part.substring(0, sp))
                list.add(PathParser.createPathFromPathData(part.substring(sp + 1)) to color)
            } catch (_: Throwable) {
            }
        }
        cache[key] = list
        return list
    }

    /** Draws the picture [key] centred on ([cx], [cy]) in a box of [size] pixels; [tint] colours the fallback line icon. */
    @Synchronized
    fun draw(c: Canvas, key: String, cx: Float, cy: Float, size: Float, tint: Int, alpha: Int = 255) {
        if (key.startsWith("line:")) {
            // asked for the plain line icon (e.g. the difficulties of a piste, told apart by their tint)
            EditIcons.draw(c, key.substring(5), cx, cy, size, (tint and 0x00FFFFFF) or ((((tint ushr 24) * alpha) / 255) shl 24))
            return
        }
        val list = paths(key)
        if (list == null) {
            EditIcons.draw(c, key, cx, cy, size * 0.78f, (tint and 0x00FFFFFF) or ((((tint ushr 24) * alpha) / 255) shl 24))
            return
        }
        val s = size / 48f
        m.reset()
        m.setScale(s, s)
        m.postTranslate(cx - size / 2f, cy - size / 2f)
        for ((p, col) in list) {
            tmp.rewind()
            p.transform(m, tmp)
            fill.color = col
            fill.alpha = alpha
            c.drawPath(tmp, fill)
        }
    }

    fun drawable(key: String, tint: Int, sizePx: Int): Drawable = ArtDrawable(key, tint, sizePx)

    private class ArtDrawable(val key: String, val tint: Int, val sizePx: Int) : Drawable() {
        private var alphaV = 255

        override fun draw(canvas: Canvas) {
            val b = bounds
            EditArt.draw(canvas, key, b.exactCenterX(), b.exactCenterY(), minOf(b.width(), b.height()).toFloat(), tint, alphaV)
        }

        override fun setAlpha(alpha: Int) {
            alphaV = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = sizePx

        override fun getIntrinsicHeight(): Int = sizePx
    }
}
