package app.skiin.viewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import app.skiin.R
import kotlin.math.min

/**
 * Compass of the 3D map: a round glass button whose needle always points to true north on the map
 * (red half = north). A tap turns the map north-up. The owner supplies the current camera heading
 * through [headingProvider] and invalidates the view whenever the camera moves.
 */
class ViewerHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Returns the camera heading in degrees (compass direction of screen-up). Called on the UI thread. */
    var headingProvider: (() -> Float)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val glass = context.getColor(R.color.skiin_glass)
    private val stroke = context.getColor(R.color.skiin_glass_stroke)
    private val north = context.getColor(R.color.skiin_bad)
    private val south = context.getColor(R.color.skiin_text)
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(w, h) / 2f
        if (r <= 1f) return
        val cx = w / 2f
        val cy = h / 2f

        paint.style = Paint.Style.FILL
        paint.color = glass
        canvas.drawCircle(cx, cy, r - 0.5f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = stroke
        canvas.drawCircle(cx, cy, r - 0.5f * d, paint)

        val heading = try {
            headingProvider?.invoke() ?: 0f
        } catch (_: Throwable) {
            0f
        }
        canvas.save()
        canvas.rotate(-heading, cx, cy)
        // a tick at the rim for north
        paint.style = Paint.Style.FILL
        paint.color = north
        canvas.drawCircle(cx, cy - r * 0.78f, r * 0.055f, paint)
        // the needle: a slim diamond, red towards north
        val len = r * 0.56f
        val half = r * 0.17f
        path.reset()
        path.moveTo(cx, cy - len)
        path.lineTo(cx - half, cy)
        path.lineTo(cx + half, cy)
        path.close()
        canvas.drawPath(path, paint)
        path.reset()
        path.moveTo(cx, cy + len)
        path.lineTo(cx - half, cy)
        path.lineTo(cx + half, cy)
        path.close()
        paint.color = south
        paint.alpha = 150
        canvas.drawPath(path, paint)
        paint.alpha = 255
        paint.color = glass
        canvas.drawCircle(cx, cy, r * 0.06f, paint)
        canvas.restore()
    }
}
