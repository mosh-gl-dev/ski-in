package app.skiin.debug

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import app.skiin.viewer.Viewer3DActivity
import app.skiin.viewer.ViewerDebug
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Debug-only window into the 3D viewer for the gesture test harness (module :gesturetest, see
 * README). It never changes user data; "jump" only moves the camera.
 *
 * Methods of `call()`:
 *  - open: starts the viewer (the app must be in the foreground)
 *  - state: camera state (ViewerCamera.debugState), frame counter, touch state, view position, avatars
 *  - pick (px, py): terrain point under a view pixel, found by a slow brute-force march that shares
 *    no code with the picking of the camera
 *  - ground (x, y): render-space height of the drawn surface
 *  - jump (x, y, dist, tilt, az): puts the camera pivot on the ground at (x, y)
 *  - rect (arg = view id name, optionally "#childIndex"): position of a view on screen
 *  - edit: state of the map editor (EditController.debugInfo); coachOff: hides its first-run coach
 *  - lifts: ends of the lift lines detected in the GPS data; project (x, y): screen pixel of a terrain point
 *  - ambient (arg = "freeze" / "run" / anything else): stops / restarts the crowd of ambient skiers and
 *    reports how many there are and how many the last frame drew
 */
class GestureProbeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        try {
            if (method == "open") {
                val ctx = context ?: return out
                // (arg = the id of a resort of the bundled index: the viewer opens on its official map)
                val i = Intent(ctx, Viewer3DActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!arg.isNullOrEmpty()) i.putExtra("app.skiin.viewer.RESORT_ID", arg)
                ctx.startActivity(i)
                out.putBoolean("ok", true)
                return out
            }
            val a = ViewerDebug.current
            if (a == null) {
                out.putBoolean("ok", false)
                out.putString("error", "viewer not open")
                return out
            }
            when (method) {
                "state" -> state(a, out)
                "pick" -> pick(a, extras!!.getFloat("px"), extras.getFloat("py"), out)
                "ground" -> {
                    val g = a.height.ground(extras!!.getDouble("x").toFloat(), extras.getDouble("y").toFloat(), 0)
                    out.putDouble("z", if (g.isNaN()) Double.NaN else ((g - a.z0()) * a.exaggeration()).toDouble())
                    out.putBoolean("ok", true)
                }
                "jump" -> jump(a, extras!!, out)
                "edit" -> {
                    out.putString("info", onMain { a.editInfo() } ?: "")
                    out.putBoolean("ok", true)
                }
                "coachOff" -> {
                    onMain { a.editCoachOff() }
                    out.putBoolean("ok", true)
                }
                // "on": the editor neither flies the camera nor reacts to a long press on the normal map
                "harness" -> {
                    onMain { a.editHarness(arg != "off") }
                    out.putBoolean("ok", true)
                }
                "lifts" -> {
                    // every detected lift line: base x, y and top x, y (frame metres)
                    val list = a.liftTraces()
                    val ends = FloatArray(list.size * 4)
                    for (i in list.indices) {
                        val p = list[i]
                        val n = p.size / 3
                        if (n < 2) continue
                        ends[i * 4] = p[0]; ends[i * 4 + 1] = p[1]
                        ends[i * 4 + 2] = p[(n - 1) * 3]; ends[i * 4 + 3] = p[(n - 1) * 3 + 1]
                    }
                    out.putFloatArray("ends", ends)
                    out.putBoolean("ok", true)
                }
                "project" -> {
                    // screen pixel of the terrain point at frame (x, y)
                    val x = extras!!.getDouble("x")
                    val y = extras.getDouble("y")
                    val g = a.height.ground(x.toFloat(), y.toFloat(), 0).let { if (it.isNaN()) a.height.nearest(x.toFloat(), y.toFloat()) else it }
                    val p = FloatArray(3)
                    val ok = !g.isNaN() && a.camera.project(x, y, ((g - a.z0()) * a.exaggeration()).toDouble(), p)
                    out.putFloat("px", p[0])
                    out.putFloat("py", p[1])
                    out.putBoolean("ok", ok)
                }
                "ambient" -> {
                    out.putString("info", a.ambient(arg ?: ""))
                    out.putBoolean("ok", true)
                }
                "rect" -> rect(a, arg ?: "", out)
                else -> out.putString("error", "unknown method $method")
            }
        } catch (t: Throwable) {
            out.putBoolean("ok", false)
            out.putString("error", t.toString())
        }
        return out
    }

    private fun state(a: ViewerDebug.Access, out: Bundle) {
        val cam = DoubleArray(24)
        a.camera.debugState(cam)
        out.putDoubleArray("cam", cam)
        out.putLong("frames", a.frames())
        out.putInt("touchMode", a.touchMode())
        out.putFloatArray("seen", a.touchSeen())
        out.putBoolean("ready", a.ready())
        out.putBoolean("editMode", a.editMode())
        out.putInt("editCount", a.editCount())
        val loc = IntArray(2)
        a.view.getLocationOnScreen(loc)
        out.putInt("viewX", loc[0])
        out.putInt("viewY", loc[1])
        out.putInt("viewW", a.view.width)
        out.putInt("viewH", a.view.height)
        val z0 = a.z0()
        val ex = a.exaggeration()
        val av = a.avatars()
        val arr = DoubleArray(av.size * 3)
        for (i in av.indices) {
            val g = a.height.ground(av[i].x, av[i].y, 0)
            arr[i * 3] = av[i].x.toDouble()
            arr[i * 3 + 1] = av[i].y.toDouble()
            arr[i * 3 + 2] = (((if (g.isNaN()) av[i].z else g) - z0) * ex).toDouble()
        }
        out.putDoubleArray("avatars", arr)
        val s = a.height.surface
        if (s != null) {
            out.putDoubleArray(
                "surface",
                doubleArrayOf(s.x0.toDouble(), s.y0.toDouble(), s.cell.toDouble(), s.nx.toDouble(), s.ny.toDouble()),
            )
        }
        out.putBoolean("ok", true)
    }

    /** Brute force: walk along the ray of the pixel in small steps until it is below the drawn surface. */
    private fun pick(a: ViewerDebug.Access, px: Float, py: Float, out: Bundle) {
        val o = DoubleArray(3)
        val d = DoubleArray(3)
        a.camera.pickRay(px, py, o, d)
        val cam = DoubleArray(24)
        a.camera.debugState(cam)
        val z0 = a.z0()
        val ex = a.exaggeration()
        val far = cam[9] * 45.0 + 200.0
        var s = 0.0
        var prevAbove = false
        var prevS = 0.0
        var n = 0
        out.putBoolean("ok", true)
        out.putBoolean("hit", false)
        while (s < far && n++ < 400_000) {
            val x = o[0] + d[0] * s
            val y = o[1] + d[1] * s
            val g = a.height.ground(x.toFloat(), y.toFloat(), 0)
            if (!g.isNaN()) {
                val gz = (g - z0).toDouble() * ex
                val above = o[2] + d[2] * s > gz
                if (!above && prevAbove) {
                    val m = (prevS + s) * 0.5
                    val mx = o[0] + d[0] * m
                    val my = o[1] + d[1] * m
                    val mg = a.height.ground(mx.toFloat(), my.toFloat(), 0)
                    out.putBoolean("hit", true)
                    out.putDoubleArray("p", doubleArrayOf(mx, my, if (mg.isNaN()) gz else (mg - z0).toDouble() * ex))
                    return
                }
                prevAbove = above
            } else {
                prevAbove = false
            }
            prevS = s
            s += max(0.05, s * 0.0004)
        }
    }

    private fun jump(a: ViewerDebug.Access, e: Bundle, out: Bundle) {
        val x = e.getDouble("x")
        val y = e.getDouble("y")
        // the pivot goes on the DRAWN surface (what the camera itself seats it on), so the jump leaves
        // the camera in a state that a touch does not change; off the surface: the nearest known height
        var g = a.height.ground(x.toFloat(), y.toFloat(), 0)
        if (g.isNaN()) g = a.height.nearest(x.toFloat(), y.toFloat())
        val z = if (g.isNaN()) 0.0 else ((g - a.z0()) * a.exaggeration()).toDouble()
        a.camera.jump(x, y, z, e.getDouble("dist"), e.getDouble("az"), e.getDouble("tilt"))
        (a.view as? GLSurfaceView)?.requestRender()
        out.putBoolean("ok", true)
    }

    /** Runs [block] on the UI thread and waits for its result (null after two seconds). */
    private fun <T> onMain(block: () -> T): T? {
        val latch = CountDownLatch(1)
        var result: T? = null
        Handler(Looper.getMainLooper()).post {
            try {
                result = block()
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return result
    }

    private fun rect(a: ViewerDebug.Access, spec: String, out: Bundle) {
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val name = spec.substringBefore('#')
                val child = spec.substringAfter('#', "").toIntOrNull()
                val ctx = a.view.context
                val id = ctx.resources.getIdentifier(name, "id", ctx.packageName)
                var v: View? = a.view.rootView.findViewById(id)
                if (v is ViewGroup) out.putInt("children", v.childCount)
                if (v != null && child != null) v = (v as? ViewGroup)?.getChildAt(child)
                if (v != null && v.isShown && v.width > 0) {
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    out.putIntArray("rect", intArrayOf(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height))
                }
            } catch (t: Throwable) {
                out.putString("error", t.toString())
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        out.putBoolean("ok", true)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
