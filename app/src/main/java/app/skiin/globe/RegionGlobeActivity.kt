package app.skiin.globe

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.planet.Planet
import app.skiin.planet.PlanetActivity
import app.skiin.resorts.Resorts
import app.skiin.resorts.SiteCatalog
import app.skiin.resorts.SiteRow
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The whole world on one globe, cut into our regions. It turns (east-west, north-south) and two
 * fingers bring it closer, so that a small country can be hit: a tap on a region opens the little
 * universe of that region. The search finds any ski site: the globe
 * turns to it, its region lights up, and a tap on the region (or on the card) opens the universe
 * at that site.
 */
class RegionGlobeActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val view = GlobeView()
    private var data: GlobeData? = null
    private var gl: GLSurfaceView? = null
    private var labels: GlobeLabels? = null
    @Volatile private var catalog: SiteCatalog? = null
    /** The planet (asset name) of every group that has one. */
    private var planets: Map<String, String> = emptyMap()

    private var chosenSite: String? = null
    /** What was typed to find it: it may name one ski area or village inside a big site. */
    private var chosenPlace: String? = null
    private var typed = ""
    private var quiet = false
    private var opening = false

    // what still moves the globe after the finger left
    private var vLon = 0.0
    private var vLat = 0.0
    private var flying = false
    private var fly0 = 0L
    private var flyLat0 = 0.0; private var flyLon0 = 0.0; private var flyLat1 = 0.0; private var flyLon1 = 0.0
    private var flyZoom0 = 1.0; private var flyZoom1 = 1.0
    private var lastTick = 0L
    private var ticking = false

    private val results = ArrayList<SiteRow>()
    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = results.size
        override fun getItem(position: Int): Any = results[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_globe_result, parent, false)
            val r = results[position]
            v.findViewById<TextView>(R.id.result_title).text = r.meant(typed).second
            val region = data?.regionOf(r.groups.firstOrNull() ?: "")?.title ?: ""
            // (under the name of a part, the big site it is in)
            val own = if (r.he.isNotEmpty()) r.he else r.title
            val latin = if (r.meant(typed).second != own) own else if (r.he.isNotEmpty()) r.title else ""
            v.findViewById<TextView>(R.id.result_sub).text = listOf(latin, region).filter { it.isNotEmpty() }.joinToString(" · ")
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Throwable) {
        }
        Ui.forceRtl(this)
        setContentView(R.layout.activity_region_globe)
        applyInsets()
        findViewById<View>(R.id.globe_btn_back).setOnClickListener {
            Ux.tick(it)
            finish()
        }
        val gles = (getSystemService(ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val d = try {
            if (gles < 0x30000) null else GlobeData.load(assets)
        } catch (t: Throwable) {
            Log.e(GlobeRenderer.TAG, "the globe cannot be read", t)
            null
        }
        if (d == null) {
            Ui.toast(this, getString(R.string.ui_cannot_open))
            finish()
            return
        }
        data = d
        if (savedInstanceState != null) {
            view.lat = savedInstanceState.getDouble("lat", view.lat); view.lon = savedInstanceState.getDouble("lon", view.lon)
            view.zoom = savedInstanceState.getDouble("zoom", view.zoom).coerceIn(1.0, GlobeView.MAX_ZOOM)
        } else {
            val p = getSharedPreferences(PREFS, MODE_PRIVATE)
            view.lat = p.getFloat("lat", 46f).toDouble(); view.lon = p.getFloat("lon", 10f).toDouble()
            view.zoom = p.getFloat("zoom", 1f).toDouble().coerceIn(1.0, GlobeView.MAX_ZOOM)
        }
        // (for looking at a zoom over adb: --ef zoom 6 --ef lat 47.5 --ef lon 13.5)
        intent?.let {
            if (it.hasExtra("zoom")) view.zoom = it.getFloatExtra("zoom", 1f).toDouble().coerceIn(1.0, GlobeView.MAX_ZOOM)
            if (it.hasExtra("lat")) view.lat = it.getFloatExtra("lat", 46f).toDouble().coerceIn(-GlobeView.MAX_LAT, GlobeView.MAX_LAT)
            if (it.hasExtra("lon")) view.lon = wrap(it.getFloatExtra("lon", 10f).toDouble())
        }
        val names = HashMap<String, String>()
        for (n in Planet.list(assets)) Planet.groupOf(assets, n)?.let { names[it] = n }
        planets = names

        val g: GLSurfaceView = findViewById(R.id.globe_gl)
        g.setEGLContextClientVersion(3)
        g.preserveEGLContextOnPause = true
        g.setRenderer(GlobeRenderer(d, view))
        g.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        gl = g
        val l: GlobeLabels = findViewById(R.id.globe_labels)
        l.data = d; l.globe = view
        labels = l
        touch(g)

        // the sites for the search: a few hundred milliseconds, off the main thread
        Thread {
            val c = Resorts.sites(applicationContext)
            catalog = c
            // (whoever typed before the sites were read gets the answer now)
            runOnUiThread {
                val f: EditText = findViewById(R.id.globe_search)
                if (f.hasFocus() && f.text.isNotEmpty()) f.text = f.text
            }
        }.start()

        val search: EditText = findViewById(R.id.globe_search)
        val list: ListView = findViewById(R.id.globe_results)
        val clear: View = findViewById(R.id.globe_clear)
        list.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim() ?: ""
                clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                results.clear()
                if (!quiet) typed = q
                if (q.length >= 2) catalog?.search(q, limit = 300)?.sortedByDescending { it.km }?.take(7)?.let { results.addAll(it) }
                Log.i(GlobeRenderer.TAG, "search '$q': ${results.size} rows, catalog ${catalog != null}, quiet $quiet")
                if (quiet) results.clear()
                adapter.notifyDataSetChanged()
                list.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
            }
        })
        search.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH && results.isNotEmpty()) found(results[0])
            true
        }
        clear.setOnClickListener {
            search.setText("")
            choose(0, null, null)
        }
        list.setOnItemClickListener { _, v, position, _ ->
            Ux.tick(v)
            found(results[position])
        }
        findViewById<View>(R.id.globe_card).setOnClickListener {
            Ux.tick(it)
            open(view.selected, chosenSite)
        }
    }

    /** A site of the search: turn to it, light its region up, and wait for the tap that opens it. */
    private fun found(r: SiteRow) {
        val d = data ?: return
        val search: EditText = findViewById(R.id.globe_search)
        search.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(search.windowToken, 0)
        findViewById<View>(R.id.globe_results).visibility = View.GONE
        val (site, name) = r.meant(typed)
        quiet = true
        search.setText(name)
        quiet = false
        val region = d.regionOf(r.groups.firstOrNull() ?: "") ?: d.region(d.at(site.lat, site.lon, 12))
        choose(region?.k ?: 0, r, region, site, name)
        flyTo(site.lat, site.lon, max(view.zoom, FOUND_ZOOM))
    }

    private fun choose(k: Int, row: SiteRow?, region: GlobeRegion?, site: app.skiin.resorts.SkiSite? = row?.site, name: String? = null) {
        view.selected = k
        chosenSite = site?.id
        chosenPlace = name
        labels?.let {
            it.pinLat = site?.lat ?: Double.NaN; it.pinLon = site?.lon ?: Double.NaN
        }
        val card: View = findViewById(R.id.globe_card)
        if (k == 0 || region == null) {
            card.visibility = View.GONE
        } else {
            val title: TextView = findViewById(R.id.globe_card_title)
            val sub: TextView = findViewById(R.id.globe_card_sub)
            if (row != null) {
                title.text = name ?: if (row.he.isNotEmpty()) row.he else row.title
                sub.text = getString(R.string.globe_site_sub, region.title, Math.round(row.km))
            } else {
                title.text = region.title
                sub.text = getString(R.string.globe_region_sub, region.sites, region.km)
            }
            card.visibility = View.VISIBLE
        }
        redraw()
        tick()
    }

    private fun open(k: Int, siteId: String?) {
        val region = data?.region(k) ?: return
        val planet = planets[region.id]
        if (planet == null) {
            Ui.toast(this, getString(R.string.globe_not_ready))
            return
        }
        if (opening) return
        opening = true
        try {
            val i = Intent(this, PlanetActivity::class.java).putExtra(PlanetActivity.EXTRA_PLANET, planet)
            if (siteId != null) i.putExtra(PlanetActivity.EXTRA_SITE, siteId).putExtra(PlanetActivity.EXTRA_PLACE, chosenPlace)
            startActivity(i)
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        } catch (t: Throwable) {
            Log.w(GlobeRenderer.TAG, "cannot open the planet", t)
            Ui.toast(this, getString(R.string.ui_cannot_open))
            opening = false
        }
    }

    private fun tapped(x: Float, y: Float) {
        val d = data ?: return
        val search: EditText = findViewById(R.id.globe_search)
        if (search.hasFocus()) {
            search.clearFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(search.windowToken, 0)
            findViewById<View>(R.id.globe_results).visibility = View.GONE
        }
        var k = labels?.hit(x, y) ?: 0
        if (k == 0) {
            val at = DoubleArray(2)
            // (the closer the look, the less a tap beside a coast may reach)
            if (view.pick(x, y, at)) k = d.at(at[0], at[1], max(1, (6 / view.zoom).toInt()))
        }
        val region = d.region(k)
        if (region == null) {
            if (view.selected != 0) choose(0, null, null)
            return
        }
        if (k == view.selected) {
            // lit already (the search did it, or the first tap): this tap opens it
            open(k, chosenSite)
            return
        }
        // a region nobody searched for: it lights up, comes to the middle and opens
        choose(k, null, region)
        flyTo(region.lat, region.lon)
        if (planets.containsKey(region.id)) ui.postDelayed({ if (view.selected == k && !isFinishing) open(k, null) }, 650)
        else Ui.toast(this, getString(R.string.globe_not_ready))
    }

    // ------------------------------------------------------------------ turning

    @SuppressLint("ClickableViewAccessibility")
    private fun touch(g: GLSurfaceView) {
        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                tapped(e.x, e.y)
                return true
            }
        })
        var pinched = false
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(det: ScaleGestureDetector): Boolean {
                pinched = true
                zoomAt(det.focusX, det.focusY, view.zoom * det.scaleFactor)
                redraw()
                return true
            }
        })
        var lastX = 0f; var lastY = 0f
        var tracker: VelocityTracker? = null
        g.setOnTouchListener { _, ev ->
            taps.onTouchEvent(ev)
            pinch.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    vLon = 0.0; vLat = 0.0; flying = false; pinched = false
                    lastX = ev.x; lastY = ev.y
                    tracker?.recycle(); tracker = VelocityTracker.obtain(); tracker?.addMovement(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(ev)
                    if (ev.pointerCount == 1) {
                        turn((ev.x - lastX).toDouble(), (ev.y - lastY).toDouble())
                        lastX = ev.x; lastY = ev.y
                        redraw()
                    }
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_POINTER_DOWN -> {
                    val keep = if (ev.actionMasked == MotionEvent.ACTION_POINTER_UP && ev.actionIndex == 0) 1 else 0
                    lastX = ev.getX(keep); lastY = ev.getY(keep)
                }
                MotionEvent.ACTION_UP -> {
                    tracker?.let { t ->
                        t.computeCurrentVelocity(1000)
                        // (the last finger of a pinch leaves in any direction: that is not a throw)
                        if (!pinched && hypot(t.xVelocity, t.yVelocity) > 300f) {
                            val k = Math.toDegrees(1.0 / view.radiusPx)
                            vLon = -t.xVelocity * k; vLat = t.yVelocity * k
                            tick()
                        }
                        t.recycle()
                    }
                    tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    tracker?.recycle(); tracker = null
                }
            }
            true
        }
    }

    /** The finger moved by these pixels: what is under it goes with it (at the middle of the globe). */
    private fun turn(dx: Double, dy: Double) {
        val k = Math.toDegrees(1.0 / view.radiusPx)
        view.lon = wrap(view.lon - dx * k)
        view.lat = (view.lat + dy * k).coerceIn(-GlobeView.MAX_LAT, GlobeView.MAX_LAT)
    }

    /** Two fingers: the globe comes closer or steps back, and the place between the fingers stays there. */
    private fun zoomAt(x: Float, y: Float, zoom: Double) {
        val z = zoom.coerceIn(1.0, GlobeView.MAX_ZOOM)
        if (z == view.zoom) return
        val held = DoubleArray(2); val now = DoubleArray(2)
        val had = view.pick(x, y, held)
        view.zoom = z
        if (!had) return
        // turning moves what is under the fingers almost, not exactly, by the same angle: twice is enough
        for (i in 0..1) {
            if (!view.pick(x, y, now)) return
            view.lat = (view.lat + held[0] - now[0]).coerceIn(-GlobeView.MAX_LAT, GlobeView.MAX_LAT)
            view.lon = wrap(view.lon + wrap(held[1] - now[1]))
        }
    }

    private fun flyTo(lat: Double, lon: Double, zoom: Double = view.zoom) {
        vLon = 0.0; vLat = 0.0
        flyZoom0 = view.zoom; flyZoom1 = zoom.coerceIn(1.0, GlobeView.MAX_ZOOM)
        flyLat0 = view.lat; flyLon0 = view.lon
        flyLat1 = lat.coerceIn(-GlobeView.MAX_LAT, GlobeView.MAX_LAT)
        flyLon1 = flyLon0 + wrap(lon - flyLon0)        // the short way round
        fly0 = System.nanoTime()
        flying = true
        tick()
    }

    private val step = object : Runnable {
        override fun run() {
            ticking = false
            val now = System.nanoTime()
            val dt = min(0.05, (now - lastTick) / 1e9)
            lastTick = now
            var more = false
            if (flying) {
                val t = min(1.0, (now - fly0) / 1e9 / 0.6)
                val s = t * t * (3 - 2 * t)
                view.lat = flyLat0 + (flyLat1 - flyLat0) * s
                view.lon = wrap(flyLon0 + (flyLon1 - flyLon0) * s)
                view.zoom = flyZoom0 + (flyZoom1 - flyZoom0) * s
                flying = t < 1.0
                more = true
            } else if (vLon != 0.0 || vLat != 0.0) {
                view.lon = wrap(view.lon + vLon * dt)
                view.lat = (view.lat + vLat * dt).coerceIn(-GlobeView.MAX_LAT, GlobeView.MAX_LAT)
                val k = exp(-dt * 3.2)
                vLon *= k; vLat *= k
                if (abs(vLon) + abs(vLat) < 1.5) {
                    vLon = 0.0; vLat = 0.0
                }
                more = true
            }
            // the chosen region breathes: that needs frames too
            if (view.selected != 0) more = true
            redraw()
            if (more) tick()
        }
    }

    private fun tick() {
        if (ticking || isFinishing) return
        ticking = true
        lastTick = if (lastTick == 0L) System.nanoTime() else lastTick
        gl?.postOnAnimation(step) ?: run { ticking = false }
    }

    private fun redraw() {
        gl?.requestRender()
        labels?.invalidate()
    }

    private fun wrap(lon: Double): Double {
        var l = lon % 360.0
        if (l > 180.0) l -= 360.0
        if (l < -180.0) l += 360.0
        return l
    }

    // ------------------------------------------------------------------ life

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putDouble("lat", view.lat); outState.putDouble("lon", view.lon); outState.putDouble("zoom", view.zoom)
    }

    override fun onResume() {
        super.onResume()
        opening = false
        lastTick = 0L
        gl?.onResume()
        redraw()
        if (view.selected != 0) tick()
    }

    override fun onPause() {
        gl?.removeCallbacks(step)
        ticking = false
        ui.removeCallbacksAndMessages(null)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("lat", view.lat.toFloat()).putFloat("lon", view.lon.toFloat()).putFloat("zoom", view.zoom.toFloat()).apply()
        gl?.onPause()
        super.onPause()
    }

    private fun applyInsets() {
        val bar: View = findViewById(R.id.globe_bar)
        val card: View = findViewById(R.id.globe_card)
        val m = resources.getDimensionPixelSize(R.dimen.hud_margin)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + m, b.top + m, b.right + m, m)
            (card.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.bottomMargin = b.bottom + m
                card.layoutParams = it
            }
            insets
        }
    }

    private companion object {
        const val PREFS = "globe"
        /** A site that was searched for is shown at least this close. */
        const val FOUND_ZOOM = 3.0
    }
}
