package app.skiin.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Name chips above the characters: a small dark-glass pill with the colour dot of the device and its
 * name, always the same size on screen and always upright.
 *
 * The chips are painted once into a bitmap (Canvas text, so Hebrew and any other script just work)
 * whenever the list of names changes ([prepare], any thread) and drawn as screen-aligned quads in
 * the very frame that draws the characters, so a chip never lags behind its figure.
 *
 * They never pile up: chips are placed in order of importance (this phone first, then the nearest
 * ones) and a chip that would cover one already placed is simply left out for that frame; the
 * figure itself stays visible and can still be tapped.
 */
internal class LabelGl {

    /** One chip of the atlas. */
    class Spec(val deviceId: String, val name: String, val color: Int, val isSelf: Boolean)

    private class Atlas(val bmp: Bitmap, val ids: Array<String>, val widths: IntArray, val rowH: Int)

    @Volatile
    private var pending: Atlas? = null

    private var prog = 0
    private var aPos = -1
    private var aUv = -1
    private var uTex = -1
    private var texId = 0
    private var ids: Array<String> = emptyArray()
    private var widths = IntArray(0)
    private var rowH = 1
    private var atlasW = 1
    private var atlasH = 1
    /** Kept for a lost context. */
    private var atlas: Atlas? = null

    private var buf: FloatBuffer = GlUtil.floatBuffer(MAX * 6 * 4)
    private val quad = FloatArray(MAX * 6 * 4)
    private var count = 0

    // per-frame candidates
    private val cRow = IntArray(MAX)
    private val cX = FloatArray(MAX)
    private val cY = FloatArray(MAX)
    private val cKey = FloatArray(MAX)
    private var cN = 0
    private val placed = FloatArray(MAX * 4)
    private val order = IntArray(MAX)

    /**
     * Paints the chips. [density] = pixels per dp. Safe on any thread; the texture is replaced at the
     * start of the next frame.
     */
    fun prepare(specs: List<Spec>, density: Float) {
        val list = if (specs.size > MAX) specs.subList(0, MAX) else specs
        if (list.isEmpty()) {
            pending = Atlas(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888), emptyArray(), IntArray(0), 1)
            return
        }
        try {
            val h = ceil(CHIP_H_DP * density).toInt()
            val pad = PAD_DP * density
            val dot = DOT_DP * density
            val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = 0xFFF2F6FC.toInt()
                textSize = TEXT_DP * density
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val maxText = MAX_TEXT_DP * density
            val names = Array(list.size) { i ->
                var n = list[i].name.trim().ifEmpty { "?" }
                if (text.measureText(n) > maxText) {
                    while (n.length > 1 && text.measureText("$n…") > maxText) n = n.substring(0, n.length - 1)
                    n = "$n…"
                }
                n
            }
            val widths = IntArray(list.size) { i -> ceil(pad + dot + GAP_DP * density + text.measureText(names[i]) + pad * 1.15f).toInt() + 2 }
            val w = max(8, widths.max())
            val bmp = Bitmap.createBitmap(w, (h + ROW_GAP) * list.size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val r = RectF()
            val fm = text.fontMetrics
            for (i in list.indices) {
                val s = list[i]
                val top = (i * (h + ROW_GAP)).toFloat()
                val inset = density * 0.75f
                r.set(inset, top + inset, widths[i] - inset, top + h - inset)
                fill.color = if (s.isSelf) 0xF2102338.toInt() else 0xE60C1424.toInt()
                c.drawRoundRect(r, h / 2f, h / 2f, fill)
                stroke.strokeWidth = if (s.isSelf) density * 1.4f else density
                stroke.color = if (s.isSelf) 0xFF5CC6FA.toInt() else 0x3DFFFFFF
                c.drawRoundRect(r, h / 2f, h / 2f, stroke)
                // the colour dot first (on the left), then the name
                fill.color = s.color or (0xFF shl 24)
                c.drawCircle(pad + dot / 2f, top + h / 2f, dot / 2f, fill)
                c.drawText(names[i], pad + dot + GAP_DP * density, top + h / 2f - (fm.ascent + fm.descent) / 2f, text)
            }
            pending = Atlas(bmp, Array(list.size) { list[it].deviceId }, widths, h)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "label atlas failed: $t")
        }
    }

    fun onSurfaceCreated() {
        prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aUv = GLES20.glGetAttribLocation(prog, "aUv")
            uTex = GLES20.glGetUniformLocation(prog, "uTex")
        }
        texId = 0
        // the old texture died with its context: upload the last atlas again
        if (pending == null) pending = atlas
    }

    /** GL thread, once per frame, before the [add] calls. */
    fun begin() {
        cN = 0
        val p = pending ?: return
        pending = null
        atlas = p
        ids = p.ids
        widths = p.widths
        rowH = p.rowH
        atlasW = p.bmp.width
        atlasH = p.bmp.height
        try {
            if (texId == 0) {
                val t = IntArray(1)
                GLES20.glGenTextures(1, t, 0)
                texId = t[0]
            }
            if (texId == 0) return
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, p.bmp, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "label upload failed: $t")
        }
    }

    /**
     * The chip of [deviceId] wants to sit centred above the pixel ([px], [py]) (y down, the top of the
     * head). [key] orders the chips: smaller = more important.
     */
    fun add(deviceId: String, px: Float, py: Float, key: Float) {
        if (cN >= MAX) return
        var row = -1
        for (i in ids.indices) if (ids[i] == deviceId) { row = i; break }
        // (kept even without a chip, so that the rectangles stay in the order of the calls)
        cRow[cN] = row
        cX[cN] = px
        cY[cN] = py
        cKey[cN] = key
        cN++
    }

    /**
     * Places and draws the chips of this frame. Expects blending off; draws without the depth test
     * (a name is never hidden by a ridge) and restores depth test on, depth writes on, blending off.
     * [rects], when given, receives left, top, right, bottom (view pixels) of every chip drawn, four
     * floats per chip in the order of the [add] calls (zeros for a chip that was left out).
     */
    fun flush(viewW: Int, viewH: Int, density: Float, rects: FloatArray?) {
        val n = cN
        if (rects != null) java.util.Arrays.fill(rects, 0, min(rects.size, n * 4), 0f)
        if (n == 0 || prog == 0 || texId == 0 || aPos < 0 || aUv < 0) return
        // order by importance (tiny n: selection sort over an index array)
        val order = order
        for (i in 0 until n) order[i] = i
        for (i in 0 until n) {
            var b = i
            for (j in i + 1 until n) if (cKey[order[j]] < cKey[order[b]]) b = j
            val t = order[i]; order[i] = order[b]; order[b] = t
        }
        val gap = GAP_ABOVE_DP * density
        val margin = 3f * density
        var np = 0
        var q = 0
        for (k in 0 until n) {
            val i = order[k]
            if (cRow[i] < 0) continue
            val w = widths[cRow[i]].toFloat()
            val h = rowH.toFloat()
            // whole pixels: the text stays crisp
            val l = Math.round(cX[i] - w / 2f).toFloat()
            val t = Math.round(cY[i] - gap - h).toFloat()
            val r = l + w
            val b = t + h
            if (r < 0f || l > viewW || b < 0f || t > viewH) continue
            var free = true
            for (p in 0 until np) {
                val o = p * 4
                if (l < placed[o + 2] + margin && r > placed[o] - margin && t < placed[o + 3] + margin && b > placed[o + 1] - margin) {
                    free = false
                    break
                }
            }
            if (!free) continue
            placed[np * 4] = l; placed[np * 4 + 1] = t; placed[np * 4 + 2] = r; placed[np * 4 + 3] = b
            np++
            if (rects != null && i * 4 + 3 < rects.size) {
                rects[i * 4] = l; rects[i * 4 + 1] = t; rects[i * 4 + 2] = r; rects[i * 4 + 3] = b
            }
            val x0 = l / viewW * 2f - 1f
            val x1 = r / viewW * 2f - 1f
            val y0 = 1f - t / viewH * 2f
            val y1 = 1f - b / viewH * 2f
            val v0 = (cRow[i] * (rowH + ROW_GAP)).toFloat() / atlasH
            val v1 = (cRow[i] * (rowH + ROW_GAP) + rowH).toFloat() / atlasH
            val u1 = w / atlasW
            q = put(q, x0, y0, 0f, v0)
            q = put(q, x1, y0, u1, v0)
            q = put(q, x1, y1, u1, v1)
            q = put(q, x0, y0, 0f, v0)
            q = put(q, x1, y1, u1, v1)
            q = put(q, x0, y1, 0f, v1)
        }
        count = q / 4
        if (count == 0) return
        buf.clear()
        buf.put(quad, 0, q)
        buf.position(0)
        GLES20.glUseProgram(prog)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aUv)
        buf.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun put(q: Int, x: Float, y: Float, u: Float, v: Float): Int {
        quad[q] = x; quad[q + 1] = y; quad[q + 2] = u; quad[q + 3] = v
        return q + 4
    }

    companion object {
        const val MAX = 24
        private const val CHIP_H_DP = 22f
        private const val TEXT_DP = 11.5f
        private const val PAD_DP = 7f
        private const val DOT_DP = 6f
        private const val GAP_DP = 5f
        private const val MAX_TEXT_DP = 120f
        private const val GAP_ABOVE_DP = 5f
        private const val ROW_GAP = 2

        private const val VS = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val FS = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vUv;
void main() {
    gl_FragColor = texture2D(uTex, vUv);
}
"""
    }
}
