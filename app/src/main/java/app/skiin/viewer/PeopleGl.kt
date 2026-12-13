package app.skiin.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The markers of the REAL people on the map (this phone and every friend / other device).
 *
 * The characters are true size now, so from any distance that shows more than one piste a person is a
 * few pixels. What finds him is a marker of constant size on screen:
 *
 *  - far: a round bubble in the colour of his jacket with his initial, on a short stem that ends in a
 *    dot at the exact spot on the snow, the name on a small tag next to it when there is room.
 *    "Me" has an ice-blue ring, is a little bigger and always drawn on top;
 *  - close (the figure itself is clearly visible): the bubble shrinks away into a small name chip
 *    above the head - one continuous transition driven by the height of the figure on screen;
 *  - several people within a few dp: one bubble (me, or else the nearest) with a "+2" badge, which
 *    opens up again when zooming in;
 *  - outside the picture: a small bubble at the edge of the screen with an arrow towards the person;
 *  - behind a ridge: dimmed, never hidden; an old position: faded.
 *
 * Everything is painted once into one bitmap (Canvas, so any script works) when the list of people
 * changes ([prepare], any thread) and drawn as screen-aligned quads without the depth test in the
 * very frame that draws the scene, so nothing lags behind the camera. [flush] also reports where each
 * marker is, for taps (at least 48 dp).
 */
internal class PeopleGl {

    /** One person of the atlas. [color] = the jacket. */
    class Spec(val deviceId: String, val name: String, val color: Int, val isSelf: Boolean)

    private class Sprite(val x: Int, val y: Int, val w: Int, val h: Int)

    private class Atlas(
        val bmp: Bitmap, val ids: Array<String>, val self: BooleanArray,
        val bubble: Array<Sprite>, val tag: Array<Sprite>, val chip: Array<Sprite>,
        val badge: Array<Sprite>, val dot: Sprite, val white: Sprite, val glass: Sprite,
        val density: Float,
    )

    @Volatile
    private var pending: Atlas? = null
    private var atlas: Atlas? = null
    private var live: Atlas? = null

    private var prog = 0
    private var aPos = -1
    private var aUv = -1
    private var uTex = -1
    private var texId = 0

    private val quad = FloatArray(MAX_QUADS * 6 * 5)
    private val buf: FloatBuffer = GlUtil.floatBuffer(MAX_QUADS * 6 * 5)
    private var q = 0

    // ---- per frame: the people as the renderer reports them (in its order)
    private val row = IntArray(MAX)
    private val gx = FloatArray(MAX)
    private val gy = FloatArray(MAX)
    private val cwv = FloatArray(MAX)
    private val hPx = FloatArray(MAX)
    private val dist = FloatArray(MAX)
    private val dim = FloatArray(MAX)
    private val stale = BooleanArray(MAX)
    private var n = 0

    // ---- per person, smoothed over time (index = row of the atlas)
    private val lead = FloatArray(MAX) { 1f }
    private val hidden = FloatArray(MAX)
    private val seen = BooleanArray(MAX)

    private val order = IntArray(MAX)
    private val cluster = IntArray(MAX)
    private val members = IntArray(MAX)
    private val bx = FloatArray(MAX)
    private val by = FloatArray(MAX)
    private val placed = FloatArray(MAX * 3 * 4)
    private var np = 0

    /** True while a marker is still easing towards its place: the caller should draw another frame. */
    var animating = false
        private set

    fun prepare(specs: List<Spec>, density: Float) {
        val list = if (specs.size > MAX) specs.subList(0, MAX) else specs
        try {
            pending = paint(list, density)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "people atlas failed: $t")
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
        live = null
        if (pending == null) pending = atlas
    }

    /** GL thread, once per frame, before the [add] calls. */
    fun begin() {
        n = 0
        val p = pending ?: return
        pending = null
        // (the smoothed states belong to the rows of the old atlas)
        val old = atlas
        if (old == null || !old.ids.contentEquals(p.ids)) {
            lead.fill(1f)
            hidden.fill(0f)
            seen.fill(false)
        }
        atlas = p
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
            live = p
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "people upload failed: $t")
        }
    }

    /**
     * One person: the pixel of the spot he stands on ([px], [py], y down) and the clip-space w of
     * that spot ([cw] <= 0 = behind the camera, then px / py only give the direction), the height of
     * his figure on screen, his distance, how hidden he is ([occluded]: 0 = in plain view, 1 = behind a
     * ridge) and whether his position is old ([isStale]) - both dim the marker.
     */
    fun add(deviceId: String, px: Float, py: Float, cw: Float, figurePx: Float, distance: Float, occluded: Float, isStale: Boolean) {
        if (n >= MAX) return
        var r = -1
        val a = live
        if (a != null) for (i in a.ids.indices) if (a.ids[i] == deviceId) { r = i; break }
        row[n] = r
        gx[n] = px; gy[n] = py; cwv[n] = cw
        hPx[n] = figurePx; dist[n] = distance
        dim[n] = max(occluded, if (isStale) STALE_DIM else 0f)
        stale[n] = isStale
        n++
    }

    /**
     * Lays the markers out and draws them. [rects] receives left, top, right, bottom of the tap area
     * of every person in the order of the [add] calls (zeros = none) and [kinds] what a tap there
     * means ([KIND_NONE] ..). Expects blending off; restores depth test on, depth writes on, blending off.
     */
    fun flush(
        viewW: Int, viewH: Int, density: Float, safeTop: Float, safeBottom: Float, showNames: Boolean, dt: Float,
        rects: FloatArray, kinds: IntArray, edges: Boolean = true,
    ) {
        animating = false
        java.util.Arrays.fill(rects, 0, min(rects.size, n * 4), 0f)
        java.util.Arrays.fill(kinds, 0, min(kinds.size, n), KIND_NONE)
        val a = live
        if (n == 0 || a == null || prog == 0 || texId == 0 || aPos < 0 || aUv < 0) return
        q = 0
        np = 0
        val d = density
        val ease = (dt / EASE_S).coerceIn(0.02f, 1f)
        val closeLo = CLOSE_FROM_DP * d
        val closeHi = CLOSE_TO_DP * d

        // most important first: me, then the nearest
        for (i in 0 until n) order[i] = i
        for (i in 0 until n) {
            var b = i
            for (j in i + 1 until n) if (key(a, order[j]) < key(a, order[b])) b = j
            val t = order[i]; order[i] = order[b]; order[b] = t
        }

        // ---- who is in the picture, and where his bubble would sit
        val pointer = POINTER_DP * d
        for (k in 0 until n) {
            val i = order[k]
            cluster[i] = -1
            members[i] = 0
            if (row[i] < 0) continue
            val on = cwv[i] > 0.01f && gx[i] >= -4f && gx[i] <= viewW + 4f && gy[i] >= -4f && gy[i] <= viewH + 4f
            if (!on) { cluster[i] = -2; continue }
            val sp = a.bubble[row[i]]
            bx[i] = gx[i]
            // (the stem stands on the spot; from the middle distance on it starts above the head)
            by[i] = gy[i] - min(hPx[i], closeHi) * 1.04f - STEM_DP * d - pointer - (sp.h - pointer) / 2f
        }
        // ---- people within a few dp of each other share one bubble
        val joinR = JOIN_DP * d
        for (k in 0 until n) {
            val i = order[k]
            if (cluster[i] != -1) continue
            var into = -1
            // (close up nobody is merged: the figures themselves tell them apart)
            if (hPx[i] < closeLo) {
                for (m in 0 until k) {
                    val j = order[m]
                    if (cluster[j] != j || hPx[j] >= closeLo) continue
                    val ex = bx[j] - bx[i]
                    val ey = by[j] - by[i]
                    if (ex * ex + ey * ey < joinR * joinR) { into = j; break }
                }
            }
            if (into >= 0) {
                cluster[i] = into
                members[into]++
            } else {
                cluster[i] = i
                members[i] = 1
            }
        }
        // ---- ease the states
        for (k in 0 until n) {
            val i = order[k]
            val r = row[i]
            if (r < 0) continue
            val wantLead = if (cluster[i] == i || cluster[i] == -2) 1f else 0f
            if (!seen[r]) {
                seen[r] = true
                lead[r] = wantLead
                hidden[r] = dim[i]
            } else {
                lead[r] += (wantLead - lead[r]) * ease
                hidden[r] += (dim[i] - hidden[r]) * ease
                if (abs(wantLead - lead[r]) > 0.01f || abs(dim[i] - hidden[r]) > 0.01f) animating = true
            }
        }

        // ---- far to near, me last: stems and bubbles
        for (k in n - 1 downTo 0) {
            val i = order[k]
            val r = row[i]
            if (r < 0 || cluster[i] == -2) continue
            val sp = a.bubble[r]
            val close = smooth((hPx[i] - closeLo) / (closeHi - closeLo))
            val vis = lead[r] * (1f - close)
            val alpha = (1f - DIM_BY * hidden[r])
            if (vis > 0.02f) {
                val s = 0.55f + 0.45f * vis
                val w = sp.w * s
                val h = sp.h * s
                val top = by[i] - (sp.h - pointer) / 2f + (sp.h - h) * 0.5f + (1f - vis) * pointer
                val tipY = top + h - a.density * SHADOW_DP * s
                // the stem from the tip of the bubble down to the spot, and the dot on the snow
                val headY = gy[i] - min(hPx[i], closeHi) * 1.04f
                if (cluster[i] == i) {
                    val sw = max(1f, STEM_W_DP * d)
                    if (gy[i] - tipY > 1f) sprite(a.white, gx[i] - sw / 2f, tipY - 1f, sw, (if (hPx[i] > 6f * d) headY else gy[i]) - tipY + 1f, alpha * vis * 0.9f, viewW, viewH)
                    if (hPx[i] < 6f * d) {
                        val ds = a.dot.w.toFloat()
                        sprite(a.dot, gx[i] - ds / 2f, gy[i] - ds / 2f, ds, ds, alpha * vis, viewW, viewH)
                    }
                }
                val left = Math.round(bx[i] - w / 2f).toFloat()
                sprite(sp, left, top, w, h, alpha * vis, viewW, viewH)
                if (cluster[i] == i) {
                    // (the disc itself, without the soft shadow around it)
                    val sh = SHADOW_DP * d * 0.8f
                    remember(left + sh, top + sh, left + w - sh, top + h - sh)
                    val half = max(TAP_DP * d / 2f, w / 2f)
                    val o = i * 4
                    if (o + 3 < rects.size) {
                        rects[o] = bx[i] - half
                        rects[o + 1] = min(top, gy[i] - TAP_DP * d)
                        rects[o + 2] = bx[i] + half
                        rects[o + 3] = max(gy[i] + 6f * d, top + TAP_DP * d)
                        kinds[i] = if (members[i] > 1) KIND_CLUSTER else KIND_PERSON
                    }
                    if (members[i] > 1) {
                        val bs = a.badge[min(members[i] - 1, a.badge.size) - 1]
                        sprite(bs, left + w - bs.w * 0.78f, top - bs.h * 0.18f, bs.w.toFloat(), bs.h.toFloat(), alpha, viewW, viewH)
                    }
                }
            }
        }
        // ---- the names: a tag next to the bubble (far) or a chip above the head (close), most important first
        for (k in 0 until n) {
            val i = order[k]
            val r = row[i]
            if (r < 0 || cluster[i] != i) continue
            val close = smooth((hPx[i] - closeLo) / (closeHi - closeLo))
            val alpha = (1f - DIM_BY * hidden[r])
            if (close > 0.02f) {
                val sp = a.chip[r]
                val l = Math.round(gx[i] - sp.w / 2f).toFloat()
                val t = Math.round(gy[i] - hPx[i] * 1.04f - CHIP_GAP_DP * d - sp.h).toFloat()
                if (showNames && free(l, t, l + sp.w, t + sp.h, 3f * d)) {
                    remember(l, t, l + sp.w, t + sp.h)
                    sprite(sp, l, t, sp.w.toFloat(), sp.h.toFloat(), alpha * close, viewW, viewH)
                    val o = i * 4
                    if (close >= 0.5f && o + 3 < rects.size) {
                        // (the figure itself is added by the caller)
                        val half = max(TAP_DP * d / 2f, sp.w / 2f)
                        rects[o] = gx[i] - half; rects[o + 1] = min(t, gy[i] - TAP_DP * d)
                        rects[o + 2] = gx[i] + half; rects[o + 3] = gy[i] + 6f * d
                        kinds[i] = KIND_PERSON
                    }
                }
            }
            if (close < 0.98f && showNames && lead[r] > 0.6f && members[i] == 1) {
                val sp = a.tag[r]
                val bs = a.bubble[r]
                val cy = by[i]
                val t = Math.round(cy - sp.h / 2f).toFloat()
                var l = Math.round(bx[i] + bs.w / 2f - SHADOW_DP * d + TAG_GAP_DP * d).toFloat()
                var ok = l + sp.w <= viewW - 4f * d && free(l, t, l + sp.w, t + sp.h, 0f)
                if (!ok) {
                    l = Math.round(bx[i] - bs.w / 2f + SHADOW_DP * d - TAG_GAP_DP * d - sp.w).toFloat()
                    ok = l >= 4f * d && free(l, t, l + sp.w, t + sp.h, 0f)
                }
                if (ok) {
                    remember(l, t, l + sp.w, t + sp.h)
                    sprite(sp, l, t, sp.w.toFloat(), sp.h.toFloat(), alpha * (1f - close) * lead[r], viewW, viewH)
                    val o = i * 4
                    if (o + 3 < rects.size && kinds[i] != KIND_NONE) {
                        rects[o] = min(rects[o], l)
                        rects[o + 2] = max(rects[o + 2], l + sp.w)
                    }
                }
            }
        }
        // ---- people outside the picture: a small bubble on the edge, an arrow towards them
        val inset = EDGE_INSET_DP * d
        val left = inset
        val right = viewW - inset
        val top = safeTop + inset
        val bottom = viewH - safeBottom - inset
        val mx = viewW / 2f
        val my = (top + bottom) / 2f
        if (edges && right > left && bottom > top) {
            for (k in 0 until n) {
                val i = order[k]
                val r = row[i]
                if (r < 0 || cluster[i] != -2) continue
                var ux = gx[i] - mx
                var uy = gy[i] - my
                // (behind the camera the projection is mirrored)
                if (cwv[i] <= 0.01f) { ux = -ux; uy = -uy }
                val ul = sqrt(ux * ux + uy * uy)
                if (ul < 1e-3f) { ux = 0f; uy = 1f } else { ux /= ul; uy /= ul }
                // where the ray from the middle of the map leaves the inset frame
                var s = Float.MAX_VALUE
                if (ux > 1e-4f) s = min(s, (right - mx) / ux) else if (ux < -1e-4f) s = min(s, (left - mx) / ux)
                if (uy > 1e-4f) s = min(s, (bottom - my) / uy) else if (uy < -1e-4f) s = min(s, (top - my) / uy)
                var ex = mx + ux * s
                var ey = my + uy * s
                val sp = a.bubble[r]
                val pointerH = POINTER_DP * d
                val size = (sp.h - pointerH) * EDGE_SCALE
                // slide along the edge until it does not sit on another one: one step this way, one
                // that way, two this way ... (in a corner only one way is open)
                val ex0 = ex
                val ey0 = ey
                val alongY = abs(ux) > abs(uy)
                var tries = 0
                while (tries < 8 && !free(ex - size / 2f, ey - size / 2f, ex + size / 2f, ey + size / 2f, 2f * d)) {
                    tries++
                    val step = size * 1.05f * ((tries + 1) / 2) * (if (tries % 2 == 1) 1f else -1f)
                    if (alongY) ey = (ey0 + step).coerceIn(top, bottom) else ex = (ex0 + step).coerceIn(left, right)
                }
                remember(ex - size / 2f, ey - size / 2f, ex + size / 2f, ey + size / 2f)
                // (out of the picture there is no "behind a ridge": only an old position dims it)
                val alpha = (if (stale[i]) 1f - DIM_BY * STALE_DIM else 1f) * 0.96f
                // a dark glass disc with a nose towards the person, and on it the round part of his
                // bubble (the pointer of the bubble itself would point the wrong way)
                rotated(a.glass, ex, ey, ux, uy, alpha, viewW, viewH)
                val w = sp.w * EDGE_SCALE
                spriteUv(sp, 0f, 0f, 1f, (sp.h - pointerH) / sp.h, ex - w / 2f, ey - size / 2f, w, size, alpha, viewW, viewH)
                val o = i * 4
                if (o + 3 < rects.size) {
                    val half = TAP_DP * d / 2f
                    rects[o] = ex - half; rects[o + 1] = ey - half; rects[o + 2] = ex + half; rects[o + 3] = ey + half
                    kinds[i] = KIND_EDGE
                }
            }
        }
        if (q == 0) return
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
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 20, buf)
        buf.position(2)
        GLES20.glVertexAttribPointer(aUv, 3, GLES20.GL_FLOAT, false, 20, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, q / 5)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun key(a: Atlas, i: Int): Float = if (row[i] >= 0 && a.self[row[i]]) -1f else dist[i]

    private fun smooth(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    private fun remember(l: Float, t: Float, r: Float, b: Float) {
        if (np * 4 + 3 >= placed.size) return
        placed[np * 4] = l; placed[np * 4 + 1] = t; placed[np * 4 + 2] = r; placed[np * 4 + 3] = b
        np++
    }

    private fun free(l: Float, t: Float, r: Float, b: Float, margin: Float): Boolean {
        for (p in 0 until np) {
            val o = p * 4
            if (l < placed[o + 2] + margin && r > placed[o] - margin && t < placed[o + 3] + margin && b > placed[o + 1] - margin) return false
        }
        return true
    }

    private fun sprite(s: Sprite, l: Float, t: Float, w: Float, h: Float, alpha: Float, viewW: Int, viewH: Int) =
        spriteUv(s, 0f, 0f, 1f, 1f, l, t, w, h, alpha, viewW, viewH)

    private fun spriteUv(
        s: Sprite, fu0: Float, fv0: Float, fu1: Float, fv1: Float, l: Float, t: Float, w: Float, h: Float, alpha: Float,
        viewW: Int, viewH: Int,
    ) {
        val a = live ?: return
        if (q + 30 > quad.size || alpha <= 0.004f) return
        val x0 = l / viewW * 2f - 1f
        val x1 = (l + w) / viewW * 2f - 1f
        val y0 = 1f - t / viewH * 2f
        val y1 = 1f - (t + h) / viewH * 2f
        val u0 = (s.x + s.w * fu0) / a.bmp.width
        val u1 = (s.x + s.w * fu1) / a.bmp.width
        val v0 = (s.y + s.h * fv0) / a.bmp.height
        val v1 = (s.y + s.h * fv1) / a.bmp.height
        put(x0, y0, u0, v0, alpha); put(x1, y0, u1, v0, alpha); put(x1, y1, u1, v1, alpha)
        put(x0, y0, u0, v0, alpha); put(x1, y1, u1, v1, alpha); put(x0, y1, u0, v1, alpha)
    }

    /** A sprite centred on (cx, cy) and turned so that its +x axis points along (ux, uy). */
    private fun rotated(s: Sprite, cx: Float, cy: Float, ux: Float, uy: Float, alpha: Float, viewW: Int, viewH: Int) {
        val a = live ?: return
        if (q + 30 > quad.size) return
        val hw = s.w / 2f
        val hh = s.h / 2f
        val u0 = s.x.toFloat() / a.bmp.width
        val u1 = (s.x + s.w).toFloat() / a.bmp.width
        val v0 = s.y.toFloat() / a.bmp.height
        val v1 = (s.y + s.h).toFloat() / a.bmp.height
        fun px(lx: Float, ly: Float): Float = (cx + ux * lx - uy * ly) / viewW * 2f - 1f
        fun py(lx: Float, ly: Float): Float = 1f - (cy + uy * lx + ux * ly) / viewH * 2f
        put(px(-hw, -hh), py(-hw, -hh), u0, v0, alpha); put(px(hw, -hh), py(hw, -hh), u1, v0, alpha); put(px(hw, hh), py(hw, hh), u1, v1, alpha)
        put(px(-hw, -hh), py(-hw, -hh), u0, v0, alpha); put(px(hw, hh), py(hw, hh), u1, v1, alpha); put(px(-hw, hh), py(-hw, hh), u0, v1, alpha)
    }

    private fun put(x: Float, y: Float, u: Float, v: Float, alpha: Float) {
        quad[q] = x; quad[q + 1] = y; quad[q + 2] = u; quad[q + 3] = v; quad[q + 4] = alpha
        q += 5
    }

    // ------------------------------------------------------------------ painting

    private fun paint(list: List<Spec>, density: Float): Atlas {
        val d = density
        val gap = 2
        val shadow = SHADOW_DP * d
        val pointer = POINTER_DP * d
        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = 0xFFF2F6FC.toInt()
            textSize = TEXT_DP * d
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val maxText = MAX_TEXT_DP * d
        val names = Array(list.size) { i ->
            var s = list[i].name.trim().ifEmpty { "?" }
            if (text.measureText(s) > maxText) {
                while (s.length > 1 && text.measureText("$s…") > maxText) s = s.substring(0, s.length - 1)
                s = "$s…"
            }
            s
        }
        val chipH = ceil(CHIP_H_DP * d).toInt()
        val pad = CHIP_PAD_DP * d
        val dotD = CHIP_DOT_DP * d
        // ---- sizes, packed on shelves
        val w = 512
        var x = 0
        var y = 0
        var shelf = 0
        fun place(sw: Int, sh: Int): Sprite {
            if (x + sw + gap > w) { x = 0; y += shelf + gap; shelf = 0 }
            val s = Sprite(x, y, sw, sh)
            x += sw + gap
            if (sh > shelf) shelf = sh
            return s
        }
        val bubble = Array(list.size) { i ->
            val dia = (if (list[i].isSelf) BUBBLE_ME_DP else BUBBLE_DP) * d
            val side = ceil(dia + 2f * shadow).toInt()
            place(side, ceil(dia + 2f * shadow + pointer).toInt())
        }
        val tag = Array(list.size) { i -> place(ceil(pad * 2f + text.measureText(names[i])).toInt() + 2, chipH) }
        val chip = Array(list.size) { i -> place(ceil(pad + dotD + CHIP_GAP_IN_DP * d + text.measureText(names[i]) + pad * 1.15f).toInt() + 2, chipH) }
        val badgeSide = ceil(BADGE_DP * d).toInt() + 2
        val badge = Array(9) { place(badgeSide, badgeSide) }
        val dotSide = ceil(GROUND_DOT_DP * d).toInt() + 2
        val dot = place(dotSide, dotSide)
        val white = place(4, 4)
        // the plate of an edge marker: big enough for the scaled-down bubble plus a nose on its +x side
        val edgeDisc = BUBBLE_ME_DP * EDGE_SCALE * d * 0.5f + EDGE_RIM_DP * d
        val glassSide = ceil((edgeDisc + EDGE_NOSE_DP * d) * 2f).toInt() + 4
        val glass = place(glassSide, glassSide)
        val h = y + shelf + gap
        val bmp = Bitmap.createBitmap(w, max(8, h), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val r = RectF()
        val fm = text.fontMetrics
        val initial = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        for (i in list.indices) {
            val s = list[i]
            val jacket = s.color or (0xFF shl 24)
            // ---- the bubble: shadow, ring with a pointer, disc in the colour of the jacket, the initial
            val b = bubble[i]
            val dia = (if (s.isSelf) BUBBLE_ME_DP else BUBBLE_DP) * d
            val rad = dia / 2f
            val cx = b.x + b.w / 2f
            val cy = b.y + shadow + rad
            val ring = if (s.isSelf) ACCENT else 0xFFFFFFFF.toInt()
            val pin = Path().apply {
                addCircle(cx, cy, rad, Path.Direction.CW)
                moveTo(cx - rad * 0.42f, cy + rad * 0.86f)
                lineTo(cx, cy + rad + pointer)
                lineTo(cx + rad * 0.42f, cy + rad * 0.86f)
                close()
            }
            fill.shader = null
            fill.color = ring
            fill.setShadowLayer(shadow * 0.75f, 0f, shadow * 0.3f, 0x73000A1E)
            c.drawPath(pin, fill)
            fill.clearShadowLayer()
            if (s.isSelf) {
                // a fine dark line inside the blue ring keeps it apart from a blue jacket
                fill.color = 0xFF0C1424.toInt()
                c.drawCircle(cx, cy, rad - RING_ME_DP * d + 0.8f * d, fill)
            }
            val inner = rad - (if (s.isSelf) RING_ME_DP else RING_DP) * d
            fill.color = jacket
            c.drawCircle(cx, cy, inner, fill)
            fill.shader = RadialGradient(
                cx - inner * 0.35f, cy - inner * 0.45f, inner * 1.5f,
                intArrayOf(0x52FFFFFF, 0x00FFFFFF, 0x24000000), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawCircle(cx, cy, inner, fill)
            fill.shader = null
            val lum = (0.299f * ((jacket shr 16) and 0xFF) + 0.587f * ((jacket shr 8) and 0xFF) + 0.114f * (jacket and 0xFF)) / 255f
            initial.color = if (lum > 0.62f) 0xFF0C1424.toInt() else 0xFFFFFFFF.toInt()
            initial.textSize = inner * 1.12f
            val letter = firstLetter(s.name)
            val ifm = initial.fontMetrics
            c.drawText(letter, cx, cy - (ifm.ascent + ifm.descent) / 2f, initial)
            // ---- the name tag (next to the bubble) and the chip (above the head, with the colour dot)
            for (kind in 0 until 2) {
                val sp = if (kind == 0) tag[i] else chip[i]
                val inset = d * 0.75f
                r.set(sp.x + inset, sp.y + inset, sp.x + sp.w - inset, sp.y + sp.h - inset)
                fill.color = if (s.isSelf) 0xF2102338.toInt() else 0xE60C1424.toInt()
                c.drawRoundRect(r, sp.h / 2f, sp.h / 2f, fill)
                stroke.strokeWidth = if (s.isSelf) d * 1.4f else d
                stroke.color = if (s.isSelf) ACCENT else 0x3DFFFFFF
                c.drawRoundRect(r, sp.h / 2f, sp.h / 2f, stroke)
                val base = sp.y + sp.h / 2f - (fm.ascent + fm.descent) / 2f
                if (kind == 0) {
                    c.drawText(names[i], sp.x + pad, base, text)
                } else {
                    fill.color = jacket
                    c.drawCircle(sp.x + pad + dotD / 2f, sp.y + sp.h / 2f, dotD / 2f, fill)
                    c.drawText(names[i], sp.x + pad + dotD + CHIP_GAP_IN_DP * d, base, text)
                }
            }
        }
        // ---- "+1" .. "+9": how many more people share a bubble
        val small = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = BADGE_TEXT_DP * d
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val sfm = small.fontMetrics
        for (k in badge.indices) {
            val sp = badge[k]
            val cx = sp.x + sp.w / 2f
            val cy = sp.y + sp.h / 2f
            fill.color = 0xFF0C1424.toInt()
            c.drawCircle(cx, cy, sp.w / 2f - 1f, fill)
            stroke.strokeWidth = d * 1.2f
            stroke.color = 0xFFFFFFFF.toInt()
            c.drawCircle(cx, cy, sp.w / 2f - 1f - d * 0.6f, stroke)
            c.drawText("+" + (k + 1), cx, cy - (sfm.ascent + sfm.descent) / 2f, small)
        }
        // ---- the plate of an edge marker: dark glass with a nose (along +x) in ice blue: "this way"
        run {
            val cx = glass.x + glass.w / 2f
            val cy = glass.y + glass.h / 2f
            val nose = EDGE_NOSE_DP * d
            val plate = Path().apply {
                addCircle(cx, cy, edgeDisc, Path.Direction.CW)
                moveTo(cx + edgeDisc * 0.80f, cy - edgeDisc * 0.56f)
                lineTo(cx + edgeDisc + nose, cy)
                lineTo(cx + edgeDisc * 0.80f, cy + edgeDisc * 0.56f)
                close()
            }
            fill.color = 0xF00C1424.toInt()
            c.drawPath(plate, fill)
            val tip = Path().apply {
                moveTo(cx + edgeDisc + nose * 0.10f, cy - nose * 0.66f)
                lineTo(cx + edgeDisc + nose, cy)
                lineTo(cx + edgeDisc + nose * 0.10f, cy + nose * 0.66f)
                close()
            }
            fill.color = ACCENT
            c.drawPath(tip, fill)
        }
        // ---- the dot on the snow at the foot of a stem
        run {
            val sp = dot
            val cx = sp.x + sp.w / 2f
            val cy = sp.y + sp.h / 2f
            fill.color = 0xFF0C1424.toInt()
            c.drawCircle(cx, cy, GROUND_DOT_DP * d / 2f, fill)
            fill.color = 0xFFFFFFFF.toInt()
            c.drawCircle(cx, cy, GROUND_DOT_DP * d / 2f - d, fill)
        }
        fill.color = 0xFFFFFFFF.toInt()
        c.drawRect(white.x.toFloat(), white.y.toFloat(), (white.x + white.w).toFloat(), (white.y + white.h).toFloat(), fill)
        // (the stem samples the middle of the white block)
        val w1 = Sprite(white.x + 1, white.y + 1, 2, 2)
        return Atlas(
            bmp, Array(list.size) { list[it].deviceId }, BooleanArray(list.size) { list[it].isSelf },
            bubble, tag, chip, badge, dot, w1, glass, d,
        )
    }

    private fun firstLetter(name: String): String {
        val t = name.trim()
        if (t.isEmpty()) return "?"
        val cp = t.codePointAt(0)
        return String(Character.toChars(cp)).uppercase()
    }

    companion object {
        const val MAX = 24
        const val KIND_NONE = 0
        const val KIND_PERSON = 1
        const val KIND_CLUSTER = 2
        const val KIND_EDGE = 3

        private const val MAX_QUADS = MAX * 8

        /** The bubble gives way to the name chip while the figure grows from .. to this height (dp). */
        const val CLOSE_FROM_DP = 26f
        const val CLOSE_TO_DP = 46f

        private const val BUBBLE_DP = 30f
        private const val BUBBLE_ME_DP = 36f
        private const val RING_DP = 2.2f
        private const val RING_ME_DP = 3.2f
        private const val SHADOW_DP = 5f
        private const val POINTER_DP = 5f
        private const val STEM_DP = 9f
        private const val STEM_W_DP = 1.4f
        private const val GROUND_DOT_DP = 6f
        private const val JOIN_DP = 26f
        private const val TAP_DP = 48f
        private const val EDGE_INSET_DP = 26f
        private const val EDGE_SCALE = 0.72f
        private const val EDGE_RIM_DP = 2.5f
        private const val EDGE_NOSE_DP = 6f
        private const val BADGE_DP = 17f
        private const val BADGE_TEXT_DP = 9.5f
        private const val CHIP_H_DP = 22f
        private const val TEXT_DP = 11.5f
        private const val CHIP_PAD_DP = 7f
        private const val CHIP_DOT_DP = 6f
        private const val CHIP_GAP_IN_DP = 5f
        private const val CHIP_GAP_DP = 5f
        private const val TAG_GAP_DP = 3f
        private const val MAX_TEXT_DP = 110f
        private const val DIM_BY = 0.55f
        /** How much of the dimming of "behind a ridge" an old position gets. */
        private const val STALE_DIM = 0.6f
        private const val EASE_S = 0.14f
        private const val ACCENT = 0xFF5CC6FA.toInt()

        private const val VS = """
attribute vec2 aPos;
attribute vec3 aUv;
varying vec3 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val FS = """
precision mediump float;
uniform sampler2D uTex;
varying vec3 vUv;
void main() {
    gl_FragColor = texture2D(uTex, vUv.xy) * vUv.z;
}
"""
    }
}
