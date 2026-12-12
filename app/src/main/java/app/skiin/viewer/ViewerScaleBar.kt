package app.skiin.viewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import app.skiin.R
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Scale bar of the 3D map: a short rule with its length ("200 m", "1 km") in a small glass pill.
 * The length is always a round 1 / 2 / 5 number and the rule is as long on screen as that distance
 * is at the point the camera looks at. The owner supplies the current ground metres per pixel through
 * [metresPerPx] and invalidates the view while the camera moves.
 */
class ViewerScaleBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Ground metres per screen pixel at the centre of the view. Called on the UI thread. */
    var metresPerPx: (() -> Float)? = null

    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * d
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFEAF0FA.toInt()
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEAF0FA.toInt()
        textSize = 11.5f * d
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.skiin_glass) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d
        color = context.getColor(R.color.skiin_glass_stroke)
    }
    private val box = RectF()
    private var lastMetres = -1f
    private var label = ""

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val mpp = try {
            metresPerPx?.invoke() ?: 0f
        } catch (_: Throwable) {
            0f
        }
        if (!(mpp > 0f) || mpp.isInfinite() || width <= 0) return
        val h = height.toFloat()
        val pad = 9f * d
        val gap = 7f * d
        // the longest rule that fits: a round number of metres
        val maxPx = MAX_BAR_DP * d
        val raw = (maxPx * mpp).toDouble()
        val p = 10.0.pow(floor(log10(raw)))
        val m = raw / p
        val metres = ((if (m >= 5.0) 5.0 else if (m >= 2.0) 2.0 else 1.0) * p).toFloat()
        val barPx = metres / mpp
        if (metres != lastMetres) {
            lastMetres = metres
            label = if (metres >= 1000f) {
                val km = metres / 1000f
                context.getString(R.string.viewer_scale_km, if (km == floor(km)) km.toInt().toString() else String.format(Locale.US, "%.1f", km))
            } else if (metres >= 1f) {
                context.getString(R.string.viewer_scale_m, metres.toInt())
            } else {
                context.getString(R.string.viewer_scale_m, 1)
            }
        }
        val tw = text.measureText(label)
        val w = pad + barPx + gap + tw + pad
        // anchored to the physical left edge of the view, whatever the layout direction
        box.set(0.5f * d, 0.5f * d, w, h - 0.5f * d)
        canvas.drawRoundRect(box, h / 2f, h / 2f, fill)
        canvas.drawRoundRect(box, h / 2f, h / 2f, edge)
        val y = h / 2f + 2.5f * d
        val tick = 4.5f * d
        val x0 = pad
        val x1 = pad + barPx
        canvas.drawLine(x0, y, x1, y, line)
        canvas.drawLine(x0, y, x0, y - tick, line)
        canvas.drawLine(x1, y, x1, y - tick, line)
        val fm = text.fontMetrics
        canvas.drawText(label, x1 + gap, h / 2f - (fm.ascent + fm.descent) / 2f, text)
    }

    private companion object {
        const val MAX_BAR_DP = 64f
    }
}
