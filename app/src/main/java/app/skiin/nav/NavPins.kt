package app.skiin.nav

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import app.skiin.R
import app.skiin.planet.PlanetView
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/** The ends of the way and the numbers of its steps, over the planet. Drawn with the view of the last GL frame. */
internal class NavPins @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val pending = PlanetView()
    private val view = PlanetView()
    private var has = false
    private val dp = resources.displayMetrics.density

    private var start: FloatArray? = null
    private var goal: FloatArray? = null
    private var steps: List<FloatArray?> = emptyList()
    private var radius = 1f

    private val violet = ContextCompat.getColor(context, R.color.nav_route)
    private val green = ContextCompat.getColor(context, R.color.skiin_ok)
    private val dark = ContextCompat.getColor(context, R.color.skiin_bg)
    private val white = ContextCompat.getColor(context, R.color.nav_on_route)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val pin = Path()
    private val px = FloatArray(2)
    private val taken = ArrayList<FloatArray>()

    /** World points in km from the centre of the planet; null = not chosen. [start] is left out when it is this phone (that has its own mark), and so are steps that are not to be marked. */
    fun show(radiusKm: Float, start: FloatArray?, goal: FloatArray?, steps: List<FloatArray?>) {
        radius = radiusKm
        this.start = start; this.goal = goal; this.steps = steps
        visibility = if (start == null && goal == null && steps.isEmpty()) GONE else VISIBLE
        postInvalidateOnAnimation()
    }

    /** GL thread: this is what the frame was drawn with. */
    fun post(v: PlanetView) {
        synchronized(pending) {
            pending.copyFrom(v)
            has = true
        }
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    /** The view of the last frame, or null before the first one. UI thread. */
    fun latest(): PlanetView? {
        synchronized(pending) {
            if (!has) return null
            view.copyFrom(pending)
        }
        return view
    }

    private fun place(v: PlanetView, p: FloatArray): Boolean {
        val rr = p[0] * p[0] + p[1] * p[1] + p[2] * p[2]
        // on the far side of the planet
        if (p[0] * v.eye[0] + p[1] * v.eye[1] + p[2] * v.eye[2] <= radius * sqrt(rr)) return false
        return v.project(p[0], p[1], p[2], px)
    }

    override fun onDraw(canvas: Canvas) {
        val v = latest() ?: return
        taken.clear()
        val g = goal
        val s = start
        if (g != null && place(v, g)) taken.add(floatArrayOf(px[0], px[1]))
        if (s != null && place(v, s)) taken.add(floatArrayOf(px[0], px[1]))
        text.textSize = 12f * dp
        for ((i, p) in steps.withIndex()) {
            if (p == null || !place(v, p)) continue
            val x = px[0]; val y = px[1]
            if (taken.any { hypot(it[0] - x, it[1] - y) < 26f * dp }) continue
            taken.add(floatArrayOf(x, y))
            fill.color = white
            canvas.drawCircle(x, y, 10.5f * dp, fill)
            fill.color = violet
            canvas.drawCircle(x, y, 9f * dp, fill)
            text.color = white
            canvas.drawText((i + 1).toString(), x, y + 4.3f * dp, text)
        }
        if (s != null && place(v, s)) {
            fill.color = white
            canvas.drawCircle(px[0], px[1], 9f * dp, fill)
            fill.color = green
            canvas.drawCircle(px[0], px[1], 6.5f * dp, fill)
        }
        if (g != null && place(v, g)) {
            val x = px[0]; val y = px[1]; val r = 12f * dp; val cy = y - 27f * dp
            pin.rewind()
            pin.moveTo(x, y)
            pin.quadTo(x - r * 0.35f, y - 9f * dp, x - r * 0.86f, cy + r * 0.5f)
            pin.arcTo(x - r, cy - r, x + r, cy + r, 150f, 240f, false)
            pin.quadTo(x + r * 0.35f, y - 9f * dp, x, y)
            pin.close()
            fill.color = violet
            canvas.drawPath(pin, fill)
            line.color = white; line.strokeWidth = 1.8f * dp
            canvas.drawPath(pin, line)
            fill.color = white
            canvas.drawCircle(x, cy, 4.6f * dp, fill)
            fill.color = dark and 0x55FFFFFF
            canvas.drawOval(x - 5f * dp, y - 1.5f * dp, x + 5f * dp, y + 1.5f * dp, fill)
        }
    }
}

/** A scroller that never gets higher than [mostPx]: the mountain stays in sight behind a long list of steps. */
internal class LowScroll @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ScrollView(context, attrs) {
    var mostPx = (186 * resources.displayMetrics.density).toInt()
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val given = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) mostPx else min(mostPx, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(given, MeasureSpec.AT_MOST))
    }
}
