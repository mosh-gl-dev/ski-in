package app.skiin.gesturetest

import android.app.Instrumentation
import android.app.UiAutomation
import android.net.Uri
import android.opengl.Matrix
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import java.util.Locale
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Scripted multi-touch gestures for the 3D viewer, injected through the real input pipeline
 * (UiAutomation), with numeric checks after EVERY injected event:
 *  - the terrain point that was under the finger / between the fingers when the gesture locked is
 *    picked by the debug provider (brute force, independent of the camera code) and projected back
 *    with the same matrices the renderer uses: its distance from the finger is the "drift";
 *  - tilt / heading / distance must only change in the gestures that are meant to change them (a pan
 *    follows the terrain: what must stay is the height of the eye above the ground in the middle of
 *    the screen, not its altitude);
 *  - a handful of terrain points spread over the screen must never move more than the fingers
 *    explain (no jumps, in particular when a finger lands or lifts);
 *  - no NaN, the eye stays above the terrain, frames are drawn while the fingers move, and after
 *    release everything comes to rest.
 */
class GestureTests(
    private val inst: Instrumentation,
    private val only: String?,
    private val shots: Boolean,
) {
    private val ui: UiAutomation = inst.uiAutomation
    private val uri = Uri.parse("content://app.skiin.debug.gesture")

    var passed = 0
        private set
    var failed = 0
        private set
    private var shotNo = 0
    private var viewX = 0
    private var viewY = 0
    private var viewW = 1080
    private var viewH = 2340
    private var spots: List<DoubleArray> = emptyList()
    private var fitDist = 8000.0

    /**
     * One touch event per display frame (90 Hz on a Galaxy A16). A real panel samples faster and
     * Android resamples that to the frame clock; injecting at any other fixed rate (say 60 Hz on a
     * 90 Hz display) beats against the frame clock and the app receives a stuttering finger that no
     * real finger produces.
     */
    private var frameNs = 16_666_667L

    class P(val x: Float, val y: Float) {
        operator fun plus(o: P) = P(x + o.x, y + o.y)
        operator fun minus(o: P) = P(x - o.x, y - o.y)
        operator fun times(k: Float) = P(x * k, y * k)
        fun len() = hypot(x, y)
    }

    class St(b: Bundle) {
        val c: DoubleArray = b.getDoubleArray("cam") ?: DoubleArray(24) { Double.NaN }
        val frames = b.getLong("frames")
        val touchMode = b.getInt("touchMode")
        val seen: FloatArray = b.getFloatArray("seen") ?: FloatArray(4)
        val ready = b.getBoolean("ready")
        val editMode = b.getBoolean("editMode")
        val editCount = b.getInt("editCount")
        val viewX = b.getInt("viewX")
        val viewY = b.getInt("viewY")
        val viewW = b.getInt("viewW")
        val viewH = b.getInt("viewH")
        val avatars: DoubleArray = b.getDoubleArray("avatars") ?: DoubleArray(0)
        val surface: DoubleArray? = b.getDoubleArray("surface")
        val gliding get() = c[15] == 1.0
        val zooming get() = c[16] == 1.0
        val anchorReal get() = c[21] == 1.0
        fun eye(): DoubleArray {
            val h = Math.toRadians(c[4])
            val t = Math.toRadians(c[5])
            return doubleArrayOf(c[0] - sin(h) * sin(t) * c[3], c[1] - cos(h) * sin(t) * c[3], c[2] + cos(t) * c[3])
        }
    }

    // ------------------------------------------------------------------ plumbing

    private fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle {
        val b = inst.context.contentResolver.call(uri, method, arg, extras)
            ?: throw IllegalStateException("debug provider not found - is a DEBUG build of app.skiin installed?")
        b.getString("error")?.let { if (method != "state") log("provider $method: $it") }
        return b
    }

    private fun stateOrNull(): St? {
        val b = call("state")
        return if (b.getBoolean("ok")) St(b) else null
    }

    private fun state(): St = stateOrNull() ?: throw IllegalStateException("the 3D viewer is not open")

    private fun pick(p: P): DoubleArray? {
        val e = Bundle()
        e.putFloat("px", p.x)
        e.putFloat("py", p.y)
        val b = call("pick", null, e)
        return if (b.getBoolean("hit")) b.getDoubleArray("p") else null
    }

    private fun groundZ(x: Double, y: Double): Double {
        val e = Bundle()
        e.putDouble("x", x)
        e.putDouble("y", y)
        return call("ground", null, e).getDouble("z", Double.NaN)
    }

    private fun jump(x: Double, y: Double, dist: Double, tilt: Double, az: Double) {
        val e = Bundle()
        e.putDouble("x", x); e.putDouble("y", y); e.putDouble("dist", dist)
        e.putDouble("tilt", tilt); e.putDouble("az", az)
        call("jump", null, e)
        SystemClock.sleep(120)
    }

    private fun rect(name: String): IntArray? = call("rect", name).getIntArray("rect")

    private fun children(name: String): Int = call("rect", name).getInt("children", 0)

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = ui.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        val b = Bundle()
        b.putString("line", line)
        inst.sendStatus(0, b)
    }

    private fun shot(label: String) {
        if (!shots) return
        shotNo++
        val safe = label.replace(Regex("[^A-Za-z0-9_.-]+"), "_").take(60)
        shell("screencap -p $SHOT_DIR/${String.format(Locale.US, "%03d", shotNo)}_$safe.png")
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun f3(v: Double) = String.format(Locale.US, "%.3f", v)

    /** World point -> view pixel, with exactly the matrices ViewerRenderer builds; null behind the eye. */
    private fun project(c: DoubleArray, w: DoubleArray): P? {
        val tx = c[0].toFloat(); val ty = c[1].toFloat(); val tz = c[2].toFloat()
        val dist = c[3].toFloat()
        val h = Math.toRadians(c[4])
        val t = Math.toRadians(c[5])
        val fx = sin(h).toFloat(); val fy = cos(h).toFloat()
        val st = sin(t).toFloat(); val ct = cos(t).toFloat()
        val ex = tx - fx * st * dist
        val ey = ty - fy * st * dist
        val ez = tz + ct * dist
        val view = FloatArray(16)
        val proj = FloatArray(16)
        val vp = FloatArray(16)
        Matrix.setLookAtM(view, 0, ex, ey, ez, tx, ty, tz, fx * ct, fy * ct, st)
        Matrix.perspectiveM(proj, 0, 45f, viewW.toFloat() / viewH, max(0.3f, dist * 0.03f), dist * 45f + 200f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        val v = floatArrayOf(w[0].toFloat(), w[1].toFloat(), w[2].toFloat(), 1f)
        val o = FloatArray(4)
        Matrix.multiplyMV(o, 0, vp, 0, v, 0)
        if (o[3] <= 1e-6f) return null
        return P((o[0] / o[3] + 1f) / 2f * viewW, (1f - o[1] / o[3]) / 2f * viewH)
    }

    private fun smooth(u: Double): Double = u * u * (3.0 - 2.0 * u)

    private fun lerp(a: P, b: P, u: Double): P = P((a.x + (b.x - a.x) * u).toFloat(), (a.y + (b.y - a.y) * u).toFloat())

    private fun polar(c: P, r: Double, deg: Double): P =
        P((c.x + r * cos(Math.toRadians(deg))).toFloat(), (c.y + r * sin(Math.toRadians(deg))).toFloat())

    // ------------------------------------------------------------------ one scripted gesture

    private class Tracker(val kind: String, val w: DoubleArray, val real: Boolean, val fixed: P?) {
        var maxDrift = 0f
        var n = 0
    }

    private inner class Session(val name: String, val noise: Float = 1f) {
        private val ids = ArrayList<Int>()
        private val nominal = HashMap<Int, P>()
        private val actual = HashMap<Int, P>()
        private val phase = HashMap<Int, DoubleArray>()
        private val rnd = Random(name.hashCode().toLong() * 31 + 7)
        private var downTime = 0L
        private var frameAtNs = 0L
        private var frameNo = 0
        private var firstDown: P? = null

        val fails = ArrayList<String>()
        val start: St = state()
        var last: St = start
        var atRelease: St? = null
        private var framesAtDown = -1L
        private var touchEvents = 0
        var touchFrames = 0L

        var nan = false
        var maxStillJump = 0f
        var maxFrameMove = 0f
        var maxExcess = -1e9f
        var minClear = Double.MAX_VALUE
        var minTilt = Double.MAX_VALUE; var maxTilt = -Double.MAX_VALUE
        var minHead = Double.MAX_VALUE; var maxHead = -Double.MAX_VALUE
        /** Height of the eye above the gesture anchor while a pinch runs: the honest measure of zoom. */
        var minH = Double.MAX_VALUE; var maxH = -Double.MAX_VALUE
        /**
         * While a pan runs: height of the eye above the ground under the pivot, as a fraction of what
         * the pivot distance and the tilt say it should be (1 = the view axis meets the ground exactly
         * at the pivot distance). A pan that follows the terrain keeps it constant.
         */
        var minFollow = Double.MAX_VALUE; var maxFollow = -Double.MAX_VALUE
        /** Pivot distance while a tilt runs (the pivot may be re-seated between gestures without any visible change). */
        var minPivot = Double.MAX_VALUE; var maxPivot = -Double.MAX_VALUE
        var first: St? = null
        val modes = LinkedHashSet<Int>()
        val trackers = ArrayList<Tracker>()
        private var active: Tracker? = null
        private val fixed = ArrayList<Tracker>()
        private val refs = ArrayList<DoubleArray>()
        private var prevRef: Array<P?> = emptyArray()
        var rested = false
        var restMs = 0L
        val postEyes = ArrayList<DoubleArray>()
        var checkExcess = true
        var maxResample = 0f
        var lastFingerMove = 0f
        private val moves = ArrayList<Float>()
        private var prevFrames = 0L

        init {
            for (p in listOf(P(540f, 1300f), P(300f, 1250f), P(780f, 1250f), P(540f, 1020f), P(540f, 1580f), P(330f, 1650f), P(760f, 950f))) {
                pick(p)?.let { refs.add(it) }
            }
            prevRef = Array(refs.size) { project(start.c, refs[it]) }
            shot("${name}_before")
        }

        /** Tracks the terrain point now under view pixel [p]; it is expected to stay exactly there. */
        fun trackFixed(p: P): Boolean {
            val w = pick(p) ?: return false
            fixed.add(Tracker("fixed", w, true, p))
            return true
        }

        fun clearFixed() {
            trackers.addAll(fixed)
            fixed.clear()
        }

        private fun noisy(id: Int, p: P): P {
            if (noise <= 0f) return p
            val ph = phase.getOrPut(id) { doubleArrayOf(rnd.nextDouble() * 6.28, rnd.nextDouble() * 6.28) }
            val nx = rnd.nextGaussian() * 0.8 * noise + 2.2 * noise * sin(frameNo * 0.31 + ph[0])
            val ny = rnd.nextGaussian() * 0.8 * noise + 2.2 * noise * sin(frameNo * 0.27 + ph[1])
            return P((p.x + nx).toFloat(), (p.y + ny).toFloat())
        }

        private fun pace() {
            val now = System.nanoTime()
            if (frameAtNs < now - 60_000_000L) frameAtNs = now
            val wait = (frameAtNs - now) / 1_000_000L
            if (wait > 0) SystemClock.sleep(wait)
            frameAtNs += frameNs
            frameNo++
        }

        private fun send(action: Int, index: Int) {
            val n = ids.size
            val props = Array(n) { i ->
                MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(n) { i ->
                val p = actual[ids[i]]!!
                MotionEvent.PointerCoords().apply { x = p.x + viewX; y = p.y + viewY; pressure = 1f; size = 1f }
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
                if (!ui.injectInputEvent(ev, true)) fails.add("event injection refused")
            } finally {
                ev.recycle()
            }
        }

        /** [still] = false when the finger lands on a map that is moving by itself (it stops it). */
        fun down(id: Int, p: P, still: Boolean = true) {
            pace()
            nominal[id] = p
            actual[id] = p
            ids.add(id)
            if (ids.size == 1) {
                downTime = SystemClock.uptimeMillis()
                firstDown = p
                if (framesAtDown < 0) framesAtDown = last.frames
                send(MotionEvent.ACTION_DOWN, 0)
            } else {
                send(MotionEvent.ACTION_POINTER_DOWN, ids.size - 1)
            }
            sample(if (still) 0f else Float.NaN, still)
        }

        /** Looks at the camera without touching anything. */
        fun watch(ms: Int) {
            val until = SystemClock.uptimeMillis() + ms
            while (SystemClock.uptimeMillis() < until) {
                pace()
                sample(Float.NaN, false)
            }
        }

        /** [still] = false when lifting this finger is supposed to set the map in motion (fling, tap zoom). */
        fun up(id: Int, still: Boolean = true) {
            pace()
            val idx = ids.indexOf(id)
            if (ids.size == 1) {
                send(MotionEvent.ACTION_UP, 0)
            } else {
                send(MotionEvent.ACTION_POINTER_UP, idx)
            }
            ids.removeAt(idx)
            nominal.remove(id)
            actual.remove(id)
            sample(if (still) 0f else Float.NaN, still)
            if (ids.isEmpty()) {
                atRelease = last
                touchFrames = last.frames - framesAtDown
            }
        }

        private fun moveTo(target: Map<Int, P>) {
            pace()
            var disp = 0f
            for ((id, p) in target) {
                if (!ids.contains(id)) continue
                nominal[id] = p
                val np = noisy(id, p)
                disp = max(disp, (np - actual[id]!!).len())
                actual[id] = np
            }
            send(MotionEvent.ACTION_MOVE, 0)
            lastFingerMove = disp
            sample(disp, false)
        }

        /** Moves the fingers for [ms] along f(u), u = 0..1, one event per 60 Hz frame. */
        fun glide(ms: Int, f: (Double) -> Map<Int, P>) {
            val n = max(1, (ms * 1_000_000L / frameNs).toInt())
            for (i in 1..n) moveTo(f(i.toDouble() / n))
        }

        /** Fingers rest (with their natural jitter) for [ms]. */
        fun hold(ms: Int) {
            val keep = HashMap(nominal)
            glide(ms) { keep }
        }

        fun pos(id: Int): P = nominal[id]!!

        private fun sample(fingerMove: Float, expectStill: Boolean) {
            val st = state()
            last = st
            if (ids.isNotEmpty() || expectStill) touchEvents++
            val c = st.c
            for (i in 0 until 12) if (c[i].isNaN() || c[i].isInfinite()) nan = true
            if (nan) return
            if (ids.isNotEmpty()) {
                if (first == null) first = st
                minTilt = min(minTilt, c[5]); maxTilt = max(maxTilt, c[5])
                minHead = min(minHead, c[4]); maxHead = max(maxHead, c[4])
                val m = st.touchMode
                if (m == TWO_XFORM || m == QUICK_SCALE) {
                    val hh = abs(st.eye()[2] - c[20])
                    minH = min(minH, hh); maxH = max(maxH, hh)
                } else if (m == ONE_DRAG) {
                    val gp = groundZ(c[0], c[1])
                    val nominal = cos(Math.toRadians(c[5])) * c[3]
                    if (!gp.isNaN() && nominal > 1.0) {
                        val fr = (st.eye()[2] - gp) / nominal
                        minFollow = min(minFollow, fr); maxFollow = max(maxFollow, fr)
                    }
                } else if (m == TWO_TILT) {
                    minPivot = min(minPivot, c[3]); maxPivot = max(maxPivot, c[3])
                }
            }
            modes.add(st.touchMode)

            // terrain points spread over the screen: how far did the picture move in this frame?
            var move = 0f
            for (i in refs.indices) {
                val p = project(c, refs[i])
                val q = prevRef[i]
                if (p != null && q != null && onScreen(p) && onScreen(q)) move = max(move, (p - q).len())
                prevRef[i] = p
            }
            // While an animation is merely watched (no finger down), one poll can span two display
            // frames (90 / 120 Hz panels) or none: count per drawn frame.
            val drawn = st.frames - prevFrames
            prevFrames = st.frames
            val watching = ids.isEmpty() && !expectStill
            if (watching && drawn > 1) move /= drawn
            maxFrameMove = max(maxFrameMove, move)
            if (!watching || drawn > 0) moves.add(move)
            if (expectStill) maxStillJump = max(maxStillJump, move)
            if (!fingerMove.isNaN() && checkExcess) maxExcess = max(maxExcess, move - (AMP * fingerMove + 6f))

            // the anchored point of the running gesture
            val want: String? = when (st.touchMode) {
                ONE_DRAG -> "pan"
                TWO_XFORM -> "focal"
                QUICK_SCALE -> "quick"
                else -> null
            }
            if (want != active?.kind) {
                active?.let { trackers.add(it) }
                active = null
                if (want != null) {
                    val at = expected(want)
                    val w = if (at != null) pick(at) else null
                    if (w != null) active = Tracker(want, w, st.anchorReal, null)
                }
            }
            active?.let { tr ->
                val e = expected(tr.kind)
                val p = project(c, tr.w)
                if (e != null && p != null) {
                    tr.maxDrift = max(tr.maxDrift, (p - e).len())
                    tr.n++
                }
            }
            for (tr in fixed) {
                val p = project(c, tr.w)
                if (p != null) {
                    tr.maxDrift = max(tr.maxDrift, (p - tr.fixed!!).len())
                    tr.n++
                }
            }

            val e = st.eye()
            val g = groundZ(e[0], e[1])
            if (!g.isNaN()) minClear = min(minClear, e[2] - g)
        }

        private fun onScreen(p: P) = p.x > -200f && p.x < viewW + 200f && p.y > -200f && p.y < viewH + 200f

        /**
         * Where the anchored point has to be: the finger / the midpoint AS THE APP RECEIVED IT. (Android
         * resamples touch positions to the display frame, so at speed they differ by a few pixels from
         * what was injected; the difference is reported separately as "resample".)
         */
        private fun expected(kind: String): P? {
            val seen = P(last.seen[0], last.seen[1])
            val injected = when (kind) {
                "pan" -> if (ids.size == 1) actual[ids[0]] else null
                "focal" -> if (ids.size >= 2) (actual[ids[0]]!! + actual[ids[1]]!!) * 0.5f else null
                else -> null
            }
            if (kind == "quick") return P(last.seen[2], last.seen[3])
            if (injected == null) return null
            maxResample = max(maxResample, (seen - injected).len())
            return seen
        }

        /** After the last finger lifted: samples until the camera has been at rest for a while. */
        fun end(maxMs: Long = 5000L): Session {
            val t0 = SystemClock.uptimeMillis()
            var still = 0
            var prev = last.c
            while (SystemClock.uptimeMillis() - t0 < maxMs) {
                pace()
                sample(Float.NaN, false)
                val c = last.c
                postEyes.add(last.eye() + doubleArrayOf((SystemClock.uptimeMillis() - t0).toDouble()))
                var same = !last.gliding && !last.zooming
                for (i in 0 until 6) {
                    if (abs(c[i] - prev[i]) > 1e-7 * max(1.0, abs(c[i]))) same = false
                    if (abs(c[i] - c[i + 6]) > 1e-7 * max(1.0, abs(c[i]))) same = false
                }
                prev = c
                if (same) still++ else still = 0
                if (still == 1) restMs = SystemClock.uptimeMillis() - t0
                if (still >= 8) break
            }
            rested = still >= 8
            active?.let { trackers.add(it) }
            active = null
            clearFixed()
            shot("${name}_after")
            return this
        }

        fun maxDrift(kind: String? = null, realOnly: Boolean = true): Float {
            var m = -1f
            for (t in trackers) {
                if (kind != null && t.kind != kind) continue
                if (realOnly && !t.real) continue
                if (t.n > 0) m = max(m, t.maxDrift)
            }
            return m
        }

        fun need(cond: Boolean, msg: String) {
            if (!cond) fails.add(msg)
        }

        /** Checks every scenario shares; [drift] < 0 skips the glue check. */
        fun common(drift: Float = DRIFT_PX, kind: String? = null, frameLimit: Boolean = true) {
            need(!nan, "NaN in the camera state")
            need(rested, "camera did not come to rest")
            need(maxStillJump <= STILL_PX, "picture jumped ${f1(maxStillJump.toDouble())} px when a finger landed / lifted")
            if (checkExcess) need(maxExcess <= 0f, "picture moved ${f1(maxExcess.toDouble())} px more in one frame than the fingers explain")
            // a discontinuity is one frame that moves far more than both of its neighbours
            var spike = 0f
            for (i in 1 until moves.size - 1) spike = max(spike, moves[i] - 3f * max(moves[i - 1], moves[i + 1]) - 12f)
            need(spike <= 0f, "picture jerked: one frame moved ${f1(spike.toDouble())} px more than 3x its neighbours (px per frame: ${moves.joinToString(" ") { it.toInt().toString() }})")
            if (frameLimit) need(maxFrameMove <= 0.07f * DIAG, "frame-to-frame move ${f1(maxFrameMove.toDouble())} px > 7 % of the screen diagonal")
            if (minClear != Double.MAX_VALUE) need(minClear >= 1.0, "eye only ${f2(minClear)} m above the terrain")
            if (touchEvents > 12) {
                need(touchFrames >= touchEvents * 0.6, "only $touchFrames frames drawn for $touchEvents touch events")
            }
            if (drift >= 0f) {
                val d = maxDrift(kind)
                need(d >= 0f, "no anchored terrain point could be tracked")
                need(d <= drift, "anchor drifted ${f1(d.toDouble())} px from the finger")
            }
        }

        fun tiltChange() = if (first == null) 0.0 else maxTilt - minTilt
        fun headChange() = if (first == null) 0.0 else maxHead - minHead
        fun distRatio(): Double {
            var r = 1.0
            if (minH != Double.MAX_VALUE && minH > 0.0) r = max(r, maxH / minH)
            if (minPivot != Double.MAX_VALUE && minPivot > 0.0) r = max(r, maxPivot / minPivot)
            return r
        }

        /** Largest over smallest height above the ground in the middle of the screen during the pans (1 = constant). */
        fun followRatio(): Double =
            if (minFollow == Double.MAX_VALUE || minFollow <= 0.0) 1.0 else maxFollow / minFollow

        fun report(extra: String = "") {
            val ok = fails.isEmpty()
            if (ok) passed++ else failed++
            val d = maxDrift(null, true)
            val dv = maxDrift(null, false)
            val sb = StringBuilder()
            sb.append(if (ok) "[PASS] " else "[FAIL] ").append(name)
            sb.append(" | drift ").append(if (d >= 0f) f1(d.toDouble()) + "px" else if (dv >= 0f) "(virtual anchor " + f1(dv.toDouble()) + "px)" else "-")
            sb.append(" | tilt d").append(f2(tiltChange())).append(" head d").append(f2(headChange()))
            sb.append(" dist x").append(f3(distRatio()))
            if (minFollow != Double.MAX_VALUE) sb.append(" follow x").append(f3(followRatio()))
            sb.append(" | still-jump ").append(f1(maxStillJump.toDouble())).append("px")
            sb.append(" | max frame move ").append(f1(maxFrameMove.toDouble())).append("px")
            sb.append(" | frames ").append(touchFrames).append('/').append(touchEvents)
            if (minClear != Double.MAX_VALUE) sb.append(" | eye above ground ").append(f1(minClear)).append("m")
            sb.append(" | rest ").append(restMs).append("ms")
            if (maxResample > 0f) sb.append(" | resample ").append(f1(maxResample.toDouble())).append("px")
            if (extra.isNotEmpty()) sb.append(" | ").append(extra)
            log(sb.toString())
            for (f in fails) log("        -> $f")
        }
    }

    // ------------------------------------------------------------------ scenarios

    private fun wants(name: String) = only == null || name.contains(only, ignoreCase = true)

    private fun waitRest(ms: Long = 3000L) {
        val t0 = SystemClock.uptimeMillis()
        var prev: DoubleArray? = null
        var still = 0
        while (SystemClock.uptimeMillis() - t0 < ms) {
            SystemClock.sleep(40)
            val c = state().c
            var same = prev != null && c[15] == 0.0 && c[16] == 0.0
            if (prev != null) for (i in 0 until 6) if (abs(c[i] - prev[i]) > 1e-7 * max(1.0, abs(c[i])) || abs(c[i] - c[i + 6]) > 1e-7 * max(1.0, abs(c[i]))) same = false
            prev = c
            if (same) still++ else still = 0
            if (still >= 3) return
        }
    }

    private fun spot(i: Int): DoubleArray = spots[i % spots.size]

    private fun place(i: Int, dist: Double, tilt: Double, az: Double) {
        val s = spot(i)
        jump(s[0], s[1], dist, tilt, az)
        waitRest(1500)
    }

    private fun eyeClearance(): Double {
        val e = state().eye()
        val g = groundZ(e[0], e[1])
        return if (g.isNaN()) Double.MAX_VALUE else e[2] - g
    }

    /** Like [place], but turns the view until the camera is not standing in a slope behind it. */
    private fun placeClear(i: Int, dist: Double, tilt: Double, az: Double) {
        for (k in 0 until 8) {
            place(i, dist, tilt, az + 45.0 * k)
            // (a jump into a slope is answered by a steeper view: not what the scenario asked for)
            if (abs(state().c[5] - tilt) < 0.01 && eyeClearance() > max(25.0, dist * 0.1)) return
        }
    }

    fun runAll() {
        shell("am start -n app.skiin/.ui.MainActivity")
        SystemClock.sleep(1200)
        call("open")
        var st: St? = null
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < 40_000) {
            SystemClock.sleep(300)
            st = stateOrNull()
            if (st != null && st.ready && st.viewW > 0) break
        }
        if (st == null || !st.ready) throw IllegalStateException("viewer did not load a terrain (generate the demo mountain first)")
        // the crowd of ambient skiers redraws the map continuously: frozen here, so that every frame
        // that is counted and compared below was caused by a finger
        log("ambient crowd frozen: " + call("ambient", "freeze").getString("info"))
        // the editor in harness mode: no camera flight to a placed object, no first-run guide and no
        // quick menu on a long press of the normal map (the scenarios of those switch it off themselves)
        call("harness", "on")
        waitRest(6000)
        st = state()
        viewX = st.viewX; viewY = st.viewY; viewW = st.viewW; viewH = st.viewH
        val hz = try {
            val dm = inst.context.getSystemService(android.content.Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate
        } catch (_: Throwable) {
            60f
        }
        if (hz in 30f..240f) frameNs = (1e9 / hz).toLong()
        fitDist = st.c[9]
        val sp = ArrayList<DoubleArray>()
        var i = 0
        while (i + 2 < st.avatars.size) {
            val x = st.avatars[i]; val y = st.avatars[i + 1]
            if (!groundZ(x, y).isNaN() && hypot(x, y) > 50.0) sp.add(doubleArrayOf(x, y))
            i += 3
        }
        if (sp.isEmpty()) sp.add(doubleArrayOf(st.c[6], st.c[7]))
        spots = sp
        if (shots) {
            shell("mkdir -p $SHOT_DIR")
            shell("sh -c 'rm -f $SHOT_DIR/*.png'")
        }
        log("display ${f1(hz.toDouble())} Hz: one touch event every ${f2(frameNs / 1e6)} ms")
        log("viewer ${viewW}x$viewH at ($viewX,$viewY), fit distance ${f1(fitDist)} m, ${spots.size} test spots, furthest zoom ${f1(st.c[23])} m")

        try {
            pans()
            climb()
            horizon()
            pinches()
            tilts()
            twists()
            sloppy()
            transitions()
            flings()
            taps()
            jitter()
            zoomRange()
            editTaps()
            panels()
            editPaint()
            editQuickMenu()
            editHandles()
            editLift()
            editAddButton()
            editBuilding()
            editLongPressNormal()
            avatarTaps()
        } finally {
            // leave the viewer the way a user would
            call("harness", "off")
            call("ambient", "run")
            call("rect", "viewer_gl")
            shell("input keyevent 4")
        }
        log("SUMMARY passed=$passed failed=$failed")
    }

    private fun pans() {
        val dirs = listOf("right" to P(430f, 0f), "left" to P(-430f, 0f), "up" to P(0f, -430f), "down" to P(0f, 430f))
        val setups = listOf(
            Triple(0.0, 0.0, 2500.0), Triple(0.0, 135.0, 900.0),
            Triple(45.0, 0.0, 1500.0), Triple(45.0, 120.0, 700.0), Triple(45.0, 250.0, 3500.0),
            Triple(75.0, 0.0, 900.0), Triple(75.0, 200.0, 500.0), Triple(75.0, 310.0, 1800.0),
            Triple(60.0, 45.0, 90.0),
        )
        var n = 0
        for ((tilt, az, dist) in setups) {
            for ((dn, d) in dirs) {
                val name = "pan tilt${tilt.toInt()} az${az.toInt()} dist${dist.toInt()} $dn"
                n++
                if (!wants(name)) continue
                place(n / 4, dist, tilt, az)
                val s = Session(name)
                val a = P(540f - d.x / 2f, 1380f - d.y / 2f)
                val onTerrain = pick(a) != null
                // a slope rising right behind the camera: the pan may have to look steeper to stay out of it
                val nearSlope = abs(state().c[5] - tilt) > 0.01 || eyeClearance() < max(25.0, dist * 0.1)
                val b = a + d
                val perp = P(-d.y, d.x) * (1f / d.len())
                s.down(0, a)
                s.glide(560) { u -> mapOf(0 to lerp(a, b, smooth(u)) + perp * (38f * sin(PI * u).toFloat())) }
                s.hold(130)
                s.up(0)
                s.end()
                s.common(if (onTerrain) DRIFT_PX else -1f, "pan")
                val blocked = nearSlope || s.minClear < max(25.0, dist * 0.06)
                if (blocked) {
                    s.need(s.last.c[5] <= s.first!!.c[5] + 1e-6, "tilt went towards the horizon")
                    s.need(s.followRatio() < 1.6, "pan changed the height above the ground x${f3(s.followRatio())}")
                } else {
                    s.need(s.tiltChange() < 0.05, "pan changed the tilt by ${f2(s.tiltChange())} deg")
                    // The pan follows the terrain: the eye keeps its height above the ground in the middle
                    // of the screen. Where that ground drops out of sight on the way (the view passes over
                    // a summit or the rim of the map) there is nothing to follow; what counts then is where
                    // it ends: the ground in the middle of the screen as far away as before, or none there.
                    val centreOn = pick(P(viewW / 2f, viewH / 2f)) != null
                    val endRatio = s.last.c[3] / s.start.c[3]
                    val kept = s.followRatio() < 1.15 || !centreOn || (endRatio > 0.85 && endRatio < 1.18)
                    s.need(kept, "pan changed the height above the ground x${f3(s.followRatio())} (pivot distance x${f3(endRatio)})")
                }
                s.need(s.headChange() < 0.05, "pan changed the heading by ${f2(s.headChange())} deg")
                // direction: the camera went the opposite way of the finger, measured on screen
                val c0 = s.start.c
                val c1 = s.last.c
                val probe = doubleArrayOf(c0[0], c0[1], c0[2])
                val p0 = project(c0, probe)
                val p1 = project(c1, probe)
                if (p0 != null && p1 != null) {
                    val mv = p1 - p0
                    s.need(mv.x * d.x + mv.y * d.y > 0f, "map moved against the finger")
                }
                s.report((if (onTerrain) "" else "no drawn terrain under the finger: glue not measured ") +
                    (if (blocked) "camera against a slope: allowed to look steeper" else ""))
            }
        }
    }

    /**
     * Dragging the map again and again towards the camera travels UP the mountain: the camera climbs
     * with the terrain, every drag covers about the same ground, and the ground in the middle of the
     * screen stays as far away as it was (it used to slide at a constant altitude and end nose to the snow).
     */
    private fun climb() {
        val name = "pan travels up the mountain keeping its height above the ground"
        if (!wants(name)) return
        val s0 = spot(0)
        val g0 = groundZ(s0[0], s0[1])
        var bestAz = 0.0
        var bestRise = -1e9
        for (k in 0 until 12) {
            val az = k * 30.0
            var rise = 0.0
            var ok = true
            for (r in listOf(500.0, 1000.0, 1500.0)) {
                val g = groundZ(s0[0] + sin(Math.toRadians(az)) * r, s0[1] + cos(Math.toRadians(az)) * r)
                if (g.isNaN()) ok = false else rise = g - g0
            }
            if (ok && rise > bestRise) {
                bestRise = rise
                bestAz = az
            }
        }
        place(0, 600.0, 60.0, bestAz)
        val s = Session(name)
        val c0 = s.start.c
        val travel = ArrayList<Double>()
        for (k in 0 until 6) {
            val before = state().c
            val a = P(540f, 900f)
            val b = P(540f, 1760f)
            s.down(0, a)
            s.glide(420) { u -> mapOf(0 to lerp(a, b, smooth(u))) }
            s.hold(130)
            s.up(0)
            s.watch(250)
            val after = state().c
            travel.add(hypot(after[0] - before[0], after[1] - before[1]))
        }
        s.end()
        s.common(DRIFT_PX, "pan")
        val c1 = s.last.c
        val g1 = groundZ(c1[0], c1[1])
        s.need(c1[3] > c0[3] * 0.8 && c1[3] < c0[3] * 1.25, "distance to the ground went from ${f1(c0[3])} m to ${f1(c1[3])} m")
        s.need(travel.last() > travel.first() * 0.6, "the drags stalled: ${travel.joinToString { f1(it) }} m")
        s.need(s.followRatio() < 1.25, "height above the ground changed x${f3(s.followRatio())}")
        s.need(s.tiltChange() < 0.05 && s.headChange() < 0.05, "tilt / heading changed")
        s.report("six drags: ${travel.joinToString { f1(it) }} m, ground under the screen centre rose ${f1(if (g1.isNaN()) Double.NaN else g1 - g0)} m " +
            "(expected about ${f1(bestRise)} m per 1500 m), pivot distance ${f1(c0[3])} -> ${f1(c1[3])} m")
    }

    /** Grabbing the far distance / the sky at a flat viewing angle: must stay sane, never explode. */
    private fun horizon() {
        val cases = listOf(
            Triple("horizon grab far ground drag down", P(540f, 860f), P(60f, 520f)),
            Triple("horizon grab sky drag sideways", P(300f, 780f), P(480f, 30f)),
            Triple("horizon drag from ground up into the sky", P(540f, 1500f), P(-40f, -740f)),
        )
        for ((name, a, d) in cases) {
            if (!wants(name)) continue
            placeClear(1, 1200.0, 82.0, 20.0)
            val s = Session(name)
            s.checkExcess = false
            val b = a + d
            s.down(0, a)
            s.glide(620) { u -> mapOf(0 to lerp(a, b, smooth(u))) }
            s.hold(120)
            s.up(0)
            s.end()
            // grabbing the far distance legitimately sweeps the foreground across the screen
            s.common(-1f, null, false)
            val e0 = s.start.eye()
            val e1 = s.last.eye()
            val travel = hypot(e1[0] - e0[0], e1[1] - e0[1])
            s.need(travel < s.start.c[3] * 2.5, "camera flew ${f1(travel)} m away (distance ${f1(s.start.c[3])} m)")
            s.need(s.tiltChange() < 0.05 && s.headChange() < 0.05, "pan changed tilt / heading")
            s.report("camera travel ${f1(travel)} m, anchor ${if (s.maxDrift(null, true) >= 0f) "on terrain" else "virtual"}")
        }
    }

    private fun pinches() {
        class C(val label: String, val tilt: Double, val az: Double, val dist: Double, val focal: P, val r0: Double, val r1: Double, val ang: Double)
        val cases = listOf(
            C("out centre top-down", 0.0, 0.0, 2500.0, P(540f, 1350f), 110.0, 330.0, 20.0),
            C("in centre top-down", 0.0, 60.0, 800.0, P(540f, 1350f), 330.0, 120.0, 75.0),
            C("out centre tilt45", 45.0, 30.0, 1800.0, P(540f, 1350f), 100.0, 340.0, -35.0),
            C("in centre tilt45", 45.0, 200.0, 600.0, P(540f, 1350f), 340.0, 110.0, 50.0),
            C("out off-centre tilt45", 45.0, 300.0, 1500.0, P(330f, 1650f), 90.0, 250.0, 10.0),
            C("out off-centre tilt70", 70.0, 0.0, 1200.0, P(720f, 1600f), 100.0, 280.0, 100.0),
            C("in off-centre tilt70", 70.0, 140.0, 500.0, P(360f, 1500f), 270.0, 100.0, -20.0),
            C("out centre tilt75 vertical fingers", 75.0, 250.0, 900.0, P(540f, 1450f), 120.0, 380.0, 90.0),
        )
        var n = 0
        for (c in cases) {
            val name = "pinch ${c.label}"
            n++
            if (!wants(name)) continue
            placeClear(n, c.dist, c.tilt, c.az)
            val s = Session(name)
            s.down(0, polar(c.focal, c.r0, c.ang))
            s.hold(30)
            s.down(1, polar(c.focal, c.r0, c.ang + 180.0))
            s.hold(50)
            s.glide(650) { u ->
                val r = c.r0 + (c.r1 - c.r0) * smooth(u)
                // a real hand: the pair turns a few degrees and wanders a little while pinching
                val a = c.ang + 4.0 * sin(PI * u)
                val f = c.focal + P((14.0 * sin(PI * u)).toFloat(), (-10.0 * sin(2 * PI * u)).toFloat())
                mapOf(0 to polar(f, r, a), 1 to polar(f, r * 1.03, a + 180.0))
            }
            s.hold(110)
            s.up(1)
            s.hold(40)
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "focal")
            s.need(s.modes.contains(TWO_XFORM), "pinch was not recognised as zoom")
            s.need(!s.modes.contains(TWO_TILT), "pinch was taken for a tilt")
            s.need(s.tiltChange() < 1.0, "pinch changed the tilt by ${f2(s.tiltChange())} deg")
            s.need(s.headChange() < 1.5, "pinch changed the heading by ${f2(s.headChange())} deg")
            val got = s.distRatio()
            val want = max(c.r1, c.r0) / min(c.r1, c.r0)
            s.need(got > want * 0.72 && got < want * 1.15, "zoom factor x${f2(got)} for a finger spread of x${f2(want)}")
            s.report("zoom x${f2(got)} for spread x${f2(want)}")
        }
    }

    private fun tilts() {
        class C(val label: String, val tilt: Double, val az: Double, val dist: Double, val dy: Float, val gap: Float)
        val cases = listOf(
            C("up from top-down", 0.0, 0.0, 2000.0, -520f, 260f),
            C("down from tilt70", 70.0, 110.0, 900.0, 560f, 320f),
            C("up from tilt30 wide fingers", 30.0, 220.0, 1400.0, -380f, 480f),
            C("up to the limit", 60.0, 300.0, 1000.0, -700f, 220f),
        )
        var n = 0
        for (c in cases) {
            val name = "tilt ${c.label}"
            n++
            if (!wants(name)) continue
            placeClear(n, c.dist, c.tilt, c.az)
            val s = Session(name)
            val y0 = if (c.dy < 0) 1750f else 1050f
            val a = P(540f - c.gap / 2f, y0)
            val b = P(540f + c.gap / 2f, y0 + 22f)
            s.down(0, a)
            s.hold(40)
            s.down(1, b)
            // the pivot of a tilt is the ground in the middle of the screen
            s.trackFixed(P(viewW / 2f, viewH / 2f))
            s.hold(40)
            s.glide(600) { u ->
                // the second finger starts a little late and drifts sideways a bit
                val ua = smooth(u)
                val ub = smooth(max(0.0, (u - 0.06) / 0.94))
                mapOf(
                    0 to P(a.x + (12.0 * sin(PI * u)).toFloat(), a.y + (c.dy * ua).toFloat()),
                    1 to P(b.x + (18.0 * u).toFloat(), b.y + (c.dy * 0.96 * ub).toFloat()),
                )
            }
            s.hold(100)
            s.up(0)
            s.hold(30)
            s.up(1)
            s.end()
            s.common(DRIFT_PX, "fixed")
            s.need(s.modes.contains(TWO_TILT), "tilt gesture was not recognised")
            s.need(!s.modes.contains(TWO_XFORM), "tilt gesture was taken for zoom / rotate")
            s.need(s.headChange() < 0.05, "tilt changed the heading by ${f2(s.headChange())} deg")
            s.need(s.distRatio() < 1.01, "tilt changed the distance x${f3(s.distRatio())}")
            val t0 = s.first!!.c[5]
            val t1 = s.atRelease!!.c[5]
            val expect = (-c.dy / inst.context.resources.displayMetrics.density * 0.38).toDouble()
            val lo = if (expect > 0) min(82.0 - t0, expect) else max(-t0, expect)
            val gotT = t1 - t0
            // towards the horizon the terrain may stop the camera early: then it must sit right on its clearance
            val blocked = expect > 0 && s.minClear < max(4.0, c.dist * 0.06)
            s.need(gotT * expect > 0 && (blocked || abs(gotT) > abs(lo) * 0.8 - 4.0), "tilt went ${f1(gotT)} deg, expected about ${f1(lo)}")
            s.need(t1 >= -1e-6 && t1 <= 82.0 + 1e-6, "tilt ${f1(t1)} outside 0..82")
            s.report("tilt ${f1(t0)} -> ${f1(t1)} deg")
        }
    }

    private fun twists() {
        class C(val label: String, val tilt: Double, val az: Double, val dist: Double, val focal: P, val r: Double, val a0: Double, val turn: Double)
        val cases = listOf(
            C("clockwise centre top-down", 0.0, 0.0, 2000.0, P(540f, 1350f), 230.0, 10.0, 75.0),
            C("anticlockwise centre tilt45", 45.0, 80.0, 1200.0, P(540f, 1350f), 260.0, 60.0, -70.0),
            C("clockwise off-centre tilt60", 60.0, 190.0, 900.0, P(380f, 1600f), 200.0, -30.0, 60.0),
            C("anticlockwise off-centre tilt70", 70.0, 300.0, 1500.0, P(700f, 1550f), 180.0, 120.0, -55.0),
        )
        var n = 0
        for (c in cases) {
            val name = "twist ${c.label}"
            n++
            if (!wants(name)) continue
            placeClear(n, c.dist, c.tilt, c.az)
            val s = Session(name)
            s.down(0, polar(c.focal, c.r, c.a0))
            s.hold(30)
            s.down(1, polar(c.focal, c.r, c.a0 + 180.0))
            s.hold(50)
            s.glide(700) { u ->
                val a = c.a0 + c.turn * smooth(u)
                // the fingers do not keep their distance perfectly while turning
                val r = c.r * (1.0 + 0.035 * sin(2 * PI * u))
                val f = c.focal + P((8.0 * sin(PI * u)).toFloat(), (6.0 * sin(2 * PI * u)).toFloat())
                mapOf(0 to polar(f, r, a), 1 to polar(f, r * 0.98, a + 180.0))
            }
            s.hold(110)
            s.up(0)
            s.hold(40)
            s.up(1)
            s.end()
            s.common(DRIFT_PX, "focal")
            s.need(!s.modes.contains(TWO_TILT), "twist was taken for a tilt")
            s.need(s.tiltChange() < 0.05, "twist changed the tilt by ${f2(s.tiltChange())} deg")
            s.need(s.distRatio() < 1.03, "twist zoomed x${f3(s.distRatio())}")
            val turned = s.first!!.c[4] - s.atRelease!!.c[4]
            s.need(turned * c.turn > 0 && abs(turned) > abs(c.turn) - 14.0 && abs(turned) < abs(c.turn) + 3.0,
                "map turned ${f1(turned)} deg for a finger twist of ${f1(c.turn)}")
            s.report("map turned ${f1(turned)} deg for a twist of ${f1(c.turn)}")
        }
    }

    private fun sloppy() {
        class C(val label: String, val tilt: Double, val az: Double, val dist: Double)
        val cases = listOf(C("tilt40", 40.0, 15.0, 1600.0), C("tilt68", 68.0, 230.0, 800.0), C("top-down", 0.0, 100.0, 2500.0))
        var n = 0
        for (c in cases) {
            val name = "sloppy pinch+twist+pan ${c.label}"
            n++
            if (!wants(name)) continue
            placeClear(n, c.dist, c.tilt, c.az)
            val s = Session(name, 1.6f)
            val f0 = P(430f, 1560f)
            s.down(0, polar(f0, 130.0, 200.0))
            s.hold(70)
            s.down(1, polar(f0, 130.0, 20.0))
            s.hold(30)
            s.glide(900) { u ->
                val e = smooth(u)
                val f = P((f0.x + 210.0 * e + 30.0 * sin(2 * PI * u)).toFloat(), (f0.y - 260.0 * e).toFloat())
                val r = 130.0 + 190.0 * e + 12.0 * sin(5 * PI * u)
                val a = 20.0 + 52.0 * e
                mapOf(0 to polar(f, r, a + 180.0), 1 to polar(f, r * 1.08, a))
            }
            s.hold(90)
            s.up(1)
            s.hold(30)
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "focal")
            s.need(s.tiltChange() < 0.05, "tilt changed by ${f2(s.tiltChange())} deg")
            s.need(s.distRatio() > 1.6, "zoom did not engage (x${f3(s.distRatio())})")
            s.need(s.headChange() > 15.0, "rotation did not engage (${f1(s.headChange())} deg)")
            s.report("zoom x${f2(s.distRatio())}, turned ${f1(s.headChange())} deg")
        }
    }

    private fun transitions() {
        var name = "transition pan -> second finger -> pinch -> first finger lifts -> pan"
        if (wants(name)) {
            placeClear(0, 1400.0, 55.0, 40.0)
            val s = Session(name)
            val a0 = P(380f, 1560f)
            s.down(0, a0)
            s.glide(330) { u -> mapOf(0 to lerp(a0, P(560f, 1470f), smooth(u))) }
            s.hold(50)
            val b0 = P(760f, 1080f)
            s.down(1, b0)
            s.hold(70)
            val a1 = s.pos(0)
            s.glide(480) { u -> mapOf(0 to lerp(a1, a1 + P(-130f, 150f), smooth(u)), 1 to lerp(b0, b0 + P(90f, -160f), smooth(u))) }
            s.hold(60)
            s.up(0)
            s.hold(90)
            val b1 = s.pos(1)
            s.glide(380) { u -> mapOf(1 to lerp(b1, b1 + P(-260f, 330f), smooth(u))) }
            s.hold(120)
            s.up(1)
            s.end()
            s.common(DRIFT_PX)
            s.need(s.modes.containsAll(listOf(ONE_DRAG, TWO_XFORM, ONE_REST)), "expected pan, zoom and a resting finger, saw ${s.modes}")
            s.need(s.trackers.count { it.kind == "pan" && it.n > 3 } >= 2, "the pan after the pinch did not start")
            s.report("trackers " + s.trackers.joinToString { "${it.kind}:${f1(it.maxDrift.toDouble())}px" })
        }
        name = "transition third finger lands and lifts during a pinch"
        if (wants(name)) {
            placeClear(1, 1000.0, 50.0, 300.0)
            val s = Session(name)
            val f = P(520f, 1400f)
            s.down(0, polar(f, 140.0, 30.0))
            s.down(1, polar(f, 140.0, 210.0))
            s.glide(300) { u -> val r = 140.0 + 90.0 * smooth(u); mapOf(0 to polar(f, r, 30.0), 1 to polar(f, r, 210.0)) }
            s.down(2, P(820f, 1750f))
            s.glide(250) { u -> val r = 230.0 + 80.0 * smooth(u); mapOf(0 to polar(f, r, 30.0), 1 to polar(f, r, 210.0), 2 to P(820f + (40 * u).toFloat(), 1750f)) }
            s.up(2)
            s.glide(250) { u -> val r = 310.0 - 120.0 * smooth(u); mapOf(0 to polar(f, r, 30.0), 1 to polar(f, r, 210.0)) }
            s.hold(80)
            s.up(1)
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "focal")
            s.need(s.tiltChange() < 0.05 && s.headChange() < 1.5, "tilt / heading changed")
            s.report()
        }
        name = "transition two-finger tilt, one finger lifts, the other pans"
        if (wants(name)) {
            placeClear(2, 1300.0, 35.0, 170.0)
            val s = Session(name)
            val a = P(400f, 1700f)
            val b = P(690f, 1715f)
            s.down(0, a)
            s.down(1, b)
            s.glide(380) { u -> mapOf(0 to a + P(0f, (-300 * smooth(u)).toFloat()), 1 to b + P(0f, (-290 * smooth(u)).toFloat())) }
            s.hold(60)
            s.up(1)
            s.hold(70)
            val a1 = s.pos(0)
            s.glide(350) { u -> mapOf(0 to lerp(a1, a1 + P(260f, 180f), smooth(u))) }
            s.hold(120)
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "pan")
            s.need(s.modes.contains(TWO_TILT) && s.modes.contains(ONE_DRAG), "expected tilt then pan, saw ${s.modes}")
            s.report()
        }
    }

    private fun flings() {
        class C(val label: String, val tilt: Double, val az: Double, val dist: Double, val a: P, val d: P)
        val cases = listOf(
            C("right top-down", 0.0, 0.0, 2000.0, P(300f, 1400f), P(520f, 40f)),
            C("down-left tilt50", 50.0, 70.0, 1200.0, P(760f, 1100f), P(-380f, 520f)),
            C("towards the horizon tilt75", 75.0, 160.0, 900.0, P(540f, 1750f), P(30f, -640f)),
            C("pull the distance closer tilt75", 75.0, 290.0, 900.0, P(540f, 1150f), P(-20f, 640f)),
        )
        var n = 0
        for (c in cases) {
            val name = "fling ${c.label}"
            n++
            if (!wants(name)) continue
            placeClear(n, c.dist, c.tilt, c.az)
            val s = Session(name)
            s.checkExcess = false
            s.down(0, c.a)
            // accelerating flick, released at full speed
            s.glide(190) { u -> mapOf(0 to lerp(c.a, c.a + c.d, u * u)) }
            val lastMove = s.lastFingerMove
            val moveBefore = s.maxFrameMove
            s.up(0, false)
            val rel = s.last
            s.end(6000)
            s.common(DRIFT_PX, "pan", false)
            val e0 = rel.eye()
            val e1 = s.last.eye()
            val travel = hypot(e1[0] - e0[0], e1[1] - e0[1])
            s.need(travel > rel.c[3] * 0.02, "no inertia after a fast flick (moved ${f1(travel)} m)")
            s.need(travel < rel.c[3] * 6.0, "inertia threw the camera ${f1(travel)} m away (distance ${f1(rel.c[3])} m)")
            s.need(s.restMs in 250..3500, "inertia lasted ${s.restMs} ms")
            // the glide continues the way the map was moving and only ever slows down:
            // travel per 100 ms window (single samples are too coarse against the 60 Hz frames)
            val win = ArrayList<Double>()
            var prev = e0
            var acc = 0.0
            var edge = 100.0
            var backwards = 0
            for (e in s.postEyes) {
                val dx = e[0] - prev[0]
                val dy = e[1] - prev[1]
                if (dx * (e1[0] - e0[0]) + dy * (e1[1] - e0[1]) < -1e-6) backwards++
                acc += hypot(dx, dy)
                prev = e
                if (e[3] >= edge) {
                    win.add(acc); acc = 0.0; edge += 100.0
                }
            }
            var faster = 0
            for (i in 1 until win.size) if (win[i] > win[i - 1] * 1.2 + travel * 0.01) faster++
            s.need(faster == 0, "inertia sped up $faster times (travel per 100 ms: ${win.joinToString { f1(it) }})")
            s.need(backwards == 0, "inertia reversed $backwards times")
            // no kick at the moment of release: the first glide frames are not faster than the finger was
            s.need(s.maxFrameMove <= max(moveBefore, AMP * lastMove) * 1.6f + 8f, "release kicked the map: ${f1(s.maxFrameMove.toDouble())} px in a frame, ${f1(moveBefore.toDouble())} px before")
            s.need(s.tiltChange() < 0.05 && s.headChange() < 0.05, "fling changed tilt / heading")
            s.report("glide ${f1(travel)} m in ${s.restMs} ms at distance ${f1(rel.c[3])} m")
        }
        val name = "fling stopped by a touch"
        if (wants(name)) {
            placeClear(0, 1500.0, 45.0, 20.0)
            val s = Session(name)
            s.checkExcess = false
            val a = P(300f, 1300f)
            s.down(0, a)
            s.glide(180) { u -> mapOf(0 to lerp(a, a + P(520f, 160f), u * u)) }
            s.up(0, false)
            s.watch(140)
            val gliding = s.last.gliding
            s.down(0, P(540f, 1400f), false)
            s.hold(30)
            val c0 = s.last.c
            s.hold(250)
            val c1 = s.last.c
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "pan")
            s.need(gliding, "there was no glide to stop")
            s.need(abs(c0[0] - c1[0]) < 1e-6 && abs(c0[1] - c1[1]) < 1e-6, "the map kept moving under a resting finger")
            s.report()
        }
    }

    private fun tap(s: Session, id: Int, p: P, ms: Int, still: Boolean = true) {
        s.down(id, p)
        if (ms > 0) SystemClock.sleep(ms.toLong())
        s.up(id, still)
    }

    private fun rangeTo(st: St, w: DoubleArray): Double {
        val e = st.eye()
        return sqrt((e[0] - w[0]) * (e[0] - w[0]) + (e[1] - w[1]) * (e[1] - w[1]) + (e[2] - w[2]) * (e[2] - w[2]))
    }

    private fun taps() {
        var name = "double tap zooms in on the point"
        if (wants(name)) {
            placeClear(0, 1500.0, 50.0, 30.0)
            val s = Session(name, 0.6f)
            s.checkExcess = false
            val p = P(700f, 1550f)
            val w = pick(p)
            s.trackFixed(p)
            tap(s, 0, p, 45)
            SystemClock.sleep(110)
            tap(s, 0, p + P(5f, -4f), 45, false)
            s.end()
            s.common(DRIFT_PX + 6f, "fixed")
            if (w != null) {
                val z = rangeTo(s.start, w) / rangeTo(s.last, w)
                s.need(z > 1.8 && z < 2.2, "double tap zoomed x${f2(z)}")
                s.report("zoom x${f2(z)} in ${s.restMs} ms")
            } else {
                s.fails.add("nothing to pick under the tap")
                s.report()
            }
        }
        name = "two double taps in quick succession zoom x4"
        if (wants(name)) {
            placeClear(0, 2400.0, 50.0, 30.0)
            val s = Session(name, 0.6f)
            s.checkExcess = false
            val p = P(540f, 1400f)
            val w = pick(p)
            tap(s, 0, p, 45)
            SystemClock.sleep(90)
            tap(s, 0, p, 45, false)
            // the second pair lands while the first zoom is still running (the picture is sampled every
            // frame meanwhile: the zoom must go on smoothly through the taps)
            for (k in 0 until 2) {
                s.watch(90)
                s.down(0, p, false)
                s.watch(45)
                s.up(0, false)
            }
            s.end()
            s.common(-1f, null, false)
            if (w != null) {
                val z = rangeTo(s.start, w) / rangeTo(s.last, w)
                s.need(z > 3.6 && z < 4.4, "four quick taps zoomed x${f2(z)} (expected x4)")
                s.report("zoom x${f2(z)} in ${s.restMs} ms")
            } else {
                s.fails.add("nothing to pick under the tap")
                s.report()
            }
        }
        name = "double tap and drag zooms (quick scale)"
        if (wants(name)) {
            placeClear(1, 2200.0, 55.0, 200.0)
            val s = Session(name, 0.6f)
            s.checkExcess = false
            val p = P(420f, 1250f)
            val w = pick(p)
            tap(s, 0, p, 45)
            SystemClock.sleep(110)
            s.down(0, p)
            s.glide(520) { u -> mapOf(0 to P(p.x + (10 * u).toFloat(), p.y + (400.0 * smooth(u)).toFloat())) }
            s.hold(80)
            s.glide(300) { u -> mapOf(0 to P(p.x + 10f, p.y + 400f - (150.0 * smooth(u)).toFloat())) }
            s.hold(80)
            s.up(0)
            s.end()
            s.common(DRIFT_PX, "quick", false)
            s.need(s.modes.contains(QUICK_SCALE), "double tap and drag was not recognised")
            s.need(s.tiltChange() < 0.05 && s.headChange() < 0.05, "tilt / heading changed")
            if (w != null) {
                val z = rangeTo(s.start, w) / rangeTo(s.last, w)
                s.need(z > 1.5 && z < 3.2, "quick scale zoomed x${f2(z)}")
                s.report("zoom x${f2(z)}")
            } else {
                s.report()
            }
        }
        name = "two-finger tap zooms out"
        if (wants(name)) {
            placeClear(2, 700.0, 45.0, 120.0)
            val s = Session(name, 0.6f)
            s.checkExcess = false
            val a = P(430f, 1380f)
            val b = P(650f, 1330f)
            val mid = (a + b) * 0.5f
            val w = pick(mid)
            s.trackFixed(mid)
            s.down(0, a)
            s.down(1, b)
            SystemClock.sleep(40)
            s.up(1)
            s.up(0, false)
            s.end()
            s.common(DRIFT_PX + 6f, "fixed")
            if (w != null) {
                val z = rangeTo(s.last, w) / rangeTo(s.start, w)
                s.need(z > 1.8 && z < 2.2, "two-finger tap zoomed out x${f2(z)}")
                s.report("zoom out x${f2(z)}")
            } else {
                s.report()
            }
        }
        name = "single tap does nothing"
        if (wants(name)) {
            placeClear(0, 1500.0, 50.0, 30.0)
            val s = Session(name, 0.6f)
            tap(s, 0, P(520f, 1300f), 60)
            SystemClock.sleep(500)
            s.end()
            s.common(-1f)
            for (i in 0 until 6) s.need(abs(s.start.c[i] - s.last.c[i]) < 1e-6 * max(1.0, abs(s.start.c[i])), "camera value $i changed")
            s.report()
        }
    }

    private fun jitter() {
        var name = "jitter one resting finger"
        if (wants(name)) {
            placeClear(1, 1200.0, 60.0, 75.0)
            val s = Session(name, 1.3f)
            s.down(0, P(560f, 1420f))
            val c0 = s.last.c
            s.hold(900)
            val c1 = s.last.c
            s.up(0)
            s.end()
            s.common(-1f)
            for (i in 0 until 6) s.need(abs(c0[i] - c1[i]) < 1e-6 * max(1.0, abs(c0[i])), "camera value $i changed under a resting finger")
            s.report()
        }
        name = "jitter two resting fingers"
        if (wants(name)) {
            placeClear(2, 1200.0, 60.0, 75.0)
            val s = Session(name, 1.3f)
            s.down(0, P(400f, 1500f))
            s.down(1, P(700f, 1300f))
            val c0 = s.last.c
            s.hold(900)
            val c1 = s.last.c
            s.need(s.last.touchMode == TWO_PENDING, "resting fingers started a gesture (mode ${s.last.touchMode})")
            // long enough not to count as a two-finger tap
            s.up(1)
            s.up(0)
            s.end()
            s.common(-1f)
            for (i in 0 until 6) s.need(abs(c0[i] - c1[i]) < 1e-6 * max(1.0, abs(c0[i])), "camera value $i changed under resting fingers")
            for (i in 0 until 6) s.need(abs(c0[i] - s.last.c[i]) < 1e-6 * max(1.0, abs(c0[i])), "camera value $i changed after lifting")
            s.report()
        }
    }

    /** From the whole resort down to standing next to a skier and back out. */
    private fun zoomRange() {
        val name = "zoom range whole resort <-> next to a skier"
        if (!wants(name)) return
        place(0, fitDist, 52.0, 0.0)
        val target = spot(0)
        val tz = groundZ(target[0], target[1])
        val w = doubleArrayOf(target[0], target[1], tz)
        val s = Session(name)
        s.checkExcess = false
        val f = P(viewW / 2f, viewH / 2f)
        var closest = Double.MAX_VALUE
        var stuckIn = 0
        var earlyWall = 0
        for (k in 0 until 14) {
            val before = rangeTo(s.last, w)
            // pinch on the skier, wherever the previous (never perfectly centred) pinch left him
            val on = project(state().c, w)
            val a = if (on == null) f else P(on.x.coerceIn(330f, 750f), on.y.coerceIn(1000f, 1700f))
            s.down(0, polar(a, 90.0, 35.0))
            s.down(1, polar(a, 90.0, 215.0))
            s.glide(260) { u -> val r = 90.0 + 230.0 * smooth(u); mapOf(0 to polar(a, r, 35.0), 1 to polar(a, r, 215.0)) }
            s.hold(50)
            s.up(1)
            s.up(0)
            SystemClock.sleep(60)
            val after = rangeTo(state(), w)
            if (after > before * 0.97) {
                stuckIn++
                if (after > 60.0) earlyWall++
            }
            if (k == 2) shot("${name}_halfway")
        }
        SystemClock.sleep(300)
        val near = state()
        closest = rangeTo(near, w)
        shot("${name}_closest")
        val closeClear = s.minClear
        var stuckOut = 0
        for (k in 0 until 16) {
            val before = state().c[3]
            s.down(0, polar(f, 420.0, 100.0))
            s.down(1, polar(f, 420.0, 280.0))
            s.glide(260) { u -> val r = 420.0 - 330.0 * smooth(u); mapOf(0 to polar(f, r, 100.0), 1 to polar(f, r, 280.0)) }
            s.hold(50)
            s.up(1)
            s.up(0)
            SystemClock.sleep(60)
            if (state().c[3] < before * 1.03) stuckOut++
        }
        s.end()
        s.common(DRIFT_PX, "focal", false)
        val far = s.last
        s.need(earlyWall == 0, "zooming in stopped $earlyWall times while still far from the ground")
        s.need(closest < 20.0, "closest zoom still ${f1(closest)} m from the skier")
        val onScreen = project(near.c, w)
        s.need(onScreen != null && onScreen.x > 0f && onScreen.x < viewW && onScreen.y > 0f && onScreen.y < viewH, "the skier is not in the picture at the closest zoom")
        // far enough to see the whole area with room around it - and not so far that it becomes a speck
        s.need(far.c[3] > fitDist * 1.2, "furthest zoom only ${f1(far.c[3])} m (the whole area needs ${f1(fitDist)} m)")
        s.need(far.c[3] < fitDist * 2.5, "zoomed out to ${f1(far.c[3])} m: the area (fits at ${f1(fitDist)} m) is a speck")
        s.need(far.c[3] <= far.c[23] * 1.001, "zoomed out past the limit")
        s.need(s.tiltChange() < 1.0 && s.headChange() < 1.5, "tilt / heading changed while zooming (${f2(s.tiltChange())} / ${f2(s.headChange())})")
        s.report("closest ${f1(closest)} m from the skier (pivot distance ${f1(near.c[3])} m, eye ${f1(closeClear)} m above ground), furthest ${f1(far.c[3])} m; pinches without effect: in $stuckIn/14, out $stuckOut/16")
    }

    private fun uiTap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        for (a in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val ev = MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, x, y, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            ui.injectInputEvent(ev, true)
            ev.recycle()
            SystemClock.sleep(50)
        }
        SystemClock.sleep(350)
    }

    private fun tapView(name: String): Boolean {
        val r = rect(name) ?: return false
        uiTap((r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f)
        return true
    }

    private fun editTaps() {
        val name = "edit mode taps place objects, drags and pinches do not"
        if (!wants(name)) return
        placeClear(0, 900.0, 45.0, 10.0)
        val fails = ArrayList<String>()
        if (!tapView("viewer_btn_edit")) fails.add("edit button not found")
        var st = state()
        if (!st.editMode) fails.add("edit mode did not open")
        call("coachOff")
        // the editor opens on its tool sheet; single objects are placed with the tree tool of "nature"
        if (!tapView("viewer_tab_area")) fails.add("nature category not found")
        SystemClock.sleep(200)
        if (!tapView("viewer_tool_tree")) fails.add("tree tool not found")
        SystemClock.sleep(200)
        val n0 = st.editCount
        val s = Session(name, 0.6f)
        // one tap = one object
        tap(s, 0, P(520f, 1150f), 50)
        SystemClock.sleep(500)
        val n1 = state().editCount
        s.need(n1 == n0 + 1, "a tap added ${n1 - n0} objects")
        // a quick second tap is another object, not a zoom (a finger's width away: a tap right ON the
        // object just placed would select it instead)
        val d0 = state().c[3]
        tap(s, 0, P(650f, 1050f), 45)
        SystemClock.sleep(100)
        tap(s, 0, P(790f, 1010f), 45)
        SystemClock.sleep(600)
        val n2 = state().editCount
        s.need(n2 == n1 + 2, "two quick taps added ${n2 - n1} objects")
        s.need(abs(state().c[3] / d0 - 1.0) < 0.01, "double tap zoomed in edit mode")
        // dragging and pinching still move the map and add nothing
        val a = P(350f, 1150f)
        s.down(0, a)
        s.glide(350) { u -> mapOf(0 to lerp(a, a + P(300f, -120f), smooth(u))) }
        s.hold(100)
        s.up(0)
        val f = P(540f, 1100f)
        s.down(0, polar(f, 120.0, 10.0))
        s.down(1, polar(f, 120.0, 190.0))
        s.glide(350) { u -> val r = 120.0 + 150.0 * smooth(u); mapOf(0 to polar(f, r, 10.0), 1 to polar(f, r, 190.0)) }
        s.hold(80)
        s.up(1)
        s.up(0)
        s.end()
        val n3 = state().editCount
        s.need(n3 == n2, "drag / pinch added ${n3 - n2} objects")
        s.need(s.distRatio() > 1.5, "pinch did not zoom in edit mode")
        s.common(DRIFT_PX)
        // clean up: undo the three objects, leave edit mode
        for (i in 0 until 3) tapView("viewer_btn_undo")
        SystemClock.sleep(400)
        val n4 = state().editCount
        s.need(n4 == n0, "undo left ${n4 - n0} test objects behind")
        tapView("viewer_btn_edit_done")
        st = state()
        s.need(!st.editMode, "edit mode did not close")
        s.fails.addAll(0, fails)
        s.report("objects $n0 -> $n1 -> $n2 -> $n3 -> $n4")
    }

    // ------------------------------------------------------------------ the map editor

    /** State of the editor (EditController.debugInfo) as a map. */
    private fun info(): Map<String, String> {
        val m = HashMap<String, String>()
        for (part in (call("edit").getString("info") ?: "").split(';')) {
            val i = part.indexOf('=')
            if (i > 0) m[part.substring(0, i)] = part.substring(i + 1)
        }
        return m
    }

    private fun Map<String, String>.int(key: String): Int = this[key]?.toIntOrNull() ?: -1
    private fun Map<String, String>.num(key: String): Double = this[key]?.toDoubleOrNull() ?: Double.NaN

    /** Screen position of the handle of [type] of the selected object (view pixels), or null. */
    private fun handle(i: Map<String, String>, type: Int, index: Int = -1): P? {
        for (h in (i["handles"] ?: "").split(',')) {
            val f = h.split(':')
            if (f.size == 4 && f[0].toIntOrNull() == type && (index < 0 || f[1].toIntOrNull() == index)) {
                return P(f[2].toFloat(), f[3].toFloat())
            }
        }
        return null
    }

    private fun screenOf(x: Double, y: Double): P? {
        val e = Bundle()
        e.putDouble("x", x)
        e.putDouble("y", y)
        val b = call("project", null, e)
        return if (b.getBoolean("ok")) P(b.getFloat("px"), b.getFloat("py")) else null
    }

    /** Opens the editor with one tool armed: [path] = the ids to tap in the tool sheet. */
    private fun openEditor(fails: ArrayList<String>, vararg path: String) {
        if (!state().editMode && !tapView("viewer_btn_edit")) fails.add("edit button not found")
        call("coachOff")
        if (info().int("sheet") != 1 && !tapView("viewer_btn_tool")) fails.add("tool button not found")
        for (id in path) {
            SystemClock.sleep(150)
            if (!tapView(id)) fails.add("$id not found in the tool sheet")
        }
        SystemClock.sleep(250)
    }

    private fun undoTo(target: Int): Int {
        var guard = 0
        while (info().int("undo") > target && guard++ < 30) tapView("viewer_btn_undo")
        SystemClock.sleep(400)
        return info().int("undo")
    }

    private fun closeEditor(s: Session) {
        tapView("viewer_btn_edit_done")
        s.need(!state().editMode, "edit mode did not close")
    }

    /** A place on screen with snow under it and no map object near (so a press there selects nothing). */
    private fun freeSpot(candidates: List<P>): P? {
        for (p in candidates) {
            if (pick(p) == null) continue
            return p
        }
        return null
    }

    /**
     * Brush: one finger paints and the map stays put; a second finger landing right after the first
     * turns the gesture into a pinch and leaves no paint; a stroke that starts where the last one ended
     * extends it instead of making a second record; painting the same place again adds nothing; the
     * eraser cuts a stroke in two; undo takes it all back.
     */
    private fun editPaint() {
        val name = "edit: brush paints with one finger, a second finger takes over, strokes join, eraser cuts"
        if (!wants(name)) return
        placeClear(0, 700.0, 30.0, 20.0)
        val fails = ArrayList<String>()
        openEditor(fails, "viewer_tab_area", "viewer_tool_forest")
        val i0 = info()
        val s = Session(name, 0.5f)
        s.checkExcess = false
        s.need(i0["tool"] == "area:forest", "armed tool is ${i0["tool"]}, not the forest brush")
        val mine0 = i0.int("mine")
        val undo0 = i0.int("undo")
        val cam0 = state().c

        // 1. the first finger starts to paint, the second lands 100 ms later: a pinch, no paint
        val f = P(540f, 1150f)
        val a0 = polar(f, 130.0, 20.0)
        val b0 = polar(f, 130.0, 200.0)
        s.down(0, a0)
        s.glide(100) { u -> mapOf(0 to lerp(a0, a0 + P(46f, -10f), u)) }
        s.down(1, b0)
        s.glide(380) { u -> val r = 130.0 + 170.0 * smooth(u); mapOf(0 to polar(f, r, 20.0) + P(46f, -10f), 1 to polar(f, r, 200.0)) }
        s.hold(80)
        s.up(1)
        s.up(0)
        waitRest(1500)
        SystemClock.sleep(300)
        val i1 = info()
        s.need(s.modes.contains(PAINT), "the first finger did not start a stroke (modes ${s.modes})")
        s.need(s.modes.contains(TWO_XFORM), "the second finger did not turn it into a pinch (modes ${s.modes})")
        s.need(i1.int("mine") == mine0, "the interrupted stroke left ${i1.int("mine") - mine0} record(s)")
        val zoom = cam0[3] / state().c[3]
        s.need(zoom > 1.3, "the pinch zoomed only x${f2(zoom)}")

        // 2. a real stroke: one record, and the camera does not move while painting
        // (back to the known scale: the brush is 40 m wide, the strokes must be clearly longer)
        placeClear(0, 700.0, 30.0, 20.0)
        val c1 = state().c
        val p0 = P(170f, 930f)
        val p1 = P(680f, 1070f)
        s.down(0, p0)
        s.glide(650) { u -> mapOf(0 to lerp(p0, p1, smooth(u))) }
        s.hold(60)
        s.up(0)
        SystemClock.sleep(600)
        val i2 = info()
        val c2 = state().c
        s.need(i2.int("mine") == mine0 + 1, "a stroke added ${i2.int("mine") - mine0} records")
        s.need(hypot(c2[0] - c1[0], c2[1] - c1[1]) < 0.01 && abs(c2[3] / c1[3] - 1.0) < 1e-4, "the map moved while painting")
        s.need(i2["sel"] == null, "the stroke was left selected (${i2["sel"]}): the next stroke would not start freely")

        // 3. the next stroke starts where that one ended: one longer stroke, not two
        val p2 = P(880f, 1330f)
        s.down(0, p1 + P(6f, 4f))
        s.glide(600) { u -> mapOf(0 to lerp(p1 + P(6f, 4f), p2, smooth(u))) }
        s.hold(60)
        s.up(0)
        SystemClock.sleep(600)
        val i3 = info()
        s.need(i3.int("mine") == mine0 + 1, "the continued stroke made ${i3.int("mine") - mine0} records instead of 1")
        s.need(i3.int("undo") == undo0 + 2, "the join is not its own undo step (undo ${i3.int("undo") - undo0})")

        // 4. painting over what is painted adds nothing
        val q0 = lerp(p0, p1, 0.25)
        val q1 = lerp(p0, p1, 0.8)
        s.down(0, q0)
        s.glide(450) { u -> mapOf(0 to lerp(q0, q1, smooth(u))) }
        s.up(0)
        SystemClock.sleep(600)
        val i4 = info()
        s.need(i4.int("mine") == mine0 + 1 && i4.int("undo") == undo0 + 2, "painting over the same place changed something (mine ${i4.int("mine") - mine0}, undo ${i4.int("undo") - undo0})")

        // 5. the eraser across the middle of the first part: two pieces
        if (!tapView("viewer_opt_1")) fails.add("eraser chip not found")
        SystemClock.sleep(200)
        val mid = lerp(p0, p1, 0.5)
        val e0 = mid + P(-40f, 170f)
        val e1 = mid + P(40f, -170f)
        s.down(0, e0)
        s.glide(500) { u -> mapOf(0 to lerp(e0, e1, smooth(u))) }
        s.up(0)
        SystemClock.sleep(600)
        val i5 = info()
        s.need(i5.int("mine") == mine0 + 2, "the eraser left ${i5.int("mine") - mine0} strokes instead of 2 pieces")
        s.need(i5.int("undo") == undo0 + 3, "the eraser stroke is not one undo step (undo ${i5.int("undo") - undo0})")
        s.end()

        // 6. undo everything
        undoTo(undo0)
        val i6 = info()
        s.need(i6.int("mine") == mine0, "undo left ${i6.int("mine") - mine0} test strokes behind")
        closeEditor(s)
        s.need(!s.nan, "NaN in the camera")
        s.fails.addAll(0, fails)
        s.report("records $mine0 -> ${i2.int("mine")} -> ${i3.int("mine")} -> ${i4.int("mine")} -> ${i5.int("mine")} -> ${i6.int("mine")}, pinch x${f2(zoom)}")
    }

    /**
     * Long press with the hand tool: the quick menu opens around the finger, the map does not move, and
     * the chosen thing lands exactly on the pressed point - by a tap on an item, or by sliding to it.
     * Long press with a tool armed: the finger steers the spot and the object lands where it lifts.
     */
    private fun editQuickMenu() {
        val name = "edit: long press opens the quick menu and places exactly there"
        if (!wants(name)) return
        placeClear(1, 600.0, 35.0, 0.0)
        val fails = ArrayList<String>()
        openEditor(fails, "viewer_tool_hand")
        val s = Session(name, 0.4f)
        s.checkExcess = false
        val i0 = info()
        val mine0 = i0.int("mine")
        val undo0 = i0.int("undo")
        val cam0 = state().c
        var report = ""
        // a place with snow and nothing on it: a long press ON an object selects that object instead
        var p: P? = null
        var held = -1
        var i1 = i0
        var tried = 0
        for (c in listOf(P(560f, 1250f), P(330f, 1480f), P(760f, 1030f), P(300f, 1000f), P(800f, 1500f), P(540f, 900f))) {
            if (pick(c) == null) continue
            tried++
            s.down(0, c)
            s.hold(620)
            held = state().touchMode
            s.up(0)
            SystemClock.sleep(350)
            i1 = info()
            if (i1["menu"] != null) {
                p = c
                break
            }
            // something was there and got selected: let go of it ("back") and press elsewhere
            if (i1["sel"] != null) shell("input keyevent 4")
            SystemClock.sleep(300)
        }
        if (p == null) {
            fails.add("no free snow under any of the $tried test points (last press: touch mode $held, selected ${i1["sel"]})")
        } else {
            // 1. press, lift, tap an item
            val w = pick(p)!!
            s.need(held == HOLD, "a resting finger was not taken as a long press (touch mode $held)")
            s.need(i1["menu"] != null, "the quick menu did not open")
            s.need(i1.int("mine") == mine0, "the long press itself placed something")
            val c1 = state().c
            s.need(hypot(c1[0] - cam0[0], c1[1] - cam0[1]) < 0.01, "the map moved under the long press")
            val item = (i1["menu"] ?: "").split(',').map { it.split(':') }.firstOrNull { it.size == 3 && it[0] == "TREE" }
            if (item == null) {
                fails.add("no tree in the quick menu (${i1["menu"]})")
            } else {
                tap(s, 0, P(item[1].toFloat(), item[2].toFloat()), 60)
                SystemClock.sleep(500)
                i1 = info()
                s.need(i1.int("mine") == mine0 + 1, "choosing from the menu added ${i1.int("mine") - mine0} objects")
                s.need(i1["sel"] == "TREE", "the new tree is not selected (${i1["sel"]})")
                val off = hypot(i1.num("selX") - w[0], i1.num("selY") - w[1])
                s.need(off < 1.5, "the tree landed ${f2(off)} m from the pressed point")
                report += "menu tap: ${f2(off)} m off"
            }
            // 2. press and slide to an item without lifting
            val p2 = p + P(-190f, 210f)
            val w2 = pick(p2)
            if (w2 != null) {
                tap(s, 0, p + P(250f, -330f), 50) // lets go of the selection
                SystemClock.sleep(300)
                s.down(0, p2)
                s.hold(620)
                val im = info()
                val it2 = (im["menu"] ?: "").split(',').map { it.split(':') }.firstOrNull { it.size == 3 && it[0] == "ROCK" }
                if (it2 == null) {
                    s.up(0)
                    fails.add("no rock in the quick menu (${im["menu"]})")
                } else {
                    val target = P(it2[1].toFloat(), it2[2].toFloat())
                    s.glide(350) { u -> mapOf(0 to lerp(p2, target, smooth(u))) }
                    s.hold(80)
                    s.up(0)
                    SystemClock.sleep(500)
                    val i2 = info()
                    s.need(i2.int("mine") == mine0 + 2, "sliding to an item added ${i2.int("mine") - mine0 - 1} objects")
                    val off = hypot(i2.num("selX") - w2[0], i2.num("selY") - w2[1])
                    s.need(i2["sel"] == "ROCK" && off < 1.5, "the rock (${i2["sel"]}) landed ${f2(off)} m from the pressed point")
                    report += ", slide: ${f2(off)} m off"
                }
            }
            // 3. a tool armed: press, steer, lift
            openEditor(fails, "viewer_tab_area", "viewer_tool_tree")
            val before = info().int("mine")
            val p3 = p + P(200f, 240f)
            val p4 = p3 + P(110f, -90f)
            s.down(0, p3)
            s.hold(620)
            val held3 = state().touchMode
            s.glide(400) { u -> mapOf(0 to lerp(p3, p4, smooth(u))) }
            s.hold(120)
            val seen = state().seen
            val w4 = pick(P(seen[0], seen[1]))
            s.up(0)
            SystemClock.sleep(500)
            val i3 = info()
            s.need(held3 == HOLD, "a resting finger with a tool armed was not taken as a long press (touch mode $held3)")
            s.need(i3.int("mine") == before + 1, "press-steer-lift added ${i3.int("mine") - before} objects")
            if (w4 != null) {
                val off = hypot(i3.num("selX") - w4[0], i3.num("selY") - w4[1])
                s.need(off < 2.0, "the steered tree landed ${f2(off)} m from where the finger lifted")
                report += ", steer: ${f2(off)} m off"
            }
            val c3 = state().c
            s.need(hypot(c3[0] - cam0[0], c3[1] - cam0[1]) < 0.01 && abs(c3[3] / cam0[3] - 1.0) < 1e-4, "the map moved during the long presses")
        }
        s.end()
        undoTo(undo0)
        s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
        closeEditor(s)
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /**
     * Handles of a selected object: the height knob raises a hill (the map does not move), the width
     * knob widens it to where the finger is, the centre moves it with the finger, and a second finger
     * landing during a drag puts the object back and pinches the map.
     */
    private fun editHandles() {
        val name = "edit: handles raise, widen and move a hill; a second finger cancels the drag"
        if (!wants(name)) return
        placeClear(2, 650.0, 50.0, 10.0)
        val fails = ArrayList<String>()
        openEditor(fails, "viewer_tab_height", "viewer_tool_hill")
        val s = Session(name, 0.4f)
        s.checkExcess = false
        val i0 = info()
        val mine0 = i0.int("mine")
        val undo0 = i0.int("undo")
        val cam0 = state().c
        var report = ""
        val p = P(520f, 1250f)
        tap(s, 0, p, 60)
        SystemClock.sleep(700)
        var i = info()
        s.need(i.int("mine") == mine0 + 1 && i["sel"] == "HILL", "a tap with the raise tool did not make a selected hill (sel ${i["sel"]})")
        val hH = handle(i, 2)
        val hR = handle(i, 1)
        val hM = handle(i, 0)
        if (hH == null || hR == null || hM == null) {
            fails.add("the hill has no move / width / height handles (${i["handles"]})")
        } else {
            // 1. widen first (the height of a bump is limited by its width)
            val r0 = i.num("selR")
            val out = hR + P((hR.x - hM.x) * 1.2f, (hR.y - hM.y) * 1.2f)
            s.down(0, hR)
            val grabbed = state().touchMode
            s.glide(450) { u -> mapOf(0 to lerp(hR, out, smooth(u))) }
            s.hold(100)
            val seen = state().seen
            val wEdge = pick(P(seen[0], seen[1]))
            s.up(0)
            SystemClock.sleep(600)
            i = info()
            s.need(grabbed == GRAB, "a finger on the width knob was not taken as a handle drag (touch mode $grabbed)")
            val r1 = i.num("selR")
            s.need(r1 > r0 * 1.5, "the width knob changed the radius only from ${f1(r0)} to ${f1(r1)} m")
            if (wEdge != null) {
                val want = hypot(wEdge[0] - i.num("selX"), wEdge[1] - i.num("selY"))
                s.need(abs(r1 - want) < max(6.0, want * 0.08), "radius ${f1(r1)} m, but the finger is ${f1(want)} m from the centre")
            }
            report += "radius ${f1(r0)} -> ${f1(r1)} m"
            // 2. raise
            val h0 = i.num("selH")
            val hH2 = handle(i, 2) ?: hH
            s.down(0, hH2)
            s.glide(500) { u -> mapOf(0 to lerp(hH2, hH2 + P(0f, -170f), smooth(u))) }
            s.hold(100)
            s.up(0)
            SystemClock.sleep(600)
            i = info()
            val h1 = i.num("selH")
            s.need(h1 > h0 + 8.0, "the height knob raised the hill only from ${f1(h0)} to ${f1(h1)} m")
            s.need(h1 <= r1 * 0.6 + 0.5, "hill of ${f1(h1)} m on a radius of ${f1(r1)} m: a needle")
            report += ", height ${f1(h0)} -> ${f1(h1)} m"
            // 3. move by the centre handle: the hill ends under the finger (minus the grab offset: none here)
            val hM2 = handle(i, 0) ?: hM
            val to = hM2 + P(210f, -150f)
            s.down(0, hM2)
            s.glide(500) { u -> mapOf(0 to lerp(hM2, to, smooth(u))) }
            s.hold(100)
            val seen2 = state().seen
            val wTo = pick(P(seen2[0], seen2[1]))
            s.up(0)
            SystemClock.sleep(600)
            i = info()
            if (wTo != null) {
                val off = hypot(i.num("selX") - wTo[0], i.num("selY") - wTo[1])
                s.need(off < max(3.0, state().c[3] * 0.012), "the moved hill is ${f1(off)} m from the finger")
                report += ", moved to ${f1(off)} m from the finger"
            }
            s.need(i.int("undo") == undo0 + 4, "widen, raise and move are not three undo steps (undo ${i.int("undo") - undo0 - 1})")
            // 4. a second finger during a drag: the hill goes back, the pair zooms
            val x0 = i.num("selX")
            val y0 = i.num("selY")
            val hM3 = handle(i, 0) ?: to
            val other = hM3 + P(-300f, 330f)
            val d0 = state().c[3]
            s.down(0, hM3)
            s.glide(250) { u -> mapOf(0 to lerp(hM3, hM3 + P(120f, 60f), smooth(u))) }
            s.down(1, other)
            s.glide(400) { u -> mapOf(0 to lerp(hM3 + P(120f, 60f), hM3 + P(260f, -90f), smooth(u)), 1 to lerp(other, other + P(-130f, 150f), smooth(u))) }
            s.hold(80)
            s.up(1)
            s.up(0)
            SystemClock.sleep(600)
            i = info()
            val back = hypot(i.num("selX") - x0, i.num("selY") - y0)
            s.need(back < 0.5, "the cancelled drag left the hill ${f1(back)} m away")
            s.need(i.int("undo") == undo0 + 4, "the cancelled drag became an undo step")
            s.need(d0 / state().c[3] > 1.2, "the two fingers did not zoom (x${f2(d0 / state().c[3])})")
            val cNow = state().c
            s.need(!cNow[0].isNaN(), "NaN in the camera")
        }
        s.end()
        undoTo(undo0)
        s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
        closeEditor(s)
        s.need(hypot(cam0[0], cam0[1]).isFinite(), "NaN")
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /** A lift is two taps, and taps near the ends of a lift line found in the GPS data snap onto them. */
    private fun editLift() {
        val name = "edit: a lift is two taps and snaps to the detected lift line"
        if (!wants(name)) return
        val ends = call("lifts").getFloatArray("ends") ?: FloatArray(0)
        val s0 = state()
        if (ends.size < 4) {
            val s = Session(name, 0f)
            s.report("skipped: no lift line was detected in the data")
            return
        }
        // the longest detected line, seen whole from above
        var k = 0
        var bestLen = 0.0
        var j = 0
        while (j + 3 < ends.size) {
            val len = hypot((ends[j + 2] - ends[j]).toDouble(), (ends[j + 3] - ends[j + 1]).toDouble())
            if (len > bestLen) {
                bestLen = len
                k = j
            }
            j += 4
        }
        val bx = ends[k].toDouble(); val by = ends[k + 1].toDouble()
        val tx = ends[k + 2].toDouble(); val ty = ends[k + 3].toDouble()
        jump((bx + tx) / 2, (by + ty) / 2, max(900.0, bestLen * 2.7), 20.0, 0.0)
        waitRest(2000)
        val fails = ArrayList<String>()
        openEditor(fails, "viewer_tab_lifts", "viewer_tool_chair")
        val s = Session(name, 0.4f)
        s.checkExcess = false
        val i0 = info()
        val mine0 = i0.int("mine")
        val undo0 = i0.int("undo")
        val pb = screenOf(bx, by)
        val pt = screenOf(tx, ty)
        var report = "line of ${f1(bestLen)} m"
        if (pb == null || pt == null || pb.y > viewH - 520f || pt.y < 330f) {
            fails.add("the ends of the lift line are not on the free part of the screen ($pb, $pt)")
        } else {
            // a finger's width beside each end
            tap(s, 0, pb + P(34f, 22f), 60)
            SystemClock.sleep(450)
            val i1 = info()
            s.need(i1.int("draft") == 1, "the first tap did not start the line (draft ${i1.int("draft")})")
            tap(s, 0, pt + P(-30f, 26f), 60)
            SystemClock.sleep(700)
            val i2 = info()
            s.need(i2.int("mine") == mine0 + 1 && i2["sel"] == "LIFT", "two taps did not make a lift (sel ${i2["sel"]}, +${i2.int("mine") - mine0})")
            s.need(i2.int("selN") == 2, "the lift has ${i2.int("selN")} points")
            val off = hypot(i2.num("selX") - bx, i2.num("selY") - by)
            s.need(off < 1.0, "the bottom station is ${f1(off)} m from the end of the detected line")
            s.need(handle(i2, 3, 0) != null && handle(i2, 3, 1) != null && handle(i2, 4, 0) != null, "the lift has no station handles / mid point (${i2["handles"]})")
            report += ", bottom station ${f2(off)} m from the detected end"
            // dragging the "+" in the middle bends the line there (a third point)
            val mid = handle(i2, 4, 0)
            if (mid != null) {
                s.down(0, mid)
                s.glide(350) { u -> mapOf(0 to lerp(mid, mid + P(90f, 40f), smooth(u))) }
                s.hold(80)
                s.up(0)
                SystemClock.sleep(600)
                val i3 = info()
                s.need(i3.int("selN") == 3, "dragging the mid point gave ${i3.int("selN")} points instead of 3")
            }
        }
        s.end()
        undoTo(undo0)
        s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
        closeEditor(s)
        s.need(s0.ready, "viewer not ready")
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /** Bearing (degrees clockwise from north) of world point [w] seen from ([cx], [cy]). */
    private fun bearing(cx: Double, cy: Double, w: DoubleArray): Double =
        (Math.toDegrees(atan2(w[0] - cx, w[1] - cy)) + 360.0) % 360.0

    /**
     * The way in for somebody who has never edited: the floating "add to the map" button of the normal
     * map opens the picker, a big tile arms the house, ONE tap puts it there - selected, with its
     * handles, and the tool lets go (a second tap must not drop a second house). "One more" in the
     * snackbar arms it again.
     */
    private fun editAddButton() {
        val name = "edit: the floating add button, pick a house, tap: it stands there selected"
        if (!wants(name)) return
        placeClear(1, 260.0, 35.0, 0.0)
        val fails = ArrayList<String>()
        if (state().editMode) tapView("viewer_btn_edit_done")
        SystemClock.sleep(300)
        val s = Session(name, 0.4f)
        s.checkExcess = false
        var report = ""
        if (rect("viewer_btn_edit") == null) fails.add("the floating add button is not on the normal map")
        tapView("viewer_btn_edit")
        SystemClock.sleep(450)
        call("coachOff")
        SystemClock.sleep(250)
        var i = info()
        val mine0 = i.int("mine")
        val undo0 = i.int("undo")
        s.need(state().editMode, "the add button did not open the editor")
        s.need(i.int("sheet") == 1, "the editor did not open on its picker")
        s.need(rect("viewer_btn_edit") == null, "the floating button stays on top of the editor")
        if (!tapView("viewer_tool_house")) fails.add("no house tile on the first page of the picker")
        SystemClock.sleep(350)
        i = info()
        s.need(i["tool"] == "build:house", "the house tile armed ${i["tool"]}")
        s.need(i.int("sheet") == 0, "the picker stayed open after a tile was chosen")
        s.need(i.int("hint") == 1, "no \"tap here\" finger while the house waits for its tap")
        // a free place: a tap right ON an object would select that one instead
        var placed: P? = null
        var w: DoubleArray? = null
        for (c in listOf(P(540f, 1150f), P(330f, 1350f), P(760f, 1000f), P(300f, 950f), P(780f, 1400f))) {
            w = pick(c) ?: continue
            tap(s, 0, c, 60)
            SystemClock.sleep(600)
            i = info()
            if (i.int("mine") == mine0 + 1) {
                placed = c
                break
            }
            // something was there and got selected: let go of it, arm again, try elsewhere
            shell("input keyevent 4")
            SystemClock.sleep(250)
            if (info()["tool"] != "build:house") {
                tapView("viewer_btn_tool")
                SystemClock.sleep(200)
                tapView("viewer_tool_house")
                SystemClock.sleep(300)
            }
        }
        if (placed == null || w == null) {
            fails.add("no free snow under any of the test points")
        } else {
            s.need(i["sel"] == "BUILDING" && i["selSub"] == "house", "the tap made ${i["sel"]} / ${i["selSub"]}, not a selected house")
            val off = hypot(i.num("selX") - w[0], i.num("selY") - w[1])
            s.need(off < 1.5, "the house stands ${f2(off)} m from the tapped point")
            s.need(i["tool"] == "hand", "the house tool stayed armed after its one house (${i["tool"]})")
            s.need(i.int("snack") == 1, "no \"added - undo\" message")
            s.need(handle(i, 0) != null && handle(i, 1, 0) != null && handle(i, 1, 1) != null && handle(i, 5) != null,
                "the house has no move / width / length / turn handles (${i["handles"]})")
            s.need(rect("viewer_edit_build") != null, "no options row (floors, roof, colours) under the selected house")
            report += "house ${f2(off)} m from the tap, ${i.num("selW").toInt()} x ${i.num("selL").toInt()} m, ${i.int("selFloors")} floors"
            // "one more": armed again, and now it stays armed
            if (!tapView("viewer_btn_snack2")) fails.add("no \"one more\" next to \"undo\"")
            SystemClock.sleep(300)
            i = info()
            s.need(i["tool"] == "build:house" && i.int("repeat") == 1, "\"one more\" did not arm the house again (${i["tool"]}, repeat ${i.int("repeat")})")
            val p2 = placed + P(if (placed.x > 540f) -330f else 330f, -260f)
            if (pick(p2) != null) {
                tap(s, 0, p2, 60)
                SystemClock.sleep(600)
                i = info()
                s.need(i.int("mine") == mine0 + 2, "the second house: ${i.int("mine") - mine0} objects")
                s.need(i["tool"] == "build:house", "the tool let go after \"one more\" (${i["tool"]})")
            }
        }
        s.end()
        undoTo(undo0)
        s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
        closeEditor(s)
        SystemClock.sleep(300)
        s.need(rect("viewer_btn_edit") != null, "the floating add button did not come back after \"done\"")
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /**
     * Handles of a building: the turn knob rotates it with the finger around its middle (the map and
     * the house stay where they are), the side knob makes it as wide as the finger says, "+ floor"
     * adds a floor, a roof chip changes the roof - each one undo step.
     */
    private fun editBuilding() {
        val name = "edit: the rotate handle turns a house, the side knob widens it, options change floors and roof"
        if (!wants(name)) return
        placeClear(2, 170.0, 25.0, 0.0)
        val fails = ArrayList<String>()
        openEditor(fails, "viewer_tool_house")
        val s = Session(name, 0.4f)
        s.checkExcess = false
        val i0 = info()
        val mine0 = i0.int("mine")
        val undo0 = i0.int("undo")
        val cam0 = state().c
        var report = ""
        var i = i0
        for (c in listOf(P(540f, 1050f), P(360f, 1250f), P(740f, 900f), P(330f, 850f))) {
            if (pick(c) == null) continue
            tap(s, 0, c, 60)
            SystemClock.sleep(650)
            i = info()
            if (i.int("mine") == mine0 + 1) break
            shell("input keyevent 4")
            SystemClock.sleep(250)
            if (info()["tool"] != "build:house") openEditor(fails, "viewer_tool_house")
        }
        val hT = handle(i, 5)
        if (i["sel"] != "BUILDING" || hT == null) {
            fails.add("no selected house with a turn handle (sel ${i["sel"]}, handles ${i["handles"]})")
        } else {
            val cx = i.num("selX")
            val cy = i.num("selY")
            val centre = screenOf(cx, cy)
            // 1. turn: the finger goes a sixth of the way round the middle of the house
            val rot0 = i.num("selRot")
            if (centre == null) {
                fails.add("the middle of the house is not on screen")
            } else {
                val r = hypot((hT.x - centre.x).toDouble(), (hT.y - centre.y).toDouble())
                val a0 = Math.toDegrees(atan2((hT.y - centre.y).toDouble(), (hT.x - centre.x).toDouble()))
                val w0 = pick(hT)
                s.down(0, hT)
                val grabbed = state().touchMode
                s.glide(600) { u -> mapOf(0 to polar(centre, r, a0 + 60.0 * smooth(u))) }
                s.hold(120)
                val seen = state().seen
                val w1 = pick(P(seen[0], seen[1]))
                s.up(0)
                SystemClock.sleep(600)
                i = info()
                s.need(grabbed == GRAB, "a finger on the turn knob was not taken as a handle drag (touch mode $grabbed)")
                val rot1 = i.num("selRot")
                var turned = rot1 - rot0
                while (turned > 180.0) turned -= 360.0
                while (turned < -180.0) turned += 360.0
                s.need(abs(turned) > 30.0, "the turn knob turned the house only ${f1(turned)} degrees")
                if (w0 != null && w1 != null) {
                    var want = bearing(cx, cy, w1) - bearing(cx, cy, w0)
                    while (want > 180.0) want -= 360.0
                    while (want < -180.0) want += 360.0
                    s.need(abs(turned - want) < 8.0, "the house turned ${f1(turned)} degrees, the finger went ${f1(want)} round it")
                    report += "turned ${f1(turned)} deg (finger ${f1(want)})"
                }
                s.need(abs(rot1 / 5.0 - Math.round(rot1 / 5.0)) < 1e-3, "rotation ${f1(rot1)} is not a step of five degrees")
                s.need(hypot(i.num("selX") - cx, i.num("selY") - cy) < 0.05, "turning moved the house")
                s.need(i.int("undo") == undo0 + 2, "the turn is not one undo step (undo ${i.int("undo") - undo0 - 1})")
            }
            // 2. wider: the side knob goes away from the middle
            val hW = handle(i, 1, 0)
            val c2 = screenOf(cx, cy)
            if (hW == null || c2 == null) {
                fails.add("no width knob after the turn (${i["handles"]})")
            } else {
                val w0 = i.num("selW")
                val out = hW + P((hW.x - c2.x) * 0.8f, (hW.y - c2.y) * 0.8f)
                s.down(0, hW)
                s.glide(450) { u -> mapOf(0 to lerp(hW, out, smooth(u))) }
                s.hold(120)
                val seen = state().seen
                val wEdge = pick(P(seen[0], seen[1]))
                s.up(0)
                SystemClock.sleep(600)
                i = info()
                val w1 = i.num("selW")
                s.need(w1 > w0 * 1.3, "the side knob changed the width only from ${f1(w0)} to ${f1(w1)} m")
                if (wEdge != null) {
                    val want = 2.0 * hypot(wEdge[0] - cx, wEdge[1] - cy)
                    s.need(abs(w1 - want) < max(1.5, want * 0.1), "width ${f1(w1)} m, but the finger is ${f1(want / 2)} m from the middle")
                }
                s.need(hypot(i.num("selX") - cx, i.num("selY") - cy) < 0.05, "resizing moved the middle of the house")
                report += ", width ${f1(w0)} -> ${f1(w1)} m"
            }
            // 3. the options row: one more floor, another roof
            val f0 = i.int("selFloors")
            if (!tapView("viewer_build_plus")) fails.add("no \"+ floor\" in the options row")
            SystemClock.sleep(450)
            i = info()
            s.need(i.int("selFloors") == f0 + 1, "\"+ floor\": $f0 -> ${i.int("selFloors")} floors")
            val roof0 = i["selRoof"]
            if (!tapView("viewer_build_roof")) fails.add("no roof chip in the options row")
            SystemClock.sleep(350)
            if (!tapView("viewer_opt_2")) fails.add("no roof choices after a tap on the roof chip")
            SystemClock.sleep(450)
            i = info()
            s.need(i["selRoof"] != roof0, "the roof stayed $roof0")
            s.need(i["sel"] == "BUILDING", "the house lost its selection while its options were changed")
            report += ", floors $f0 -> ${i.int("selFloors")}, roof $roof0 -> ${i["selRoof"]}"
            val c3 = state().c
            s.need(hypot(c3[0] - cam0[0], c3[1] - cam0[1]) < 0.01 && abs(c3[3] / cam0[3] - 1.0) < 1e-4, "the map moved while the house was shaped")
        }
        s.end()
        undoTo(undo0)
        s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
        closeEditor(s)
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /**
     * A long press on the NORMAL map (no edit mode, nothing armed): the editor opens on its quick menu
     * around the finger, the chosen house stands on the pressed point, and the camera goes to look at
     * it. "Back" on the open menu leaves the editor again as if nothing happened.
     */
    private fun editLongPressNormal() {
        val name = "edit: a long press on the normal map opens the quick menu; the house lands there and is shown"
        if (!wants(name)) return
        placeClear(1, 1400.0, 40.0, 30.0)
        if (state().editMode) tapView("viewer_btn_edit_done")
        SystemClock.sleep(300)
        call("harness", "off")
        val fails = ArrayList<String>()
        val s = Session(name, 0.4f)
        s.checkExcess = false
        var report = ""
        try {
            val count0 = state().editCount
            var p: P? = null
            var i = info()
            var held = -1
            for (c in listOf(P(560f, 1200f), P(330f, 1400f), P(760f, 1000f), P(300f, 950f), P(800f, 1450f), P(540f, 850f))) {
                if (pick(c) == null) continue
                s.down(0, c)
                s.hold(620)
                held = state().touchMode
                s.up(0)
                SystemClock.sleep(400)
                i = info()
                if (i["menu"] != null) {
                    p = c
                    break
                }
                // (a press right on something big enough to see selects it: let go, leave, try elsewhere)
                if (state().editMode) {
                    shell("input keyevent 4")
                    SystemClock.sleep(250)
                    if (state().editMode) tapView("viewer_btn_edit_done")
                    SystemClock.sleep(300)
                }
            }
            if (p == null) {
                fails.add("no long press on the normal map opened the quick menu (touch mode $held, selected ${i["sel"]})")
                s.end()
            } else {
                val w = pick(p)!!
                s.need(held == HOLD, "a resting finger was not taken as a long press (touch mode $held)")
                s.need(state().editMode, "the quick menu is open but the editor is not")
                s.need(state().editCount == count0, "the long press itself placed something")
                // 1. "back": the menu closes and so does the editor that only opened for it
                shell("input keyevent 4")
                SystemClock.sleep(450)
                s.need(!state().editMode, "\"back\" on the quick menu did not leave the editor")
                s.need(rect("viewer_gl") != null, "\"back\" on the quick menu closed the map")
                // 2. again, and this time a house
                s.down(0, p)
                s.hold(620)
                s.up(0)
                SystemClock.sleep(400)
                i = info()
                val mine0 = i.int("mine")
                val undo0 = i.int("undo")
                val item = (i["menu"] ?: "").split(',').map { it.split(':') }.firstOrNull { it.size == 3 && it[0] == "build_house" }
                if (item == null) {
                    fails.add("no house in the quick menu (${i["menu"]})")
                    shell("input keyevent 4")
                } else {
                    uiTap(item[1].toFloat() + viewX, item[2].toFloat() + viewY)
                    SystemClock.sleep(500)
                    i = info()
                    s.need(i.int("mine") == mine0 + 1 && i["sel"] == "BUILDING", "the menu made ${i["sel"]} (+${i.int("mine") - mine0}), not a selected house")
                    val off = hypot(i.num("selX") - w[0], i.num("selY") - w[1])
                    s.need(off < 1.5, "the house landed ${f2(off)} m from the pressed point")
                    // the camera goes there: the house is big enough to see and in the free part of the screen
                    waitRest(4000)
                    SystemClock.sleep(300)
                    val at = screenOf(i.num("selX"), i.num("selY"))
                    s.need(at != null && at.y > 300f && at.y < viewH - 700f && at.x > 100f && at.x < viewW - 100f,
                        "after the flight the house is at $at: not in the free part of the screen")
                    val d = state().c[3]
                    s.need(d < 700.0, "the camera did not fly in to show the house (distance ${f1(d)} m)")
                    report += "house ${f2(off)} m from the press, shown from ${f1(d)} m at ${at?.let { "(" + it.x.toInt() + ", " + it.y.toInt() + ")" }}"
                    i = info()
                    s.need(handle(i, 0) != null && handle(i, 5) != null, "no handles on the house after the flight (${i["handles"]})")
                }
                s.end()
                undoTo(undo0)
                s.need(info().int("mine") == mine0, "undo left ${info().int("mine") - mine0} test objects behind")
                closeEditor(s)
            }
        } finally {
            call("harness", "on")
        }
        s.fails.addAll(0, fails)
        s.report(report)
    }

    /**
     * The list of skiers (with the status text under it) lives in the pill at the top, which opens on
     * a tap of its header: make sure it is open / closed.
     */
    private fun topPanel(open: Boolean): Boolean {
        val isOpen = rect("viewer_txt_status") != null
        if (isOpen == open) return true
        if (!tapView("viewer_top_header")) return false
        SystemClock.sleep(450)
        return (rect("viewer_txt_status") != null) == open
    }

    private fun centre(name: String): P? {
        val r = rect(name) ?: return null
        return P((r[0] + r[2]) / 2f - viewX, (r[1] + r[3]) / 2f - viewY)
    }

    /**
     * The translucent panels over the map do not swallow gestures: a drag or a pinch that starts on the
     * background of a panel (or with one finger on it) moves the map, a second finger on the map takes
     * a held button away from the first, and only a TAP on a panel does nothing.
     */
    private fun panels() {
        var name = "panel: a drag that starts on the top panel moves the map"
        if (wants(name)) {
            placeClear(0, 1500.0, 15.0, 0.0)
            topPanel(true)
            val a = centre("viewer_txt_status")
            val s = Session(name)
            if (a == null) {
                s.fails.add("status text of the top panel not found")
            } else {
                val onTerrain = pick(a) != null
                val b = a + P(-240f, 520f)
                s.down(0, a)
                s.glide(450) { u -> mapOf(0 to lerp(a, b, smooth(u))) }
                s.hold(130)
                s.up(0)
                s.end()
                s.common(if (onTerrain) DRIFT_PX else -1f, "pan")
                s.need(s.modes.contains(ONE_DRAG), "the drag did not reach the map (modes ${s.modes})")
                val moved = hypot(s.last.c[0] - s.start.c[0], s.last.c[1] - s.start.c[1])
                s.need(moved > 60.0, "the map moved only ${f1(moved)} m")
                s.report("map moved ${f1(moved)} m")
            }
            if (a == null) s.report()
            topPanel(false)
        }
        name = "panel: a pinch with the first finger on the top panel zooms the map"
        if (wants(name)) {
            placeClear(1, 1500.0, 15.0, 0.0)
            topPanel(true)
            val a = centre("viewer_txt_status")
            val s = Session(name)
            if (a == null) {
                s.fails.add("status text of the top panel not found")
                s.report()
            } else {
                val b = P(420f, 1250f)
                s.down(0, a)
                s.hold(40)
                s.down(1, b)
                s.hold(40)
                s.glide(520) { u -> mapOf(0 to lerp(a, a + P(40f, -60f), smooth(u)), 1 to lerp(b, b + P(-160f, 560f), smooth(u))) }
                s.hold(100)
                s.up(1)
                s.up(0)
                s.end()
                s.common(-1f)
                s.need(s.modes.contains(TWO_XFORM), "the pinch did not reach the map (modes ${s.modes})")
                s.need(s.distRatio() > 1.3, "pinch zoomed only x${f3(s.distRatio())}")
                s.report("zoom x${f2(s.distRatio())}")
            }
            topPanel(false)
        }
        name = "panel: a second finger on the map takes a held button away (pinch, no click)"
        if (wants(name)) {
            placeClear(2, 1500.0, 15.0, 0.0)
            val a = centre("viewer_btn_more")
            val s = Session(name)
            if (a == null) {
                s.fails.add("display button not found")
                s.report()
            } else {
                val b = P(540f, 1500f)
                s.down(0, a)
                s.hold(60)
                s.down(1, b)
                s.hold(40)
                s.glide(520) { u -> mapOf(1 to lerp(b, b + P(-30f, -620f), smooth(u))) }
                s.hold(100)
                s.up(1)
                s.up(0)
                s.end()
                s.common(-1f)
                s.need(s.modes.contains(TWO_XFORM), "the pinch did not reach the map (modes ${s.modes})")
                s.need(s.distRatio() > 1.3, "pinch zoomed only x${f3(s.distRatio())}")
                SystemClock.sleep(300)
                val opened = rect("viewer_panel_settings") != null
                s.need(!opened, "the button was clicked: the display settings opened")
                if (opened) tapView("viewer_btn_more")
                s.report("zoom x${f2(s.distRatio())}")
            }
        }
        name = "panel: a tap on the edit panel places nothing, a drag from it moves the map"
        if (wants(name)) {
            placeClear(0, 900.0, 20.0, 10.0)
            val fails = ArrayList<String>()
            if (!tapView("viewer_btn_edit")) fails.add("edit button not found")
            call("coachOff")
            if (!tapView("viewer_tab_area")) fails.add("nature category not found")
            SystemClock.sleep(200)
            if (!tapView("viewer_tool_tree")) fails.add("tree tool not found")
            SystemClock.sleep(200)
            val n0 = state().editCount
            val a = centre("viewer_txt_edit_hint")
            val s = Session(name, 0.6f)
            if (a == null) {
                fails.add("hint text of the edit panel not found")
            } else {
                tap(s, 0, a, 50)
                SystemClock.sleep(500)
                val n1 = state().editCount
                s.need(n1 == n0, "a tap on the panel added ${n1 - n0} objects under it")
                // (the hint pill is at the top of the screen: the drag goes down from it)
                val b = a + P(60f, 560f)
                s.down(0, a)
                s.glide(420) { u -> mapOf(0 to lerp(a, b, smooth(u))) }
                s.hold(120)
                s.up(0)
                s.end()
                s.common(-1f)
                s.need(s.modes.contains(ONE_DRAG), "the drag from the panel did not reach the map (modes ${s.modes})")
                val moved = hypot(s.last.c[0] - s.start.c[0], s.last.c[1] - s.start.c[1])
                s.need(moved > 30.0, "the map moved only ${f1(moved)} m")
                val n2 = state().editCount
                s.need(n2 == n0, "the drag added ${n2 - n0} objects")
                for (i in 0 until n2 - n0) tapView("viewer_btn_undo")
            }
            tapView("viewer_btn_edit_done")
            s.need(!state().editMode, "edit mode did not close")
            s.fails.addAll(0, fails)
            s.report()
        }
    }

    private fun avatarTaps() {
        val name = "tapping a name in the list flies to that skier"
        if (!wants(name)) return
        placeClear(0, 2500.0, 50.0, 0.0)
        val kids = children("viewer_legend")
        val s = Session(name, 0f)
        s.checkExcess = false
        var flown = 0
        for (i in 0 until min(kids, 4)) {
            // (a tap on a name closes the list again)
            topPanel(true)
            // (this phone records real GPS: its own skier may move a few metres while the camera
            // flies, so the place it was at when the name was tapped counts as well)
            val before = state().avatars
            if (!tapView("viewer_legend#$i")) continue
            waitRest(3000)
            val st = state()
            var best = Double.MAX_VALUE
            var k = 0
            while (k + 2 < st.avatars.size) {
                best = min(best, hypot(st.c[0] - st.avatars[k], st.c[1] - st.avatars[k + 1]))
                k += 3
            }
            k = 0
            while (k + 2 < before.size) {
                best = min(best, hypot(st.c[0] - before[k], st.c[1] - before[k + 1]))
                k += 3
            }
            if (best < 2.0) flown++ else s.fails.add("row $i: camera ended ${f1(best)} m from the nearest skier")
        }
        topPanel(false)
        s.need(kids > 0, "the device list is empty")
        s.need(flown >= min(kids, 4) && flown > 0, "only $flown of ${min(kids, 4)} rows flew to their skier")
        // and the map still answers to the finger afterwards
        val a = P(400f, 1500f)
        s.down(0, a)
        s.glide(300) { u -> mapOf(0 to lerp(a, a + P(250f, -150f), smooth(u))) }
        s.hold(100)
        s.up(0)
        s.end()
        s.need(!s.nan && s.rested, "NaN or no rest")
        s.need(s.maxDrift("pan") in 0f..DRIFT_PX, "pan after the flight drifted ${s.maxDrift("pan")} px")
        s.report("$flown of $kids rows")
    }

    companion object {
        const val TAG = "SkiInGesture"
        const val SHOT_DIR = "/sdcard/Download/skiin_gesture"

        /** Largest allowed distance between the finger and the terrain point it grabbed, pixels. */
        const val DRIFT_PX = 10f

        /** Largest picture movement in a frame in which only a finger landed or lifted, pixels. */
        const val STILL_PX = 3f

        /** How much more than a finger a terrain point elsewhere on screen may move (perspective, zoom leverage). */
        const val AMP = 12f
        val DIAG = hypot(1080f, 2340f)

        // ViewerTouch states
        const val ONE_DRAG = 2
        const val TWO_PENDING = 3
        const val TWO_TILT = 4
        const val TWO_XFORM = 5
        const val QUICK_SCALE = 7
        const val ONE_REST = 8
        const val PAINT = 9
        const val GRAB = 10
        const val HOLD = 11
    }
}
