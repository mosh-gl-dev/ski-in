package app.skiin.universe

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * A universe on a globe - v0: the flat preview of the baked map of Europe on a small planet that can
 * be turned, pinched and double-tapped. No resorts to tap yet, no labels of its own, one picture.
 *
 * The screen is the GL surface ([GlobeRenderer]) under a small top bar: back and the name of the
 * universe, and a button that flies back to the opening view (so does a tap on the name).
 *
 * Debuggable builds also take the camera from the intent (the screen is opened over adb to be
 * photographed): --ef x_km / --ef y_km = map point to look at (km east / north of the map centre),
 * --ef span_km = kilometres across the narrow side of the screen, --ef spin = degrees per second,
 * --ez hud true = the debug line (pace of drawing, triangles, zoom) and the camera in logcat. The
 * debug build is the one in daily use, so without that extra it shows nothing a release would not.
 */
class UniverseActivity : AppCompatActivity() {

    private var glView: GLSurfaceView? = null
    private var renderer: GlobeRenderer? = null
    private var camera: GlobeCamera? = null
    private var map: UniverseMap? = null
    private var exec: ExecutorService? = null
    private var debugLine: TextView? = null
    private val ui = Handler(Looper.getMainLooper())
    private val debuggable: Boolean get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    private var lastCamLog = ""
    private var failed = false
    private var blocks: UniverseBlocks? = null

    /** A tap on the globe: the resort there gets its card, a tap on anything else puts the card away. */
    private fun tapped(cam: GlobeCamera, m: UniverseMap, px: Float, py: Float) {
        val p = DoubleArray(3)
        val km = DoubleArray(2)
        cam.pick(px, py, p)
        GlobeMath.unitToMap(p[0], p[1], p[2], m.radiusKm, km)
        // a finger covers about a twentieth of the narrow side of the screen
        val b = blocks?.at(km[0], km[1], maxOf(1.5, cam.spanKm() * 0.05))
        showResort(b)
    }

    private fun showResort(b: UniverseBlocks.Block?) {
        val card = findViewById<View>(R.id.universe_card)
        if (b == null) {
            card.visibility = View.GONE
            return
        }
        Ux.tick(card)
        findViewById<TextView>(R.id.universe_card_title).text = b.name.ifBlank { b.country }
        findViewById<TextView>(R.id.universe_card_sub).text =
            getString(R.string.universe_card_sub, java.util.Locale("", b.country).getDisplayCountry(java.util.Locale("he")), Math.round(b.runsKm).toInt())
        findViewById<View>(R.id.universe_card_open).setOnClickListener {
            Ux.confirm(it)
            try {
                startActivity(Intent(this, app.skiin.viewer.Viewer3DActivity::class.java).putExtra(app.skiin.resorts.Resorts.EXTRA_RESORT_ID, b.resortId))
            } catch (t: Throwable) {
                Log.w(GlobeRenderer.TAG, "cannot open the map", t)
                Ui.toast(this, getString(R.string.ui_cannot_open))
            }
        }
        card.visibility = View.VISIBLE
    }

    /** The picture has a strip of sea around the land; the camera's room ends this far inside the picture's edge. */
    private val EDGE_SEA_KM = 60.0

    private val debugTick = object : Runnable {
        override fun run() {
            val r = renderer
            val c = camera
            if (r != null && c != null) {
                // standing still there is no frame time to show; the number is the pace of drawing
                val paced = r.lastPacedNs
                val ms = if (paced != 0L && System.nanoTime() - paced < 700_000_000L) String.format(Locale.US, "%.1f", r.frameMs) else "—"
                debugLine?.text = String.format(Locale.US, "%s ms · %,d tris · %.0f km", ms, r.triangles, c.spanKm())
                val cam = String.format(Locale.US, "lon %.3f lat %.3f span %.1f km", Math.toDegrees(c.lonRad()), Math.toDegrees(c.latRad()), c.spanKm())
                if (cam != lastCamLog) {
                    lastCamLog = cam
                    Log.i(GlobeRenderer.TAG, "globe cam: $cam")
                }
            }
            ui.postDelayed(this, 500L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Throwable) {
        }
        Ui.forceRtl(this)
        setContentView(R.layout.activity_universe)
        applyInsets()
        findViewById<View>(R.id.universe_btn_back).setOnClickListener {
            Ux.tick(it)
            finish()
        }

        val gles = (getSystemService(ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val m = try {
            UniverseMap.load(assets, UniverseMap.EUROPE)
        } catch (t: Throwable) {
            Log.e(GlobeRenderer.TAG, "cannot read the map of the universe", t)
            null
        }
        if (gles < 0x30000 || m == null) {
            Ui.toast(this, getString(R.string.ui_cannot_open))
            finish()
            return
        }
        map = m
        exec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "skiin-universe-load").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }

        val gl: GLSurfaceView = findViewById(R.id.universe_gl)
        // the camera stays over the land: close up it reaches the edge of the map, from far it stays near the middle
        val cam = GlobeCamera(
            m.radiusKm,
            latLimit = minOf(GlobeCamera.LAT_MAX - 0.01, (m.heightKm / 2.0 - EDGE_SEA_KM) / m.radiusKm),
            lonLimit = minOf(Math.PI - 0.01, (m.widthKm / 2.0 - EDGE_SEA_KM) / m.radiusKm),
        )
        val r = GlobeRenderer(cam, m, resources.displayMetrics.density, object : GlobeRenderer.Host {
            override fun requestRender() {
                glView?.requestRender()
            }

            override fun loadMap(maxSide: Int) = this@UniverseActivity.loadMap(maxSide)

            override fun onFailed() = fail()
        })
        r.refreshHz = refreshRate()
        try {
            gl.setEGLContextClientVersion(3)
            gl.setEGLConfigChooser(UniverseConfigChooser())
            gl.preserveEGLContextOnPause = true
            gl.setRenderer(r)
            gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        } catch (t: Throwable) {
            Log.e(GlobeRenderer.TAG, "GL setup failed", t)
            Ui.toast(this, getString(R.string.ui_cannot_open))
            finish()
            return
        }
        camera = cam
        renderer = r
        glView = gl
        gl.setOnTouchListener(
            GlobeTouch(this, cam, {
                r.noteRequest()
                gl.requestRender()
            }, { x, y -> tapped(cam, m, x, y) }),
        )
        blocks = try {
            UniverseBlocks.load(assets, UniverseMap.EUROPE)
        } catch (t: Throwable) {
            Log.w(GlobeRenderer.TAG, "no resorts on the globe", t)
            null
        }
        findViewById<View>(R.id.universe_card_close).setOnClickListener { showResort(null) }

        val home = View.OnClickListener {
            Ux.tick(it)
            cam.goHome()
            r.noteRequest()
            gl.requestRender()
        }
        findViewById<View>(R.id.universe_btn_home).setOnClickListener(home)
        findViewById<View>(R.id.universe_title).setOnClickListener(home)

        if (debuggable) {
            applyDebugCamera(intent)
            showDebugLine(intent.getBooleanExtra("hud", false))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (debuggable) {
            applyDebugCamera(intent)
            showDebugLine(intent.getBooleanExtra("hud", false))
        }
    }

    private fun showDebugLine(show: Boolean) {
        ui.removeCallbacks(debugTick)
        val line: TextView = findViewById(R.id.universe_debug)
        line.visibility = if (show) View.VISIBLE else View.GONE
        debugLine = if (show) line else null
        renderer?.logFrames = show
        if (show) ui.post(debugTick)
    }

    /** Any thread: the globe cannot be shown. Says so and closes the screen, once. */
    private fun fail() {
        ui.post {
            if (failed || isFinishing || isDestroyed) return@post
            failed = true
            Ui.toast(this, getString(R.string.ui_cannot_open))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
        ui.removeCallbacks(debugTick)
        if (debugLine != null) ui.post(debugTick)
    }

    override fun onPause() {
        ui.removeCallbacks(debugTick)
        glView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        exec?.shutdownNow()
        renderer?.dropPendingMap()
        super.onDestroy()
    }

    /**
     * The picture is decoded off the UI and GL threads; until it is there the globe is all sea. A
     * picture that is missing, broken or too big for the memory closes the screen with a message:
     * a globe of nothing but sea would look like a working screen with no data.
     */
    private fun loadMap(maxSide: Int) {
        val m = map ?: return
        val e = exec ?: return
        try {
            e.execute {
                try {
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    var bmp = assets.open(m.asset).use { BitmapFactory.decodeStream(it, null, opts) }
                    if (bmp == null) {
                        Log.e(GlobeRenderer.TAG, "the map picture ${m.asset} cannot be decoded")
                        fail()
                        return@execute
                    }
                    val side = max(bmp.width, bmp.height)
                    if (side > maxSide) {
                        val k = maxSide.toFloat() / side
                        val small = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
                        if (small !== bmp) bmp.recycle()
                        bmp = small
                    }
                    val r = renderer
                    if (r == null || isDestroyed) {
                        bmp.recycle()
                        return@execute
                    }
                    // uploaded by the next frame, where the GL context is certainly current
                    r.offerMap(bmp)
                } catch (t: Throwable) {
                    Log.e(GlobeRenderer.TAG, "cannot load the map picture", t)
                    fail()
                }
            }
        } catch (_: Throwable) {
            // the screen is closing
        }
    }

    private fun applyDebugCamera(intent: Intent?) {
        val cam = camera ?: return
        val i = intent ?: return
        val x = i.getFloatExtra("x_km", Float.NaN)
        val y = i.getFloatExtra("y_km", Float.NaN)
        val span = i.getFloatExtra("span_km", Float.NaN)
        val spin = i.getFloatExtra("spin", Float.NaN)
        if (!x.isNaN() || !y.isNaN()) cam.lookAtMap(if (x.isNaN()) 0.0 else x.toDouble(), if (y.isNaN()) 0.0 else y.toDouble())
        if (!span.isNaN()) cam.setSpanKm(span.toDouble())
        cam.setSpin(if (spin.isNaN()) 0.0 else Math.toRadians(spin.toDouble()))
        glView?.requestRender()
    }

    @Suppress("DEPRECATION")
    private fun refreshRate(): Float {
        val hz = try {
            (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay)?.refreshRate ?: 60f
        } catch (_: Throwable) {
            60f
        }
        return if (hz.isNaN() || hz < 30f) 60f else hz
    }

    private fun applyInsets() {
        val bar: View = findViewById(R.id.universe_bar)
        val m = resources.getDimensionPixelSize(R.dimen.hud_margin)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + m, b.top + m, b.right + m, m)
            insets
        }
    }
}
