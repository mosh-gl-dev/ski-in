package app.skiin.avatar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * One big round colour swatch of the avatar editor. Square (height follows width, capped), shows a
 * ring and a check mark when selected. Created from code by [AvatarEditorActivity].
 */
class SwatchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x40FFFFFF
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = Color.WHITE
    }
    private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val checkPath = Path()

    /** Opaque ARGB colour shown by this swatch. */
    var color: Int = Color.GRAY
        set(value) {
            field = value or 0xFF000000.toInt()
            fill.color = field
            invalidate()
        }

    /** Whether this is the colour currently used by the selected part. */
    var chosen: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                isSelected = value
                // A tiny pop makes the tap feel alive.
                animate().cancel()
                animate().scaleX(if (value) 1.08f else 1f).scaleY(if (value) 1.08f else 1f).setDuration(140L).start()
                invalidate()
            }
        }

    init {
        isClickable = true
        isFocusable = true
        fill.color = color
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val cap = (MAX_SIZE_DP * density).toInt()
        val side = if (w > 0) min(w, cap) else cap
        setMeasuredDimension(
            if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) side else w,
            side,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outer = min(width, height) * 0.5f - 2f * density
        if (outer <= 0f) return
        val r = if (chosen) outer - 5f * density else outer - 3f * density
        canvas.drawCircle(cx, cy, r, fill)
        canvas.drawCircle(cx, cy, r, edge)
        if (chosen) {
            canvas.drawCircle(cx, cy, outer - 1.5f * density, ring)
            // Check mark in whichever of black / white contrasts with the swatch.
            val lum = 0.30f * Color.red(color) + 0.59f * Color.green(color) + 0.11f * Color.blue(color)
            check.color = if (lum > 150f) 0xFF10182A.toInt() else Color.WHITE
            check.strokeWidth = r * 0.16f
            checkPath.rewind()
            checkPath.moveTo(cx - r * 0.38f, cy + r * 0.02f)
            checkPath.lineTo(cx - r * 0.10f, cy + r * 0.30f)
            checkPath.lineTo(cx + r * 0.40f, cy - r * 0.28f)
            canvas.drawPath(checkPath, check)
        }
    }

    private companion object {
        const val MAX_SIZE_DP = 68f
    }
}
