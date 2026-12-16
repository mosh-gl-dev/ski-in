package app.skiin.nav

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.planet.MeRide
import app.skiin.planet.Planet
import app.skiin.planet.PlanetCamera
import app.skiin.planet.PlanetSite
import app.skiin.resorts.Resort
import app.skiin.resorts.Resorts
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Finding the way inside a site, on the planet screen: choose where from and where to (this phone,
 * a place from the list, or a point of the map), see the way on the mountain and step by step, and
 * let it lead - it follows the position of the phone and looks for a new way when one leaves it.
 *
 * Everything is on the UI thread except the work in [bg] (the network of a site, the search) and
 * [frame], which the renderer calls.
 */
internal class NavController(
    private val activity: AppCompatActivity,
    root: FrameLayout,
    private val planet: Planet,
    private val camera: PlanetCamera,
    private val host: Host,
) {
    interface Host {
        fun requestRender()
        /** The site the camera is in, if it is close enough to be in one. */
        fun siteInView(): PlanetSite?
        /** Bring the camera to this phone and keep it there. */
        fun followMe()
        /** The camera is taken somewhere else: do not pull it back to the phone. */
        fun stopFollowing()
    }

    private enum class Mode { SHUT, PLAN, LIST, MAP, GO, THERE }

    /** One end of the way. For [SpotKind.ME] the place is wherever the phone is. */
    private class End(val spot: NavSpot, val site: PlanetSite?) {
        val isMe: Boolean get() = spot.kind == SpotKind.ME
    }

    val gl = RouteGl(planet, activity.resources.displayMetrics.density)

    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor { Thread(it, "skiin-nav") }
    private val view: View = activity.layoutInflater.inflate(R.layout.view_nav, root, false)
    private val pins: NavPins = view.findViewById(R.id.nav_pins)
    private val button: View = view.findViewById(R.id.nav_btn)
    private val hint: View = view.findViewById(R.id.nav_hint)
    private val sheet: View = view.findViewById(R.id.nav_sheet)
    private val picker: View = view.findViewById(R.id.nav_picker)
    private val query: EditText = view.findViewById(R.id.nav_query)
    private val spots: ListView = view.findViewById(R.id.nav_spots)
    private val summary: TextView = view.findViewById(R.id.nav_summary)
    private val warn: TextView = view.findViewById(R.id.nav_warn)
    private val scroll: LowScroll = view.findViewById(R.id.nav_scroll)
    private val steps: LinearLayout = view.findViewById(R.id.nav_steps)
    private val startButton: View = view.findViewById(R.id.nav_start)
    private val meButton: View? = activity.findViewById(R.id.planet_btn_me)
    private val topBar: View? = activity.findViewById(R.id.planet_btn_back)
    private val siteCard: View? = activity.findViewById(R.id.planet_site)
    private val prefs = activity.getSharedPreferences("nav", Context.MODE_PRIVATE)

    private var mode = Mode.SHUT
    private var from: End? = null
    private var to: End? = null
    private var picksFrom = false
    private var taste = Taste.values().getOrElse(prefs.getInt("taste", Taste.MEDIUM.ordinal)) { Taste.MEDIUM }
    private var route: SkiRoute? = null
    private var routeNet: SiteNet? = null
    private var tracker: RouteTracker? = null
    private var stepsOpen = false
    /** Lines of a site that the skier found closed, for as long as the screen is open. */
    private val closed = HashMap<String, HashSet<Int>>()

    private var meDir: FloatArray? = null
    private var meSite: PlanetSite? = null
    private var meTime = 0L
    private var meFresh = false
    private var meRide: MeRide? = null
    private var movedTime = 0L
    private var reroutedAt = 0L
    private var rerouting = false
    private var shownLeg = -1
    /** The lift outside the way that a new way was already looked for from. */
    private var wrongLift = -1

    /** Counts the searches: an answer to an older question is thrown away. */
    private var asked = 0

    private val meSpot = NavSpot(SpotKind.ME, activity.getString(R.string.nav_me), "", FloatArray(3))

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = goBack()
    }

    init {
        root.addView(view)
        activity.onBackPressedDispatcher.addCallback(activity, back)
        button.setOnClickListener {
            Ux.tick(it)
            open()
        }
        view.findViewById<View>(R.id.nav_close).setOnClickListener {
            Ux.tick(it)
            shut()
        }
        view.findViewById<View>(R.id.nav_hint_close).setOnClickListener {
            Ux.tick(it)
            set(Mode.PLAN)
        }
        view.findViewById<View>(R.id.nav_from).setOnClickListener {
            Ux.tick(it)
            pick(true)
        }
        view.findViewById<View>(R.id.nav_to).setOnClickListener {
            Ux.tick(it)
            pick(false)
        }
        view.findViewById<View>(R.id.nav_swap).setOnClickListener {
            Ux.tick(it)
            val f = from
            from = to; to = f
            search(true)
        }
        for ((id, t) in TASTES) view.findViewById<View>(id).setOnClickListener {
            Ux.tick(it)
            if (taste != t) {
                taste = t
                prefs.edit().putInt("taste", t.ordinal).apply()
                search(false)
            }
        }
        view.findViewById<View>(R.id.nav_closed).setOnClickListener {
            Ux.tick(it)
            routeSite()?.let { s -> closed.remove(s.id) }
            search(false)
        }
        startButton.setOnClickListener {
            Ux.confirm(it)
            go()
        }
        view.findViewById<View>(R.id.nav_go_stop).setOnClickListener {
            Ux.tick(it)
            if (mode == Mode.THERE) shut() else set(Mode.PLAN)
        }
        view.findViewById<View>(R.id.nav_go_steps).setOnClickListener {
            Ux.tick(it)
            stepsOpen = !stepsOpen
            render()
        }
        sheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> liftMeButton() }
        hint.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> liftMeButton() }
        setUpPicker()
        insets()
        render()
    }

    // ------------------------------------------------------------------ what the screen tells

    /** GL thread, after every frame. */
    fun frame(v: app.skiin.planet.PlanetView) = pins.post(v)

    /**
     * Where this phone is now: [dir] null when that is not inside a site of this planet. [timeMs] is
     * the time of the fix, so that one fix is not taken for several. [ride] = it hangs on a lift.
     */
    fun me(dir: FloatArray?, site: PlanetSite?, timeMs: Long, fresh: Boolean, ride: MeRide?) {
        meRide = ride
        val first = meDir == null && dir != null
        meDir = dir; meSite = if (dir != null) site else null; meTime = timeMs; meFresh = fresh
        when (mode) {
            Mode.GO -> follow()
            Mode.PLAN -> if (first && route == null && (from?.isMe == true || to?.isMe == true)) search(true) else render()
            else -> {}
        }
    }

    /** A tap on the map; true when it was an answer to "where?". */
    fun tapped(x: Float, y: Float): Boolean {
        if (mode != Mode.MAP) return false
        choose(x, y, picksFrom)
        return true
    }

    /** A long press on the map: go there. */
    fun pressed(x: Float, y: Float) {
        if (mode == Mode.GO || mode == Mode.LIST) return
        Ux.confirm(view)
        if (mode == Mode.THERE) clearRoute()
        if (from == null && meDir != null) from = End(meSpot, null)
        choose(x, y, if (mode == Mode.MAP) picksFrom else false)
    }

    fun destroy() {
        ui.removeCallbacksAndMessages(null)
        bg.shutdownNow()
    }

    // ------------------------------------------------------------------ opening and closing

    private fun open() {
        if (from == null && meDir != null) from = End(meSpot, null)
        set(Mode.PLAN)
        if (route == null && from != null && to != null) search(true)
    }

    private fun shut() {
        asked++
        from = null; to = null
        clearRoute()
        set(Mode.SHUT)
    }

    private fun clearRoute() {
        route = null; tracker = null; routeNet = null
        message = null
        gl.show(null)
        host.requestRender()
    }

    private fun goBack() {
        when (mode) {
            Mode.LIST, Mode.MAP -> set(Mode.PLAN)
            Mode.GO -> if (stepsOpen) {
                stepsOpen = false
                render()
            } else set(Mode.PLAN)
            else -> shut()
        }
    }

    private fun set(m: Mode) {
        if (mode == Mode.LIST && m != Mode.LIST) {
            query.clearFocus()
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(query.windowToken, 0)
        }
        val was = mode
        mode = m
        if (m == Mode.GO) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (was == Mode.GO && m == Mode.PLAN) {
            // back to choosing: from where the phone is by now
            tracker = null; stepsOpen = false
            gl.done = 0f
            host.stopFollowing()
            search(true)
        }
        back.isEnabled = m != Mode.SHUT
        render()
    }

    // ------------------------------------------------------------------ the two ends

    private fun pick(start: Boolean) {
        picksFrom = start
        listSite = (if (start) to else from)?.let { siteOf(it) } ?: host.siteInView() ?: meSite
        query.setText("")
        set(Mode.LIST)
        loadSpots()
    }

    private fun siteOf(e: End): PlanetSite? = if (e.isMe) meSite else e.site

    private fun take(e: End) {
        if (picksFrom) from = e else to = e
        // the same end twice makes no way: the other one is asked again
        val o = if (picksFrom) to else from
        if (o != null && o.isMe && e.isMe) if (picksFrom) to = null else from = null
        set(Mode.PLAN)
        search(true)
    }

    /** The place under a pixel becomes one end of the way. */
    private fun choose(x: Float, y: Float, start: Boolean) {
        val dir = FloatArray(3)
        if (!camera.pick(x, y, dir)) {
            Ui.toast(activity, activity.getString(R.string.nav_miss))
            return
        }
        val v = pins.latest()
        val near = 26f * activity.resources.displayMetrics.density
        work {
            val site = SiteNet.siteAt(planet, dir)
            val net = site?.let { net(it) }
            var spot: NavSpot? = null
            if (net != null && v != null) {
                // a finger next to a known place means the place
                var best = near
                val px = FloatArray(2)
                for (s in net.spots) {
                    if (s.kind == SpotKind.RUN || s.kind == SpotKind.LIFT_TOP) continue
                    val r = planet.radiusKm + planet.heightKm(s.dir[0], s.dir[1], s.dir[2])
                    if (s.dir[0] * dir[0] + s.dir[1] * dir[1] + s.dir[2] * dir[2] < 0.99f) continue
                    if (!v.project(s.dir[0] * r, s.dir[1] * r, s.dir[2] * r, px)) continue
                    val d = kotlin.math.hypot(px[0] - x, px[1] - y)
                    if (d < best) {
                        best = d; spot = s
                    }
                }
                if (spot == null) {
                    val o = FloatArray(2)
                    val l = net.nearestLine(dir, false, o)
                    val q = if (l >= 0 && o[0] < 0.08f) net.net.lines[l] else null
                    spot = NavSpot(SpotKind.POINT, if (q != null && q.key.isNotEmpty()) activity.getString(R.string.nav_point_run, runName(q)) else activity.getString(R.string.nav_point), "", dir)
                }
            }
            val found = spot
            ui.post {
                if (activity.isDestroyed) return@post
                if (found == null) Ui.toast(activity, activity.getString(R.string.nav_miss))
                else {
                    picksFrom = start
                    take(End(found, site))
                }
            }
        }
    }

    // ------------------------------------------------------------------ the search for the way

    private var message: String? = null

    private fun work(job: () -> Unit) {
        try {
            bg.execute {
                try {
                    job()
                } catch (t: Throwable) {
                    Log.e(TAG, "navigation failed", t)
                    ui.post {
                        if (activity.isDestroyed) return@post
                        rerouting = false
                        if (route == null) message = activity.getString(R.string.nav_failed)
                        render()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    // touched by the thread of bg only
    private val nets = object : LinkedHashMap<String, SiteNet>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SiteNet>?): Boolean = size > 3
    }

    /** The network of a site; on [bg]. */
    private fun net(site: PlanetSite): SiteNet = nets.getOrPut(site.id) {
        val t0 = System.currentTimeMillis()
        val areas = (Resorts.sites(activity)?.sites?.firstOrNull { it.id == site.id }?.areas ?: emptyList()).ifEmpty { listOf(site.area) }
        val n = SiteNet.build(planet, site, areas.take(MAX_AREAS).mapNotNull { Resorts.detail(activity, it) })
        Log.i(TAG, "network of ${site.name}: ${n.net.lines.size} lines, ${n.net.size} nodes, ${n.spots.size} places in ${System.currentTimeMillis() - t0} ms")
        n
    }

    private fun routeSite(): PlanetSite? = from?.let { siteOf(it) } ?: to?.let { siteOf(it) }

    private fun dirOf(e: End): FloatArray? = if (e.isMe) meDir?.copyOf() else e.spot.dir

    /** Looks for the way between the two ends; [show] = then bring all of it into the picture. */
    private fun search(show: Boolean) {
        val id = ++asked
        clearRoute()
        val f = from; val t = to
        if (f == null || t == null) {
            render()
            return
        }
        val fd = dirOf(f); val td = dirOf(t)
        if (fd == null || td == null) {
            message = activity.getString(R.string.nav_me_none)
            render()
            return
        }
        val fs = siteOf(f); val ts = siteOf(t)
        if (fs == null || ts == null || fs !== ts) {
            message = if (fs != null && ts != null) activity.getString(R.string.nav_two_sites, fs.title, ts.title) else activity.getString(R.string.nav_miss)
            render()
            return
        }
        message = activity.getString(R.string.nav_building)
        render()
        val like = taste
        val shut = closed[fs.id]?.toSet() ?: emptySet()
        val ride = meRide
        work {
            val n = net(fs)
            val r = n.router.route(fd, td, like, shut, if (f.isMe) rideOf(n, ride, fd) else null)
            ui.post {
                if (activity.isDestroyed || id != asked) return@post
                message = if (r == null) activity.getString(R.string.nav_none) else null
                route = r; routeNet = n
                gl.show(r)
                render()
                if (r != null) {
                    if (show) fit(r)
                    Log.i(TAG, "way: ${r.legs.size} steps, ${"%.1f".format(Locale.US, r.km)} km, ${(r.seconds / 60).roundToInt()} min")
                }
                host.requestRender()
            }
        }
    }

    private fun rideOf(n: SiteNet, ride: MeRide?, dir: FloatArray): Riding? =
        if (ride != null) n.riding(ride.line, ride.share, ride.way) else n.ridingAt(dir)

    /** A step that cannot be used today: everything of that run or lift is left out from now on. */
    private fun shutLine(leg: Leg) {
        val n = routeNet ?: return
        val set = closed.getOrPut(n.site.id) { HashSet() }
        set.addAll(leg.lines)
        val q = leg.line
        if (q != null && q.key.isNotEmpty()) for ((l, o) in n.net.lines.withIndex()) if (o.isLift == q.isLift && o.key == q.key) set.add(l)
        if (mode == Mode.GO) reroute() else search(false)
    }

    // ------------------------------------------------------------------ on the way

    private fun go() {
        val r = route ?: return
        if (from?.isMe != true) return
        tracker = RouteTracker(r, planet.radiusKm)
        movedTime = 0L; shownLeg = -1; wrongLift = -1; rerouting = false; stepsOpen = false
        set(Mode.GO)
        host.followMe()
        follow()
    }

    private fun follow() {
        val t = tracker ?: return
        val d = meDir
        if (d != null && meFresh && meTime != movedTime && !rerouting) {
            movedTime = meTime
            t.move(d)
            // on a lift that is not part of the way: no need to wait until it is far from it
            val ride = meRide
            if (ride != null && ride.line != wrongLift && t.route.legs.none { l -> l.lines.any { routeNet?.net?.lines?.get(it)?.id == ride.line } }) {
                wrongLift = ride.line
                reroutedAt = 0L
                reroute()
                return
            }
            if (ride == null) wrongLift = -1
            gl.done = t.along
            host.requestRender()
            if (t.arrived) {
                Ux.confirm(view)
                set(Mode.THERE)
                return
            }
            if (t.strayed) {
                reroute()
                return
            }
            if (t.leg != shownLeg) {
                if (shownLeg >= 0) Ux.confirm(view)
                shownLeg = t.leg
            }
        }
        render()
    }

    private fun reroute() {
        val n = routeNet ?: return
        val d = meDir?.copyOf() ?: return
        val goal = to?.let { dirOf(it) } ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (rerouting || (now - reroutedAt < REROUTE_MS && tracker?.strayed == true)) return
        rerouting = true; reroutedAt = now
        render()
        val id = ++asked
        val like = taste
        val shut = closed[n.site.id]?.toSet() ?: emptySet()
        val ride = meRide
        work {
            val r = n.router.route(d, goal, like, shut, rideOf(n, ride, d))
            ui.post {
                if (activity.isDestroyed || id != asked) return@post
                rerouting = false
                if (mode != Mode.GO) return@post
                if (r != null) {
                    route = r
                    tracker = RouteTracker(r, planet.radiusKm)
                    shownLeg = -1; movedTime = 0L
                    gl.show(r)
                    Ux.confirm(view)
                }
                follow()
                host.requestRender()
            }
        }
    }

    // ------------------------------------------------------------------ what is shown

    private fun render() {
        button.visibility = if (mode == Mode.SHUT) View.VISIBLE else View.GONE
        // the card of the site would stand in front of the way (moved out, because its alpha is animated by the screen)
        siteCard?.translationY = if (mode == Mode.SHUT) 0f else -2f * view.resources.displayMetrics.heightPixels
        hint.visibility = if (mode == Mode.MAP) View.VISIBLE else View.GONE
        picker.visibility = if (mode == Mode.LIST) View.VISIBLE else View.GONE
        Ux.showSheet(sheet, mode == Mode.PLAN || mode == Mode.GO || mode == Mode.THERE)
        val leading = mode == Mode.GO || mode == Mode.THERE
        view.findViewById<View>(R.id.nav_plan).visibility = if (leading) View.GONE else View.VISIBLE
        view.findViewById<View>(R.id.nav_go).visibility = if (leading) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.nav_go_buttons).visibility = if (leading) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.nav_go_steps).visibility = if (mode == Mode.GO) View.VISIBLE else View.GONE
        if (mode == Mode.MAP) view.findViewById<TextView>(R.id.nav_hint_text).setText(if (picksFrom) R.string.nav_map_hint_from else R.string.nav_map_hint_to)
        marks()
        when (mode) {
            Mode.PLAN -> {
                scroll.mostPx = (PLAN_STEPS_DP * activity.resources.displayMetrics.density).toInt()
                renderPlan()
            }
            Mode.GO -> {
                scroll.mostPx = (GO_STEPS_DP * activity.resources.displayMetrics.density).toInt()
                renderGo()
            }
            Mode.THERE -> {
                badge(view.findViewById(R.id.nav_go_icon), R.drawable.ic_flag, R.color.nav_route)
                view.findViewById<TextView>(R.id.nav_go_title).setText(R.string.nav_arrived)
                view.findViewById<TextView>(R.id.nav_go_sub).text = to?.spot?.let { nameOf(it) } ?: ""
                summary.visibility = View.GONE; warn.visibility = View.GONE; scroll.visibility = View.GONE; startButton.visibility = View.GONE
            }
            else -> {}
        }
    }

    private fun renderPlan() {
        fun end(id: Int, e: End?, ask: Int) {
            val t: TextView = view.findViewById(id)
            t.text = if (e == null) activity.getString(ask) else nameOf(e.spot)
            t.setTextColor(ContextCompat.getColor(activity, if (e == null) R.color.skiin_text_dim else R.color.skiin_text))
        }
        end(R.id.nav_from_text, from, R.string.nav_pick_from)
        end(R.id.nav_to_text, to, R.string.nav_pick_to)
        for ((id, t) in TASTES) view.findViewById<View>(id).isSelected = t == taste
        val r = route
        val old = if ((from?.isMe == true || to?.isMe == true) && meDir != null && !meFresh && meTime > 0L) activity.getString(R.string.nav_me_old, Ui.age(activity, meTime)) else null
        if (r == null) {
            summary.visibility = if (message != null) View.VISIBLE else View.GONE
            summary.text = message ?: ""
            warn.visibility = View.GONE
            // (the list stays when things were marked closed and no way is left: that is where the mark is taken back)
            val n = closed[routeSite()?.id]?.size ?: 0
            scroll.visibility = if (n > 0 && message != null) View.VISIBLE else View.GONE
            steps.removeAllViews(); stepsOf = null
            closedLine()
            startButton.visibility = View.GONE
            return
        }
        summary.visibility = View.VISIBLE
        val lifts = when (r.lifts) {
            0 -> activity.getString(R.string.nav_lifts_none)
            1 -> activity.getString(R.string.nav_lifts_one)
            else -> activity.getString(R.string.nav_lifts_many, r.lifts)
        }
        summary.text = listOf(time(r.seconds), far(r.km), lifts).joinToString(" · ")
        val w = warnings(r).toMutableList()
        if (old != null) w.add(0, old)
        warn.visibility = if (w.isEmpty()) View.GONE else View.VISIBLE
        warn.text = w.joinToString("\n")
        scroll.visibility = View.VISIBLE
        fillSteps(r, -1)
        closedLine()
        startButton.visibility = if (from?.isMe == true) View.VISIBLE else View.GONE
    }

    private fun closedLine() {
        val shut = routeSite()?.let { closed[it.id] }
        val line: TextView = view.findViewById(R.id.nav_closed)
        line.visibility = if (shut.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (!shut.isNullOrEmpty()) {
            // runs and lifts as people count them, not the pieces of the map
            val n = routeNet?.net?.lines
            val count = if (n == null) shut.size else shut.map { n[it] }.distinctBy { if (it.key.isEmpty()) "#" + it.id else (if (it.isLift) "l" else "r") + it.key }.size
            line.text = activity.getString(R.string.nav_closed_count, count)
        }
    }

    private fun warnings(r: SkiRoute): List<String> {
        val out = ArrayList<String>()
        if (r.hasTransfer) out.add(activity.getString(R.string.nav_warn_transfer))
        val free = r.kmByGrade[NetLine.OFF_PISTE]
        val hard = r.tooHardKm - free
        if (hard > 0.05f) out.add(activity.getString(R.string.nav_warn_hard, far(hard)))
        if (free > 0.05f) out.add(activity.getString(R.string.nav_warn_free, far(free)))
        if (r.walkKm > 0.35f) out.add(activity.getString(R.string.nav_warn_walk, far(r.walkKm)))
        return out
    }

    private fun renderGo() {
        val r = route ?: return
        val t = tracker ?: return
        startButton.visibility = View.GONE
        val leg = r.legs[t.leg]
        val next = r.legs.getOrNull(t.leg + 1)
        val title: TextView = view.findViewById(R.id.nav_go_title)
        val sub: TextView = view.findViewById(R.id.nav_go_sub)
        badge(view.findViewById(R.id.nav_go_icon), iconOf(leg), colourOf(leg))
        title.text = titleOf(leg)
        sub.text = if (next == null) activity.getString(R.string.nav_then_end, far(t.legLeftKm)) else activity.getString(R.string.nav_then, far(t.legLeftKm), titleOf(next))
        summary.visibility = View.VISIBLE
        summary.text = activity.getString(R.string.nav_left, time(t.secondsLeft), far(t.kmLeft), Ui.clock(System.currentTimeMillis() + (t.secondsLeft * 1000).toLong()))
        val trouble = when {
            rerouting -> activity.getString(R.string.nav_rerouting)
            meDir == null || !meFresh -> activity.getString(R.string.nav_lost)
            else -> null
        }
        warn.visibility = if (trouble == null) View.GONE else View.VISIBLE
        warn.text = trouble ?: ""
        scroll.visibility = if (stepsOpen) View.VISIBLE else View.GONE
        if (stepsOpen) {
            fillSteps(r, t.leg)
            closedLine()
        }
    }

    private var stepsOf: SkiRoute? = null
    private var stepsAt = -2

    private fun fillSteps(r: SkiRoute, now: Int) {
        if (stepsOf === r && stepsAt == now) return
        val fresh = stepsOf !== r
        stepsOf = r; stepsAt = now
        steps.removeAllViews()
        for ((i, l) in r.legs.withIndex()) {
            val row = activity.layoutInflater.inflate(R.layout.item_nav_step, steps, false)
            badge(row.findViewById(R.id.step_icon), iconOf(l), colourOf(l))
            row.findViewById<TextView>(R.id.step_title).text = titleOf(l)
            row.findViewById<TextView>(R.id.step_sub).text = subOf(l)
            row.alpha = if (i < now) 0.45f else 1f
            row.setOnClickListener {
                Ux.tick(it)
                look(r, l)
            }
            val shut: View = row.findViewById(R.id.step_closed)
            if (l.lines.isEmpty()) shut.visibility = View.INVISIBLE
            else shut.setOnClickListener {
                Ux.tick(it)
                shutLine(l)
            }
            steps.addView(row)
        }
        if (fresh) scroll.scrollTo(0, 0)
    }

    private fun iconOf(l: Leg): Int = when (l.kind) {
        LegKind.LIFT -> R.drawable.ic_lift
        LegKind.WALK -> R.drawable.ic_walk
        LegKind.TRANSFER -> R.drawable.ic_bus
        LegKind.RUN -> when (l.turn) {
            Turn.LEFT -> R.drawable.ic_turn_left
            Turn.RIGHT -> R.drawable.ic_turn_right
            else -> R.drawable.ic_slope
        }
    }

    private fun colourOf(l: Leg): Int = if (l.kind == LegKind.RUN) gradeColour(l.grade) else R.color.nav_lift

    private fun gradeColour(grade: Int): Int = when (grade) {
        NetLine.BLUE -> R.color.nav_blue
        NetLine.RED -> R.color.nav_red
        NetLine.BLACK -> R.color.nav_black
        NetLine.OFF_PISTE -> R.color.nav_free
        else -> R.color.nav_lift
    }

    private fun gradeName(grade: Int): String = activity.getString(
        when (grade) {
            NetLine.BLUE -> R.string.nav_grade_blue
            NetLine.RED -> R.string.nav_grade_red
            NetLine.BLACK -> R.string.nav_grade_black
            NetLine.OFF_PISTE -> R.string.nav_grade_free
            else -> R.string.nav_grade_unknown
        },
    )

    private fun badge(v: ImageView, icon: Int, colour: Int) {
        v.setImageResource(icon)
        v.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, colour))
    }

    private fun runName(q: NetLine): String = when {
        q.way == Way.LINK -> activity.getString(R.string.nav_run_link)
        q.key.isEmpty() -> activity.getString(R.string.nav_run_plain)
        else -> activity.getString(R.string.nav_run_number, q.key)
    }

    private fun titleOf(l: Leg): String = when (l.kind) {
        LegKind.WALK -> activity.getString(if (l.km > 0.35f) R.string.nav_do_walk_long else R.string.nav_do_walk)
        LegKind.TRANSFER -> activity.getString(R.string.nav_do_transfer)
        LegKind.LIFT -> activity.getString(if (l.down) R.string.nav_do_down else R.string.nav_do_up, l.line?.let { (it.ref + " " + it.title).trim() } ?: "").trim()
        LegKind.RUN -> activity.getString(
            when (l.turn) {
                Turn.LEFT -> R.string.nav_do_left
                Turn.RIGHT -> R.string.nav_do_right
                Turn.STRAIGHT -> R.string.nav_do_straight
                Turn.NONE -> R.string.nav_do_ski
            },
            l.line?.let { runName(it) } ?: "",
        )
    }

    private fun subOf(l: Leg): String = when (l.kind) {
        LegKind.TRANSFER -> activity.getString(R.string.nav_transfer_sub, far(l.km))
        LegKind.RUN -> gradeName(l.grade) + " · " + far(l.km) + " · " + time(l.seconds)
        else -> far(l.km) + " · " + time(l.seconds)
    }

    private fun nameOf(s: NavSpot): String = if (s.kind == SpotKind.LIFT_TOP) activity.getString(R.string.nav_spot_lift_top, s.name) else if (s.kind == SpotKind.RUN) activity.getString(R.string.nav_run_number, s.name) else s.name

    private fun time(seconds: Float): String = Ui.duration(activity, max(60_000L, (seconds * 1000).toLong()))

    private fun far(km: Float): String = if (km < 0.995f) activity.getString(R.string.nav_metres, (km * 100).roundToInt() * 10)
    else activity.getString(R.string.nav_km, String.format(Locale.US, "%.1f", km))

    private fun marks() {
        if (mode == Mode.SHUT) {
            pins.show(planet.radiusKm, null, null, emptyList())
            return
        }
        fun at(e: End?): FloatArray? {
            if (e == null || e.isMe) return null
            val d = e.spot.dir
            val r = planet.radiusKm + planet.heightKm(d[0], d[1], d[2]) + 0.004f
            return floatArrayOf(d[0] * r, d[1] * r, d[2] * r)
        }
        val r = route
        val list = if (r == null || mode == Mode.THERE) emptyList() else {
            // a number on top of this phone would hide it, and steps that are behind need none
            val from0 = if (mode == Mode.GO) (tracker?.leg ?: 0) + 1 else if (from?.isMe == true) 1 else 0
            r.legs.mapIndexed { i, l -> if (i < from0) null else floatArrayOf(r.pts[l.first * 3], r.pts[l.first * 3 + 1], r.pts[l.first * 3 + 2]) }
        }
        pins.show(planet.radiusKm, if (mode == Mode.GO) null else at(from), at(to), list)
    }

    // ------------------------------------------------------------------ the camera

    /** All of the way in the part of the screen above the sheet. */
    private fun fit(r: SkiRoute) = frameOn(r, 0, r.cum.size - 1, 3.2)

    private fun look(r: SkiRoute, l: Leg) {
        host.stopFollowing()
        frameOn(r, l.first, l.last, 1.6)
    }

    private fun frameOn(r: SkiRoute, first: Int, last: Int, least: Double) {
        // (posted: the sheet gets its height for this way only in the next layout)
        sheet.post {
            if (activity.isDestroyed || route !== r) return@post
            val every = max(1, (last - first) / 120)
            val some = (first..last step every).toMutableList()
            if (some.last() != last) some.add(last)
            val p = FloatArray(some.size * 3)
            for ((k, i) in some.withIndex()) System.arraycopy(r.pts, i * 3, p, k * 3, 3)
            val dp = activity.resources.displayMetrics.density
            // under the buttons at the top, with room for the pin of the goal and for the numbers of the steps
            val top = (topBar?.let { b -> IntArray(2).also { b.getLocationInWindow(it) }[1] + b.height } ?: 0) + 52f * dp
            val bottom = view.height - (if (sheet.visibility == View.VISIBLE) sheet.height else 0) - 24f * dp
            camera.flyToSee(p, 30f * dp, top, view.width - 30f * dp, max(bottom, top + 60f * dp), least, 1.1)
            host.requestRender()
        }
    }

    private fun liftMeButton() {
        val me = meButton ?: return
        val h = when {
            sheet.visibility == View.VISIBLE -> sheet.height
            hint.visibility == View.VISIBLE -> hint.height + bottomInset
            else -> 0
        }
        val m = (me.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val want = if (h == 0) 0f else -max(0, h + margin - m).toFloat()
        if (me.translationY != want) me.translationY = want
    }

    private var bottomInset = 0
    private val margin = activity.resources.getDimensionPixelSize(R.dimen.hud_margin)

    private fun insets() {
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keys = i.getInsets(WindowInsetsCompat.Type.ime()).bottom
            bottomInset = b.bottom
            (button.layoutParams as ViewGroup.MarginLayoutParams).let {
                // above the button that shows this phone
                it.bottomMargin = b.bottom + 2 * margin + (72 * activity.resources.displayMetrics.density).toInt()
                button.layoutParams = it
            }
            (hint.layoutParams as ViewGroup.MarginLayoutParams).let {
                it.bottomMargin = b.bottom + margin
                hint.layoutParams = it
            }
            sheet.setPadding(0, sheet.paddingTop, 0, b.bottom + margin)
            picker.setPadding(b.left, b.top, b.right, 0)
            spots.setPadding(0, 0, 0, max(b.bottom, keys))
            i
        }
        ViewCompat.requestApplyInsets(view)
    }

    // ------------------------------------------------------------------ the list of places

    private sealed class Row {
        object Me : Row()
        object Map : Row()
        class Place(val spot: NavSpot, val key: String) : Row()
        class Site(val site: PlanetSite, val key: String) : Row()
    }

    private var listSite: PlanetSite? = null
    private var listAsked = 0
    private var places: List<Row.Place> = emptyList()
    private val siteRows: List<Row.Site> by lazy {
        planet.sites.sortedByDescending { it.km }.map { Row.Site(it, Resort.fold(it.name + " " + it.nameHe + " " + it.destName + " " + it.destNameHe)) }
    }
    private val rows = ArrayList<Row>()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: activity.layoutInflater.inflate(R.layout.item_nav_spot, parent, false)
            val icon: ImageView = v.findViewById(R.id.spot_icon)
            val title: TextView = v.findViewById(R.id.spot_title)
            val sub: TextView = v.findViewById(R.id.spot_sub)
            var tint = R.color.skiin_text_dim
            when (val r = rows[position]) {
                Row.Me -> {
                    icon.setImageResource(R.drawable.ic_me); tint = R.color.skiin_primary
                    title.setText(R.string.nav_me)
                    sub.text = if (meDir == null) activity.getString(R.string.nav_me_none) else if (!meFresh) activity.getString(R.string.nav_me_old, Ui.age(activity, meTime)) else activity.getString(R.string.nav_me_sub)
                }
                Row.Map -> {
                    icon.setImageResource(R.drawable.ic_map); tint = R.color.skiin_primary
                    title.setText(R.string.nav_map); sub.setText(R.string.nav_map_sub)
                }
                is Row.Site -> {
                    icon.setImageResource(R.drawable.ic_resort)
                    title.text = r.site.title
                    sub.text = activity.getString(R.string.planet_card_sub, Math.round(r.site.km), r.site.lifts)
                }
                is Row.Place -> {
                    val s = r.spot
                    title.text = if (s.kind == SpotKind.RUN) activity.getString(R.string.nav_run_number, s.name) else s.name
                    when (s.kind) {
                        SpotKind.VILLAGE -> { icon.setImageResource(R.drawable.ic_resort); sub.setText(R.string.nav_kind_village) }
                        SpotKind.FOOD -> { icon.setImageResource(R.drawable.ic_food); sub.setText(R.string.nav_kind_food) }
                        SpotKind.PEAK -> { icon.setImageResource(R.drawable.ic_mountain); sub.setText(R.string.nav_kind_peak) }
                        SpotKind.LIFT_BOTTOM -> { icon.setImageResource(R.drawable.ic_lift); sub.setText(R.string.nav_kind_lift_bottom) }
                        SpotKind.LIFT_TOP -> { icon.setImageResource(R.drawable.ic_lift); sub.setText(R.string.nav_kind_lift_top) }
                        SpotKind.RUN -> {
                            icon.setImageResource(R.drawable.ic_slope)
                            // (black does not show on the dark list)
                            if (s.grade != NetLine.BLACK && s.grade != NetLine.UNKNOWN) tint = gradeColour(s.grade)
                            sub.text = activity.getString(R.string.nav_kind_run, gradeName(s.grade))
                        }
                        else -> { icon.setImageResource(R.drawable.ic_pin); sub.setText(R.string.nav_kind_mark) }
                    }
                }
            }
            icon.setColorFilter(if (tint == 0) Color.WHITE else ContextCompat.getColor(activity, tint))
            return v
        }
    }

    private fun setUpPicker() {
        spots.adapter = adapter
        view.findViewById<View>(R.id.nav_picker_back).setOnClickListener {
            Ux.tick(it)
            set(Mode.PLAN)
        }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = filter()
        })
        spots.setOnItemClickListener { v, _, position, _ ->
            Ux.tick(v)
            when (val r = rows.getOrNull(position)) {
                Row.Me -> if (meDir == null) Ui.toast(activity, activity.getString(R.string.nav_me_none)) else take(End(meSpot, null))
                Row.Map -> set(Mode.MAP)
                is Row.Site -> {
                    listSite = r.site
                    query.setText("")
                    loadSpots()
                }
                is Row.Place -> take(End(r.spot, listSite))
                null -> {}
            }
        }
    }

    private fun loadSpots() {
        places = emptyList()
        val s = listSite
        val id = ++listAsked
        head(if (s != null) activity.getString(R.string.nav_building) else activity.getString(R.string.nav_no_site))
        filter()
        if (s == null) return
        work {
            val list = net(s).spots.map { Row.Place(it, Resort.fold(it.name + " " + it.also)) }
            ui.post {
                if (activity.isDestroyed || id != listAsked) return@post
                places = list
                head(s.title + " · " + activity.getString(R.string.nav_site_row))
                filter()
            }
        }
    }

    private fun head(t: String) {
        view.findViewById<TextView>(R.id.nav_picker_site).text = t
    }

    private fun filter() {
        val words = Resort.fold(query.text?.toString() ?: "").split(' ', ',', '/', '-').filter { it.isNotEmpty() }
        rows.clear()
        if (words.isEmpty()) {
            rows.add(Row.Me); rows.add(Row.Map)
            rows.addAll(places)
            if (listSite == null) rows.addAll(siteRows)
        } else {
            rows.addAll(places.filter { p -> words.all { p.key.contains(it) } }.sortedBy { if (it.key.startsWith(words[0])) 0 else 1 })
            rows.addAll(siteRows.filter { p -> p.site !== listSite && words.all { p.key.contains(it) } })
        }
        adapter.notifyDataSetChanged()
        spots.setSelection(0)
    }

    // ------------------------------------------------------------------ driving it from outside (debug builds)

    /** "from|to" or "from|to|go": names of places of the site [siteId], "me" = this phone. */
    fun debug(spec: String, siteId: String?) {
        val parts = spec.split("|")
        if (parts.size < 2) return
        val site = planet.sites.firstOrNull { it.id == siteId || it.name.equals(siteId, true) } ?: meSite ?: return
        work {
            val n = net(site)
            fun find(s: String): End? = if (s == "me") End(meSpot, null) else n.spots.firstOrNull { it.name.startsWith(s, true) || it.also.startsWith(s, true) }?.let { End(it, site) }
            val a = find(parts[0]); val b = find(parts[1])
            ui.post {
                from = a; to = b
                set(Mode.PLAN)
                search(true)
                if (parts.getOrNull(2) == "go") ui.postDelayed({ go() }, 4000)
            }
        }
    }

    private companion object {
        const val TAG = "SkiInNav"
        const val MAX_AREAS = 24
        const val REROUTE_MS = 8000L
        /** How high the list of steps gets: while choosing, the way on the mountain needs the room. */
        const val PLAN_STEPS_DP = 128
        const val GO_STEPS_DP = 230
        val TASTES = listOf(R.id.nav_taste_easy to Taste.EASY, R.id.nav_taste_medium to Taste.MEDIUM, R.id.nav_taste_all to Taste.ALL)
    }
}
