package app.skiin.universe

import android.annotation.SuppressLint
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Fingers on the globe (UI thread):
 *
 *  - one finger turns it: the point under the finger stays under the finger, and after the finger
 *    leaves the globe keeps turning and slows down;
 *  - two fingers zoom: the ground follows the distance between them, and the point between them
 *    stays between them (the globe does not roll: north stays up);
 *  - a double tap zooms in on the tapped point;
 *  - a tap with two fingers zooms one step back out (the way out that does not need a pinch).
 *
 * Whenever the number of fingers changes the gesture simply takes a new hold at the middle of the
 * fingers that remain, so nothing jumps.
 */
internal class GlobeTouch(
    context: Context,
    private val camera: GlobeCamera,
    private val onChange: () -> Unit,
    /** One finger tapped the globe once (and it was not the first half of a double tap). */
    private val onTap: (Float, Float) -> Unit = { _, _ -> },
) : View.OnTouchListener {

    private var lastSpan = 0f
    private var zooming = false
    private val minSpan = 24f * context.resources.displayMetrics.density

    // a tap with two fingers: both came down and went up again quickly, and neither travelled
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val downX = FloatArray(2)
    private val downY = FloatArray(2)
    private val downId = IntArray(2)
    private var twoTap = false

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zooming = true
            camera.doubleTap(e.x, e.y)
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        taps.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                twoTap = false
                downId[0] = ev.getPointerId(0)
                downX[0] = ev.x
                downY[0] = ev.y
                // the second tap of a double tap only starts the zoom; it must not stop it again
                if (!zooming) hold(ev, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                zooming = false
                val i = ev.actionIndex
                // the first finger must still be where it landed, and there are just the two
                twoTap = ev.pointerCount == 2 && ev.eventTime - ev.downTime <= TWO_TAP_MS && !strayed(ev)
                if (twoTap) {
                    downId[1] = ev.getPointerId(i)
                    downX[1] = ev.getX(i)
                    downY[1] = ev.getY(i)
                }
                hold(ev, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (twoTap && ev.pointerCount == 2 && ev.eventTime - ev.downTime <= TWO_TAP_MS && !strayed(ev)) {
                    twoTap = false
                    // from here to the last finger leaving nothing else moves the camera
                    zooming = true
                    camera.release(ev.eventTime, fling = false)
                    camera.twoFingerTap((ev.getX(0) + ev.getX(1)) / 2f, (ev.getY(0) + ev.getY(1)) / 2f)
                } else {
                    twoTap = false
                    if (!zooming) hold(ev, ev.actionIndex)
                }
            }
            MotionEvent.ACTION_MOVE -> if (!zooming) {
                if (twoTap && strayed(ev)) twoTap = false
                val n = ev.pointerCount
                var cx = 0f
                var cy = 0f
                for (i in 0 until n) {
                    cx += ev.getX(i); cy += ev.getY(i)
                }
                cx /= n; cy /= n
                if (n >= 2) {
                    val span = span(ev, cx, cy, -1)
                    if (lastSpan >= minSpan && span >= minSpan) camera.pinch(span / lastSpan)
                    lastSpan = span
                }
                camera.dragTo(cx, cy, ev.eventTime)
            }
            MotionEvent.ACTION_UP -> {
                if (!zooming) camera.release(ev.eventTime, fling = true)
                zooming = false
                twoTap = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!zooming) camera.release(ev.eventTime, fling = false)
                zooming = false
                twoTap = false
            }
        }
        onChange()
        return true
    }

    /** True when a finger of the two-finger tap has left the spot where it came down. */
    private fun strayed(ev: MotionEvent): Boolean {
        for (i in 0 until ev.pointerCount) {
            val id = ev.getPointerId(i)
            for (k in 0..1) {
                if (downId[k] == id && (k == 0 || twoTap) && hypot(ev.getX(i) - downX[k], ev.getY(i) - downY[k]) > slop) return true
            }
        }
        return false
    }

    /** Takes a new hold at the middle of the fingers, leaving out the one that is going up. */
    private fun hold(ev: MotionEvent, skip: Int) {
        var n = 0
        var cx = 0f
        var cy = 0f
        for (i in 0 until ev.pointerCount) {
            if (i == skip) continue
            cx += ev.getX(i); cy += ev.getY(i); n++
        }
        if (n == 0) return
        cx /= n; cy /= n
        camera.grab(cx, cy)
        lastSpan = if (n >= 2) span(ev, cx, cy, skip) else 0f
    }

    /** Mean distance of the fingers from their middle. */
    private fun span(ev: MotionEvent, cx: Float, cy: Float, skip: Int): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until ev.pointerCount) {
            if (i == skip) continue
            sum += hypot(ev.getX(i) - cx, ev.getY(i) - cy); n++
        }
        return if (n > 0) sum / n else 0f
    }

    private companion object {
        /** Both fingers of a two-finger tap are down and one is up again within this long. */
        const val TWO_TAP_MS = 350L
    }
}
