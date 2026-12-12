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
            avatarTaps()
        } finally {
            // leave the viewer the way a user would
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
        // the palette opens on "select"; single objects are placed with the tree tool of the area group
        if (!tapView("viewer_tab_area")) fails.add("area tab not found")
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
        // a quick second tap is another object, not a zoom
        val d0 = state().c[3]
        tap(s, 0, P(650f, 1050f), 45)
        SystemClock.sleep(100)
        tap(s, 0, P(655f, 1052f), 45)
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
            if (!tapView("viewer_tab_area")) fails.add("area tab not found")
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
                val b = a + P(60f, -560f)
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
    }
}
