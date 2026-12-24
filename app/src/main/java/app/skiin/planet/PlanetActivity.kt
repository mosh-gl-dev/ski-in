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
import kotlin.math.min

/**
 * A universe: one small planet with every ski site of a geographic group on it. The whole planet
 * is loaded when the screen opens; choosing a site only moves the camera.
 *
 * With [EXTRA_ME] it opens on the planet this phone is on now, at the place where it stands.
 *
 * Debug builds can be driven over adb ("--es at lat,lon" stands in for the GPS): `am start -n app.skiin/.planet.PlanetActivity --es planet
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
            var name = ""
            try {
                var wanted = intent.getStringExtra(EXTRA_PLANET)
                if (wanted == null && intent.getBooleanExtra(EXTRA_ME, false)) {
                    val fix = fix()
                    wanted = fix?.let { PlanetMe.planetFor(this, it) }
                    if (wanted == null) {
                        // no planet was built for this part of the world yet: the map of the mountain itself
                        ui.post { openMountain(fix != null) }
                        return@Thread
                    }
                }
                if (wanted == null) wanted = prefs.getString(KEY_LAST, null)
                name = if (wanted != null && wanted in names) wanted else names.first()
                prefs.edit().putString(KEY_LAST, name).apply()
                val words = Planet.titleOf(assets, name)
                ui.post { findViewById<TextView>(R.id.planet_title).text = words }
                val t0 = System.currentTimeMillis()
                val p = Planet.load(assets, name)
                val t1 = System.currentTimeMillis()
                val models = PlanetModels.load(assets)
                val t2 = System.currentTimeMillis()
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
                        nav?.frame(view)
                        watch(p, view)
                    }

                    override fun onFailed() {
                        ui.post { fail() }
                    }
                }) { PlanetRelief.load(applicationContext.assets, name) }
                Log.i(PlanetRenderer.TAG, "planet $name ready in ${System.currentTimeMillis() - t0} ms: ${p.sites.size} sites, models ${models != null}; planet ${t1 - t0}, models ${t2 - t1}, scene ${System.currentTimeMillis() - t2}")
                ui.post { if (!isDestroyed) start(p, cam, r) }
            } catch (t: Throwable) {
                Log.e(PlanetRenderer.TAG, "cannot read the planet $name", t)
                ui.post { fail() }
            }
        }, "skiin-planet-load").start()
    }

    private var labels: PlanetLabels? = null
    /** Finding the way from one place of a site to another (nav package). */
    @Volatile private var nav: app.skiin.nav.NavController? = null

    private fun start(p: Planet, cam: PlanetCamera, r: PlanetRenderer) {
        val gl = glView ?: return
        planet = p; camera = cam; renderer = r
        val way = app.skiin.nav.NavController(this, findViewById(R.id.planet_root), p, cam, object : app.skiin.nav.NavController.Host {
            override fun requestRender() = gl.requestRender()
            override fun siteInView(): PlanetSite? = nowSite
            override fun followMe() = goToMe()
            override fun stopFollowing() {
                following = false
            }
        })
        nav = way
        r.way = way.gl
        gl.queueEvent { shell.set(r) }
        val lab: PlanetLabels = findViewById(R.id.planet_labels)
        lab.setPlanet(p)
        labels = lab
        val fingers = PlanetTouch(this, cam, { gl.requestRender() }, { x, y -> tapped(x, y) }, { x, y -> way.pressed(x, y) })
        gl.setOnTouchListener { v, ev ->
            following = false       // whoever moves the map looks at something else now
            fingers.onTouch(v, ev)
        }
        findViewById<View>(R.id.planet_btn_me).setOnClickListener {
            Ux.tick(it)
            goToMe()
        }
        findViewById<View>(R.id.planet_btn_home).setOnClickListener {
            Ux.tick(it)
            cam.goHome()
            gl.requestRender()
        }
        gl.requestRender()
        findViewById<View>(R.id.planet_loading).visibility = View.GONE

        setUpSearch(p)
        // opened for one site (the search of the globe): the camera goes down to it
        val wanted = intent.getStringExtra(EXTRA_SITE)
        val ws = if (wanted != null) p.sites.firstOrNull { it.id == wanted || it.name.equals(wanted, true) } else null
        if (ws != null) {
            val inside = finder?.inside(ws, intent.getStringExtra(EXTRA_PLACE) ?: "")
            if (inside != null) flyTo(inside, 1.6) else cam.flyTo(ws.heart[0], ws.heart[1], ws.heart[2], siteDist(ws), 1.6, ws.north)
            gl.requestRender()
        }
        askedForMe = intent.getBooleanExtra(EXTRA_ME, false)
        rides = PlanetRide(p, if (debuggable) intent.getStringExtra("ride") else null) { PlanetMe.lastFixes(this, it) }
        pollMe()

        if (debuggable) {
            val site = intent.getStringExtra("site")
            val s = if (site != null) p.sites.firstOrNull { it.name.equals(site, true) || it.id == site } else null
            val dist = intent.getFloatExtra("dist", 0f)
            if (s != null && dist > 0f) cam.flyTo(s.heart[0], s.heart[1], s.heart[2], if (dist > 0f) dist.toDouble() else siteDist(s), 0.05, s.north)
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
            r.bench = intent.getBooleanExtra("bench", false); r.off = intent.getIntExtra("off", 0)
            // "from|to" or "me|to|go": names of places of the site
            intent.getStringExtra("nav")?.let { ui.postDelayed({ way.debug(it, site) }, 1200) }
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

    // ------------------------------------------------------------------ this phone

    private var meSpot: MeSpot? = null
    private var meRide: MeRide? = null
    @Volatile private var rides: PlanetRide? = null
    private var meKnown = false
    private var following = false
    private var askedForMe = false
    private var followedAt = 0L
    private val meDir = FloatArray(3)
    private val bg = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val mePoll = Runnable { pollMe() }

    /** A position given over adb: the recorded fixes have nothing to do with it. */
    private val fixed: Boolean get() = debuggable && intent.hasExtra("at")

    private fun fix(): MeFix? {
        if (debuggable) intent.getStringExtra("at")?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() }?.let {
            if (it.size == 2) return MeFix(it[0], it[1], System.currentTimeMillis())
        }
        return PlanetMe.lastFix(this)
    }

    /** Reads the newest position every two seconds while the screen is in front. */
    private fun pollMe() {
        ui.removeCallbacks(mePoll)
        val p = planet ?: return
        try {
            bg.execute {
                val r = rides
                val f = r?.fakeFix() ?: fix()
                // on a lift one hangs on its cable; anywhere else one stands on the ground
                val ride = if (r != null && f != null && (r.faked || !fixed)) r.update(f) else null
                val spot = if (ride != null) MeSpot(ride.dir, ride.site, 0f) else f?.let { p.place(it.lat, it.lon, PlanetMe.NEAR_KM) }
                val fresh = f != null && System.currentTimeMillis() - f.timeMs < ME_FRESH_MS
                ui.post {
                    if (isDestroyed) return@post
                    meSpot = spot; meKnown = f != null
                    labels?.setMe(spot?.dir, fresh)
                    nav?.me(spot?.dir, spot?.site, f?.timeMs ?: 0L, fresh, ride)
                    if (ride != null) labels?.setRide(ride.name)
                    val boarded = ride != null && meRide == null
                    if (ride?.line != meRide?.line) Log.i(PlanetRenderer.TAG, if (ride == null) "off the lift" else "on lift ${ride.line} ${ride.name}, share ${ride.share}, ${ride.speedKmS * 1000f} m/s")
                    meRide = ride
                    renderer?.ride = ride
                    if (askedForMe) {
                        askedForMe = false
                        goToMe()
                    } else if (following && boarded) goToMe()
                    else if (following && spot?.dir != null) follow(p, spot.dir)
                    if (resumed) ui.postDelayed(mePoll, ME_EVERY_MS)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    private fun goToMe() {
        val p = planet ?: return
        val cam = camera ?: return
        val spot = meSpot
        val dir = spot?.dir
        if (spot != null && dir != null) {
            following = true
            followedAt = System.currentTimeMillis()
            System.arraycopy(dir, 0, meDir, 0, 3)
            // (a cabin of a site in its real size is a small thing: closer)
            val want = if (meRide != null && spot.site.trueScale) RIDE_DIST else ME_DIST
            cam.flyTo(dir[0], dir[1], dir[2], if (cam.distance() > want) want else cam.distance(), 1.4, spot.site.north)
            glView?.requestRender()
            return
        }
        if (!meKnown) {
            Ui.toast(this, getString(R.string.viewer_me_unknown))
            return
        }
        // not on this planet: another one may be the right one, else the nearest site is the answer
        bg.execute {
            val other = fix()?.let { PlanetMe.planetFor(this, it) }
            ui.post {
                if (isDestroyed || isFinishing) return@post
                if (other != null && other != p.name) {
                    startActivity(Intent(this, PlanetActivity::class.java).putExtra(EXTRA_ME, true).apply { intent.getStringExtra("at")?.let { putExtra("at", it) } })
                    finish()
                } else if (spot != null) {
                    val s = spot.site
                    cam.flyTo(s.heart[0], s.heart[1], s.heart[2], siteDist(s), 1.4, s.north)
                    glView?.requestRender()
                    Ui.toast(this, getString(R.string.planet_me_near, s.title, max(1, Math.round(spot.awayKm))))
                } else Ui.toast(this, getString(R.string.planet_me_far))
            }
        }
    }

    /** The camera goes along with the phone until somebody touches the map. */
    private fun follow(p: Planet, dir: FloatArray) {
        val now = System.currentTimeMillis()
        if (now - followedAt < 1800L) return
        val dx = dir[0] - meDir[0]; val dy = dir[1] - meDir[1]; val dz = dir[2] - meDir[2]
        if (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * p.radiusKm < 0.015f) return
        System.arraycopy(dir, 0, meDir, 0, 3)
        followedAt = now
        camera?.let { it.flyTo(dir[0], dir[1], dir[2], it.distance(), 1.6) }
        glView?.requestRender()
    }

    private fun openMountain(known: Boolean) {
        if (isFinishing || isDestroyed) return
        if (known) Ui.toast(this, getString(R.string.globe_not_ready))
        startActivity(Intent(this, app.skiin.viewer.Viewer3DActivity::class.java))
        finish()
    }

    private fun siteDist(s: PlanetSite): Double = max(7.0, min(s.radiusKm * 2.3f, (s.heartKm + 1f) * 2.6f) / PlanetCamera.TAN_HALF / 2.0)

    /** A ski area of a big site fills the screen, a village is seen with the slopes over it. */
    private fun flyTo(f: PlanetFind, seconds: Double) {
        val cam = camera ?: return
        val dist = when {
            f.part != null -> max(4.5, f.part.wideKm * 1.15 / PlanetCamera.TAN_HALF / 2.0)
            f.place != null -> 4.5
            else -> siteDist(f.site)
        }
        cam.flyTo(f.at[0], f.at[1], f.at[2], dist, seconds, f.site.north)
        glView?.requestRender()
    }

    private val picked = FloatArray(3)

    private fun tapped(x: Float, y: Float) {
        if (nav?.tapped(x, y) == true) return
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
            val nearer = cam.distance() > want * 1.3
            cam.flyTo(site.heart[0], site.heart[1], site.heart[2], if (nearer) want else cam.distance(), 0.75, if (nearer) site.north else null)
            glView?.requestRender()
        }
    }

    private var finder: PlanetFinder? = null

    /** The sites of this planet as a list with a search ([PlanetFinder]): a tap flies the camera there. */
    private fun setUpSearch(p: Planet) {
        val panel: View = findViewById(R.id.planet_search_panel)
        val field: android.widget.EditText = findViewById(R.id.planet_search)
        val list: android.widget.ListView = findViewById(R.id.planet_results)
        val find = PlanetFinder(p)
        finder = find
        val shown = ArrayList<PlanetFind>(find.find(""))
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(position: Int): Any = shown[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = convertView ?: layoutInflater.inflate(R.layout.item_globe_result, parent, false)
                val f = shown[position]
                v.findViewById<TextView>(R.id.result_title).text = f.title
                val latin = if (f.title != f.latin) f.latin + " · " else ""
                v.findViewById<TextView>(R.id.result_sub).text = latin + (if (f.at === f.site.heart) getString(R.string.planet_card_sub, Math.round(f.site.km), f.site.lifts) else f.site.title)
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
                shown.clear()
                shown.addAll(find.find(s?.toString() ?: ""))
                adapter.notifyDataSetChanged()
            }
        })
        list.setOnItemClickListener { v, _, position, _ ->
            Ux.tick(v)
            val f = shown[position]
            close()
            flyTo(f, 1.2)
        }
    }

    @Volatile private var nowSite: PlanetSite? = null
    private var nowPart: PlanetPart? = null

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
        // inside a big site also which of its ski areas: the nearest one
        var part: PlanetPart? = null
        if (site != null && site.parts.isNotEmpty() && view.kmPerPx < PART_KM_PX) {
            var best = -1f
            for (q in site.parts) {
                val dot = q.p[0] * view.focus[0] + q.p[1] * view.focus[1] + q.p[2] * view.focus[2]
                if (dot > best) {
                    best = dot; part = q
                }
            }
            // (far from all of them the camera is simply in the site)
            if (part != null && kotlin.math.acos(best.coerceIn(-1f, 1f)) * p.radiusKm > max(4f, part.wideKm)) part = null
        }
        if (site !== nowSite || part !== nowPart) {
            nowSite = site; nowPart = part
            ui.post { showSite(site, part) }
        }
    }

    private fun showSite(s: PlanetSite?, part: PlanetPart?) {
        val chip = findViewById<View>(R.id.planet_site)
        if (s == null) {
            chip.animate().alpha(0f).setDuration(180).withEndAction { chip.visibility = View.GONE }.start()
            return
        }
        findViewById<TextView>(R.id.planet_site_title).text = part?.title ?: s.title
        val sub = StringBuilder()
        if (part != null && part.title != s.title) sub.append(s.title).append("\n")
        else if (s.destTitle.isNotEmpty() && s.destTitle != s.title) sub.append(s.destTitle).append("\n")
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

    private var resumed = false

    override fun onResume() {
        super.onResume()
        glView?.onResume()
        glView?.requestRender()
        resumed = true
        pollMe()
    }

    override fun onPause() {
        resumed = false
        ui.removeCallbacks(mePoll)
        ui.removeCallbacks(soon)
        glView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        nav?.destroy()
        bg.shutdown()
        super.onDestroy()
    }

    private fun applyInsets() {
        val bar: View = findViewById(R.id.planet_bar)
        val m = resources.getDimensionPixelSize(R.dimen.hud_margin)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + m, b.top + m, b.right + m, m)
            val me: View = findViewById(R.id.planet_btn_me)
            (me.layoutParams as android.view.ViewGroup.MarginLayoutParams).let {
                it.bottomMargin = b.bottom + 2 * m
                me.layoutParams = it
            }
            insets
        }
    }

    companion object {
        const val EXTRA_PLANET = "planet"
        /** The id of a site of the planet to fly to when it opens. */
        const val EXTRA_SITE = "site"
        /** What was typed to find that site: when it names a ski area or a village inside it, the camera goes there. */
        const val EXTRA_PLACE = "place"
        /** Open where this phone is now (then [EXTRA_PLANET] is not needed). */
        const val EXTRA_ME = "me"
        /** How far away the camera stands from the phone: the screen is about 1.6 km wide. */
        private const val ME_DIST = 3.0
        private const val RIDE_DIST = 1.3
        private const val ME_EVERY_MS = 2000L
        /** An older position than this is drawn grey. */
        private const val ME_FRESH_MS = 12 * 60_000L // (a phone at rest records one fix in ten minutes)
        private const val PREFS = "planet"
        private const val KEY_LAST = "last"
        /** Animations that nobody is touching run at about 30 frames a second. */
        private const val ANIM_FRAME_MS = 20L
        private const val FAR_FRAME_MS = 90L
        /** Closer than this many km to a pixel the camera is "in" the site under it. */
        private const val SITE_KM_PX = 0.02f
        /** And below this one its name is that of the ski area inside a big site. */
        private const val PART_KM_PX = 0.012f
    }
}
