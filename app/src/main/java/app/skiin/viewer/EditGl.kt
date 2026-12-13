package app.skiin.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import app.skiin.R
import java.nio.FloatBuffer
import kotlin.math.max

/** One choice of a categorical property (kind of place, lift type ...): stored value, icon, label. */
internal class Choice(val sub: String, val icon: String, val label: Int, val color: Int = 0)

/**
 * The catalogue of what can be put on the map: stored sub types with their icons (emoji, also used
 * for the pins on the map) and Hebrew labels.
 */
internal object EditCatalog {

    private const val BLUE = 0xFF1E6FD9.toInt()
    private const val GREEN = 0xFF1B9E5A.toInt()
    private const val ORANGE = 0xFFF28C1B.toInt()
    private const val RED = 0xFFD92B2B.toInt()
    private const val GREY = 0xFF5B6472.toInt()
    private const val PURPLE = 0xFF7A4FD0.toInt()
    private const val DARK = 0xFF2B2F38.toInt()

    /** Places; the position in this list is the cell of the pin atlas. */
    val PLACES: List<Choice> = listOf(
        Choice("restaurant", "🍴", R.string.viewer_poi_restaurant, ORANGE),
        Choice("wc", "🚻", R.string.viewer_poi_wc, BLUE),
        Choice("aid", "⛑️", R.string.viewer_poi_aid, RED),
        Choice("parking", "🅿️", R.string.viewer_poi_parking, BLUE),
        Choice("school", "🎓", R.string.viewer_poi_school, PURPLE),
        Choice("meet", "📍", R.string.viewer_poi_meet, GREEN),
        Choice("rental", "🎿", R.string.viewer_poi_rental, GREEN),
        Choice("view", "📷", R.string.viewer_poi_view, PURPLE),
        Choice("park", "🏂", R.string.viewer_poi_park, ORANGE),
        Choice("webcam", "📹", R.string.viewer_poi_webcam, GREY),
        Choice("hazard_rocks", "⚠️", R.string.viewer_poi_hazard_rocks, DARK),
        Choice("hazard_ice", "❄️", R.string.viewer_poi_hazard_ice, DARK),
        Choice("hazard_closed", "⛔", R.string.viewer_poi_hazard_closed, 0xFFFFFFFF.toInt()),
        Choice("hazard_avalanche", "🏔️", R.string.viewer_poi_hazard_avalanche, RED),
        Choice("note", "💬", R.string.viewer_poi_note, GREY),
        Choice("", "❓", R.string.viewer_poi_other, GREY),
    )

    val AREAS: List<Choice> = listOf(
        Choice(AreaSub.FOREST, "🌲", R.string.viewer_area_forest),
        Choice(AreaSub.STREAM, "💧", R.string.viewer_area_stream),
        Choice(AreaSub.CLIFF, "⛰️", R.string.viewer_area_cliff),
        Choice(AreaSub.VALLEY, "🏞️", R.string.viewer_area_valley),
        Choice(AreaSub.ROCK, "🪨", R.string.viewer_area_rock),
        Choice(AreaSub.SNOW, "❄️", R.string.viewer_area_snow),
        Choice(AreaSub.ICE, "🧊", R.string.viewer_area_ice),
        Choice(AreaSub.MOGULS, "〰️", R.string.viewer_area_moguls),
        Choice(AreaSub.POWDER, "🌨️", R.string.viewer_area_powder),
        Choice(AreaSub.CLOSED, "⛔", R.string.viewer_area_closed),
        Choice(AreaSub.SLOW, "🐢", R.string.viewer_area_slow),
    )

    val LIFTS: List<Choice> = listOf(
        Choice("chair", "🚡", R.string.viewer_lift_chair),
        Choice("gondola", "🚠", R.string.viewer_lift_gondola),
        Choice("tbar", "⚓", R.string.viewer_lift_tbar),
        Choice("carpet", "➡️", R.string.viewer_lift_carpet),
    )

    val STATIONS: List<Choice> = listOf(
        Choice("bottom", "🏠", R.string.viewer_station_bottom),
        Choice("mid", "🏠", R.string.viewer_station_mid),
        Choice("top", "🏠", R.string.viewer_station_top),
    )

    /** Buildings: the sub type is the [BuildingType]. */
    val BUILDINGS: List<Choice> = listOf(
        Choice(BuildingType.HOUSE, "", R.string.viewer_build_house),
        Choice(BuildingType.HUT, "", R.string.viewer_build_hut),
        Choice(BuildingType.HOTEL, "", R.string.viewer_build_hotel),
        Choice(BuildingType.STATION, "", R.string.viewer_build_station),
        Choice(BuildingType.SHED, "", R.string.viewer_build_shed),
    )

    val DIFFICULTIES: List<Choice> = listOf(
        Choice("green", "🟢", R.string.viewer_piste_green),
        Choice("blue", "🔵", R.string.viewer_piste_blue),
        Choice("red", "🔴", R.string.viewer_piste_red),
        Choice("black", "⚫", R.string.viewer_piste_black),
    )

    /** Emoji that old Android versions may lack -> something every version has. */
    private val FALLBACK = mapOf(
        "🪨" to "⚫", "🧊" to "💎", "🟢" to "⭕",
    )
    private val glyphPaint = Paint()

    fun safeIcon(icon: String): String = try {
        if (glyphPaint.hasGlyph(icon)) icon else (FALLBACK[icon] ?: "•")
    } catch (_: Throwable) {
        icon
    }

    /** The choices of the categorical property of a kind, or null when it has none. */
    fun choices(kind: String): List<Choice>? = when (kind) {
        EditKind.AREA -> AREAS
        EditKind.LIFT -> LIFTS
        EditKind.STATION -> STATIONS
        EditKind.PISTE -> DIFFICULTIES
        EditKind.BUILDING -> BUILDINGS
        EditKind.POI -> PLACES.subList(0, PLACES.size - 2)
        else -> null
    }

    fun pinIndex(kind: String, sub: String): Int {
        val key = if (kind == EditKind.NOTE) "note" else sub
        val i = PLACES.indexOfFirst { it.sub == key }
        return if (i >= 0) i else PLACES.size - 1
    }

    fun icon(kind: String, sub: String): String = safeIcon(
        when (kind) {
            EditKind.TREE -> "🎄"
            EditKind.ROCK -> "🪨"
            EditKind.HILL -> "🔺"
            EditKind.VALLEY -> "🔻"
            EditKind.HEIGHT -> "↕️"
            EditKind.PYLON -> "🗼"
            EditKind.PISTE -> "⛷️"
            EditKind.NOTE -> "💬"
            EditKind.POI -> PLACES[pinIndex(kind, sub)].icon
            else -> choices(kind)?.firstOrNull { it.sub == sub }?.icon ?: "•"
        }
    )

    /** String resource of the name of a kind + sub type. */
    fun label(kind: String, sub: String): Int = when (kind) {
        EditKind.TREE -> R.string.viewer_tool_tree
        EditKind.ROCK -> R.string.viewer_tool_rock
        EditKind.HILL -> R.string.viewer_tool_hill
        EditKind.VALLEY -> R.string.viewer_tool_valley
        EditKind.HEIGHT -> R.string.viewer_tool_height
        EditKind.PYLON -> R.string.viewer_tool_pylon
        EditKind.NOTE -> R.string.viewer_poi_note
        EditKind.POI -> PLACES[pinIndex(kind, sub)].label
        EditKind.PISTE -> R.string.viewer_tool_piste
        EditKind.LIFT -> LIFTS.firstOrNull { it.sub == sub }?.label ?: R.string.viewer_lift_chair
        EditKind.STATION -> STATIONS.firstOrNull { it.sub == sub }?.label ?: R.string.viewer_station_bottom
        EditKind.AREA -> AREAS.firstOrNull { it.sub == sub }?.label ?: R.string.viewer_area_forest
        EditKind.BUILDING -> BUILDINGS.firstOrNull { it.sub == sub }?.label ?: R.string.viewer_build_house
        else -> R.string.viewer_poi_other
    }
}

/**
 * Icon pins for places: textured quads that always face the screen and keep the same size in pixels,
 * standing with their tip on the ground point (hidden behind a mountain like any object). The icons
 * are drawn once per GL context into a 4 x 4 atlas.
 * GL thread only; [set] makes no GL calls.
 */
internal class PinGl {
    private var prog = 0
    private var uVp = -1; private var uEye = -1; private var uZ0 = -1; private var uExag = -1
    private var uView = -1; private var uSize = -1; private var uTex = -1; private var uFar = -1
    private var aPos = -1; private var aCorner = -1; private var aUv = -1
    private var buf: FloatBuffer? = null
    private var vbo = 0
    private var dirty = false
    private var texId = 0
    var count = 0
        private set

    fun onSurfaceCreated() {
        prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            uVp = GLES20.glGetUniformLocation(prog, "uVP")
            uEye = GLES20.glGetUniformLocation(prog, "uEye")
            uZ0 = GLES20.glGetUniformLocation(prog, "uZ0")
            uExag = GLES20.glGetUniformLocation(prog, "uExag")
            uView = GLES20.glGetUniformLocation(prog, "uView")
            uSize = GLES20.glGetUniformLocation(prog, "uSize")
            uTex = GLES20.glGetUniformLocation(prog, "uTex")
            uFar = GLES20.glGetUniformLocation(prog, "uFar")
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aCorner = GLES20.glGetAttribLocation(prog, "aCorner")
            aUv = GLES20.glGetAttribLocation(prog, "aUv")
        }
        vbo = 0
        texId = 0
        dirty = true
    }

    /** [pins] = [EditModel.PIN_FLOATS] floats per pin. */
    fun set(pins: FloatArray, n: Int) {
        val floats = n * 6 * STRIDE_F
        var b = buf
        if (b == null || b.capacity() < floats) {
            b = GlUtil.floatBuffer(max(floats, 6 * STRIDE_F * 16))
            buf = b
        }
        b.clear()
        val cx = floatArrayOf(-0.5f, 0.5f, 0.5f, -0.5f, 0.5f, -0.5f)
        val cy = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f)
        val v = FloatArray(STRIDE_F)
        for (i in 0 until n) {
            val o = i * EditModel.PIN_FLOATS
            val icon = pins[o + 3].toInt().coerceIn(0, GRID * GRID - 1)
            val u0 = (icon % GRID).toFloat() / GRID
            val v0 = (icon / GRID).toFloat() / GRID
            for (k in 0 until 6) {
                v[0] = pins[o]; v[1] = pins[o + 1]; v[2] = pins[o + 2]
                v[3] = cx[k]; v[4] = cy[k]; v[5] = pins[o + 4]; v[6] = pins[o + 5]
                v[7] = u0 + (cx[k] + 0.5f) / GRID
                v[8] = v0 + (1f - cy[k]) / GRID
                b.put(v)
            }
        }
        b.position(0)
        count = n
        dirty = true
    }

    /** Expects depth test on; blends, writes no depth; leaves blending off. [sizePx] = height of a pin. */
    fun draw(
        vpRel: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, viewW: Int, viewH: Int, sizePx: Float,
        pxPerM: Float = 0f, farMarkPx: Float = 1f,
    ) {
        val b = buf ?: return
        if (count == 0 || prog == 0 || aPos < 0 || aCorner < 0 || aUv < 0) return
        if (texId == 0) texId = createAtlas()
        if (texId == 0) return
        if (vbo == 0) {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            vbo = ids[0]
            dirty = true
            if (vbo == 0) return
        }
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpRel, 0)
        GLES20.glUniform3f(uEye, ex, ey, ez)
        GLES20.glUniform1f(uZ0, zRef)
        GLES20.glUniform1f(uExag, exag)
        GLES20.glUniform2f(uView, viewW.toFloat(), viewH.toFloat())
        GLES20.glUniform1f(uSize, sizePx)
        // (pixels of one metre at distance 1; the size on screen under which a "far marker" shows)
        GLES20.glUniform2f(uFar, pxPerM, max(1f, farMarkPx))
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        if (dirty) {
            b.position(0)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, count * 6 * STRIDE, b, GLES20.GL_STATIC_DRAW)
            dirty = false
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aCorner)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
        GLES20.glVertexAttribPointer(aCorner, 4, GLES20.GL_FLOAT, false, STRIDE, 12)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, STRIDE, 28)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count * 6)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aCorner)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun createAtlas(): Int {
        var bmp: Bitmap? = null
        try {
            bmp = Bitmap.createBitmap(CELL * GRID, CELL * GRID, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
            for (i in EditCatalog.PLACES.indices) {
                val p = EditCatalog.PLACES[i]
                val ox = (i % GRID) * CELL.toFloat()
                val oy = (i / GRID) * CELL.toFloat()
                val cx = ox + CELL / 2f
                val cy = oy + CELL * 0.40f
                val r = CELL * 0.34f
                // a drop: circle + tip at the bottom centre of the cell
                val tip = Path()
                tip.moveTo(cx - r * 0.55f, cy + r * 0.78f)
                tip.lineTo(cx, oy + CELL - 3f)
                tip.lineTo(cx + r * 0.55f, cy + r * 0.78f)
                tip.close()
                c.drawCircle(cx + 2f, cy + 3f, r + 5f, shadow)
                c.drawPath(tip, edge)
                c.drawCircle(cx, cy, r + 5f, edge)
                fill.color = p.color
                c.drawCircle(cx, cy, r, fill)
                // the same drawn icon as on the tool tile (white on the pin's colour; dark on the white "closed" pin)
                val key = if (p.sub == "note") "NOTE" else "poi:" + p.sub
                val ink = if (p.color == 0xFFFFFFFF.toInt()) 0xFFD92B2B.toInt() else 0xFFFFFFFF.toInt()
                EditIcons.draw(c, key, cx, cy, r * 1.36f, ink, 1.25f)
            }
            // the far markers: a round badge per building type (no tip: it stands in for the house itself) ...
            for (i in BuildingType.ALL.indices) {
                val cell = CELL_BUILDING + i
                val ox = (cell % GRID) * CELL.toFloat()
                val oy = (cell / GRID) * CELL.toFloat()
                val cx = ox + CELL / 2f
                val r = CELL * 0.36f
                val cy = oy + CELL - r - 12f
                c.drawCircle(cx + 2f, cy + 4f, r + 7f, shadow)
                c.drawCircle(cx, cy, r + 7f, edge)
                fill.color = 0xFF6B4A36.toInt()
                c.drawCircle(cx, cy, r, fill)
                EditIcons.draw(c, "build:" + BuildingType.ALL[i], cx, cy, r * 1.42f, 0xFFFFFFFF.toInt(), 1.5f)
            }
            // ... and a fir-green dot with a light rim for a single tree
            run {
                val ox = (CELL_TREE % GRID) * CELL.toFloat()
                val oy = (CELL_TREE / GRID) * CELL.toFloat()
                val cx = ox + CELL / 2f
                val r = CELL * 0.17f
                val cy = oy + CELL - r - 8f
                c.drawCircle(cx, cy, r + 6f, edge)
                fill.color = 0xFF1F7A4A.toInt()
                c.drawCircle(cx, cy, r, fill)
            }
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            if (ids[0] == 0) return 0
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            return ids[0]
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "pin atlas failed", t)
            return 0
        } finally {
            bmp?.recycle()
        }
    }

    companion object {
        /** Atlas cells: the places first ([EditCatalog.PLACES]), then one badge per [BuildingType.ALL], then the tree dot. */
        const val CELL_BUILDING = 16
        const val CELL_TREE = 24
        private const val GRID = 8
        private const val CELL = 128
        /** x, y, z, corner x, corner y, scale, alpha, u, v */
        private const val STRIDE_F = 9
        private const val STRIDE = STRIDE_F * 4

        private const val VS = """
uniform mat4 uVP;
uniform vec3 uEye;
uniform float uZ0;
uniform float uExag;
uniform vec2 uView;
uniform float uSize;
uniform vec2 uFar;
attribute vec3 aPos;
attribute vec4 aCorner;
attribute vec2 aUv;
varying vec2 vUv;
varying float vA;
void main() {
    vec4 c = uVP * vec4(vec3(aPos.xy, (aPos.z - uZ0) * uExag) - uEye, 1.0);
    // full size up to a few kilometres, then shrinking to about half: a whole mountain in view must not
    // disappear under its pins
    float k = clamp(3200.0 / max(c.w, 1.0), 0.42, 1.0);
    c.xy += aCorner.xy * (aCorner.z * k * uSize * 2.0 * c.w) / uView;
    // the whole pin has the depth of its foot; pull it a little forward so the ground it stands on
    // does not cut it
    c.z -= 0.0008 * c.w;
    gl_Position = c;
    vUv = aUv;
    // a "far marker" (w = the size of the thing in metres) shows only while the thing itself is small on screen
    float a = aCorner.w;
    if (a > 1.5) {
        float px = a * uFar.x / max(c.w, 0.01);
        a = 1.0 - smoothstep(uFar.y * 0.8, uFar.y * 1.3, px);
    }
    vA = a;
}
"""

        private const val FS = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vUv;
varying float vA;
void main() {
    gl_FragColor = texture2D(uTex, vUv) * vA;
}
"""
    }
}
