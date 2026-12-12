package app.skiin.viewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import app.skiin.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The moving picture of one step of the "how do I edit the map?" guide. It shows the real gesture:
 *  0 - a finger taps "add to the map" and then a tile of the picker,
 *  1 - a finger taps the snow and a house pops up there,
 *  2 - a finger drags the round handles: the house turns, then grows.
 * Pure drawing, a few seconds long, on a loop. No touches.
 */
internal class EditGuideView(context: Context) : View(context) {

    var step = 0
        set(value) {
            field = value
            t0 = SystemClock.uptimeMillis()
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val primary = ContextCompat.getColor(context, R.color.skiin_primary)
    private val onPrimary = ContextCompat.getColor(context, R.color.skiin_on_primary)
    private val tile = ContextCompat.getColor(context, R.color.skiin_surface_high)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val rect = RectF()
    private val path = Path()
    private var t0 = SystemClock.uptimeMillis()

    private fun ease(u: Float): Float {
        val c = u.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** 0 before [a], 1 after [b], smooth in between. */
    private fun span(u: Float, a: Float, b: Float): Float = ease((u - a) / (b - a))

    private fun lerp(a: Float, b: Float, u: Float): Float = a + (b - a) * u

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val u = ((SystemClock.uptimeMillis() - t0) % PERIOD_MS) / PERIOD_MS.toFloat()
        // the stage: a rounded piece of evening sky
        rect.set(0f, 0f, w, h)
        fill.color = 0xFF14233C.toInt()
        c.drawRoundRect(rect, 18f * d, 18f * d, fill)
        val save = c.save()
        path.rewind()
        path.addRoundRect(rect, 18f * d, 18f * d, Path.Direction.CW)
        c.clipPath(path)
        when (step) {
            0 -> stepPick(c, w, h, u)
            1 -> stepTap(c, w, h, u)
            else -> stepHandles(c, w, h, u)
        }
        c.restoreToCount(save)
        postInvalidateOnAnimation()
    }

    private fun snow(c: Canvas, w: Float, h: Float, top: Float) {
        path.rewind()
        path.moveTo(0f, h * top)
        path.cubicTo(w * 0.25f, h * (top - 0.16f), w * 0.55f, h * (top + 0.10f), w, h * (top - 0.08f))
        path.lineTo(w, h)
        path.lineTo(0f, h)
        path.close()
        fill.color = 0xFFEAF2FF.toInt()
        c.drawPath(path, fill)
    }

    private fun finger(c: Canvas, x: Float, y: Float, press: Float) {
        // a ripple under the fingertip while it presses
        if (press > 0f) {
            line.strokeWidth = 2.5f * d
            line.color = (primary and 0x00FFFFFF) or ((255 * (1f - press)).toInt() shl 24)
            c.drawCircle(x, y, (8f + 22f * press) * d, line)
        }
        val s = 44f * d
        // (the tip of the drawn finger is at 11 / 24, 4 / 24 of its box)
        val cx = x + s * (0.5f - 11.1f / 24f)
        val cy = y + s * (0.5f - 3.8f / 24f) + (if (press > 0f && press < 0.5f) -2f * d else 0f)
        EditIcons.draw(c, "finger", cx + 1.5f * d, cy + 2f * d, s, 0x66000000, 2.6f)
        EditIcons.draw(c, "finger", cx, cy, s, 0xFF0B1424.toInt(), 3.2f)
        EditIcons.draw(c, "finger", cx, cy, s, 0xFFFFFFFF.toInt(), 1.5f)
    }

    private fun stepPick(c: Canvas, w: Float, h: Float, u: Float) {
        snow(c, w, h, 0.62f)
        // the picker: three tiles
        val shown = span(u, 0.30f, 0.42f)
        val keys = arrayOf("TREE", "build:house", "lift:chair")
        val tw = 62f * d
        val gap = 10f * d
        val x0 = w / 2f - (tw * 3f + gap * 2f) / 2f
        val ty = h * 0.14f
        val picked = u > 0.80f
        for (i in 0 until 3) {
            val x = x0 + i * (tw + gap)
            val k = (shown * 1.3f - i * 0.15f).coerceIn(0f, 1f)
            if (k <= 0f) continue
            val y = ty + (1f - k) * 14f * d
            rect.set(x, y, x + tw, y + tw)
            fill.color = if (i == 1 && picked) 0xFF1D3A58.toInt() else tile
            fill.alpha = (255 * k).toInt()
            c.drawRoundRect(rect, 14f * d, 14f * d, fill)
            fill.alpha = 255
            if (i == 1 && picked) {
                line.strokeWidth = 2f * d
                line.color = primary
                c.drawRoundRect(rect, 14f * d, 14f * d, line)
            }
            EditArt.draw(c, keys[i], x + tw / 2f, y + tw / 2f, tw * 0.66f, 0xFFFFFFFF.toInt(), (255 * k).toInt())
        }
        // the floating button
        val bw = 132f * d
        val bh = 40f * d
        val bx = w / 2f - bw / 2f
        val by = h - bh - 12f * d
        rect.set(bx, by, bx + bw, by + bh)
        fill.color = primary
        c.drawRoundRect(rect, bh / 2f, bh / 2f, fill)
        // (right to left: the plus leads, on the right)
        EditIcons.draw(c, "plus", bx + bw - 22f * d, by + bh / 2f, 20f * d, onPrimary, 1.3f)
        text.textSize = 14f * d
        text.color = onPrimary
        val fm = text.fontMetrics
        c.drawText(context.getString(R.string.viewer_edit_add_button), bx + bw / 2f - 10f * d, by + bh / 2f - (fm.ascent + fm.descent) / 2f, text)
        // the finger: to the button, tap, to the house tile, tap
        val fx: Float
        val fy: Float
        var press = 0f
        val bxC = w / 2f
        val byC = by + bh / 2f
        val hx = x0 + tw + gap + tw / 2f
        val hy = ty + tw * 0.62f
        if (u < 0.30f) {
            val k = span(u, 0.02f, 0.20f)
            fx = lerp(w * 0.86f, bxC, k)
            fy = lerp(h * 0.60f, byC, k)
            if (u > 0.20f) press = (u - 0.20f) / 0.10f
        } else {
            val k = span(u, 0.46f, 0.70f)
            fx = lerp(bxC, hx, k)
            fy = lerp(byC, hy, k)
            if (u > 0.70f && u < 0.82f) press = (u - 0.70f) / 0.12f
        }
        finger(c, fx, fy, press)
    }

    private fun stepTap(c: Canvas, w: Float, h: Float, u: Float) {
        snow(c, w, h, 0.50f)
        val px = w * 0.46f
        val py = h * 0.72f
        // the house grows out of the snow where the finger tapped
        val grow = span(u, 0.38f, 0.52f)
        if (grow > 0f) {
            val over = 1f + 0.18f * sin(grow * Math.PI.toFloat())
            val s = 92f * d * grow * over
            EditArt.draw(c, "build:house", px, py - s * 0.40f, s, 0xFFFFFFFF.toInt())
            val ring = span(u, 0.38f, 0.62f)
            if (ring < 1f) {
                line.strokeWidth = 3f * d * (1f - ring)
                line.color = (primary and 0x00FFFFFF) or ((255 * (1f - ring)).toInt() shl 24)
                c.drawCircle(px, py, (10f + 44f * ring) * d, line)
            }
        }
        val k = span(u, 0.05f, 0.28f)
        val away = span(u, 0.50f, 0.70f)
        val fx = lerp(lerp(w * 0.90f, px, k), w * 0.84f, away)
        val fy = lerp(lerp(h * 0.30f, py, k), h * 0.92f, away)
        val press = if (u > 0.28f && u < 0.40f) (u - 0.28f) / 0.12f else 0f
        if (away < 1f) finger(c, fx, fy, press)
    }

    private fun handle(c: Canvas, x: Float, y: Float, icon: String, on: Boolean) {
        val r = 13f * d
        fill.color = 0x59000000
        c.drawCircle(x, y + 1.5f * d, r + 1.5f * d, fill)
        fill.color = if (on) primary else 0xFFFFFFFF.toInt()
        c.drawCircle(x, y, r, fill)
        line.strokeWidth = 2.2f * d
        line.color = if (on) 0xFFFFFFFF.toInt() else primary
        c.drawCircle(x, y, r - 1.2f * d, line)
        EditIcons.draw(c, icon, x, y, r * 1.3f, if (on) onPrimary else 0xFF123A5B.toInt(), 1.2f)
    }

    private fun stepHandles(c: Canvas, w: Float, h: Float, u: Float) {
        snow(c, w, h, 0.56f)
        val cx = w * 0.50f
        val cy = h * 0.52f
        // first half: the turn handle swings the house; second half: the size handle makes it grow
        val turn = if (u < 0.5f) sin(span(u, 0.12f, 0.42f) * Math.PI.toFloat()) * 26f else 0f
        val size = if (u >= 0.5f) 1f + 0.32f * sin(span(u, 0.62f, 0.92f) * Math.PI.toFloat()) else 1f
        val s = 84f * d * size
        val save = c.save()
        c.rotate(turn, cx, cy + s * 0.3f)
        EditArt.draw(c, "build:house", cx, cy, s, 0xFFFFFFFF.toInt())
        c.restoreToCount(save)
        val half = s / 2f
        // the three handles: move (under the door), turn (a corner), size (the side)
        val mx = cx
        val my = cy + half + 16f * d
        val rad = Math.toRadians(turn.toDouble())
        val rx0 = half + 14f * d
        val ry0 = -half * 0.2f
        val rxh = cx + (rx0 * Math.cos(rad) - ry0 * Math.sin(rad)).toFloat()
        val ryh = cy + s * 0.3f + (rx0 * Math.sin(rad) + (ry0 - s * 0.3f) * Math.cos(rad)).toFloat()
        val sx = cx - half - 12f * d
        val sy = cy + half * 0.35f
        val turning = u > 0.10f && u < 0.46f
        val sizing = u > 0.60f && u < 0.95f
        handle(c, mx, my, "move", false)
        handle(c, sx, sy, "swap", sizing)
        handle(c, rxh, ryh, "rotate", turning)
        if (u < 0.5f) {
            val k = span(u, 0.0f, 0.10f)
            val away = span(u, 0.44f, 0.50f)
            val fx = lerp(lerp(w * 0.92f, rxh, k), lerp(rxh, sx, away), away)
            val fy = lerp(lerp(h * 0.95f, ryh, k), lerp(ryh, sy, away), away)
            finger(c, fx, fy, 0f)
        } else {
            finger(c, sx, sy, 0f)
        }
        // what changes, in a pill over the house
        val label = if (turning) "${Math.round(turn / 5f) * 5}°" else if (sizing) "${Math.round(10 * size)} × ${Math.round(9 * size)}" else null
        if (label != null) {
            text.textSize = 12.5f * d
            val tw = text.measureText(label) + 20f * d
            rect.set(cx - tw / 2f, 10f * d, cx + tw / 2f, 34f * d)
            fill.color = 0xE00C1424.toInt()
            c.drawRoundRect(rect, 12f * d, 12f * d, fill)
            text.color = 0xFFFFFFFF.toInt()
            val fm = text.fontMetrics
            c.drawText(label, cx, 22f * d - (fm.ascent + fm.descent) / 2f, text)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, min((176f * d).toInt(), max((120f * d).toInt(), (w * 0.52f).toInt())))
    }

    private companion object {
        const val PERIOD_MS = 4200L
    }
}
