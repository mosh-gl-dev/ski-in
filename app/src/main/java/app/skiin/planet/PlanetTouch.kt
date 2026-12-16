package app.skiin.planet

import android.annotation.SuppressLint
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Fingers on the planet (UI thread): one finger moves the ground and lets it glide on, two fingers
 * zoom around the point between them and - once they clearly turn - turn the ground, a double tap
 * zooms in on the tapped place, a tap with two fingers zooms back out.
 */
internal class PlanetTouch(
    context: Context,
    private val camera: PlanetCamera,
    private val onChange: () -> Unit,
    private val onTap: (Float, Float) -> Unit,
    private val onHold: ((Float, Float) -> Unit)? = null,
) : View.OnTouchListener {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minSpan = 24f * context.resources.displayMetrics.density
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f
    private var twistSum = 0f
    private var twisting = false
    private var maxFingers = 0
    private var travelled = 0f
    private var tracker: VelocityTracker? = null
    private val picked = FloatArray(3)

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap(e.x, e.y)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (maxFingers == 1) onHold?.invoke(e.x, e.y)
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (camera.pick(e.x, e.y, picked)) camera.flyTo(picked[0], picked[1], picked[2], camera.distance() / 2.4, 0.45)
            else camera.zoomBy(2.4)
            return true
        }
    }).apply { setIsLongpressEnabled(onHold != null) }

    private fun hold(ev: MotionEvent, skip: Int) {
        var cx = 0f; var cy = 0f; var k = 0
        for (i in 0 until ev.pointerCount) if (i != skip) {
            cx += ev.getX(i); cy += ev.getY(i); k++
        }
        if (k == 0) return
        lastX = cx / k; lastY = cy / k
        lastSpan = 0f
        val a = two(ev, skip)
        if (a != null) {
            lastSpan = hypot(a[2] - a[0], a[3] - a[1])
            lastAngle = atan2(a[3] - a[1], a[2] - a[0])
        }
    }

    private val pair = FloatArray(4)

    /** The first two fingers that are still down, or null. */
    private fun two(ev: MotionEvent, skip: Int): FloatArray? {
        var k = 0
        for (i in 0 until ev.pointerCount) if (i != skip && k < 2) {
            pair[k * 2] = ev.getX(i); pair[k * 2 + 1] = ev.getY(i); k++
        }
        return if (k == 2) pair else null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        taps.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                camera.stop()
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(ev)
                maxFingers = 1; travelled = 0f; twistSum = 0f; twisting = false
                hold(ev, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxFingers = maxOf(maxFingers, ev.pointerCount)
                twistSum = 0f; twisting = false
                hold(ev, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> hold(ev, ev.actionIndex)
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                var cx = 0f; var cy = 0f
                val n = ev.pointerCount
                for (i in 0 until n) {
                    cx += ev.getX(i); cy += ev.getY(i)
                }
                cx /= n; cy /= n
                val dx = cx - lastX; val dy = cy - lastY
                travelled += abs(dx) + abs(dy)
                camera.pan(dx, dy, cx, cy)
                lastX = cx; lastY = cy
                val a = two(ev, -1)
                if (a != null) {
                    val span = hypot(a[2] - a[0], a[3] - a[1])
                    if (lastSpan >= minSpan && span >= minSpan) {
                        travelled += abs(span - lastSpan)
                        camera.pinch(span / lastSpan, cx, cy)
                        var da = atan2(a[3] - a[1], a[2] - a[0]) - lastAngle
                        if (da > PI) da -= (2 * PI).toFloat() else if (da < -PI) da += (2 * PI).toFloat()
                        if (!twisting) {
                            twistSum += da
                            if (abs(twistSum) > TWIST_START) twisting = true
                        } else camera.twist(da)
                    }
                    lastSpan = span
                    lastAngle = atan2(a[3] - a[1], a[2] - a[0])
                }
            }
            MotionEvent.ACTION_UP -> {
                val t = tracker
                if (maxFingers == 1 && t != null) {
                    t.computeCurrentVelocity(1000)
                    if (hypot(t.xVelocity, t.yVelocity) > minFling * 3f) camera.fling(t.xVelocity, t.yVelocity)
                } else if (maxFingers == 2 && travelled < slop * 2f && ev.eventTime - ev.downTime < TWO_TAP_MS) {
                    camera.zoomBy(1.0 / 2.4)
                }
                t?.recycle(); tracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle(); tracker = null
            }
        }
        onChange()
        return true
    }

    private companion object {
        const val TWIST_START = 0.22f
        const val TWO_TAP_MS = 350L
    }
}
