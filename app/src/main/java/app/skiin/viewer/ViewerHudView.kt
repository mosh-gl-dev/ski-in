package app.skiin.viewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * North indicator: a compass disc whose needle always points to true north on the map.
 * The owner supplies the current camera heading through [headingProvider] and invalidates the view
 * whenever the camera moves.
 */
class ViewerHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Returns the camera heading in degrees (compass direction of screen-up). Called on the UI thread. */
    var headingProvider: (() -> Float)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(w, h) / 2f
        if (r <= 1f) return
        val cx = w / 2f
        val cy = h / 2f

        paint.style = Paint.Style.FILL
        paint.color = 0xB3141D2F.toInt()
        canvas.drawCircle(cx, cy, r * 0.96f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.05f
        paint.color = 0x66E8EEF9
        canvas.drawCircle(cx, cy, r * 0.93f, paint)

        val heading = try {
            headingProvider?.invoke() ?: 0f
        } catch (_: Throwable) {
            0f
        }
        canvas.save()
        canvas.rotate(-heading, cx, cy)

        paint.style = Paint.Style.FILL
        // north half of the needle
        path.reset()
        path.moveTo(cx, cy - r * 0.74f)
        path.lineTo(cx - r * 0.20f, cy)
        path.lineTo(cx + r * 0.20f, cy)
        path.close()
        paint.color = 0xFFF87171.toInt()
        canvas.drawPath(path, paint)
        // south half
        path.reset()
        path.moveTo(cx, cy + r * 0.74f)
        path.lineTo(cx - r * 0.20f, cy)
        path.lineTo(cx + r * 0.20f, cy)
        path.close()
        paint.color = 0xFF9AA8C0.toInt()
        canvas.drawPath(path, paint)

        paint.color = 0xFFFFFFFF.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = r * 0.30f
        canvas.drawText("N", cx, cy - r * 0.10f, paint)
        canvas.restore()
    }
}
