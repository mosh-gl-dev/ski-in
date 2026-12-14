package app.skiin.gesturetest

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Two fingers on the globe (app.skiin.universe): `adb shell input` has one finger only, so the pinch,
 * the two-finger tap and the change between one finger and two are injected from here, through the
 * real input pipeline (UiAutomation), one event per display frame.
 *
 * It instruments itself like [GestureInstrumentation], so the app is never force-stopped. It only
 * injects: the globe must already be on the screen (opened with --ez hud true it writes its camera to
 * logcat, tag SkiInUniverse, which is where the result is read).
 *
 *     adb shell am instrument -w -e g pinch -e x 540 -e y 1170 -e r0 120 -e r1 420 \
 *         app.skiin.gesturetest/.GlobeGestureInstrumentation
 *
 * Gestures (`-e g`), all in screen pixels:
 *  - pinch:   two fingers r0 from (x, y) on a line at `angle` degrees move to r1 from it in `ms`,
 *             while their middle travels by (dx, dy); they rest before they lift (no fling)
 *  - twotap:  two fingers r0 from (x, y) come down and go up again at once
 *  - handoff: one finger drags from (x, y) by (dx, dy); a second one lands r0 to its right and the two
 *             spread to r1 apart; the first one lifts and the second drags on by (dx, dy); it rests
 *             and lifts
 */
class GlobeGestureInstrumentation : Instrumentation() {

    private lateinit var args: Bundle
    private lateinit var ui: UiAutomation
    private var frameMs = 11L
    private var downTime = 0L
    private val ids = ArrayList<Int>()
    private val pos = HashMap<Int, FloatArray>()
    private var refused = 0
    private var sent = 0

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val out = Bundle()
        var ok = false
        try {
            ui = uiAutomation
            val hz = try {
                val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate
            } catch (_: Throwable) {
                60f
            }
            if (hz in 30f..240f) frameMs = max(4L, (1000f / hz).toLong())
            val g = args.getString("g") ?: "pinch"
            when (g) {
                "pinch" -> pinch()
                "twotap" -> twoTap()
                "handoff" -> handoff()
                else -> throw IllegalArgumentException("unknown gesture $g")
            }
            ok = refused == 0
            out.putString("summary", "gesture=$g events=$sent refused=$refused frameMs=$frameMs")
        } catch (e: Throwable) {
            Log.e(TAG, "globe gesture failed", e)
            // never leave a finger down behind
            try {
                while (ids.isNotEmpty()) up(ids.last())
            } catch (_: Throwable) {
            }
            out.putString("summary", "HARNESS ERROR: $e")
        }
        finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, out)
    }

    private fun f(name: String, def: Float): Float = args.getString(name)?.toFloatOrNull() ?: def

    // ------------------------------------------------------------------ gestures

    private fun pinch() {
        val x = f("x", 540f)
        val y = f("y", 1170f)
        val r0 = f("r0", 120f)
        val r1 = f("r1", 420f)
        val dx = f("dx", 0f)
        val dy = f("dy", 0f)
        val a = Math.toRadians(f("angle", 0f).toDouble())
        val ms = f("ms", 600f).toLong()
        val ux = cos(a).toFloat()
        val uy = sin(a).toFloat()
        down(0, x - ux * r0, y - uy * r0)
        rest(40L)
        down(1, x + ux * r0, y + uy * r0)
        rest(80L)
        val n = max(1, (ms / frameMs).toInt())
        for (i in 1..n) {
            val k = i.toFloat() / n
            val r = r0 + (r1 - r0) * k
            val cx = x + dx * k
            val cy = y + dy * k
            move(mapOf(0 to floatArrayOf(cx - ux * r, cy - uy * r), 1 to floatArrayOf(cx + ux * r, cy + uy * r)))
        }
        rest(250L)
        up(1)
        rest(60L)
        up(0)
    }

    private fun twoTap() {
        val x = f("x", 540f)
        val y = f("y", 1170f)
        val r0 = f("r0", 120f)
        down(0, x - r0, y)
        rest(20L)
        down(1, x + r0, y)
        rest(50L)
        up(1)
        rest(15L)
        up(0)
    }

    private fun handoff() {
        val x = f("x", 540f)
        val y = f("y", 1170f)
        val dx = f("dx", 150f)
        val dy = f("dy", 0f)
        val r0 = f("r0", 200f)
        val r1 = f("r1", 400f)
        val steps = max(1, (400L / frameMs).toInt())
        down(0, x, y)
        rest(40L)
        for (i in 1..steps) {
            val k = i.toFloat() / steps
            move(mapOf(0 to floatArrayOf(x + dx * k, y + dy * k)))
        }
        val ax = x + dx
        val ay = y + dy
        rest(60L)
        down(1, ax + r0, ay)
        rest(60L)
        // the two spread about their middle
        val mid = ax + r0 / 2f
        for (i in 1..steps) {
            val k = i.toFloat() / steps
            val half = (r0 + (r1 - r0) * k) / 2f
            move(mapOf(0 to floatArrayOf(mid - half, ay), 1 to floatArrayOf(mid + half, ay)))
        }
        rest(60L)
        up(0)
        rest(60L)
        val bx = mid + r1 / 2f
        for (i in 1..steps) {
            val k = i.toFloat() / steps
            move(mapOf(1 to floatArrayOf(bx + dx * k, ay + dy * k)))
        }
        rest(250L)
        up(1)
    }

    // ------------------------------------------------------------------ fingers

    private fun pace() = SystemClock.sleep(frameMs)

    private fun down(id: Int, x: Float, y: Float) {
        pace()
        pos[id] = floatArrayOf(x, y)
        ids.add(id)
        if (ids.size == 1) {
            downTime = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, 0)
        } else {
            send(MotionEvent.ACTION_POINTER_DOWN, ids.size - 1)
        }
    }

    private fun up(id: Int) {
        pace()
        val idx = ids.indexOf(id)
        if (ids.size == 1) send(MotionEvent.ACTION_UP, 0) else send(MotionEvent.ACTION_POINTER_UP, idx)
        ids.removeAt(idx)
        pos.remove(id)
    }

    private fun move(to: Map<Int, FloatArray>) {
        pace()
        for ((id, p) in to) if (ids.contains(id)) pos[id] = p
        send(MotionEvent.ACTION_MOVE, 0)
    }

    /** The fingers stay where they are (a resting finger still reports). */
    private fun rest(ms: Long) {
        val until = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < until) {
            pace()
            send(MotionEvent.ACTION_MOVE, 0)
        }
    }

    private fun send(action: Int, index: Int) {
        val n = ids.size
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(n) { i ->
            val p = pos[ids[i]]!!
            MotionEvent.PointerCoords().apply { x = p[0]; y = p[1]; pressure = 1f; size = 1f }
        }
        val act = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else {
            action
        }
        val ev = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), act, n, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            sent++
            if (!ui.injectInputEvent(ev, true)) refused++
        } finally {
            ev.recycle()
        }
    }

    private companion object {
        const val TAG = "SkiInGlobeGesture"
    }
}
