package app.skiin.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.core.content.ContextCompat
import app.skiin.R
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Everything the map editor draws ON TOP of the 3D picture, in screen space: the handles of the
 * selected object, the brush ring, the magnifier above a finger that places or drags something, the
 * quick menu of a long press, the magnet marks of the detected lift lines and the little "pop" when
 * an object appears. It lies exactly over the GL surface and takes no touches itself: the map's
 * gesture handler asks [EditController], which asks this view what is under a finger.
 *
 * World positions are frame metres with the TRUE altitude; [projector] turns them into pixels with the
 * camera of the frame on screen.
 */
internal class EditOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    fun interface Projector {
        /** Writes px, py to [out]; false when the point is behind the camera. */
        fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean
    }

    class Handle(val type: Int, val index: Int, var x: Float, var y: Float, var z: Float, /** drawn this many px above its point */ val lift: Float = 0f) {
        var sx = Float.NaN
        var sy = Float.NaN
    }

    class MenuItem(val id: String, val icon: String, val label: String, val color: Int)

    private class Pop(val x: Float, val y: Float, val z: Float, val t0: Long)

    var projector: Projector? = null

    /** Called at the end of every draw (the controller moves the action bar next to the selection). */
    var onProjected: (() -> Unit)? = null

    /** The surface the magnifier copies from. */
    var loupeSource: SurfaceView? = null

    /** Space at the top / bottom that panels cover (pixels): the quick menu and the loupe stay clear of it. */
    var safeTop = 0f
    var safeBottom = 0f

    private val d = resources.displayMetrics.density
    private val primary = ContextCompat.getColor(context, R.color.skiin_primary)
    private val onPrimary = ContextCompat.getColor(context, R.color.skiin_on_primary)
    private val amber = ContextCompat.getColor(context, R.color.skiin_secondary)
    private val glass = ContextCompat.getColor(context, R.color.skiin_glass)
    private val textColor = ContextCompat.getColor(context, R.color.skiin_text)
    private val bad = ContextCompat.getColor(context, R.color.skiin_bad)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12.5f * d
        color = textColor
        isFakeBoldText = true
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dash = DashPathEffect(floatArrayOf(5f * d, 5f * d), 0f)
    private val p2 = FloatArray(3)
    private val q2 = FloatArray(3)
    private val rect = RectF()
    private val path = Path()
    private val main = Handler(Looper.getMainLooper())

    // ---- handles
    var handles: List<Handle> = emptyList()
        set(value) {
            field = value
            invalidate()
        }
    var activeHandle: Handle? = null
    /** Shown next to the active handle (or over the selection): "+40 m", "moved 50 m" ... */
    var handleLabel: String? = null
    /** Outline of the selection in screen space is drawn by GL; this is only where its anchor is (set by [project]). */
    private var handlesSince = 0L

    // ---- brush ring
    private var ringOn = false
    private var ringX = 0f
    private var ringY = 0f
    private var ringZ = 0f
    private var ringR = 0f
    private var ringErase = false
    private var ringCentreUntil = 0L
    private var ringCentreR = 0f
    /** Unit vector of "screen right" on the ground (set by the controller from the camera heading). */
    var rightX = 1f
    var rightY = 0f
    /** Metres of ground per pixel at the middle of the screen (for the centred size preview). */
    var metresPerPx = 1f

    // ---- target under a finger (placing, dragging a handle)
    private var targetOn = false
    private var targetX = 0f
    private var targetY = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var targetIcon: String? = null
    private var targetSnapped = false
    private var loupe: Bitmap? = null
    private var loupeFresh = false
    private var loupeBusy = false
    private var loupeAt = 0L
    private var loupeCx = 0f
    private var loupeCy = 0f

    // ---- magnets
    /** Detected lift lines (x, y, z triples) to hint at while a lift is being drawn; null = none. */
    var traces: List<FloatArray>? = null
        set(value) {
            field = value
            invalidate()
        }

    /** Points of the shape being tapped out (frame x, y, true z): corner dots and the rubber line to the finger. */
    var draftDots: FloatArray? = null
        set(value) {
            field = value
            invalidate()
        }

    // ---- quick menu
    private var menu: List<MenuItem> = emptyList()
    private var menuX = 0f
    private var menuY = 0f
    private var menuPx = 0f
    private var menuPy = 0f
    private var menuT0 = 0L
    var menuHighlight = -1
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    val menuOpen: Boolean get() = menu.isNotEmpty()

    private val pops = ArrayList<Pop>()

    // ---- "tap here": a finger tapping the middle of the free map while a placing tool waits for its first tap
    private var tapHintT0 = 0L
    var tapHint = false
        set(value) {
            if (field == value) return
            field = value
            tapHintT0 = SystemClock.uptimeMillis()
            invalidate()
        }
    var tapHintText: String? = null

    // ------------------------------------------------------------------ API

    fun setHandles(list: List<Handle>, animate: Boolean) {
        if (animate) handlesSince = SystemClock.uptimeMillis()
        handles = list
    }

    /**
     * Where every handle is DRAWN (sx, sy) with the camera of right now. A size knob is never drawn on
     * top of the move handle: when the object is tiny on screen it is pushed out to a finger's width.
     */
    private fun layoutHandles(pr: Projector) {
        var move: Handle? = null
        for (h in handles) {
            if (!pr.project(h.x, h.y, h.z, p2)) {
                h.sx = Float.NaN
                continue
            }
            h.sx = p2[0]
            h.sy = p2[1] - h.lift
            if (h.type == H_MOVE) move = h
        }
        val m = move ?: return
        if (m.sx.isNaN()) return
        val gap = 40f * d
        for (h in handles) {
            if ((h.type != H_RADIUS && h.type != H_ROTATE) || h.sx.isNaN()) continue
            val dx = h.sx - m.sx
            val dy = h.sy - m.sy
            val len = hypot(dx, dy)
            if (len >= gap) continue
            if (len < 1f) {
                h.sx = m.sx + gap
                h.sy = m.sy
            } else {
                h.sx = m.sx + dx / len * gap
                h.sy = m.sy + dy / len * gap
            }
        }
    }

    /** The handle under a finger (nearest within a fingertip), with the camera of right now. */
    fun hitHandle(px: Float, py: Float): Handle? {
        val pr = projector ?: return null
        layoutHandles(pr)
        var best: Handle? = null
        var bestD = 30f * d
        for (h in handles) {
            if (h.sx.isNaN()) continue
            // (the small "add a corner" knobs give way to a real handle next to them)
            val dist = hypot(h.sx - px, h.sy - py) + (if (h.type == H_MID) 6f * d else 0f)
            if (dist < bestD) {
                bestD = dist
                best = h
            }
        }
        return best
    }

    /** Where the point of a handle really is on screen right now (not where it is drawn); false when behind the camera. */
    fun screenOf(h: Handle, out: FloatArray): Boolean {
        val pr = projector ?: return false
        if (!pr.project(h.x, h.y, h.z, out)) return false
        out[1] -= h.lift
        return true
    }

    fun setRing(x: Float, y: Float, z: Float, radiusM: Float, erase: Boolean) {
        ringOn = true
        ringX = x; ringY = y; ringZ = z; ringR = radiusM
        ringErase = erase
        invalidate()
    }

    fun clearRing() {
        if (!ringOn) return
        ringOn = false
        invalidate()
    }

    /** Shows the brush size in the middle of the screen for a moment (while its slider moves). */
    fun flashRing(radiusM: Float, erase: Boolean) {
        ringCentreR = radiusM
        ringErase = erase
        ringCentreUntil = SystemClock.uptimeMillis() + 1100L
        invalidate()
    }

    /**
     * The precise point a finger is steering ([tx], [ty] - not necessarily under the finger itself) with
     * a magnifier next to the finger. [icon] = what is being placed there (null = a plain crosshair).
     */
    fun setTarget(tx: Float, ty: Float, fx: Float, fy: Float, icon: String?, snapped: Boolean) {
        targetOn = true
        targetX = tx; targetY = ty
        fingerX = fx; fingerY = fy
        targetIcon = icon
        targetSnapped = snapped
        requestLoupe()
        invalidate()
    }

    fun clearTarget() {
        if (!targetOn) return
        targetOn = false
        loupeFresh = false
        invalidate()
    }

    fun openMenu(px: Float, py: Float, items: List<MenuItem>) {
        menu = items
        menuPx = px
        menuPy = py
        val r = MENU_R * d + 44f * d
        menuX = px.coerceIn(r, max(r, width - r))
        menuY = py.coerceIn(safeTop + r, max(safeTop + r, height - safeBottom - r - 14f * d))
        menuT0 = SystemClock.uptimeMillis()
        menuHighlight = -1
        invalidate()
    }

    fun closeMenu() {
        if (menu.isEmpty()) return
        menu = emptyList()
        menuHighlight = -1
        invalidate()
    }

    /** Index of the menu item under a finger, -1 = none. */
    fun menuHit(px: Float, py: Float): Int {
        var best = -1
        var bestD = 40f * d
        for (i in menu.indices) {
            itemCentre(i, p2)
            val dist = hypot(p2[0] - px, p2[1] - py)
            if (dist < bestD) {
                bestD = dist
                best = i
            }
        }
        return best
    }

    fun menuItem(i: Int): MenuItem? = menu.getOrNull(i)

    /** Screen centre of menu item [i] (for the test harness and the coach). */
    fun menuItemCentre(i: Int, out: FloatArray) = itemCentre(i, out)

    private fun itemCentre(i: Int, out: FloatArray) {
        val n = max(1, menu.size)
        // the first item straight up, the rest clockwise
        val a = -Math.PI / 2 + 2 * Math.PI * i / n
        out[0] = menuX + (cos(a) * MENU_R * d).toFloat()
        out[1] = menuY + (sin(a) * MENU_R * d).toFloat()
    }

    /** A little ring that grows and fades where something just appeared. */
    fun pop(x: Float, y: Float, z: Float) {
        pops.add(Pop(x, y, z, SystemClock.uptimeMillis()))
        invalidate()
    }

    // ------------------------------------------------------------------ loupe

    private fun requestLoupe() {
        val src = loupeSource ?: return
        val now = SystemClock.uptimeMillis()
        if (loupeBusy || now - loupeAt < 45L) return
        if (src.width <= 0 || src.height <= 0 || !src.holder.surface.isValid) return
        val half = (LOUPE_SRC_DP * d / 2f).toInt()
        val size = half * 2
        var bmp = loupe
        if (bmp == null || bmp.width != size) {
            bmp = try {
                Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            } catch (_: Throwable) {
                return
            }
            loupe = bmp
        }
        val cx = targetX.toInt().coerceIn(half, max(half, src.width - half))
        val cy = targetY.toInt().coerceIn(half, max(half, src.height - half))
        val r = Rect(cx - half, cy - half, cx + half, cy + half)
        loupeBusy = true
        loupeAt = now
        try {
            PixelCopy.request(src, r, bmp, { result ->
                loupeBusy = false
                if (result == PixelCopy.SUCCESS && targetOn) {
                    loupeFresh = true
                    loupeCx = cx.toFloat()
                    loupeCy = cy.toFloat()
                    invalidate()
                }
            }, main)
        } catch (_: Throwable) {
            loupeBusy = false
        }
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(c: Canvas) {
        val pr = projector
        val now = SystemClock.uptimeMillis()
        var animating = false
        if (pr != null) {
            drawTraces(c, pr)
            drawDraftDots(c, pr)
            drawRing(c, pr, now)
            if (now < ringCentreUntil) animating = true
            animating = drawPops(c, pr, now) || animating
            animating = drawHandles(c, pr, now) || animating
        }
        if (tapHint && !targetOn && menu.isEmpty()) animating = drawTapHint(c, now) || animating
        if (targetOn) drawTarget(c)
        if (menu.isNotEmpty()) animating = drawMenu(c, now) || animating
        onProjected?.invoke()
        if (animating) postInvalidateOnAnimation()
    }

    /** A finger tapping in the middle of the free part of the map, with "tap here" under it. Fades out by itself. */
    private fun drawTapHint(c: Canvas, now: Long): Boolean {
        val age = now - tapHintT0
        if (age > TAP_HINT_MS) {
            tapHint = false
            return false
        }
        val a = min(1f, age / 300f) * min(1f, (TAP_HINT_MS - age) / 500f)
        val u = (age % 1400L) / 1400f
        val x = width / 2f
        val y = safeTop + (height - safeBottom - safeTop) * 0.52f
        // the finger comes down, touches (a ring spreads), lifts
        val down = if (u < 0.35f) u / 0.35f else if (u < 0.55f) 1f else max(0f, 1f - (u - 0.55f) / 0.3f)
        if (u in 0.35f..0.95f) {
            val k = (u - 0.35f) / 0.6f
            line.pathEffect = null
            line.strokeWidth = (3.2f - 2.2f * k) * d
            line.color = (primary and 0x00FFFFFF) or ((255 * a * (1f - k)).toInt() shl 24)
            c.drawCircle(x, y, (8f + 30f * k) * d, line)
        }
        fill.color = (primary and 0x00FFFFFF) or ((230 * a).toInt() shl 24)
        c.drawCircle(x, y, 4.5f * d, fill)
        val s = 46f * d
        val lift = (1f - down) * 16f * d
        val cx = x + s * (0.5f - 11.1f / 24f) + lift * 0.4f
        val cy = y + s * (0.5f - 3.8f / 24f) + lift
        val ia = (255 * a).toInt()
        EditIcons.draw(c, "finger", cx, cy, s, ((0xD0 * a).toInt() shl 24) or 0x0B1424, 3.4f)
        EditIcons.draw(c, "finger", cx, cy, s, (ia shl 24) or 0xFFFFFF, 1.5f)
        val label = tapHintText
        if (label != null) {
            val w = text.measureText(label) + 22f * d
            val ty = y + 74f * d
            rect.set(x - w / 2f, ty - 13f * d, x + w / 2f, ty + 13f * d)
            fill.color = ((0xE0 * a).toInt() shl 24) or 0x0C1424
            c.drawRoundRect(rect, 13f * d, 13f * d, fill)
            val fm = text.fontMetrics
            text.color = (textColor and 0x00FFFFFF) or (ia shl 24)
            c.drawText(label, x, ty - (fm.ascent + fm.descent) / 2f, text)
            text.color = textColor
        }
        return true
    }

    private fun drawTraces(c: Canvas, pr: Projector) {
        val list = traces ?: return
        line.pathEffect = dash
        line.strokeWidth = 2f * d
        line.color = 0xCCFFFFFF.toInt()
        for (t in list) {
            val n = t.size / 3
            if (n < 2) continue
            path.rewind()
            var started = false
            for (i in 0 until n) {
                if (!pr.project(t[i * 3], t[i * 3 + 1], t[i * 3 + 2], p2)) {
                    started = false
                    continue
                }
                if (started) path.lineTo(p2[0], p2[1]) else path.moveTo(p2[0], p2[1])
                started = true
            }
            c.drawPath(path, line)
        }
        line.pathEffect = null
        for (t in list) {
            val n = t.size / 3
            if (n < 2) continue
            for (end in 0 until 2) {
                val o = if (end == 0) 0 else (n - 1) * 3
                if (!pr.project(t[o], t[o + 1], t[o + 2], p2)) continue
                fill.color = 0x66000000
                c.drawCircle(p2[0], p2[1] + d, 9.5f * d, fill)
                fill.color = amber
                c.drawCircle(p2[0], p2[1], 8.5f * d, fill)
                EditIcons.draw(c, "magnet", p2[0], p2[1], 11f * d, 0xFF3B2500.toInt(), 1.25f)
            }
        }
    }

    private fun drawDraftDots(c: Canvas, pr: Projector) {
        val pts = draftDots ?: return
        val n = pts.size / 3
        for (i in 0 until n) {
            if (!pr.project(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2], p2)) continue
            fill.color = 0x66000000
            c.drawCircle(p2[0], p2[1] + d, 8f * d, fill)
            fill.color = if (i == 0) primary else 0xFFFFFFFF.toInt()
            c.drawCircle(p2[0], p2[1], 7f * d, fill)
            fill.color = if (i == 0) onPrimary else primary
            c.drawCircle(p2[0], p2[1], 3f * d, fill)
        }
    }

    private fun drawRing(c: Canvas, pr: Projector, now: Long) {
        val col = if (ringErase) bad else 0xFFFFFFFF.toInt()
        if (ringOn && pr.project(ringX, ringY, ringZ, p2) && pr.project(ringX + rightX * ringR, ringY + rightY * ringR, ringZ, q2)) {
            val r = max(4f * d, hypot(q2[0] - p2[0], q2[1] - p2[1]))
            brushRing(c, p2[0], p2[1], r, col, 1f)
        } else if (now < ringCentreUntil && metresPerPx > 0f) {
            val r = max(4f * d, ringCentreR / metresPerPx)
            val a = min(1f, (ringCentreUntil - now) / 300f)
            brushRing(c, width / 2f, height * 0.42f, r, col, a)
        }
    }

    private fun brushRing(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float) {
        line.pathEffect = null
        line.strokeWidth = 3.5f * d
        line.color = ((0x66 * alpha).toInt() shl 24)
        c.drawCircle(x, y, r, line)
        line.strokeWidth = 1.8f * d
        line.color = (color and 0x00FFFFFF) or ((255 * alpha).toInt() shl 24)
        c.drawCircle(x, y, r, line)
    }

    private fun drawPops(c: Canvas, pr: Projector, now: Long): Boolean {
        if (pops.isEmpty()) return false
        val it = pops.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val u = (now - p.t0) / POP_MS
            if (u >= 1f) {
                it.remove()
                continue
            }
            if (!pr.project(p.x, p.y, p.z, p2)) continue
            val e = 1f - (1f - u) * (1f - u)
            line.pathEffect = null
            line.strokeWidth = (3.5f - 2.5f * u) * d
            line.color = (primary and 0x00FFFFFF) or ((255 * (1f - u)).toInt() shl 24)
            c.drawCircle(p2[0], p2[1], (6f + 30f * e) * d, line)
            line.color = ((200 * (1f - u)).toInt() shl 24) or 0xFFFFFF
            c.drawCircle(p2[0], p2[1], (3f + 18f * e) * d, line)
        }
        return pops.isNotEmpty()
    }

    private fun drawHandles(c: Canvas, pr: Projector, now: Long): Boolean {
        if (handles.isEmpty()) return false
        val grow = min(1f, (now - handlesSince) / 160f)
        val scale = 0.6f + 0.4f * grow
        val active = activeHandle
        layoutHandles(pr)
        // stems of the lifted handles (the height knob stands on a stalk over its hill)
        for (h in handles) {
            if (h.sx.isNaN()) continue
            if (h.lift > 0f && pr.project(h.x, h.y, h.z, p2)) {
                line.pathEffect = null
                line.strokeWidth = 4.5f * d
                line.color = 0x55000000
                c.drawLine(p2[0], p2[1], h.sx, h.sy, line)
                line.strokeWidth = 2.2f * d
                line.color = 0xFFFFFFFF.toInt()
                c.drawLine(p2[0], p2[1], h.sx, h.sy, line)
            }
        }
        for (h in handles) {
            if (h.sx.isNaN()) continue
            val on = h === active
            val base = when (h.type) {
                H_MOVE -> 15f
                H_MID -> 8.5f
                H_VERTEX -> 11f
                else -> 13f
            }
            val r = base * d * scale * (if (on) 1.25f else 1f)
            fill.color = 0x59000000
            c.drawCircle(h.sx, h.sy + 1.5f * d, r + 1.5f * d, fill)
            if (h.type == H_MID) {
                fill.color = if (on) primary else 0xE6FFFFFF.toInt()
                c.drawCircle(h.sx, h.sy, r, fill)
                EditIcons.draw(c, "plus", h.sx, h.sy, r * 1.5f, if (on) onPrimary else 0xFF123A5B.toInt(), 1.3f)
                continue
            }
            fill.color = if (on) primary else 0xFFFFFFFF.toInt()
            c.drawCircle(h.sx, h.sy, r, fill)
            line.pathEffect = null
            line.strokeWidth = 2.4f * d
            line.color = if (on) 0xFFFFFFFF.toInt() else primary
            c.drawCircle(h.sx, h.sy, r - 1.2f * d, line)
            val ink = if (on) onPrimary else 0xFF123A5B.toInt()
            when (h.type) {
                H_MOVE -> EditIcons.draw(c, "move", h.sx, h.sy, r * 1.25f, ink, 1.2f)
                H_HEIGHT -> updown(c, h.sx, h.sy, r * 0.55f, ink, true)
                H_RADIUS -> updown(c, h.sx, h.sy, r * 0.55f, ink, false)
                H_ROTATE -> EditIcons.draw(c, "rotate", h.sx, h.sy, r * 1.3f, ink, 1.25f)
                else -> {
                    fill.color = ink
                    c.drawCircle(h.sx, h.sy, 2.6f * d, fill)
                }
            }
        }
        val label = handleLabel
        val anchor = active ?: handles.firstOrNull { it.type == H_HEIGHT }
        if (label != null && anchor != null && !anchor.sx.isNaN()) {
            pill(c, label, anchor.sx, anchor.sy - 34f * d)
        }
        return grow < 1f
    }

    /** A two-headed arrow: vertical for "height", horizontal for "width". */
    private fun updown(c: Canvas, x: Float, y: Float, s: Float, color: Int, vertical: Boolean) {
        line.pathEffect = null
        line.strokeWidth = 2f * d
        line.color = color
        path.rewind()
        if (vertical) {
            path.moveTo(x, y - s); path.lineTo(x, y + s)
            path.moveTo(x - s * 0.55f, y - s * 0.45f); path.lineTo(x, y - s); path.lineTo(x + s * 0.55f, y - s * 0.45f)
            path.moveTo(x - s * 0.55f, y + s * 0.45f); path.lineTo(x, y + s); path.lineTo(x + s * 0.55f, y + s * 0.45f)
        } else {
            path.moveTo(x - s, y); path.lineTo(x + s, y)
            path.moveTo(x - s * 0.45f, y - s * 0.55f); path.lineTo(x - s, y); path.lineTo(x - s * 0.45f, y + s * 0.55f)
            path.moveTo(x + s * 0.45f, y - s * 0.55f); path.lineTo(x + s, y); path.lineTo(x + s * 0.45f, y + s * 0.55f)
        }
        c.drawPath(path, line)
    }

    private fun pill(c: Canvas, s: String, cx: Float, cy: Float) {
        val w = text.measureText(s) + 20f * d
        val h = 26f * d
        val x = cx.coerceIn(w / 2f + 6f * d, max(w / 2f + 6f * d, width - w / 2f - 6f * d))
        val y = max(safeTop + h, cy)
        rect.set(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
        fill.color = glass
        c.drawRoundRect(rect, h / 2f, h / 2f, fill)
        line.pathEffect = null
        line.strokeWidth = d
        line.color = 0x33FFFFFF
        c.drawRoundRect(rect, h / 2f, h / 2f, line)
        val fm = text.fontMetrics
        text.color = textColor
        c.drawText(s, x, y - (fm.ascent + fm.descent) / 2f, text)
    }

    private fun drawTarget(c: Canvas) {
        // the point itself: a crosshair ring (the finger may hide it - that is what the loupe is for)
        val col = if (targetSnapped) amber else primary
        line.pathEffect = null
        line.strokeWidth = 4f * d
        line.color = 0x66000000
        c.drawCircle(targetX, targetY, 12f * d, line)
        line.strokeWidth = 2.2f * d
        line.color = col
        c.drawCircle(targetX, targetY, 12f * d, line)
        fill.color = col
        c.drawCircle(targetX, targetY, 2.5f * d, fill)

        val bmp = loupe
        if (bmp == null || !loupeFresh) return
        val r = LOUPE_R_DP * d
        var lx = fingerX
        var ly = fingerY - 104f * d
        if (ly - r < safeTop + 4f * d) {
            // no room above the finger: beside it, on the side with more space
            ly = max(fingerY - 20f * d, safeTop + r + 4f * d)
            lx = if (fingerX > width / 2f) fingerX - 110f * d else fingerX + 110f * d
        }
        lx = lx.coerceIn(r + 4f * d, max(r + 4f * d, width - r - 4f * d))
        fill.color = 0x73000000
        c.drawCircle(lx, ly + 3f * d, r + 3f * d, fill)
        val save = c.save()
        path.rewind()
        path.addCircle(lx, ly, r, Path.Direction.CW)
        c.clipPath(path)
        c.drawColor(0xFF0A1120.toInt())
        // the copied square, enlarged so that the target point is in the middle of the lens
        val zoom = LOUPE_ZOOM
        val half = bmp.width / 2f
        val ox = (targetX - loupeCx) * zoom
        val oy = (targetY - loupeCy) * zoom
        rect.set(lx - half * zoom - ox, ly - half * zoom - oy, lx + half * zoom - ox, ly + half * zoom - oy)
        c.drawBitmap(bmp, null, rect, bitmapPaint)
        c.restoreToCount(save)
        line.strokeWidth = 3f * d
        line.color = 0xFFFFFFFF.toInt()
        c.drawCircle(lx, ly, r, line)
        line.strokeWidth = 1.2f * d
        line.color = col
        c.drawCircle(lx, ly, r - 2.6f * d, line)
        // what lands there
        val icon = targetIcon
        if (icon != null) {
            fill.color = 0xD90C1424.toInt()
            c.drawCircle(lx, ly - 17f * d, 13f * d, fill)
            EditIcons.draw(c, icon, lx, ly - 17f * d, 17f * d, 0xFFFFFFFF.toInt())
        }
        line.strokeWidth = 3.4f * d
        line.color = 0x80000000.toInt()
        cross(c, lx, ly, 9f * d)
        line.strokeWidth = 1.8f * d
        line.color = col
        cross(c, lx, ly, 9f * d)
    }

    private fun cross(c: Canvas, x: Float, y: Float, s: Float) {
        c.drawLine(x - s, y, x - s * 0.3f, y, line)
        c.drawLine(x + s * 0.3f, y, x + s, y, line)
        c.drawLine(x, y - s * 0.3f, x, y - s * 0.02f, line)
        c.drawLine(x, y + s * 0.3f, x, y + s, line)
    }

    private fun drawMenu(c: Canvas, now: Long): Boolean {
        val u = min(1f, (now - menuT0) / 150f)
        val e = 1f - (1f - u) * (1f - u)
        c.drawColor(((0x4D * e).toInt() shl 24) or 0x050A14)
        // the pressed point and its tie to the ring
        line.pathEffect = null
        line.strokeWidth = 2f * d
        line.color = 0x99FFFFFF.toInt()
        if (hypot(menuPx - menuX, menuPy - menuY) > 4f * d) c.drawLine(menuX, menuY, menuPx, menuPy, line)
        fill.color = 0x66000000
        c.drawCircle(menuPx, menuPy + d, 8f * d, fill)
        fill.color = primary
        c.drawCircle(menuPx, menuPy, 7f * d, fill)
        fill.color = 0xFFFFFFFF.toInt()
        c.drawCircle(menuPx, menuPy, 2.8f * d, fill)
        text.textSize = 11.5f * d
        for (i in menu.indices) {
            itemCentre(i, p2)
            val x = menuX + (p2[0] - menuX) * e
            val y = menuY + (p2[1] - menuY) * e
            val on = i == menuHighlight
            val r = (if (on) 33f else 29f) * d * (0.5f + 0.5f * e)
            fill.color = 0x73000000
            c.drawCircle(x, y + 2f * d, r + 2f * d, fill)
            fill.color = if (on) primary else 0xF2121B2E.toInt()
            c.drawCircle(x, y, r, fill)
            line.strokeWidth = 1.5f * d
            line.color = if (on) 0xFFFFFFFF.toInt() else (menu[i].color and 0x00FFFFFF) or 0xCC000000.toInt()
            c.drawCircle(x, y, r - d, line)
            EditIcons.draw(c, menu[i].icon, x, y, 27f * d, if (on) onPrimary else 0xFFFFFFFF.toInt())
            if (e > 0.7f) {
                val w = text.measureText(menu[i].label) + 14f * d
                val ty = y + r + 13f * d
                rect.set(x - w / 2f, ty - 10f * d, x + w / 2f, ty + 10f * d)
                fill.color = 0xE00C1424.toInt()
                c.drawRoundRect(rect, 10f * d, 10f * d, fill)
                val fm = text.fontMetrics
                text.color = textColor
                c.drawText(menu[i].label, x, ty - (fm.ascent + fm.descent) / 2f, text)
            }
        }
        text.textSize = 12.5f * d
        return u < 1f
    }

    companion object {
        const val H_MOVE = 0
        const val H_RADIUS = 1
        const val H_HEIGHT = 2
        const val H_VERTEX = 3
        const val H_MID = 4
        /** Turns a building around its middle. */
        const val H_ROTATE = 5
        private const val TAP_HINT_MS = 9000L

        private const val MENU_R = 92f
        private const val POP_MS = 420f
        private const val LOUPE_SRC_DP = 52f
        private const val LOUPE_R_DP = 52f
        private const val LOUPE_ZOOM = 2.2f
    }
}
