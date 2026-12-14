package app.skiin.planet

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import app.skiin.universe.UniverseConfigChooser
import kotlin.math.max

/**
 * A universe: one small planet with every ski site of a geographic group on it. The whole planet
 * is loaded when the screen opens; choosing a site only moves the camera.
 *
 * Debug builds can be driven over adb: `am start -n app.skiin/.planet.PlanetActivity --es planet
 * at_20k --es site "Ski Arlberg" --ef dist 12 --ez hud true`.
 */
class PlanetActivity : AppCompatActivity() {

    private var glView: GLSurfaceView? = null
    private var renderer: PlanetRenderer? = null
    private var camera: PlanetCamera? = null
    private var planet: Planet? = null
    private val shell = Shell()

    /** The GL view needs its renderer from the start; the planet joins it when it has been read. */
    private class Shell : GLSurfaceView.Renderer {
        private var inner: PlanetRenderer? = null
        private var fresh = false
        private var w = 0
        private var h = 0

        /** GL thread. */
        fun set(r: PlanetRenderer) {
            inner = r
            fresh = true
        }

        override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
            fresh = inner != null
        }

        override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, width: Int, height: Int) {
            w = width; h = height
            android.opengl.GLES30.glViewport(0, 0, width, height)
            if (!fresh) inner?.onSurfaceChanged(gl, width, height)
        }

        override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
            val r = inner
            if (r == null) {
                android.opengl.GLES30.glClearColor(0.04f, 0.07f, 0.16f, 1f)
                android.opengl.GLES30.glClear(android.opengl.GLES30.GL_COLOR_BUFFER_BIT)
                return
            }
            if (fresh) {
                fresh = false
                r.onSurfaceCreated(gl, null)
                r.onSurfaceChanged(gl, w, h)
            }
            r.onDrawFrame(gl)
        }
    }
    private val ui = Handler(Looper.getMainLooper())
    private val debuggable: Boolean get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private val soon = Runnable { glView?.requestRender() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Throwable) {
        }
        Ui.forceRtl(this)
        setContentView(R.layout.activity_planet)
        applyInsets()
        findViewById<View>(R.id.planet_btn_back).setOnClickListener {
            Ux.tick(it)
            finish()
        }

        val gles = (getSystemService(ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val names = Planet.list(assets)
        if (gles < 0x30000 || names.isEmpty()) {
            fail()
            return
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val wanted = intent.getStringExtra(EXTRA_PLANET) ?: prefs.getString(KEY_LAST, null)
        val name = if (wanted != null && wanted in names) wanted else names.first()
        prefs.edit().putString(KEY_LAST, name).apply()

        val title: TextView = findViewById(R.id.planet_title)
        title.text = Planet.titleOf(assets, name)

        val gl: GLSurfaceView = findViewById(R.id.planet_gl)
        try {
            gl.setEGLContextClientVersion(3)
            gl.setEGLConfigChooser(UniverseConfigChooser())
            gl.preserveEGLContextOnPause = true
            gl.setRenderer(shell)
            gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        } catch (t: Throwable) {
            Log.e(PlanetRenderer.TAG, "GL setup failed", t)
            fail()
            return
        }
        glView = gl

        // the planet is read and prepared off the UI thread; the screen shows the sky meanwhile
        Thread({
            try {
                val t0 = System.currentTimeMillis()
                val p = Planet.load(assets, name)
                val models = PlanetModels.load(assets)
                val cam = PlanetCamera(p)
                val r = PlanetRenderer(p, models, cam, object : PlanetRenderer.Host {
                    override fun requestRender() {
                        glView?.requestRender()
                    }

                    override fun requestRenderSoon() {
                        ui.removeCallbacks(soon)
                        ui.postDelayed(soon, ANIM_FRAME_MS)
                    }

                    override fun requestRenderLater() {
                        ui.removeCallbacks(soon)
                        ui.postDelayed(soon, FAR_FRAME_MS)
                    }

                    override fun onFrame(view: PlanetView) {
                        labels?.post(view)
                        watch(p, view)
                    }

                    override fun onFailed() {
                        ui.post { fail() }
                    }
                })
                Log.i(PlanetRenderer.TAG, "planet $name ready in ${System.currentTimeMillis() - t0} ms: ${p.sites.size} sites, models ${models != null}")
                ui.post { if (!isDestroyed) start(p, cam, r) }
            } catch (t: Throwable) {
                Log.e(PlanetRenderer.TAG, "cannot read the planet $name", t)
                ui.post { fail() }
            }
        }, "skiin-planet-load").start()
    }

    private var labels: PlanetLabels? = null

    private fun start(p: Planet, cam: PlanetCamera, r: PlanetRenderer) {
        val gl = glView ?: return
        planet = p; camera = cam; renderer = r
        gl.queueEvent { shell.set(r) }
        val lab: PlanetLabels = findViewById(R.id.planet_labels)
        lab.setPlanet(p)
        labels = lab
        gl.setOnTouchListener(PlanetTouch(this, cam, { gl.requestRender() }) { x, y -> tapped(x, y) })
        findViewById<View>(R.id.planet_btn_home).setOnClickListener {
            Ux.tick(it)
            cam.goHome()
            gl.requestRender()
        }
        gl.requestRender()
        findViewById<View>(R.id.planet_loading).visibility = View.GONE

        setUpSearch(p, cam)
        // opened for one site (the search of the globe): the camera goes down to it
        val wanted = intent.getStringExtra(EXTRA_SITE)
        val ws = if (wanted != null) p.sites.firstOrNull { it.id == wanted || it.name.equals(wanted, true) } else null
        if (ws != null) {
            cam.flyTo(ws.centre[0], ws.centre[1], ws.centre[2], siteDist(ws), 1.6)
            gl.requestRender()
        }

        if (debuggable) {
            val site = intent.getStringExtra("site")
            val s = if (site != null) p.sites.firstOrNull { it.name.equals(site, true) || it.id == site } else null
            val dist = intent.getFloatExtra("dist", 0f)
            if (s != null && dist > 0f) cam.flyTo(s.centre[0], s.centre[1], s.centre[2], if (dist > 0f) dist.toDouble() else siteDist(s), 0.05)
            else {
                val look = intent.getStringExtra("look")?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }
                if (look != null && look.size == 3) cam.flyTo(look[0], look[1], look[2], if (dist > 0f) dist.toDouble() else 6.0, 0.05)
                else if (dist > 0f) cam.flyTo(0f, 0f, 1f, dist.toDouble(), 0.05)
            }
            // "x,y,factor": two fingers spreading at that pixel, as no tool can do from outside
            val pinch = intent.getStringExtra("pinch")?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }
            if (pinch != null && pinch.size == 3) ui.postDelayed({
                val g = FloatArray(3)
                val hit0 = cam.pick(pinch[0], pinch[1], g)
                Log.i("SkiInPlanet", "pinch from d %.2f, holds %s %.5f,%.5f,%.5f".format(cam.distance(), hit0, g[0], g[1], g[2]))
                val step = Math.pow(pinch[2].toDouble(), 1.0 / 40).toFloat()
                var k = 0
                val go = object : Runnable {
                    override fun run() {
                        cam.pinch(step, pinch[0], pinch[1])
                        gl.requestRender()
                        if (++k < 40) ui.postDelayed(this, 16) else {
                            val hit1 = cam.pick(pinch[0], pinch[1], g)
                            Log.i("SkiInPlanet", "pinch to d %.2f, holds %s %.5f,%.5f,%.5f".format(cam.distance(), hit1, g[0], g[1], g[2]))
                        }
                    }
                }
                go.run()
            }, 1500)
            r.bench = intent.getBooleanExtra("bench", false)
            if (intent.getBooleanExtra("hud", false)) {
                val line: TextView = findViewById(R.id.planet_debug)
                line.visibility = View.VISIBLE
                val tick = object : Runnable {
                    override fun run() {
                        line.text = r.statLine
                        ui.postDelayed(this, 500)
                    }
                }
                ui.post(tick)
            }
        }
    }

    private fun siteDist(s: PlanetSite): Double = max(7.0, s.radiusKm * 2.3 / PlanetCamera.TAN_HALF / 2.0)

    private val picked = FloatArray(3)

    private fun tapped(x: Float, y: Float) {
        val p = planet ?: return
        val cam = camera ?: return
        var site = labels?.hit(x, y)
        if (site == null && cam.pick(x, y, picked)) {
            // the site the finger is on: the nearest centre that has the point inside its circle
            var best = 1f
            for (s in p.sites) {
                val dot = s.centre[0] * picked[0] + s.centre[1] * picked[1] + s.centre[2] * picked[2]
                val km = kotlin.math.acos(dot.coerceIn(-1f, 1f)) * p.radiusKm
                val q = km / max(0.6f, s.radiusKm)
                if (q < best) {
                    best = q; site = s
                }
            }
        }
        if (site != null) {
            // a tap only brings the camera closer; the site comes to life by itself as it grows
            val want = siteDist(site)
            cam.flyTo(site.centre[0], site.centre[1], site.centre[2], if (cam.distance() > want * 1.3) want else cam.distance())
            glView?.requestRender()
        }
    }

    /**
     * The sites of this planet as a list with a search: a tap flies the camera to the site. The
     * biggest first; every word of the search has to be in one of the names of the site.
     */
    private fun setUpSearch(p: Planet, cam: PlanetCamera) {
        val panel: View = findViewById(R.id.planet_search_panel)
        val field: android.widget.EditText = findViewById(R.id.planet_search)
        val list: android.widget.ListView = findViewById(R.id.planet_results)
        val all = p.sites.sortedByDescending { it.km }
        val keys = all.associateWith { app.skiin.resorts.Resort.fold(it.name + " " + it.nameHe + " " + it.destName + " " + it.destNameHe) }
        val shown = ArrayList<PlanetSite>(all)
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(position: Int): Any = shown[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = convertView ?: layoutInflater.inflate(R.layout.item_globe_result, parent, false)
                val s = shown[position]
                v.findViewById<TextView>(R.id.result_title).text = s.title
                val latin = if (s.title != s.name) s.name + " · " else ""
                v.findViewById<TextView>(R.id.result_sub).text = latin + getString(R.string.planet_card_sub, Math.round(s.km), s.lifts)
                return v
            }
        }
        list.adapter = adapter
        fun close() {
            panel.visibility = View.GONE
            field.clearFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(field.windowToken, 0)
        }
        findViewById<View>(R.id.planet_btn_search).setOnClickListener {
            Ux.tick(it)
            if (panel.visibility == View.VISIBLE) close() else panel.visibility = View.VISIBLE
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val words = app.skiin.resorts.Resort.fold(s?.toString() ?: "").split(' ', ',', '/', '-').filter { it.isNotEmpty() }
                shown.clear()
                for (site in all) if (words.all { keys.getValue(site).contains(it) }) shown.add(site)
                adapter.notifyDataSetChanged()
            }
        })
        list.setOnItemClickListener { v, _, position, _ ->
            Ux.tick(v)
            val s = shown[position]
            close()
            cam.flyTo(s.centre[0], s.centre[1], s.centre[2], siteDist(s), 1.2)
            glView?.requestRender()
        }
    }

    @Volatile private var nowSite: PlanetSite? = null

    /**
     * GL thread, every frame: which site the camera is in. Nobody opens a site - zooming into one is
     * enough: its skiers, cabins and traffic start, and its name and numbers appear under the title.
     */
    private fun watch(p: Planet, view: PlanetView) {
        var site: PlanetSite? = null
        if (view.kmPerPx < SITE_KM_PX) {
            var best = 1.15f
            for (s in p.sites) {
                val dot = s.centre[0] * view.focus[0] + s.centre[1] * view.focus[1] + s.centre[2] * view.focus[2]
                if (dot < 0.9f) continue
                val q = kotlin.math.acos(dot.coerceIn(-1f, 1f)) * p.radiusKm / max(0.8f, s.radiusKm)
                if (q < best) {
                    best = q; site = s
                }
            }
        }
        if (site !== nowSite) {
            nowSite = site
            ui.post { showSite(site) }
        }
    }

    private fun showSite(s: PlanetSite?) {
        val chip = findViewById<View>(R.id.planet_site)
        if (s == null) {
            chip.animate().alpha(0f).setDuration(180).withEndAction { chip.visibility = View.GONE }.start()
            return
        }
        findViewById<TextView>(R.id.planet_site_title).text = s.title
        val sub = StringBuilder()
        if (s.destTitle.isNotEmpty() && s.destTitle != s.title) sub.append(s.destTitle).append("\n")
        sub.append(getString(R.string.planet_card_sub, Math.round(s.km), s.lifts))
        findViewById<TextView>(R.id.planet_site_sub).text = sub
        if (chip.visibility != View.VISIBLE) {
            chip.alpha = 0f
            chip.visibility = View.VISIBLE
        }
        chip.animate().alpha(1f).setDuration(220).withEndAction(null).start()
    }

    private fun fail() {
        if (isFinishing || isDestroyed) return
        Ui.toast(this, getString(R.string.ui_cannot_open))
        finish()
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
        glView?.requestRender()
    }

    override fun onPause() {
        ui.removeCallbacks(soon)
        glView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun applyInsets() {
        val bar: View = findViewById(R.id.planet_bar)
        val m = resources.getDimensionPixelSize(R.dimen.hud_margin)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + m, b.top + m, b.right + m, m)
            insets
        }
    }

    companion object {
        const val EXTRA_PLANET = "planet"
        /** The id of a site of the planet to fly to when it opens. */
        const val EXTRA_SITE = "site"
        private const val PREFS = "planet"
        private const val KEY_LAST = "last"
        /** Animations that nobody is touching run at about 30 frames a second. */
        private const val ANIM_FRAME_MS = 20L
        private const val FAR_FRAME_MS = 90L
        /** Closer than this many km to a pixel the camera is "in" the site under it. */
        private const val SITE_KM_PX = 0.02f
    }
}
