package app.skiin.viewer

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.skiin.R
import app.skiin.avatar.AvatarConfig
import app.skiin.data.AppDatabase
import app.skiin.stats.DayStats
import app.skiin.stats.DaySummary
import app.skiin.stats.Segment
import app.skiin.stats.SkiStats
import app.skiin.stats.StatsFmt
import app.skiin.stats.StatsRepo
import app.skiin.sync.RemoteDevices
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * The statistics inside the 3D map (UI thread; the numbers come from [StatsRepo] on its own thread):
 *
 *  - the live readout: my speed, altitude and vertical metres of today, in a pill above the dock,
 *    while I am moving (or any time during a day on which I have skied);
 *  - the skier card: a tap on a character shows who it is, the current / last speed, the altitude,
 *    the day's vertical, runs and top speed, when it was last seen - with a door to all its numbers
 *    and to its last run;
 *  - a run on the map: the run picked in the statistics is drawn as a ribbon coloured by speed, the
 *    camera frames it, and "play" sends the skier's character down the run again with the camera behind
 *    it (the slider moves through the run by hand).
 */
internal class ViewerStats(
    private val act: AppCompatActivity,
    private val camera: ViewerCamera,
    private val height: HeightField,
    private val host: Host,
) {
    interface Host {
        val ownId: String
        fun frame(): Enu?
        fun avatars(): List<AvatarInst>
        fun legend(): List<LegendEntry>
        fun z0(): Float
        fun exaggeration(): Float
        /** Width / height of the map view. */
        fun aspect(): Float
        fun renderer(): ViewerRenderer?
        /** Runs [block] on the GL thread and asks for a frame. */
        fun queueGl(block: () -> Unit)
        fun requestRender()
        /** A run is shown: the dock and the sheets make room for its card. */
        fun onRunMode(on: Boolean)
        /** The card of a skier came or went (the markers at the edge of the map keep clear of it). */
        fun onCardChanged() {}
        fun openStats(deviceId: String?)
        fun editMode(): Boolean
    }

    private val main = Handler(Looper.getMainLooper())
    private val app = act.applicationContext
    private var destroyed = false

    // ---- live readout
    private val live: View = act.findViewById(R.id.viewer_live)
    private val liveSpeed: TextView = act.findViewById(R.id.viewer_live_speed)
    private val liveAlt: TextView = act.findViewById(R.id.viewer_live_alt)
    private val liveVert: TextView = act.findViewById(R.id.viewer_live_vert)
    private val liveSep: View = act.findViewById(R.id.viewer_live_sep)
    private var liveBusy = false
    private var liveSummary: DaySummary? = null
    private var liveSummaryAt = 0L
    private var liveWanted = false

    /** Desk testing (debuggable builds): show the readout for this device as if it were mine and moving now. */
    var debugLiveId: String? = null

    // ---- skier card
    private val card: View = act.findViewById(R.id.viewer_skier_card)
    private var cardId: String? = null
    private var cardRun: LongArray? = null

    // ---- run on the map
    private class Track(
        val deviceId: String,
        val seg: Segment,
        val t: LongArray,
        val x: FloatArray,
        val y: FloatArray,
        /** Altitude to stand on (the drawn ground where it is known). */
        val z: FloatArray,
        val alt: FloatArray,
        val v: FloatArray,
        val ribbons: FloatArray,
        val ribbonFloats: Int,
    )

    private class Request(val deviceId: String, val dayStart: Long, val startMs: Long, val endMs: Long, val number: Int)

    private val runCard: View = act.findViewById(R.id.viewer_run_card)
    private val runPlay: MaterialButton = act.findViewById(R.id.viewer_run_play)
    private val runSeek: Slider = act.findViewById(R.id.viewer_run_seek)
    private val runNow: TextView = act.findViewById(R.id.viewer_run_now)
    private var pending: Request? = null
    private var track: Track? = null
    private var playing = false
    private var progress = 0f
    private var playSeconds = 20f
    private var lastFrameNs = 0L
    private var ghostConfig: AvatarConfig = AvatarConfig.DEFAULT
    private var camHead = Double.NaN
    private var seekFromCode = false

    /** A run is on the map (its card replaces the dock). */
    val runMode: Boolean get() = track != null || pending != null

    val runDevice: String? get() = track?.deviceId ?: pending?.deviceId

    val cardVisible: Boolean get() = cardId != null

    init {
        live.setOnClickListener {
            Ux.tick(it)
            host.openStats(debugLiveId ?: host.ownId)
        }
        act.findViewById<View>(R.id.viewer_skier_close).setOnClickListener {
            Ux.tick(it)
            hideSkier()
        }
        act.findViewById<View>(R.id.viewer_skier_full).setOnClickListener {
            Ux.tick(it)
            host.openStats(cardId)
        }
        act.findViewById<View>(R.id.viewer_skier_last_run).setOnClickListener {
            Ux.confirm(it)
            val id = cardId
            val r = cardRun
            if (id != null && r != null) {
                hideSkier()
                showRun(id, r[0], r[1], r[2], r[3].toInt())
            }
        }
        act.findViewById<View>(R.id.viewer_run_close).setOnClickListener {
            Ux.tick(it)
            closeRun()
        }
        runPlay.setOnClickListener {
            Ux.confirm(it)
            if (playing) pause() else play()
        }
        runSeek.labelBehavior = LabelFormatter.LABEL_GONE
        runSeek.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser || seekFromCode) return@OnChangeListener
            if (playing) pause()
            progress = value.coerceIn(0f, 1f)
            applyProgress(true)
        })
        act.findViewById<View>(R.id.viewer_run_ramp).background = GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT,
            intArrayOf(rampArgb(0f), rampArgb(0.5f), rampArgb(1f)),
        ).apply { cornerRadius = 3f * act.resources.displayMetrics.density }
        for ((id, label) in arrayOf(
            R.id.viewer_skier_speed to R.string.stats_card_speed,
            R.id.viewer_skier_alt to R.string.stats_card_alt,
            R.id.viewer_skier_vert to R.string.stats_card_vert,
            R.id.viewer_skier_runs to R.string.stats_card_runs,
            R.id.viewer_skier_top to R.string.stats_card_top,
        )) {
            val cell: View = act.findViewById(id)
            cell.findViewById<TextView>(R.id.label).setText(label)
            // (one size for the five numbers: the units are in the labels)
            val v: TextView = cell.findViewById(R.id.value)
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeWithDefaults(v, androidx.core.widget.TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
            v.textSize = 19f
        }
    }

    fun destroy() {
        destroyed = true
        playing = false
        Choreographer.getInstance().removeFrameCallback(frame)
        main.removeCallbacksAndMessages(null)
    }

    /** Every few seconds while the map is on screen. */
    fun tick() {
        refreshLive()
        cardId?.let { fillCard(it) }
    }

    fun onEditMode(on: Boolean) {
        if (on) {
            hideSkier()
            if (runMode) closeRun()
        }
        updateLiveVisibility()
    }

    // ------------------------------------------------------------------ live readout

    private fun refreshLive() {
        if (liveBusy || destroyed) return
        val id = debugLiveId ?: host.ownId
        if (id.isEmpty()) return
        liveBusy = true
        val debug = debugLiveId != null
        try {
            StatsRepo.exec.execute {
                var show = false
                var speed = Float.NaN
                var alt: Double? = null
                var summary: DaySummary? = null
                // (this runs every few seconds while the map is being moved around: it must never take
                // a big core away from the renderer)
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                } catch (_: Throwable) {
                }
                try {
                    val pts = AppDatabase.get(app).points().lastPointsForDevice(id, 8)
                    if (pts.isNotEmpty()) {
                        val p = pts[0]
                        // (whoever stands still records one fix in ten minutes: that one stays true until he moves)
                        val age = System.currentTimeMillis() - p.timeMs
                        val fresh = debug || age < LIVE_MAX_AGE_MS || (age < STILL_MAX_AGE_MS && (p.speed ?: 1.0) < 1.0)
                        if (fresh) {
                            speed = SkiStats.liveSpeed(
                                LongArray(pts.size) { pts[it].timeMs },
                                FloatArray(pts.size) { pts[it].speed?.toFloat() ?: Float.NaN },
                            )
                            alt = StatsRepo.altitudeOf(app, p.lat, p.lon, p.alt, p.mslAlt)
                            // the day is read again at most twice a minute; speed and altitude are always fresh
                            val now = SystemClock.elapsedRealtime()
                            val dayStart = StatsRepo.dayStartOf(p.timeMs)
                            var s = liveSummary
                            if (s == null || s.dayStartMs != dayStart || now - liveSummaryAt > 30_000L) {
                                s = StatsRepo.day(app, id, dayStart).summary
                                liveSummary = s
                                liveSummaryAt = now
                            }
                            summary = s
                            show = (!speed.isNaN() && speed >= SkiStats.MOVE_V) || s.active
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(GlUtil.TAG, "live readout failed: $t")
                } finally {
                    try {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 1)
                    } catch (_: Throwable) {
                    }
                }
                val fSpeed = speed
                val fAlt = alt
                val fSum = summary
                val fShow = show
                main.post {
                    liveBusy = false
                    if (destroyed) return@post
                    liveWanted = fShow
                    if (fShow) {
                        setText(liveSpeed, if (fSpeed.isNaN()) "0" else StatsFmt.kmh(fSpeed))
                        setText(liveAlt, if (fAlt == null) act.getString(R.string.ui_dash) else StatsFmt.metres(act, fAlt.toFloat()))
                        val vert = fSum?.vertM ?: 0f
                        val hasVert = vert >= 1f
                        liveVert.visibility = if (hasVert) View.VISIBLE else View.GONE
                        liveSep.visibility = liveVert.visibility
                        if (hasVert) setText(liveVert, act.getString(R.string.stats_live_vert, StatsFmt.int(vert)))
                    }
                    updateLiveVisibility()
                }
            }
        } catch (_: Throwable) {
            liveBusy = false
        }
    }

    private fun updateLiveVisibility() {
        val show = liveWanted && !host.editMode() && !runMode
        val v = if (show) View.VISIBLE else View.GONE
        if (live.visibility != v) live.visibility = v
    }

    /** (a text that is set again asks for a new layout of the whole overlay: only when it changed) */
    private fun setText(tv: TextView, s: String) {
        if (tv.text.toString() != s) tv.text = s
    }

    // ------------------------------------------------------------------ skier card

    fun showSkier(deviceId: String) {
        if (host.editMode() || runMode) return
        cardId = deviceId
        cardRun = null
        val entry = host.legend().firstOrNull { it.deviceId == deviceId }
        val name = entry?.name ?: deviceId.take(8)
        act.findViewById<TextView>(R.id.viewer_skier_name).text =
            if (deviceId == host.ownId) act.getString(R.string.viewer_legend_me, name) else name
        // (the colour of the person everywhere: the jacket of his character, as on his marker on the map)
        val color = host.avatars().firstOrNull { it.deviceId == deviceId }?.config?.jacket
            ?: ViewerShaders.DEVICE_COLORS[(entry?.colorIndex ?: 0).coerceIn(0, ViewerShaders.DEVICE_COLORS.size - 1)]
        act.findViewById<View>(R.id.viewer_skier_dot).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        act.findViewById<TextView>(R.id.viewer_skier_seen).text = ""
        for (id in intArrayOf(R.id.viewer_skier_speed, R.id.viewer_skier_alt, R.id.viewer_skier_vert, R.id.viewer_skier_runs, R.id.viewer_skier_top)) {
            value(id, act.getString(R.string.ui_dash))
        }
        act.findViewById<View>(R.id.viewer_skier_last_run).visibility = View.GONE
        Ux.showSheet(card, true)
        host.onCardChanged()
        fillCard(deviceId)
    }

    fun hideSkier() {
        if (cardId == null) return
        cardId = null
        Ux.showSheet(card, false)
        host.onCardChanged()
    }

    private fun value(id: Int, s: String) {
        setText(act.findViewById<View>(id).findViewById(R.id.value), s)
    }

    private fun fillCard(deviceId: String) {
        try {
            StatsRepo.exec.execute {
                var lastMs = 0L
                var speed = Float.NaN
                var alt: Double? = null
                var day: DayStats? = null
                try {
                    val pts = AppDatabase.get(app).points().lastPointsForDevice(deviceId, 8)
                    if (pts.isNotEmpty()) {
                        val p = pts[0]
                        lastMs = p.timeMs
                        speed = SkiStats.liveSpeed(
                            LongArray(pts.size) { pts[it].timeMs },
                            FloatArray(pts.size) { pts[it].speed?.toFloat() ?: Float.NaN },
                        )
                        alt = StatsRepo.altitudeOf(app, p.lat, p.lon, p.alt, p.mslAlt)
                        day = StatsRepo.day(app, deviceId, StatsRepo.dayStartOf(p.timeMs))
                    }
                    // a friend known only from the server: where and when, no track to compute from
                    val r = RemoteDevices.latest.value.firstOrNull { it.deviceId == deviceId }
                    if (r != null && r.timeMs > lastMs) {
                        lastMs = r.timeMs
                        alt = r.alt ?: alt
                        if (pts.isEmpty()) speed = Float.NaN
                    }
                } catch (t: Throwable) {
                    Log.w(GlUtil.TAG, "skier card failed: $t")
                }
                val fLast = lastMs
                val fSpeed = speed
                val fAlt = alt
                val fDay = day
                main.post {
                    if (destroyed || cardId != deviceId) return@post
                    val now = System.currentTimeMillis()
                    val s = fDay?.summary
                    val seen = Ui.age(act, fLast, now)
                    setText(
                        act.findViewById(R.id.viewer_skier_seen),
                        if (s != null && s.active && s.dayStartMs != StatsRepo.dayStartOf(now)) {
                            act.getString(R.string.stats_card_seen_day, seen, StatsFmt.day(act, s.dayStartMs, now))
                        } else {
                            act.getString(R.string.stats_card_seen, seen)
                        },
                    )
                    val dash = act.getString(R.string.ui_dash)
                    value(R.id.viewer_skier_speed, if (fSpeed.isNaN()) dash else StatsFmt.kmh(fSpeed))
                    value(R.id.viewer_skier_alt, if (fAlt == null) dash else StatsFmt.int(fAlt.toFloat()))
                    val active = s != null && s.active
                    value(R.id.viewer_skier_vert, if (active) StatsFmt.int(s!!.vertM) else dash)
                    value(R.id.viewer_skier_runs, if (active) StatsFmt.int(s!!.runs) else dash)
                    value(R.id.viewer_skier_top, if (active && s!!.runs > 0) StatsFmt.kmh(s.topMs) else dash)
                    val runs = fDay?.runs ?: emptyList()
                    val lastRun = runs.lastOrNull()
                    cardRun = if (lastRun == null || s == null) null else longArrayOf(s.dayStartMs, lastRun.startMs, lastRun.endMs, runs.size.toLong())
                    val v = if (cardRun != null) View.VISIBLE else View.GONE
                    val btn: View = act.findViewById(R.id.viewer_skier_last_run)
                    if (btn.visibility != v) btn.visibility = v
                }
            }
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------ a run on the map

    /** Shows a run (from the statistics screen or the skier card). Waits for the map when it is still loading. */
    fun showRun(deviceId: String, dayStart: Long, startMs: Long, endMs: Long, number: Int) {
        hideSkier()
        clearRun()
        pending = Request(deviceId, dayStart, startMs, endMs, number)
        host.onRunMode(true)
        updateLiveVisibility()
        onMapReady()
    }

    /** The surface exists (or changed): a waiting run can be drawn now; a drawn one is laid on the new surface. */
    fun onMapReady() {
        val req = pending ?: return
        val frame = host.frame() ?: return
        if (height.surface == null) return
        pending = null
        try {
            StatsRepo.exec.execute {
                var tr: Track? = null
                try {
                    val day = StatsRepo.day(app, req.deviceId, req.dayStart)
                    val seg = day.segments.firstOrNull { it.type == SkiStats.RUN && it.startMs == req.startMs }
                        ?: day.segments.filter { it.type == SkiStats.RUN }.minByOrNull { Math.abs(it.startMs - req.startMs) }
                    if (seg != null) tr = buildTrack(req.deviceId, day, seg, frame)
                } catch (t: Throwable) {
                    Log.e(GlUtil.TAG, "run on the map failed", t)
                }
                val built = tr
                main.post { if (!destroyed) startRun(req, built) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun buildTrack(deviceId: String, day: DayStats, seg: Segment, frame: Enu): Track? {
        val n = seg.i1 - seg.i0 + 1
        if (n < 2) return null
        val t = LongArray(n)
        val x = FloatArray(n)
        val y = FloatArray(n)
        val z = FloatArray(n)
        val alt = FloatArray(n)
        val v = FloatArray(n)
        var vMax = 1f
        for (k in 0 until n) {
            val i = seg.i0 + k
            t[k] = day.t[i]
            x[k] = frame.east(day.lon[i]).toFloat()
            y[k] = frame.north(day.lat[i]).toFloat()
            alt[k] = day.alt[i]
            v[k] = day.speed[i]
            if (v[k] > vMax) vMax = v[k]
        }
        if (hypot(x[0], y[0]) > PointLoader.AREA_RADIUS_M) return null
        // the path itself is smoothed a little (GPS jitter of a metre or two would make the ribbon tremble)
        val sx = smooth(x)
        val sy = smooth(y)
        for (k in 0 until n) {
            val g = height.ground(sx[k], sy[k], 1)
            z[k] = if (g.isNaN()) alt[k] else g
        }
        // the ribbon: one continuous band. Fixes closer than a few metres to the last one are left out
        // (while the skier stands, the jitter of the fixes would knot the band), and every joint is cut
        // across the direction from the point before to the point after, so the pieces meet exactly.
        val keep = IntArray(n)
        var m = 0
        keep[m++] = 0
        for (k in 1 until n) {
            val p = keep[m - 1]
            if (k == n - 1 || hypot(sx[k] - sx[p], sy[k] - sy[p]) >= TRAIL_STEP_M) keep[m++] = k
        }
        val rb = RibbonBuilder(m * RibbonBuilder.STRIDE * 6)
        if (m >= 2) {
            val tx = FloatArray(m)
            val ty = FloatArray(m)
            val tz = FloatArray(m)
            for (j in 0 until m) {
                val a = keep[max(0, j - 1)]
                val b = keep[min(m - 1, j + 1)]
                tx[j] = sx[b] - sx[a]
                ty[j] = sy[b] - sy[a]
                tz[j] = z[b] - z[a]
            }
            for (j in 1 until m) {
                val a = keep[j - 1]
                val b = keep[j]
                // (a hairpin sharper than a right angle between two fixes: plain ends, or the band would twist)
                val twist = tx[j - 1] * tx[j] + ty[j - 1] * ty[j] <= 0f
                val dx = sx[b] - sx[a]
                val dy = sy[b] - sy[a]
                val dz = z[b] - z[a]
                val fa = (v[a] / vMax).coerceIn(0f, 1f)
                val fb = (v[b] / vMax).coerceIn(0f, 1f)
                rb.joined(
                    sx[a], sy[a], z[a] + TRAIL_LIFT_M,
                    if (twist) dx else tx[j - 1], if (twist) dy else ty[j - 1], if (twist) dz else tz[j - 1],
                    rampR(fa), rampG(fa), rampB(fa),
                    sx[b], sy[b], z[b] + TRAIL_LIFT_M,
                    if (twist) dx else tx[j], if (twist) dy else ty[j], if (twist) dz else tz[j],
                    rampR(fb), rampG(fb), rampB(fb),
                    TRAIL_WIDTH,
                )
            }
        }
        return Track(deviceId, seg, t, sx, sy, z, alt, v, rb.data, rb.size)
    }

    private fun smooth(a: FloatArray): FloatArray {
        val out = FloatArray(a.size)
        for (i in a.indices) {
            var s = 0f
            var m = 0
            for (j in max(0, i - 2)..min(a.size - 1, i + 2)) {
                s += a[j]; m++
            }
            out[i] = s / m
        }
        return out
    }

    private fun startRun(req: Request, tr: Track?) {
        if (tr == null) {
            try {
                Toast.makeText(act, R.string.stats_run_missing, Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
            }
            closeRun()
            return
        }
        track = tr
        progress = 0f
        playing = false
        val seg = tr.seg
        playSeconds = (seg.durationMs / 1000f / 8f).coerceIn(14f, 45f)
        val entry = host.legend().firstOrNull { it.deviceId == req.deviceId }
        val name = entry?.name ?: req.deviceId.take(8)
        ghostConfig = host.avatars().firstOrNull { it.deviceId == req.deviceId }?.config ?: AvatarConfig.forDevice(req.deviceId, null)
        val badge: TextView = act.findViewById(R.id.viewer_run_badge)
        badge.text = StatsFmt.int(req.number)
        badge.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(StatsFmt.difficultyColor(seg.difficulty))
            setStroke((1.5f * act.resources.displayMetrics.density).toInt(), 0x99FFFFFF.toInt())
        }
        act.findViewById<TextView>(R.id.viewer_run_title).text = act.getString(R.string.stats_run_card_title, name, req.number)
        act.findViewById<TextView>(R.id.viewer_run_line).text = act.getString(
            R.string.stats_run_card_line, StatsFmt.time(seg.startMs), StatsFmt.dist(act, seg.distM), StatsFmt.int(seg.vertM), StatsFmt.kmh(seg.maxMs),
        )
        setPlayButton()
        Ux.showSheet(runCard, true)
        host.renderer()?.let { r ->
            val data = tr.ribbons
            val floats = tr.ribbonFloats
            hostQueue { r.setTrail(data, floats) }
        }
        applyProgress(false)
        frameRun(tr)
    }

    private fun hostQueue(block: () -> Unit) {
        host.queueGl(block)
    }

    /** The whole run in the picture, seen from its bottom looking up the hill. */
    private fun frameRun(tr: Track) {
        var minX = tr.x[0]; var maxX = tr.x[0]; var minY = tr.y[0]; var maxY = tr.y[0]
        var zLo = tr.z[0]; var zHi = tr.z[0]
        for (k in tr.x.indices) {
            minX = min(minX, tr.x[k]); maxX = max(maxX, tr.x[k]); minY = min(minY, tr.y[k]); maxY = max(maxY, tr.y[k])
            zLo = min(zLo, tr.z[k]); zHi = max(zHi, tr.z[k])
        }
        val n = tr.x.size
        val radius = max(120.0, 0.5 * hypot((maxX - minX).toDouble(), (maxY - minY).toDouble()))
        val th = tan(Math.toRadians(ViewerCamera.FOV_DEG / 2.0))
        // (the card covers the lower part of the screen: a little more room than a plain fit)
        val dist = radius / th * 1.35 / min(1.0, host.aspect().toDouble())
        val head = Math.toDegrees(atan2((tr.x[0] - tr.x[n - 1]).toDouble(), (tr.y[0] - tr.y[n - 1]).toDouble()))
        val z = ((zLo + zHi) / 2.0 - host.z0()) * host.exaggeration()
        camera.flyTo((minX + maxX) / 2.0, (minY + maxY) / 2.0, z, dist, head, 50.0)
        host.requestRender()
    }

    private fun clearRun() {
        playing = false
        Choreographer.getInstance().removeFrameCallback(frame)
        val had = track != null
        track = null
        pending = null
        host.renderer()?.let { r ->
            r.ghost = null
            if (had) hostQueue { r.setTrail(FloatArray(0), 0) }
        }
    }

    fun closeRun() {
        if (!runMode && runCard.visibility != View.VISIBLE) return
        clearRun()
        Ux.showSheet(runCard, false)
        host.onRunMode(false)
        // (ends the chase of a replay: the camera goes back to its normal pace)
        val tgt = DoubleArray(3)
        camera.goalTarget(tgt)
        camera.flyTo(tgt[0], tgt[1], tgt[2], -1.0, Double.NaN, Double.NaN)
        host.requestRender()
        updateLiveVisibility()
    }

    private fun setPlayButton() {
        runPlay.setText(if (playing) R.string.stats_run_pause else if (progress >= 1f) R.string.stats_run_again else R.string.stats_run_play)
        runPlay.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun play() {
        val tr = track ?: return
        if (progress >= 1f) progress = 0f
        playing = true
        lastFrameNs = 0L
        camHead = Double.NaN
        setPlayButton()
        // down to the skier, behind him
        val p = position(tr, progress)
        camera.flyTo(
            p[0].toDouble(), p[1].toDouble(), ((p[2] - host.z0()) * host.exaggeration()).toDouble(),
            // (true scale: close enough for a 1.75 m skier to be a figure, not a dot)
            camera.goalDistance().coerceIn(55.0, 75.0), travelHeading(tr, progress, 25_000L, 60f), 55.0,
        )
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
        host.requestRender()
    }

    private fun pause() {
        playing = false
        Choreographer.getInstance().removeFrameCallback(frame)
        setPlayButton()
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!playing || destroyed) return
            val dt = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
            // (the first second lets the camera arrive behind the skier before he sets off)
            lastFrameNs = now
            progress += dt / playSeconds
            if (progress >= 1f) {
                progress = 1f
                playing = false
            }
            applyProgress(true)
            if (playing) Choreographer.getInstance().postFrameCallback(this) else setPlayButton()
        }
    }

    private val pos = FloatArray(5)

    /** x, y, ground altitude, speed (m/s), altitude at [p] (0..1) of the run. */
    private fun position(tr: Track, p: Float): FloatArray {
        val n = tr.t.size
        val time = tr.t[0] + ((tr.t[n - 1] - tr.t[0]) * p.toDouble()).toLong()
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (tr.t[mid] <= time) lo = mid else hi = mid
        }
        val span = (tr.t[hi] - tr.t[lo]).toFloat()
        val f = if (span <= 0f) 0f else ((time - tr.t[lo]) / span).coerceIn(0f, 1f)
        pos[0] = tr.x[lo] + (tr.x[hi] - tr.x[lo]) * f
        pos[1] = tr.y[lo] + (tr.y[hi] - tr.y[lo]) * f
        pos[2] = tr.z[lo] + (tr.z[hi] - tr.z[lo]) * f
        pos[3] = tr.v[lo] + (tr.v[hi] - tr.v[lo]) * f
        pos[4] = tr.alt[lo] + (tr.alt[hi] - tr.alt[lo]) * f
        return pos
    }

    /**
     * Compass direction of travel around [p]: over +-[halfMs], widened (up to eight times) until the
     * skier has moved at least [minM] metres - while he stands, the jitter of the fixes is no direction.
     * NaN when he did not move that far at all.
     */
    private fun travelHeading(tr: Track, p: Float, halfMs: Long, minM: Float): Double {
        val n = tr.t.size
        val total = (tr.t[n - 1] - tr.t[0]).toFloat()
        if (total <= 0f) return Double.NaN
        var half = halfMs.toFloat()
        for (k in 0 until 4) {
            val d = half / total
            val a = position(tr, (p - d).coerceIn(0f, 1f))
            val ax = a[0]
            val ay = a[1]
            val b = position(tr, (p + d).coerceIn(0f, 1f))
            if (hypot(b[0] - ax, b[1] - ay) >= minM) return Math.toDegrees(atan2((b[0] - ax).toDouble(), (b[1] - ay).toDouble()))
            half *= 2f
        }
        return Double.NaN
    }

    private fun applyProgress(moveCamera: Boolean) {
        val tr = track ?: return
        val r = host.renderer() ?: return
        val skis = travelHeading(tr, progress, 1500L, 4f)
        val far = travelHeading(tr, progress, 25_000L, 60f)
        val p = position(tr, progress)
        val old = r.ghost
        val heading = if (skis.isNaN()) old?.headingDeg ?: 0f else ((skis + 360.0) % 360.0).toFloat()
        r.ghost = AvatarInst(GHOST_ID, p[0], p[1], p[2], heading, ghostConfig, false)
        setText(runNow, act.getString(R.string.stats_val_kmh, StatsFmt.kmh(p[3])) + "  ·  " + StatsFmt.metres(act, p[4]))
        if (moveCamera) {
            if (!far.isNaN()) camHead = far
            // The replay runs several times faster than life and the camera eases after its target. Now
            // that the skier is his real size and the camera is close, that lag would leave him out of
            // the picture: aim at where he will be when the camera gets there.
            val q = if (playing) position(tr, min(1f, progress + CHASE_LEAD_S / playSeconds)) else p
            camera.follow(q[0].toDouble(), q[1].toDouble(), ((q[2] - host.z0()) * host.exaggeration()).toDouble(), if (playing) camHead else Double.NaN)
        }
        seekFromCode = true
        try {
            runSeek.value = progress.coerceIn(0f, 1f)
        } catch (_: Throwable) {
        }
        seekFromCode = false
        host.requestRender()
    }

    companion object {
        private const val LIVE_MAX_AGE_MS = 45_000L
        private const val STILL_MAX_AGE_MS = 12 * 60_000L
        private const val GHOST_ID = "~replay"
        /** How far ahead of the replayed skier the chase camera aims, seconds (its own easing time). */
        private const val CHASE_LEAD_S = 0.32f
        /** The ribbon floats this far above the snow, metres (it must not dip into the mesh between two fixes). */
        private const val TRAIL_LIFT_M = 2.5f
        private const val TRAIL_WIDTH = 2.1f
        private const val TRAIL_STEP_M = 3f

        // speed ramp of the trail: violet (slow) -> pink -> yellow (fast); one direction, light = fast,
        // and none of the piste colours
        private val RAMP = floatArrayOf(0.42f, 0.30f, 0.92f, 0.98f, 0.28f, 0.58f, 1.00f, 0.84f, 0.22f)

        private fun ramp(f: Float, c: Int): Float {
            val g = f.coerceIn(0f, 1f) * 2f
            val i = if (g >= 1f) 1 else 0
            val k = g - i
            return RAMP[i * 3 + c] + (RAMP[i * 3 + 3 + c] - RAMP[i * 3 + c]) * k
        }

        fun rampR(f: Float) = ramp(f, 0)
        fun rampG(f: Float) = ramp(f, 1)
        fun rampB(f: Float) = ramp(f, 2)

        fun rampArgb(f: Float): Int =
            (0xFF shl 24) or ((rampR(f) * 255f).toInt() shl 16) or ((rampG(f) * 255f).toInt() shl 8) or (rampB(f) * 255f).toInt()
    }
}
