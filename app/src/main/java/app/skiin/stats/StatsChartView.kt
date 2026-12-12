package app.skiin.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import app.skiin.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The day as two small charts that share the time axis (never two scales in one chart): speed above,
 * altitude below. The line is coloured by what the skier was doing - run, lift, rest - so the rhythm
 * of the day reads at a glance. A finger on the chart moves a cursor through both and shows that
 * moment (time, speed, altitude, which run).
 *
 * Time always runs left to right, also in the right-to-left screen. The samples are folded into one
 * value per two pixels (speed: the highest, altitude: the mean), so a day of 30,000 fixes draws fast.
 */
class StatsChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private val colRun = ContextCompat.getColor(context, R.color.skiin_primary)
    private val colLift = ContextCompat.getColor(context, R.color.skiin_secondary)
    private val colRest = ContextCompat.getColor(context, R.color.skiin_text_faint)
    private val colText = ContextCompat.getColor(context, R.color.skiin_text)
    private val colDim = ContextCompat.getColor(context, R.color.skiin_text_dim)
    private val colGrid = ContextCompat.getColor(context, R.color.skiin_outline_soft)
    private val colSurface = ContextCompat.getColor(context, R.color.skiin_surface)
    private val colTip = ContextCompat.getColor(context, R.color.skiin_surface_top)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val grid = Paint().apply {
        color = colGrid
        strokeWidth = max(1f, d)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colDim
        textSize = 10.5f * d
    }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colDim
        textSize = 12.5f * d
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
    }
    private val tip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colText
        textSize = 13f * d
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val area = Path()
    private val rect = RectF()

    private var day: DayStats? = null
    private var tStart = 0L
    private var tEnd = 1L
    private var cols = 0
    private var cSpeed = FloatArray(0)
    private var cAlt = FloatArray(0)
    private var cType = ByteArray(0)
    private var cSample = IntArray(0)
    private var speedMax = 40f
    private var altLo = 0f
    private var altHi = 100f
    private var cursor = -1
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    fun setDay(day: DayStats?) {
        this.day = day
        cursor = -1
        rebuild()
        invalidate()
    }

    private val padX get() = 16f * d
    /** (the numbers of the y axis have their own gutter: they never sit on the line) */
    private val plotL get() = padX + 34f * d
    private val plotR get() = width - padX

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rebuild()
    }

    private fun rebuild() {
        val day = this.day
        val w = (plotR - plotL).toInt()
        if (day == null || day.n < 2 || w <= 4) {
            cols = 0
            return
        }
        // the active part of the day (a phone that also recorded the night at the hotel would
        // squeeze the skiing into a sliver)
        val act = day.segments.filter { it.type != SkiStats.REST }
        var a = day.t[0]
        var b = day.t[day.n - 1]
        if (act.isNotEmpty()) {
            a = max(a, act.first().startMs - 4 * 60_000L)
            b = min(b, act.last().endMs + 4 * 60_000L)
        }
        if (b <= a) b = a + 1
        tStart = a
        tEnd = b
        val n = max(2, w / 2)
        cols = n
        cSpeed = FloatArray(n) { Float.NaN }
        cAlt = FloatArray(n)
        cType = ByteArray(n)
        cSample = IntArray(n) { -1 }
        val cnt = IntArray(n)
        val span = (b - a).toDouble()
        for (i in 0 until day.n) {
            val t = day.t[i]
            if (t < a || t > b) continue
            val c = min(n - 1, ((t - a) / span * n).toInt())
            val v = SkiStats.kmh(day.speed[i])
            if (cSpeed[c].isNaN() || v > cSpeed[c]) {
                cSpeed[c] = v
                cSample[c] = i
            }
            cAlt[c] += day.alt[i]
            cnt[c]++
            // run beats lift beats rest inside one column
            if (prio(day.type[i].toInt()) > prio(cType[c].toInt())) cType[c] = day.type[i]
        }
        // columns without a fix (the 15 s mode, holes): carried over from their neighbours
        var prev = -1
        for (c in 0 until n) {
            if (cnt[c] > 0) {
                cAlt[c] /= cnt[c]
                if (prev >= 0 && c - prev > 1) {
                    for (k in prev + 1 until c) {
                        val f = (k - prev).toFloat() / (c - prev)
                        cAlt[k] = cAlt[prev] + (cAlt[c] - cAlt[prev]) * f
                        cSpeed[k] = cSpeed[prev] + (cSpeed[c] - cSpeed[prev]) * f
                        cType[k] = if (cType[prev] == cType[c]) cType[c] else SkiStats.REST.toByte()
                        cSample[k] = if (f < 0.5f) cSample[prev] else cSample[c]
                    }
                } else if (prev < 0) {
                    for (k in 0 until c) {
                        cAlt[k] = cAlt[c]; cSpeed[k] = 0f; cSample[k] = cSample[c]
                    }
                }
                prev = c
            }
        }
        if (prev < 0) {
            cols = 0
            return
        }
        for (k in prev + 1 until n) {
            cAlt[k] = cAlt[prev]; cSpeed[k] = 0f; cSample[k] = cSample[prev]
        }
        var sMax = 0f
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (c in 0 until n) {
            if (cSpeed[c] > sMax) sMax = cSpeed[c]
            if (cAlt[c] < lo) lo = cAlt[c]
            if (cAlt[c] > hi) hi = cAlt[c]
        }
        val sStep = if (sMax <= 36f) 10f else 20f
        speedMax = max(sStep * 2f, ceil(sMax * 1.04f / sStep) * sStep)
        val aStep = altStep(hi - lo)
        altLo = floor(lo / aStep) * aStep
        altHi = max(altLo + aStep * 2f, ceil(hi / aStep) * aStep)
    }

    private fun altStep(range: Float): Float = when {
        range <= 60f -> 20f
        range <= 150f -> 50f
        range <= 300f -> 100f
        range <= 700f -> 200f
        range <= 1600f -> 500f
        else -> 1000f
    }

    private fun prio(type: Int): Int = if (type == SkiStats.RUN) 2 else if (type == SkiStats.LIFT) 1 else 0

    private fun colorOf(type: Int): Int = when (type) {
        SkiStats.RUN -> colRun
        SkiStats.LIFT -> colLift
        else -> colRest
    }

    override fun onDraw(canvas: Canvas) {
        if (cols < 2) return
        val tipH = 34f * d
        val titleH = 20f * d
        val axisH = 22f * d
        val gap = 16f * d
        val plots = height - tipH - 2 * titleH - axisH - gap
        if (plots < 40f * d) return
        val sTop = tipH + titleH
        val sBot = sTop + plots * 0.52f
        val aTop = sBot + gap + titleH
        val aBot = aTop + plots * 0.48f

        // ---- time axis
        val span = tEnd - tStart
        val step = when {
            span > 5 * 3_600_000L -> 3_600_000L
            span > 2 * 3_600_000L -> 1_800_000L
            span > 50 * 60_000L -> 900_000L
            else -> 300_000L
        }
        val off = java.util.TimeZone.getDefault().getOffset(tStart).toLong()
        var tick = ((tStart + off) / step + 1) * step - off
        label.textAlign = Paint.Align.CENTER
        while (tick < tEnd) {
            val x = plotL + (tick - tStart).toFloat() / span * (plotR - plotL)
            canvas.drawLine(x, sTop, x, sBot, grid)
            canvas.drawLine(x, aTop, x, aBot, grid)
            if (x > plotL + 16f * d && x < plotR - 16f * d) {
                canvas.drawText(StatsFmt.time(tick).trim('⁦', '⁩'), x, aBot + 15f * d, label)
            }
            tick += step
        }

        title.color = colDim
        canvas.drawText(context.getString(R.string.stats_chart_speed), plotR, sTop - 7f * d, title)
        canvas.drawText(context.getString(R.string.stats_chart_alt), plotR, aTop - 7f * d, title)

        pane(canvas, cSpeed, 0f, speedMax, sTop, sBot, if (speedMax <= 40f) 10f else if (speedMax <= 80f) 20f else if (speedMax == 100f) 25f else 40f, 0.20f)
        pane(canvas, cAlt, altLo, altHi, aTop, aBot, altStep(altHi - altLo).let { if ((altHi - altLo) / it > 4f) it * 2f else it }, 0.16f)

        // ---- cursor
        val c = cursor
        if (c in 0 until cols) {
            val x = plotL + (c + 0.5f) / cols * (plotR - plotL)
            grid.color = colDim
            canvas.drawLine(x, sTop, x, sBot, grid)
            canvas.drawLine(x, aTop, x, aBot, grid)
            grid.color = colGrid
            val col = colorOf(cType[c].toInt())
            dot(canvas, x, sBot - (cSpeed[c] / speedMax) * (sBot - sTop), col)
            dot(canvas, x, aBot - (cAlt[c] - altLo) / (altHi - altLo) * (aBot - aTop), col)
            val text = tipText(c)
            val tw = tip.measureText(text) + 24f * d
            val cx = x.coerceIn(plotL + tw / 2f, plotR - tw / 2f)
            rect.set(cx - tw / 2f, 2f * d, cx + tw / 2f, 2f * d + 28f * d)
            fill.color = colTip
            canvas.drawRoundRect(rect, 14f * d, 14f * d, fill)
            canvas.drawText(text, cx, rect.centerY() + tip.textSize * 0.35f, tip)
        }
    }

    private fun tipText(c: Int): String {
        val day = this.day ?: return ""
        val t = tStart + ((c + 0.5) / cols * (tEnd - tStart)).toLong()
        val sb = StringBuilder()
        sb.append(StatsFmt.time(t)).append("  ·  ")
        sb.append(context.getString(R.string.stats_val_kmh, StatsFmt.int(cSpeed[c]))).append("  ·  ")
        sb.append(context.getString(R.string.stats_val_m, StatsFmt.int(cAlt[c])))
        val type = cType[c].toInt()
        if (type == SkiStats.RUN) {
            var k = 0
            for (s in day.segments) {
                if (s.type != SkiStats.RUN) continue
                k++
                if (t >= s.startMs - 2000L && t <= s.endMs + 2000L) {
                    sb.append("  ·  ").append(context.getString(R.string.stats_scrub_run, k))
                    break
                }
            }
        } else if (type == SkiStats.LIFT) {
            sb.append("  ·  ").append(context.getString(R.string.stats_leg_lift))
        }
        return sb.toString()
    }

    private fun dot(canvas: Canvas, x: Float, y: Float, color: Int) {
        fill.color = colSurface
        canvas.drawCircle(x, y, 6.5f * d, fill)
        fill.color = color
        canvas.drawCircle(x, y, 4.5f * d, fill)
    }

    /** One chart: grid with its numbers, then the line in pieces of one colour each, filled to the base. */
    private fun pane(canvas: Canvas, v: FloatArray, lo: Float, hi: Float, top: Float, bot: Float, step: Float, fillAlpha: Float) {
        val w = plotR - plotL
        label.textAlign = Paint.Align.RIGHT
        var g = lo
        while (g <= hi + 0.01f) {
            val y = bot - (g - lo) / (hi - lo) * (bot - top)
            canvas.drawLine(plotL, y, plotR, y, grid)
            canvas.drawText(String.format(java.util.Locale.US, "%,d", g.toInt()), plotL - 6f * d, y + label.textSize * 0.36f, label)
            g += step
        }
        var c0 = 0
        while (c0 < cols) {
            val type = cType[c0].toInt()
            var c1 = c0
            while (c1 + 1 < cols && cType[c1 + 1].toInt() == type) c1++
            // (the line has no holes: the step between two pieces belongs to the stronger of the two,
            // so the climb of the speed at the start of a run is drawn as run, not as lift)
            val first = if (c0 > 0 && prio(type) > prio(cType[c0 - 1].toInt())) c0 - 1 else c0
            val last = if (c1 + 1 < cols && prio(type) > prio(cType[c1 + 1].toInt())) c1 + 1 else c1
            path.rewind()
            area.rewind()
            for (c in first..last) {
                val x = plotL + (c + 0.5f) / cols * w
                val y = bot - ((v[c] - lo) / (hi - lo)).coerceIn(0f, 1f) * (bot - top)
                if (c == first) {
                    path.moveTo(x, y)
                    area.moveTo(x, bot)
                    area.lineTo(x, y)
                } else {
                    path.lineTo(x, y)
                    area.lineTo(x, y)
                }
                if (c == last) {
                    area.lineTo(x, bot)
                    area.close()
                }
            }
            val color = colorOf(type)
            fill.color = (color and 0x00FFFFFF) or ((255 * (if (type == SkiStats.REST) fillAlpha * 0.45f else fillAlpha)).toInt() shl 24)
            canvas.drawPath(area, fill)
            line.color = color
            line.strokeWidth = (if (type == SkiStats.REST) 1.4f else 2f) * d
            canvas.drawPath(path, line)
            c0 = c1 + 1
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (cols < 2) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
                setCursor(e.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) setCursor(e.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun setCursor(x: Float) {
        val c = (((x - plotL) / (plotR - plotL)) * cols).toInt().coerceIn(0, cols - 1)
        if (c != cursor) {
            cursor = c
            invalidate()
        }
    }
}
