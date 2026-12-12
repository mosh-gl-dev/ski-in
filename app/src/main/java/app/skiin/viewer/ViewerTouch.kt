package app.skiin.viewer

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Map-app gestures for the viewer (the behaviour people know from Google / Apple Maps):
 *  - one finger drag: pan, the grabbed ground point stays under the finger; release = glide
 *  - pinch: zoom around the point between the fingers; twist: rotate around it; moving both: pan
 *  - two fingers side by side dragged up / down together: tilt
 *  - double tap: zoom in on the point; double tap and drag: zoom (down = in); two-finger tap: zoom out
 *  - single tap: reported to the host (map editing)
 *  - a finger that lands on something the host owns (a handle of the selected map object) drags that
 *    and not the map; a finger that rests without moving is a long press (both reported to the host)
 *  - while the host says a brush tool is active: a one-finger drag paints (reported to the host) and
 *    does not move the map; two fingers still zoom, rotate, pan and tilt. A second finger landing
 *    right after the first cancels the stroke that just began (it was meant as a two-finger gesture).
 *
 * Two-finger gestures are told apart by a dominant-gesture lock with hysteresis:
 *  - nothing happens until the fingers moved clearly beyond the touch slop;
 *  - a gesture that starts as a tilt stays a tilt (it never zooms or rotates) until a finger lifts,
 *    unless the fingers are then spread really far (it was a pinch after all);
 *  - inside zoom / rotate / pan, zoom and rotation are each switched on only after their own threshold,
 *    and that threshold is much higher once the other one is already running - so a pinch with slightly
 *    turning fingers does not rotate the map and a twist does not zoom it.
 * Every change of the number of fingers re-anchors the gesture, so nothing jumps when a finger lands
 * or lifts. Pointers are tracked by id.
 */
internal class ViewerTouch(
    context: Context,
    private val camera: ViewerCamera,
    private val host: Host,
) : View.OnTouchListener {

    interface Host {
        fun requestRender()
        /** A quick tap at view pixel (x, y). @return true if it was used. */
        fun onTap(x: Float, y: Float): Boolean
        /**
         * A single tap outside the edit mode at view pixel (x, y), reported once it is certain that it
         * is not the first half of a double tap. @return true if something was tapped.
         */
        fun onSingleTap(x: Float, y: Float): Boolean = false
        /** True while taps place map edits: double-tap zoom is disabled, every tap is reported at once. */
        fun tapsAreEdits(): Boolean
        /** True while a one-finger drag draws on the map instead of panning it. */
        fun paintActive(): Boolean = false
        /** A one-finger stroke at view pixel (x, y); [phase] = [PAINT_START] / MOVE / END / CANCEL. */
        fun onPaint(phase: Int, x: Float, y: Float) {}
        /**
         * A finger landed at (x, y). True = the host takes this finger for itself (it is on a handle of
         * the selected map object, or a quick menu is open); its moves arrive through [onGrab].
         */
        fun grabStart(x: Float, y: Float): Boolean = false
        /** The grabbed finger; [phase] = [PAINT_MOVE] / END / CANCEL (cancel = a second finger landed). */
        fun onGrab(phase: Int, x: Float, y: Float) {}
        /**
         * The finger has rested on the map without moving (a long press). True = the host shows something
         * under it and wants the rest of this finger through [onHold].
         */
        fun holdStart(x: Float, y: Float): Boolean = false
        fun onHold(phase: Int, x: Float, y: Float) {}
    }

    private val density = context.resources.displayMetrics.density
    private val config = ViewConfiguration.get(context)
    private val slop = config.scaledTouchSlop.toFloat()
    private val doubleTapSlop = config.scaledDoubleTapSlop.toFloat()
    private val maxFling = config.scaledMaximumFlingVelocity.toFloat()
    private var velocity: VelocityTracker? = null

    /** Current state, see the constants; read by the test harness. */
    @Volatile
    var mode = NONE
        private set

    /**
     * Where the gesture point was in the last event as THIS class saw it (one finger: the finger, two:
     * the midpoint of the tracked pair). The system resamples touch positions between injection and
     * delivery, so the test harness measures against these and not against what it injected.
     */
    @Volatile
    var seenX = 0f
        private set

    @Volatile
    var seenY = 0f
        private set

    @Volatile
    var downX = 0f
        private set

    @Volatile
    var downY = 0f
        private set
    private var downTime = 0L
    private var tapEligible = false

    /**
     * Set by [ViewerTouchLayout] before the first finger of a gesture is delivered: the gesture began on
     * the background of a panel. It still moves the map, but it is never a tap (no map edit under a
     * panel, no half of a double tap) and never a brush stroke.
     */
    @Volatile
    var tapsBlocked = false

    /** Length of the running brush stroke on screen, pixels. */
    private var paintLen = 0f
    private var paintX = 0f
    private var paintY = 0f

    private var singleTap: Runnable? = null
    private var holdCheck: Runnable? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    // quick scale (double tap and drag)
    private var quickRefY = 0f

    // two-finger tracking
    private var idA = -1
    private var idB = -1
    private var startAx = 0f
    private var startAy = 0f
    private var startBx = 0f
    private var startBy = 0f
    private var startSpan = 1f
    private var startFx = 0f
    private var startFy = 0f
    private var twoStartTime = 0L
    private var prevAngle = 0f
    /** Twist since the two fingers landed, degrees, unwrapped. */
    private var angleAccum = 0f
    private var zoomOn = false
    private var rotOn = false
    private var spanRef = 1f
    private var angleRef = 0f
    private var tiltRefY = 0f
    private var twoTap = false
    private var twoTapX = 0f
    private var twoTapY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        try {
            handle(ev)
        } catch (_: Throwable) {
            // a broken pointer sequence must never crash the viewer
            mode = NONE
            camera.touchUp()
        }
        host.requestRender()
        return true
    }

    private fun handle(ev: MotionEvent) {
        val vt = velocity ?: VelocityTracker.obtain().also { velocity = it }
        vt.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                camera.touchDown()
                downX = ev.x; downY = ev.y
                seenX = ev.x; seenY = ev.y
                downTime = ev.eventTime
                tapEligible = true
                twoTap = false
                val second = !tapsBlocked && !host.tapsAreEdits() && lastTapTime != 0L &&
                    ev.eventTime - lastTapTime <= DOUBLE_TAP_MS &&
                    hypot(ev.x - lastTapX, ev.y - lastTapY) <= doubleTapSlop
                mode = if (second) DOUBLE_PENDING else ONE_PENDING
                lastTapTime = 0L
                holdCheck?.let { main.removeCallbacks(it) }
                holdCheck = null
                if (!tapsBlocked && !second && host.grabStart(ev.x, ev.y)) {
                    mode = GRAB
                    tapEligible = false
                } else if (!tapsBlocked && !second) {
                    // a finger that rests where it landed is a long press
                    val stamp = downTime
                    val r = Runnable {
                        if (mode == ONE_PENDING && downTime == stamp && tapEligible && host.holdStart(downX, downY)) {
                            mode = HOLD
                            tapEligible = false
                            host.requestRender()
                        }
                    }
                    holdCheck = r
                    main.postDelayed(r, HOLD_MS)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // a quick, motionless two-finger touch is a "zoom out" tap
                tapEligible = false
                if (mode == GRAB) {
                    host.onGrab(PAINT_CANCEL, seenX, seenY)
                    mode = NONE
                } else if (mode == HOLD) {
                    host.onHold(PAINT_CANCEL, seenX, seenY)
                    mode = NONE
                }
                if (mode == PAINT) {
                    // a stroke that only just began (in time or in length) was the first finger of a
                    // pinch; one that was really drawn is kept
                    val drawn = ev.eventTime - downTime > PAINT_KEEP_MS && paintLen > PAINT_KEEP_DP * density
                    host.onPaint(if (drawn) PAINT_END else PAINT_CANCEL, seenX, seenY)
                    mode = NONE
                }
                if (ev.pointerCount == 2) {
                    twoTap = mode == ONE_PENDING && ev.eventTime - downTime <= TWO_TAP_MS
                    // end whatever the single finger was doing; the pair starts from the present picture
                    camera.touchUp()
                    camera.touchDown()
                    beginTwo(ev, -1)
                }
                // a third finger changes nothing: the first two keep steering
            }

            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount == 1) {
                    if (mode == PAINT) {
                        // every sample the screen delivered, not only the last one of the frame
                        for (h in 0 until ev.historySize) host.onPaint(PAINT_MOVE, ev.getHistoricalX(h), ev.getHistoricalY(h))
                    }
                    seenX = ev.x; seenY = ev.y
                    moveOne(ev.x, ev.y)
                } else {
                    moveTwo(ev)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val remaining = ev.pointerCount - 1
                val upIndex = ev.actionIndex
                if (remaining >= 2) {
                    val upId = ev.getPointerId(upIndex)
                    if (upId == idA || upId == idB) {
                        twoTap = false
                        beginTwo(ev, upIndex)
                    }
                } else {
                    // one finger stays: it starts a new pan once it really moves (no twitch from the
                    // lifting hand, no jump)
                    val keep = if (upIndex == 0) 1 else 0
                    if (twoTap && mode == TWO_PENDING && ev.eventTime - downTime <= TWO_TAP_MS * 2) {
                        twoTapX = (ev.getX(0) + ev.getX(1)) / 2f
                        twoTapY = (ev.getY(0) + ev.getY(1)) / 2f
                    } else {
                        twoTap = false
                    }
                    camera.touchUp()
                    camera.touchDown()
                    downX = ev.getX(keep); downY = ev.getY(keep)
                    seenX = downX; seenY = downY
                    mode = ONE_REST
                    vt.clear()
                }
            }

            MotionEvent.ACTION_UP -> {
                val x = ev.x
                val y = ev.y
                when (mode) {
                    ONE_DRAG -> {
                        vt.computeCurrentVelocity(1000, maxFling)
                        camera.release(x, y, vt.xVelocity, vt.yVelocity)
                    }

                    PAINT -> {
                        camera.touchUp()
                        host.onPaint(PAINT_END, x, y)
                    }

                    GRAB -> {
                        camera.touchUp()
                        host.onGrab(PAINT_END, x, y)
                    }

                    HOLD -> {
                        camera.touchUp()
                        host.onHold(PAINT_END, x, y)
                    }

                    ONE_PENDING -> {
                        camera.touchUp()
                        if (tapEligible && !tapsBlocked) {
                            if (host.tapsAreEdits()) {
                                host.onTap(x, y)
                            } else if (ev.eventTime - downTime <= TAP_MS) {
                                lastTapTime = ev.eventTime
                                lastTapX = x; lastTapY = y
                                // a tap that no second tap follows is a single tap (e.g. on a skier)
                                val stamp = lastTapTime
                                val tx = x
                                val ty = y
                                singleTap?.let { main.removeCallbacks(it) }
                                val r = Runnable { if (lastTapTime == stamp && mode == NONE) host.onSingleTap(tx, ty) }
                                singleTap = r
                                main.postDelayed(r, DOUBLE_TAP_MS + 20L)
                            }
                        }
                    }

                    DOUBLE_PENDING -> {
                        camera.touchUp()
                        camera.zoomAt(x, y, DOUBLE_TAP_FACTOR)
                    }

                    ONE_REST -> {
                        camera.touchUp()
                        if (twoTap && ev.eventTime - downTime <= TWO_TAP_MS * 3) {
                            camera.zoomAt(twoTapX, twoTapY, 1f / DOUBLE_TAP_FACTOR)
                        }
                    }

                    else -> camera.touchUp()
                }
                finish()
            }

            MotionEvent.ACTION_CANCEL -> {
                if (mode == PAINT) host.onPaint(PAINT_CANCEL, seenX, seenY)
                if (mode == GRAB) host.onGrab(PAINT_CANCEL, seenX, seenY)
                if (mode == HOLD) host.onHold(PAINT_CANCEL, seenX, seenY)
                camera.touchUp()
                finish()
            }
        }
    }

    private fun finish() {
        mode = NONE
        twoTap = false
        tapsBlocked = false
        velocity?.recycle()
        velocity = null
    }

    private fun moveOne(x: Float, y: Float) {
        when (mode) {
            ONE_PENDING, ONE_REST -> if (hypot(x - downX, y - downY) > slop) {
                twoTap = false
                tapEligible = false
                if (mode == ONE_PENDING && !tapsBlocked && host.paintActive()) {
                    mode = PAINT
                    paintLen = hypot(x - downX, y - downY)
                    paintX = x; paintY = y
                    host.onPaint(PAINT_START, downX, downY)
                    host.onPaint(PAINT_MOVE, x, y)
                } else {
                    mode = ONE_DRAG
                    // anchored where the finger is NOW: the slop distance never shows as a jump
                    camera.beginPan(x, y)
                }
            }

            PAINT -> {
                paintLen += hypot(x - paintX, y - paintY)
                paintX = x; paintY = y
                host.onPaint(PAINT_MOVE, x, y)
            }

            ONE_DRAG -> camera.panTo(x, y)

            GRAB -> host.onGrab(PAINT_MOVE, x, y)

            HOLD -> host.onHold(PAINT_MOVE, x, y)

            DOUBLE_PENDING -> if (hypot(x - downX, y - downY) > slop) {
                mode = QUICK_SCALE
                quickRefY = y
                camera.beginPinch(downX, downY)
            }

            QUICK_SCALE -> {
                val s = exp((y - quickRefY) / (QUICK_SCALE_DP * density))
                camera.pinchTo(downX, downY, s, 0f)
            }
        }
    }

    /**
     * Starts tracking two pointers (never [skipIndex], the pointer that is going up); the ones tracked
     * before are kept when they are still down.
     */
    private fun beginTwo(ev: MotionEvent, skipIndex: Int) {
        var a = -1
        var b = -1
        for (pass in 0 until 2) {
            for (i in 0 until ev.pointerCount) {
                if (i == skipIndex || i == a || i == b) continue
                val id = ev.getPointerId(i)
                val known = id == idA || id == idB
                if (pass == 0 && !known) continue
                if (a < 0) a = i else if (b < 0) b = i
            }
        }
        if (a < 0 || b < 0) return
        idA = ev.getPointerId(a)
        idB = ev.getPointerId(b)
        startAx = ev.getX(a); startAy = ev.getY(a)
        startBx = ev.getX(b); startBy = ev.getY(b)
        startSpan = hypot(startBx - startAx, startBy - startAy).coerceAtLeast(1f)
        startFx = (startAx + startBx) / 2f
        startFy = (startAy + startBy) / 2f
        prevAngle = atan2(startBy - startAy, startBx - startAx)
        angleAccum = 0f
        zoomOn = false
        rotOn = false
        twoStartTime = ev.eventTime
        mode = TWO_PENDING
    }

    private fun moveTwo(ev: MotionEvent) {
        if (mode != TWO_PENDING && mode != TWO_TILT && mode != TWO_XFORM) return
        val a = ev.findPointerIndex(idA)
        val b = ev.findPointerIndex(idB)
        if (a < 0 || b < 0) {
            beginTwo(ev, -1)
            return
        }
        val ax = ev.getX(a); val ay = ev.getY(a)
        val bx = ev.getX(b); val by = ev.getY(b)
        val span = hypot(bx - ax, by - ay).coerceAtLeast(1f)
        val angle = atan2(by - ay, bx - ax)
        val fx = (ax + bx) / 2f
        val fy = (ay + by) / 2f
        seenX = fx; seenY = fy
        angleAccum += Math.toDegrees(wrap(angle - prevAngle).toDouble()).toFloat()
        prevAngle = angle

        if (mode == TWO_PENDING) {
            val dAx = ax - startAx; val dAy = ay - startAy
            val dBx = bx - startBx; val dBy = by - startBy
            val spanChange = abs(span - startSpan)
            val arc = abs(Math.toRadians(angleAccum.toDouble())).toFloat() * startSpan / 2f
            val focalMove = hypot(fx - startFx, fy - startFy)
            val minV = min(abs(dAy), abs(dBy))
            val maxV = max(abs(dAy), abs(dBy))
            // tilt: fingers next to each other (not one above the other), both going the same way
            // vertically, about equally far, without spreading or turning
            val sideBySide = abs(startBy - startAy) <= abs(startBx - startAx) * 1.3f
            val tilt = sideBySide && dAy * dBy > 0f && minV > slop * 0.8f && maxV > slop &&
                minV > maxV * 0.35f &&
                abs(dAx) < abs(dAy) * 0.75f + slop * 0.25f && abs(dBx) < abs(dBy) * 0.75f + slop * 0.25f &&
                spanChange < minV * 0.6f + slop * 0.3f
            when {
                tilt -> {
                    mode = TWO_TILT
                    tiltRefY = fy
                    camera.beginTilt()
                }

                spanChange > slop * 1.5f -> {
                    startTransform(fx, fy, span)
                    zoomOn = true
                }

                abs(angleAccum) > ROT_START_DEG && arc > slop * 1.2f -> {
                    startTransform(fx, fy, span)
                    rotOn = true
                }

                focalMove > slop * 2f -> startTransform(fx, fy, span)
            }
            if (mode != TWO_PENDING) twoTap = false
            return
        }

        if (mode == TWO_TILT) {
            // spread far apart after all: it was a pinch
            if (abs(ln(span / startSpan)) > 0.45f && abs(span - startSpan) > slop * 5f) {
                camera.touchUp()
                camera.touchDown()
                startTransform(fx, fy, span)
                zoomOn = true
                return
            }
            camera.tiltTo(-(fy - tiltRefY) / density * TILT_DEG_PER_DP)
            return
        }

        // zoom / rotate / pan. First the event itself with what is already switched on (so the anchor is
        // under the midpoint again), only then possibly switch something on from that picture.
        camera.pinchTo(fx, fy, if (zoomOn) span / spanRef else 1f, if (rotOn) angleAccum - angleRef else 0f)
        if (!zoomOn) {
            val change = abs(span - spanRef)
            val on = if (rotOn) {
                abs(ln(span / spanRef)) > 0.28f && change > slop * 3f
            } else {
                change > slop * 1.5f
            }
            if (on) {
                zoomOn = true
                // restart from the present picture: switching zoom on is not a jump
                reanchor(fx, fy, span)
            }
        }
        if (!rotOn) {
            val turned = abs(angleAccum - angleRef)
            val arc = Math.toRadians(turned.toDouble()).toFloat() * span / 2f
            val on = if (zoomOn) {
                turned > ROT_START_ZOOMING_DEG && arc > slop * 3f
            } else {
                turned > ROT_START_DEG && arc > slop * 1.2f
            }
            if (on) {
                rotOn = true
                reanchor(fx, fy, span)
            }
        }
    }

    private fun startTransform(fx: Float, fy: Float, span: Float) {
        mode = TWO_XFORM
        zoomOn = false
        rotOn = false
        reanchor(fx, fy, span)
    }

    private fun reanchor(fx: Float, fy: Float, span: Float) {
        spanRef = span
        angleRef = angleAccum
        camera.beginPinch(fx, fy)
    }

    private fun wrap(rad: Float): Float {
        var r = rad
        val pi = Math.PI.toFloat()
        while (r > pi) r -= 2f * pi
        while (r < -pi) r += 2f * pi
        return r
    }

    companion object {
        const val NONE = 0
        const val ONE_PENDING = 1
        const val ONE_DRAG = 2
        const val TWO_PENDING = 3
        const val TWO_TILT = 4
        const val TWO_XFORM = 5
        /** Second tap of a double tap is down. */
        const val DOUBLE_PENDING = 6
        const val QUICK_SCALE = 7
        /** One finger left after a two-finger gesture, not moving yet. */
        const val ONE_REST = 8
        /** One finger is drawing on the map (brush tool). */
        const val PAINT = 9
        /** One finger drags something of the host (a handle of a map object, the quick menu). */
        const val GRAB = 10
        /** One finger rests on the map after a long press (precise placing under a magnifier). */
        const val HOLD = 11
        private const val HOLD_MS = 380L

        const val PAINT_START = 0
        const val PAINT_MOVE = 1
        const val PAINT_END = 2
        const val PAINT_CANCEL = 3
        private const val PAINT_KEEP_MS = 450L
        private const val PAINT_KEEP_DP = 48f

        private const val TAP_MS = 300L
        private const val DOUBLE_TAP_MS = 320L
        private const val TWO_TAP_MS = 220L
        private const val DOUBLE_TAP_FACTOR = 2f
        private const val QUICK_SCALE_DP = 110f
        private const val TILT_DEG_PER_DP = 0.38f
        private const val ROT_START_DEG = 8f
        private const val ROT_START_ZOOMING_DEG = 20f
    }
}
