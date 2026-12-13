package app.skiin.viewer

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.resorts.Resorts
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.Prefs
import app.skiin.stats.StatsActivity
import app.skiin.stats.StatsRepo
import app.skiin.sync.RemoteDevices
import app.skiin.ui.Ux
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Interactive 3D terrain viewer (GLSurfaceView, OpenGL ES 2.0, no third-party engine) and the
 * map edit mode. The default picture is a white snow surface stretched between the recorded fixes,
 * pistes painted on it by type (blue / red / black by gradient, grey for slow areas), lifts as amber
 * lines and one character per device; the raw fixes are an optional layer (display menu).
 *
 * Threads: UI (this class), GL ([ViewerRenderer]), one loader thread ([PointLoader]: DB paging,
 * ENU conversion, terrain grid, avatars), one terrain thread ([TerrainBuilder]: surface mesh from
 * the grid cells, throttled - see [scheduleTerrain]) and one small thread for map-edit writes and
 * their mesh.
 * World space: local ENU metres around the frame origin, x = east, y = north, z = up.
 *
 * Map edit mode ([EditController]): the user paints areas, changes heights, draws lifts and pistes and
 * places objects - also where nobody has ever skied. Every suggestion is recorded in the map_edits
 * table under this device's id; what is drawn is the combination of ALL authors' suggestions (see
 * [EditConsensus]). Height suggestions are built into the snow surface itself ([TerrainBuilder] gets a
 * [HeightOverlay]), with a shader preview while the user is still dragging the slider.
 *
 * Launch with a plain `Intent(context, Viewer3DActivity::class.java)`; no extras required.
 */
class Viewer3DActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val camera = ViewerCamera()
    private val heightField = HeightField()
    private var loadExec: ExecutorService? = null
    private var editExec: ExecutorService? = null
    private var terrainExec: ExecutorService? = null
    private val tickBusy = AtomicBoolean(false)

    private lateinit var prefs: Prefs
    private var glView: GLSurfaceView? = null
    private var renderer: ViewerRenderer? = null
    private var loader: PointLoader? = null

    private lateinit var hud: ViewerHudView
    private lateinit var txtCount: TextView
    private lateinit var txtStatus: TextView
    private lateinit var txtPoints: TextView
    private lateinit var txtLoading: TextView
    private lateinit var txtEmpty: TextView
    private lateinit var loadingBox: View
    private lateinit var topBody: View
    private lateinit var topDots: LinearLayout
    private lateinit var pisteLegend: LinearLayout
    private lateinit var scaleBar: ViewerScaleBar
    private var topOpen = false
    private var legendOpen = true
    private val legendLabels = ArrayList<View>()
    private var labelSignature = ""
    private var legendSignature = "?"
    private val legendCounts = ArrayList<TextView>()
    private lateinit var legendBox: LinearLayout
    private lateinit var panelSettings: View
    private lateinit var panelButtons: View
    private lateinit var txtExag: TextView
    private lateinit var txtSize: TextView
    private lateinit var btnColor: MaterialButton
    private lateinit var btnEdit: View

    /** Opened from "edit the map" on the main screen: the picker opens as soon as there is a map. */
    private var pendingEdit = false
    private var editOverlay: EditOverlayView? = null

    /** Lift lines detected in the GPS data (x, y, z triples) and the latest surface, for the editor's magnets. */
    @Volatile
    private var liftTraces: List<FloatArray> = emptyList()
    private var pisteMesh: TerrainMesh? = null
    private var edit: EditController? = null
    private var stats: ViewerStats? = null

    /** The crowd on the pistes: the lines of every layer of the map come together here. */
    private var ambientHub: AmbientHub? = null
    private var resumed = false
    // (terrain thread only: what the last trace of the recorded pistes was made from)
    private var ambTraceKey = 0L
    private var ambTraceSrc: AmbSource? = null
    private var debugFriends = false

    /** Opened by the statistics screen to show one run: "back" returns there. */
    private var launchedForRun = false

    /** The statistics screen, opened from here: a run chosen there is shown on this map. */
    private val statsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) showRunFrom(data)
    }

    private var ownId = ""
    private var started = false
    private var destroyed = false
    private var loading = true
    private var info: LoadInfo? = null
    private var avatars: List<AvatarInst> = emptyList()
    private var legend: List<LegendEntry> = emptyList()

    private var colorMode = 0
    private var exaggeration = 1.5f
    private var pointSize = 3f
    private var showAll = false
    private var showPoints = false
    private var lastFitMs = 0L

    // ---- terrain build throttle (UI thread)
    private var terrainBuilding = false
    private var terrainQueued = false
    private var terrainUrgent = false
    private var terrainDueAt = Long.MAX_VALUE
    private var terrainLastStart = 0L
    private var terrainMinGapMs = TERRAIN_MIN_GAP_MS
    private var terrainBuiltVersion = -1L
    private var terrainBuiltEpoch = -1
    private var loadStartMs = 0L
    private var firstSurfacePending = true
    private var debugReceiver: BroadcastReceiver? = null
    private var debugAccess: ViewerDebug.Access? = null
    private var terrainFails = 0
    private var terrainFailVersion = -1L
    private var autoAreaTried = false

    // ---- height suggestions of the map edits (UI thread): what the surface should contain, and what
    // the surface that is on screen was built with
    private var wantedOverlay = HeightOverlay.EMPTY
    private var builtOverlay = HeightOverlay.EMPTY

    // ---- the official map of the resort (UI thread): the scene of the current frame, whether its layer
    // is shown, and what the surface on screen was built with
    private var resortScene: ResortScene? = null
    private var resortOn = false
    private var builtResortSig = 0L
    private var resortLabelSig = 0L
    private lateinit var txtResort: TextView
    private lateinit var txtCredit: TextView
    private var switchResort: MaterialSwitch? = null

    /** Finds the official map for a frame (loader thread). */
    private val resortProvider = PointLoader.ResortProvider { frame, id ->
        val ctx = applicationContext
        val idx = Resorts.index(ctx) ?: return@ResortProvider null
        // (the resort that was asked for, unless the frame has moved on to another area since)
        var r = if (id != null) idx.byId(id) else null
        if (r != null && r.centreDistanceM(frame.lat0, frame.lon0) > 40_000.0) r = null
        if (r == null) r = Resorts.detailedAt(ctx, frame.lat0, frame.lon0, 3000.0)
        if (r == null || !r.hasDetail) return@ResortProvider null
        val d = Resorts.detail(ctx, r.id) ?: return@ResortProvider null
        ResortScene(r, d, frame)
    }

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Throwable) {
        }
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        setContentView(R.layout.activity_viewer3d)

        prefs = Prefs.get(this)
        ownId = try {
            DeviceIdentity.deviceId(this)
        } catch (_: Throwable) {
            ""
        }
        colorMode = prefs.getInt(KEY_COLOR_MODE, 0).coerceIn(0, 2)
        exaggeration = prefs.getFloat(KEY_EXAGGERATION, 1.5f).let { if (it.isNaN()) 1.5f else it.coerceIn(1f, 4f) }
        pointSize = prefs.getFloat(KEY_POINT_SIZE, 3f).let { if (it.isNaN()) 3f else it.coerceIn(1f, 10f) }
        showAll = prefs.getBoolean(KEY_SHOW_ALL, false)
        showPoints = prefs.getBoolean(KEY_SHOW_POINTS, false)

        hud = findViewById(R.id.viewer_hud)
        txtCount = findViewById(R.id.viewer_txt_count)
        txtStatus = findViewById(R.id.viewer_txt_status)
        txtPoints = findViewById(R.id.viewer_txt_points)
        txtLoading = findViewById(R.id.viewer_txt_loading)
        txtEmpty = findViewById(R.id.viewer_txt_empty)
        loadingBox = findViewById(R.id.viewer_loading)
        topBody = findViewById(R.id.viewer_top_body)
        topDots = findViewById(R.id.viewer_top_dots)
        pisteLegend = findViewById(R.id.viewer_piste_legend)
        scaleBar = findViewById(R.id.viewer_scale)
        legendBox = findViewById(R.id.viewer_legend)
        panelSettings = findViewById(R.id.viewer_panel_settings)
        panelButtons = findViewById(R.id.viewer_panel_buttons)
        txtExag = findViewById(R.id.viewer_txt_exag)
        txtSize = findViewById(R.id.viewer_txt_size)
        btnColor = findViewById(R.id.viewer_btn_color)
        btnEdit = findViewById(R.id.viewer_btn_edit)
        editOverlay = findViewById(R.id.viewer_edit_overlay)
        txtResort = findViewById(R.id.viewer_txt_resort)
        txtCredit = findViewById(R.id.viewer_txt_credit)

        applyInsets()

        loadExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "skiin-viewer-load").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
        editExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "skiin-viewer-edit").apply { isDaemon = true }
        }
        terrainExec = Executors.newSingleThreadExecutor { r ->
            Thread(r, "skiin-viewer-terrain").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }

        val gl: GLSurfaceView = findViewById(R.id.viewer_gl)
        val r = ViewerRenderer(camera, heightField, rendererHost)
        r.colorMode = colorMode
        r.exaggeration = exaggeration
        r.pointSize = pointSize
        r.showPoints = showPoints
        r.showEdits = prefs.getBoolean(KEY_SHOW_EDITS, true)
        r.showLabels = prefs.getBoolean(KEY_SHOW_LABELS, true)
        r.ambientOn = prefs.getBoolean(KEY_SHOW_AMBIENT, true)
        r.density = resources.displayMetrics.density
        ambientHub = AmbientHub { glView?.requestRender() }.also { r.ambientHub = it }
        try {
            gl.setEGLContextClientVersion(2)
            gl.setEGLConfigChooser(MsaaConfigChooser())
            gl.preserveEGLContextOnPause = true
            gl.setRenderer(r)
            gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "GL setup failed", t)
            EventLog.error(this, "Viewer3DActivity.gl", t)
            finish()
            return
        }
        renderer = r
        glView = gl
        val touch = ViewerTouch(this, camera, touchHost)
        // every finger of a gesture goes to one receiver: the map, or the control the first one landed on
        val root: ViewerTouchLayout = findViewById(R.id.viewer_root)
        root.mapTouch = touch
        root.mapView = gl
        root.overlay = findViewById(R.id.viewer_overlay)
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // gesture test harness (app/src/debug): read-only view of the camera and the scene
            debugAccess = ViewerDebug.Access(
                camera = camera,
                height = heightField,
                view = gl,
                z0 = { renderer?.z0 ?: 0f },
                exaggeration = { exaggeration },
                frames = { renderer?.frameCount ?: 0L },
                touchMode = { touch.mode },
                touchSeen = { floatArrayOf(touch.seenX, touch.seenY, touch.downX, touch.downY) },
                ready = { !loading && info?.empty == false && heightField.surface != null },
                editMode = { edit?.editMode == true },
                editCount = { edit?.count ?: 0 },
                editInfo = { edit?.debugInfo() ?: "" },
                editCoachOff = { edit?.debugCoachOff() },
                editHarness = { on ->
                    edit?.harness = on
                    if (on) edit?.debugCoachOff()
                },
                liftTraces = { liftTraces },
                avatars = { avatars },
                ambient = { cmd -> debugAmbient(cmd) },
            )
            ViewerDebug.current = debugAccess
        }
        hud.headingProvider = { camera.currentHeading() }
        scaleBar.metresPerPx = { if (info?.empty == false) renderer?.metresPerPx ?: 0f else 0f }
        val wantedResort = intent?.getStringExtra(EXTRA_RESORT_ID)?.takeIf { it.isNotEmpty() }
        loader = PointLoader(this, heightField, sink).also {
            it.emitPoints = showPoints
            it.resortProvider = resortProvider
            it.resortId = wantedResort
            // a resort opened by name always shows its official map; otherwise the saved choice, and
            // without one: on while little was recorded here
            it.resortMode = if (wantedResort != null) PointLoader.RESORT_ON else prefs.getInt(KEY_RESORT_LAYER, PointLoader.RESORT_AUTO)
        }

        edit = EditController(this, camera, heightField, editHost).also { it.setShowEdits(prefs.getBoolean(KEY_SHOW_EDITS, true)) }
        // "back" leaves the edit mode first (its palette hides the on-screen back button)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val e = edit
                    val st = stats
                    // first what is being drawn (kept when it is a complete shape), then the edit mode
                    if (e != null && e.editMode) {
                        if (!e.onBack()) e.setEditMode(false)
                    } else if (st != null && st.runMode) {
                        // a run from the statistics: back to the list it was picked from
                        val id = st.runDevice
                        st.closeRun()
                        if (launchedForRun) finish() else openStats(id)
                    } else if (topOpen) {
                        // the open list of skiers, the "display" sheet: "back" puts them away first
                        setTopOpen(false)
                    } else if (panelSettings.visibility == View.VISIBLE) {
                        showSettings(false)
                    } else if (st != null && st.cardVisible) {
                        st.hideSkier()
                    } else {
                        finish()
                    }
                }
            },
        )
        stats = ViewerStats(this, camera, heightField, statsHost)
        pendingEdit = savedInstanceState == null && intent?.getBooleanExtra(ViewerExtras.OPEN_EDIT, false) == true
        setupControls()
        buildPisteLegend()
        if (savedInstanceState == null && intent?.hasExtra(StatsActivity.EXTRA_RUN_DEVICE) == true) {
            launchedForRun = true
            showRunFrom(intent)
        }
        registerDebugCamera()
        setLoadingUi()
        val wantFiltered = !showAll
        if (wantedResort != null) {
            // straight to that resort (not to wherever this phone last was)
            autoAreaTried = true
            val ctx = applicationContext
            runLoad {
                val r = try {
                    Resorts.index(ctx)?.byId(wantedResort)
                } catch (_: Throwable) {
                    null
                }
                loader?.load(wantFiltered, if (r != null) doubleArrayOf(r.lat, r.lon) else null, false)
            }
        } else {
            runLoad { loader?.load(wantFiltered, null, false) }
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        try {
            RemoteDevices.start(applicationContext)
        } catch (_: Throwable) {
        }
        main.removeCallbacks(tickRunnable)
        main.postDelayed(tickRunnable, TICK_MS)
        stats?.tick()
        if (info != null) runLoad { loader?.reloadIfShrunk() }
    }

    override fun onResume() {
        super.onResume()
        // the viewer on screen is the one the test harness talks to (another instance may have taken
        // the hook and cleared it when it closed)
        debugAccess?.let { ViewerDebug.current = it }
        try {
            glView?.onResume()
        } catch (_: Throwable) {
        }
        resumed = true
        glView?.requestRender()
    }

    override fun onPause() {
        // (the crowd stops with the screen: nothing is drawn while the viewer is not in front)
        resumed = false
        main.removeCallbacks(crowdFrame)
        try {
            glView?.onPause()
        } catch (_: Throwable) {
        }
        super.onPause()
    }

    override fun onStop() {
        started = false
        main.removeCallbacks(tickRunnable)
        try {
            RemoteDevices.stop()
        } catch (_: Throwable) {
        }
        // a slider drag interrupted by leaving the screen still counts
        edit?.flush()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        ambientHub?.shutdown()
        stats?.destroy()
        main.removeCallbacksAndMessages(null)
        loader?.generation?.incrementAndGet() // cancels a running load
        try {
            loadExec?.shutdownNow()
        } catch (_: Throwable) {
        }
        try {
            editExec?.shutdown() // lets queued DB writes finish
        } catch (_: Throwable) {
        }
        try {
            terrainExec?.shutdownNow()
        } catch (_: Throwable) {
        }
        try {
            if (ViewerDebug.current === debugAccess) ViewerDebug.current = null
            debugReceiver?.let { unregisterReceiver(it) }
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!started || destroyed) return
            if (tickBusy.compareAndSet(false, true)) {
                val ok = runLoad {
                    try {
                        loader?.tick()
                    } finally {
                        tickBusy.set(false)
                    }
                }
                if (!ok) tickBusy.set(false)
            }
            edit?.reload()
            stats?.tick()
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun runLoad(block: () -> Unit): Boolean = submit(loadExec, block)

    private fun runEdit(block: () -> Unit): Boolean = submit(editExec, block)

    private fun submit(exec: ExecutorService?, block: () -> Unit): Boolean {
        return try {
            (exec ?: return false).execute {
                try {
                    block()
                } catch (t: Throwable) {
                    Log.e(GlUtil.TAG, "background task failed", t)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ------------------------------------------------------------------ callbacks from other threads

    private val rendererHost = object : ViewerRenderer.Host {
        override fun requestRender() {
            glView?.requestRender()
        }

        override fun onGridStep(stepM: Float) {
        }

        override fun onCameraMoved() {
            hud.postInvalidateOnAnimation()
            scaleBar.postInvalidateOnAnimation()
            // the handles and marks of the map editor are drawn in screen space: they follow the camera
            if (edit?.editMode == true) editOverlay?.postInvalidateOnAnimation()
        }

        override fun requestRenderIn(delayMs: Long) {
            if (!resumed) return
            if (delayMs <= 0L) {
                glView?.requestRender()
            } else {
                main.removeCallbacks(crowdFrame)
                main.postDelayed(crowdFrame, delayMs)
            }
        }
    }

    /** The next frame of the crowd when nothing else moves (see ViewerRenderer: paced by the zoom). */
    private val crowdFrame = Runnable { if (resumed && !destroyed) glView?.requestRender() }

    private val touchHost = object : ViewerTouch.Host {
        override fun requestRender() {
            glView?.requestRender()
        }

        override fun onTap(x: Float, y: Float): Boolean {
            edit?.onTap(x, y)
            return true
        }

        override fun onSingleTap(x: Float, y: Float): Boolean = tapSkier(x, y)

        override fun tapsAreEdits(): Boolean = edit?.editMode == true

        override fun paintActive(): Boolean = edit?.paintActive() == true

        override fun onPaint(phase: Int, x: Float, y: Float) {
            edit?.onPaint(phase, x, y)
        }

        override fun grabStart(x: Float, y: Float): Boolean = edit?.grabStart(x, y) == true

        override fun onGrab(phase: Int, x: Float, y: Float) {
            edit?.onGrab(phase, x, y)
        }

        override fun holdStart(x: Float, y: Float): Boolean = edit?.holdStart(x, y) == true

        override fun onHold(phase: Int, x: Float, y: Float) {
            edit?.onHold(phase, x, y)
        }
    }

    private val editHost = object : EditController.Host {
        override val ownId: String get() = this@Viewer3DActivity.ownId

        override fun frame(): Enu? = loader?.enu

        override fun pickGround(px: Float, py: Float): FloatArray? = this@Viewer3DActivity.pickGround(px, py)

        override fun nearMap(x: Float, y: Float): Boolean = this@Viewer3DActivity.nearMap(x, y)

        override fun runEdit(block: () -> Unit): Boolean = if (destroyed) false else this@Viewer3DActivity.runEdit(block)

        override fun queueGl(block: (ViewerRenderer) -> Unit) {
            val r = renderer ?: return
            val gl = glView ?: return
            gl.queueEvent { block(r) }
            gl.requestRender()
        }

        override fun z0(): Float = renderer?.z0 ?: 0f

        override fun exaggeration(): Float = exaggeration

        override fun onOverlay(overlay: HeightOverlay) {
            if (destroyed) return
            wantedOverlay = overlay
            if (overlay.signature != builtOverlay.signature) scheduleTerrain(true)
            updateTerrainPreview()
        }

        override fun reveal(x: Float, y: Float, sizeM: Float, clearBottomDp: Float) {
            val r = renderer ?: return
            val mpp = r.metresPerPx
            val d = resources.displayMetrics.density
            if (sizeM <= 0f || !(mpp > 0f)) return
            var g = heightField.ground(x, y, 0)
            if (g.isNaN()) g = heightField.nearest(x, y)
            val tgt = DoubleArray(3)
            camera.goalTarget(tgt)
            val z = if (g.isNaN()) tgt[2] else ((g - r.z0) * exaggeration).toDouble()
            // big enough to be seen and to be grabbed by its handles, and in the free part of the
            // screen (between the hint at the top and the panels of the editor): nothing moves
            val px = sizeM / mpp
            val big = px >= REVEAL_MIN_DP * d
            val root: View = findViewById(R.id.viewer_overlay)
            val w = root.width.toFloat()
            val h = root.height.toFloat()
            var free = false
            var room = kotlin.math.min(w, h * 0.5f)
            val at = FloatArray(3)
            if (w > 0f && h > 0f && camera.project(x.toDouble(), y.toDouble(), z, at)) {
                val panel: View = findViewById(R.id.viewer_panel_edit)
                val loc = IntArray(2)
                var bottom = h * 0.80f
                if (panel.visibility == View.VISIBLE && panel.height > 0) {
                    panel.getLocationInWindow(loc)
                    bottom = loc[1].toFloat()
                }
                bottom = kotlin.math.max(h * 0.45f, bottom - clearBottomDp * d)
                val top = root.paddingTop + 104f * d
                room = kotlin.math.min(w, bottom - top)
                // (the thing itself and the handles around it, not only its middle)
                val half = kotlin.math.min(px * 0.5f, room * 0.3f)
                free = at[0] - half > w * 0.04f && at[0] + half < w * 0.96f && at[1] - half > top && at[1] + half < bottom
            }
            // grown over most of the free screen (a building made bigger): the camera steps back
            val huge = room > 0f && px > room * 0.62f
            if (big && free && !huge) return
            // the distance at which it is REVEAL_DP tall (the picture scales with the distance), seen
            // from the side enough to look like a thing and not like a roof
            val now = camera.goalDistance()
            val dist = when {
                !big -> (now * (sizeM / (REVEAL_DP * d)) / mpp).coerceIn(30.0, now)
                huge -> now * (px / (room * 0.42f))
                else -> now
            }
            val tilt = if (camera.goalTilt() < 50.0) 58.0 else Double.NaN
            camera.flyTo(x.toDouble(), y.toDouble(), z, dist, Double.NaN, tilt)
            glView?.requestRender()
        }

        override fun canQuickAdd(): Boolean = !loading && info?.empty == false && stats?.runMode != true

        override fun onEditModeChanged(on: Boolean) {
            if (on) showSettings(false)
            if (on) setTopOpen(false)
            updateFab()
            // the palette takes the place of the dock, and the map gets the whole screen: the list of
            // skiers and the colour key would only swallow taps meant for the map
            Ux.showSheet(panelButtons, !on)
            findViewById<View>(R.id.viewer_panel_top).visibility = if (on) View.GONE else View.VISIBLE
            txtResort.visibility = if (on || resortScene == null) View.GONE else View.VISIBLE
            pisteLegend.visibility = if (on) View.GONE else View.VISIBLE
            stats?.onEditMode(on)
            renderer?.peopleEdges = !on
            glView?.requestRender()
            if (prefs.getBoolean(KEY_SHOW_EDITS, true) != (edit?.showEdits != false)) {
                prefs.putBoolean(KEY_SHOW_EDITS, edit?.showEdits != false)
            }
        }

        override fun liftTraces(): List<FloatArray> = this@Viewer3DActivity.liftTraces

        override fun pisteField(x: Float, y: Float): Float {
            // From the piste texture (see TerrainBuilder): R = run traffic (0.5 = the edge of a run),
            // A = distance from the centre line of the run (255 = TerrainBuilder.CENTRE_RANGE_M).
            // The answer is 1 on a centre line, falling by 1 / CENTRE_RANGE_M per metre, 0 off the runs.
            val m = pisteMesh ?: return Float.NaN
            val fx = (x - m.texX0) / m.texCell - 0.5f
            val fy = (y - m.texY0) / m.texCell - 0.5f
            val ix = kotlin.math.floor(fx).toInt()
            val iy = kotlin.math.floor(fy).toInt()
            if (ix < 0 || iy < 0 || ix >= m.texW - 1 || iy >= m.texH - 1) return 0f
            val tx = fx - ix
            val ty = fy - iy
            return try {
                var run = 0f
                var far = 0f
                for (k in 0 until 4) {
                    val o = ((iy + (k shr 1)) * m.texW + ix + (k and 1)) * 4
                    val w = (if (k and 1 == 0) 1f - tx else tx) * (if (k shr 1 == 0) 1f - ty else ty)
                    run += (m.tex.get(o).toInt() and 0xFF) * w
                    far += (m.tex.get(o + 3).toInt() and 0xFF) * w
                }
                if (run < 127.5f) 0f else 1f - far / 255f
            } catch (_: Throwable) {
                Float.NaN
            }
        }

        override fun metresPerPx(): Float = renderer?.metresPerPx ?: 1f

        override fun surface(): android.view.SurfaceView? = glView

        override fun flyTo(x: Float, y: Float, spanM: Float) {
            val r = renderer ?: return
            var g = heightField.ground(x, y, 0)
            if (g.isNaN()) g = heightField.nearest(x, y)
            val tgt = DoubleArray(3)
            camera.goalTarget(tgt)
            val z = if (g.isNaN()) tgt[2] else ((g - r.z0) * exaggeration).toDouble()
            camera.flyTo(x.toDouble(), y.toDouble(), z, (spanM * 2.6).coerceIn(150.0, 4000.0), Double.NaN, Double.NaN)
            glView?.requestRender()
        }
    }

    private val statsHost = object : ViewerStats.Host {
        override val ownId: String get() = this@Viewer3DActivity.ownId

        override fun frame(): Enu? = if (loading) null else loader?.enu

        override fun avatars(): List<AvatarInst> = avatars

        override fun legend(): List<LegendEntry> = legend

        override fun z0(): Float = renderer?.z0 ?: 0f

        override fun exaggeration(): Float = exaggeration

        override fun aspect(): Float {
            val gl = glView
            return if (gl != null && gl.width > 0 && gl.height > 0) gl.width.toFloat() / gl.height else 0.5f
        }

        override fun renderer(): ViewerRenderer? = renderer

        override fun queueGl(block: () -> Unit) {
            val gl = glView ?: return
            gl.queueEvent(block)
            gl.requestRender()
        }

        override fun requestRender() {
            glView?.requestRender()
        }

        override fun onCardChanged() {
            updateSafeArea()
        }

        override fun onRunMode(on: Boolean) {
            updateSafeArea()
            updateFab()
            if (on) {
                showSettings(false)
                setTopOpen(false)
            }
            // the card of the run takes the place of the dock
            if (edit?.editMode != true) Ux.showSheet(panelButtons, !on)
        }

        override fun openStats(deviceId: String?) {
            this@Viewer3DActivity.openStats(deviceId)
        }

        override fun editMode(): Boolean = edit?.editMode == true
    }

    /** The floating "add to the map" button: on the normal map only (the editor has its own bar, a run its card). */
    private fun updateFab() {
        val show = edit?.editMode != true && stats?.runMode != true
        btnEdit.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun openStats(deviceId: String?) {
        try {
            statsLauncher.launch(StatsActivity.intent(this, deviceId, forResult = true))
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "statistics failed to open: $t")
        }
    }

    private fun showRunFrom(data: Intent) {
        val id = data.getStringExtra(StatsActivity.EXTRA_RUN_DEVICE) ?: return
        stats?.showRun(
            id,
            data.getLongExtra(StatsActivity.EXTRA_RUN_DAY, 0L),
            data.getLongExtra(StatsActivity.EXTRA_RUN_START, 0L),
            data.getLongExtra(StatsActivity.EXTRA_RUN_END, 0L),
            data.getIntExtra(StatsActivity.EXTRA_RUN_NUMBER, 1),
        )
    }

    /** The height suggestion being edited, minus what the surface on screen already contains of it. */
    private fun updateTerrainPreview() {
        val r = renderer ?: return
        val gl = glView ?: return
        val p = edit?.preview(builtOverlay)
        gl.queueEvent { r.setTerrainPreview(p) }
        gl.requestRender()
    }

    private val sink = object : PointLoader.Sink {
        override fun onReset(generation: Int, z0: Float, newFrame: Boolean) {
            val r = renderer ?: return
            r.z0 = z0
            // same frame (filter / layer switch): keep showing the old surface until the new one is built
            glView?.queueEvent {
                r.resetPoints(generation)
                if (newFrame) r.setTerrain(null)
            }
            if (newFrame) {
                // the origin of a new frame is the place of interest: look there while points stream in
                camera.jump(0.0, 0.0, 0.0, 2500.0, 0.0, 50.0)
            }
            glView?.requestRender()
        }

        override fun onPoints(generation: Int, data: FloatArray, count: Int) {
            val r = renderer ?: return
            glView?.queueEvent { r.appendPoints(generation, data, count) }
            glView?.requestRender()
        }

        override fun onGrid(generation: Int) {
            main.post { scheduleTerrain(false) }
        }

        override fun onProgress(generation: Int, loaded: Long, total: Long) {
            main.post {
                if (!destroyed && loading && generation == loader?.generation?.get()) {
                    val pct = if (total > 0) (loaded * 100 / total).toInt().coerceIn(0, 100) else 0
                    txtLoading.text = getString(R.string.viewer_loading_pct, pct)
                }
            }
        }

        override fun onLoaded(info: LoadInfo) {
            main.post { handleLoaded(info) }
        }

        override fun onAvatars(avatars: List<AvatarInst>, legend: List<LegendEntry>) {
            main.post { handleAvatars(avatars, legend) }
        }
    }

    private fun handleLoaded(i: LoadInfo) {
        if (destroyed || i.generation != loader?.generation?.get()) return
        val first = info == null
        // Opened around this phone's last fix, but (nearly) all the data is somewhere else - e.g. back
        // home after the trip: jump once to the densest area instead of showing a handful of points.
        if (!autoAreaTried && !i.empty && i.refit && i.areas.size > 1) {
            autoAreaTried = true
            val here = i.areaCounts.getOrNull(i.areaIndex) ?: 0L
            val best = i.areaCounts.getOrNull(0) ?: 0L
            if (i.areaIndex != 0 && here * 50 < best) {
                info = i
                try {
                    Toast.makeText(this, getString(R.string.viewer_area_auto, i.areas.size), Toast.LENGTH_LONG).show()
                } catch (_: Throwable) {
                }
                val origin = i.areas[0]
                val wantFiltered = !showAll
                setLoadingUi()
                if (runLoad { loader?.load(wantFiltered, origin, false) }) return
                loading = false
            }
        } else if (!i.empty && i.refit) {
            autoAreaTried = true
        }
        val wasLoading = loading
        info = i
        loading = false
        legend = i.legend
        applyResort(i)
        if (wasLoading) {
            Log.i(GlUtil.TAG, "loaded ${i.totalRows} rows (${heightField.cellCount()} cells) in ${SystemClock.elapsedRealtime() - loadStartMs} ms")
        }
        // a finished load shows its surface at once; live appends wait for the throttle
        scheduleTerrain(wasLoading || first || i.refit)
        renderer?.zLo = i.zLo
        renderer?.zHi = i.zHi
        if (i.resortOn && i.areaPoints == 0L && heightField.surface == null && i.resort != null) {
            // a resort nobody recorded: its surface is built from the official map, which takes a few
            // seconds for a big one - keep saying so until it is on screen (see onTerrainBuilt)
            txtLoading.text = getString(R.string.viewer_resort_loading, "⁨" + i.resort.resort.displayName + "⁩")
        } else {
            loadingBox.visibility = View.GONE
        }
        scaleBar.invalidate()
        if (i.empty) {
            txtEmpty.setText(if (i.hiddenByFilter) R.string.viewer_empty_filtered else R.string.viewer_empty)
            txtEmpty.visibility = View.VISIBLE
        } else {
            txtEmpty.visibility = View.GONE
            if (i.resortOn && i.areaPoints == 0L && i.refit) toast(R.string.viewer_resort_only)
        }
        updateStatus(false)
        updateLegend()
        if (!i.empty) {
            // (once a surface exists, its own extent is the box of the map - see onTerrainBuilt)
            if (heightField.surface == null || i.refit) {
                val m = EDIT_REACH_M.toDouble()
                camera.setBounds(i.minX - m, i.minY - m, i.maxX + m, i.maxY + m)
            }
            if (!i.refit) camera.setMaxDistance(fitDistance(i) * MAX_ZOOM_OUT)
        }
        if (i.refit && !i.empty) fit(true)
        // (new GPS rows alone change nothing about the suggestions: they are rebuilt when their rows,
        // the frame or the surface change - see EditController.rebuild)
        if (first || i.refit) {
            edit?.reload()
            edit?.rebuild()
        }
        if (pendingEdit && !i.empty) {
            // "edit the map" on the main screen: straight into the picker
            pendingEdit = false
            main.postDelayed({ if (!destroyed && edit?.editMode != true) edit?.setEditMode(true) }, 350L)
        } else if (pendingEdit && !loading) {
            // nothing to edit yet: say what is missing instead of just showing an empty map
            pendingEdit = false
            try {
                android.widget.Toast.makeText(this, R.string.viewer_edit_no_data, android.widget.Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
            }
        }
        glView?.requestRender()
    }

    /** The official map of the area that was just loaded: the name chip, the switch, the layer itself. */
    private fun applyResort(i: LoadInfo) {
        val sc = i.resort
        val changed = sc !== resortScene || i.resortOn != resortOn
        resortScene = sc
        resortOn = i.resortOn && sc != null
        renderer?.showResort = resortOn
        updateSafeArea()
        if (sc == null) {
            txtResort.visibility = View.GONE
        } else {
            val name = "\u200E" + sc.resort.displayName
            if (txtResort.text.toString() != name) txtResort.text = name
            txtResort.visibility = if (edit?.editMode == true) View.GONE else View.VISIBLE
        }
        txtCredit.visibility = if (resortOn) View.VISIBLE else View.GONE
        switchResort?.let {
            it.visibility = if (sc != null) View.VISIBLE else View.GONE
            if (it.isChecked != resortOn) it.isChecked = resortOn
        }
        if (changed) {
            if (!resortOn) {
                val r = renderer
                glView?.queueEvent { r?.setResort(null) }
                r?.setResortLabels(emptyList())
                resortLabelSig = 0L
            }
            scheduleTerrain(true)
        }
    }

    /** Where labels and the markers of people at the edge of the map may go: clear of the controls. */
    private fun updateSafeArea() {
        val r = renderer ?: return
        val d = resources.displayMetrics.density
        val overlay: View = findViewById(R.id.viewer_overlay)
        // the top row with its two pills; the dock with the scale bar above it, or the card of a skier / a run
        r.labelSafeTop = overlay.paddingTop + 104f * d
        val st = stats
        // (the dock with the row of the scale bar and the "add to the map" button above it)
        r.labelSafeBottom = overlay.paddingBottom + (if (st != null && (st.cardVisible || st.runMode)) 290f else 140f) * d
        glView?.requestRender()
    }

    private fun handleAvatars(real: List<AvatarInst>, realLegend: List<LegendEntry>) {
        if (destroyed) return
        var list = real
        var newLegend = realLegend
        // desk test ("ambient" hook, command "friends"): made-up friends standing around this phone,
        // to see the markers merge and come apart. Never stored anywhere.
        val me = real.firstOrNull { it.isSelf } ?: real.firstOrNull()
        if (debugFriends && me != null) {
            val names = arrayOf("נועה", "Itay", "דנה", "Omer")
            val dx = floatArrayOf(6f, -14f, 38f, 260f)
            val dy = floatArrayOf(4f, 10f, -30f, 180f)
            val more = ArrayList(real)
            val moreLegend = ArrayList(realLegend)
            for (k in names.indices) {
                val id = "demo-friend" + (k + 1)
                val stale = if (k == 2) System.currentTimeMillis() - 45L * 60_000L else 0L
                more.add(AvatarInst(id, me.x + dx[k], me.y + dy[k], me.z, 30f * k, app.skiin.avatar.AvatarConfig.forDevice(id, null), false, stale))
                moreLegend.add(LegendEntry(id, (k + 5) % 12, names[k], 0L, false))
            }
            list = more
            newLegend = moreLegend
        }
        avatars = list
        legend = newLegend
        renderer?.avatars = list
        updateLegend()
        updateStatus(true)
        glView?.requestRender()
    }

    // ------------------------------------------------------------------ controls

    private fun applyInsets() {
        val overlay: View = findViewById(R.id.viewer_overlay)
        val pad = resources.getDimensionPixelSize(R.dimen.hud_margin)
        overlay.setPadding(pad, pad, pad, pad)
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + pad, b.top + pad, b.right + pad, b.bottom + pad)
            insets
        }
    }

    private fun setupControls() {
        // (the same as the system "back": it leaves the edit mode first)
        findViewById<View>(R.id.viewer_btn_back).setOnClickListener {
            Ux.tick(it)
            onBackPressedDispatcher.onBackPressed()
        }
        hud.setOnClickListener {
            Ux.tick(it)
            camera.northUp()
            glView?.requestRender()
        }
        findViewById<View>(R.id.viewer_top_header).setOnClickListener {
            Ux.tick(it)
            setTopOpen(!topOpen)
        }
        pisteLegend.setOnClickListener {
            Ux.tick(it)
            setLegendOpen(!legendOpen)
            prefs.putBoolean(KEY_LEGEND_OPEN, legendOpen)
        }
        findViewById<View>(R.id.viewer_btn_stats).setOnClickListener {
            Ux.tick(it)
            openStats(null)
        }
        val switchAmbient: MaterialSwitch = findViewById(R.id.viewer_switch_ambient)
        switchAmbient.isChecked = prefs.getBoolean(KEY_SHOW_AMBIENT, true)
        switchAmbient.setOnCheckedChangeListener { _, checked ->
            prefs.putBoolean(KEY_SHOW_AMBIENT, checked)
            renderer?.ambientOn = checked
            glView?.requestRender()
        }
        val switchLabels: MaterialSwitch = findViewById(R.id.viewer_switch_labels)
        switchLabels.isChecked = prefs.getBoolean(KEY_SHOW_LABELS, true)
        switchLabels.setOnCheckedChangeListener { _, checked ->
            prefs.putBoolean(KEY_SHOW_LABELS, checked)
            renderer?.showLabels = checked
            glView?.requestRender()
        }

        updateColorButton()
        btnColor.setOnClickListener {
            colorMode = (colorMode + 1) % 3
            renderer?.colorMode = colorMode
            prefs.putInt(KEY_COLOR_MODE, colorMode)
            updateColorButton()
            glView?.requestRender()
        }
        findViewById<View>(R.id.viewer_btn_fit).setOnClickListener {
            Ux.tick(it)
            setTopOpen(false)
            onFitPressed()
        }
        findViewById<View>(R.id.viewer_btn_me).setOnClickListener {
            Ux.tick(it)
            val me = avatars.firstOrNull { a -> a.isSelf }
            if (me == null) toast(R.string.viewer_me_unknown) else flyToAvatar(me)
        }
        findViewById<View>(R.id.viewer_btn_more).setOnClickListener {
            Ux.tick(it)
            showSettings(panelSettings.visibility != View.VISIBLE)
        }
        btnEdit.setOnClickListener {
            Ux.tick(it)
            setTopOpen(false)
            edit?.let { e -> e.setEditMode(!e.editMode) }
        }
        findViewById<MaterialSwitch>(R.id.viewer_switch_edits2).setOnClickListener {
            prefs.putBoolean(KEY_SHOW_EDITS, edit?.showEdits != false)
        }

        // ---- display settings
        val sliderExag: Slider = findViewById(R.id.viewer_slider_exag)
        val sliderSize: Slider = findViewById(R.id.viewer_slider_size)
        val switchAll: MaterialSwitch = findViewById(R.id.viewer_switch_all)
        for (s in arrayOf(sliderExag, sliderSize)) {
            s.labelBehavior = LabelFormatter.LABEL_GONE
        }
        sliderExag.value = exaggeration.coerceIn(sliderExag.valueFrom, sliderExag.valueTo)
        sliderSize.value = pointSize.coerceIn(sliderSize.valueFrom, sliderSize.valueTo)
        updateSettingLabels()
        sliderExag.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            val old = exaggeration
            exaggeration = value.coerceIn(1f, 4f)
            renderer?.exaggeration = exaggeration
            if (old > 0f) camera.rescaleZ((exaggeration / old).toDouble())
            updateSettingLabels()
            glView?.requestRender()
        })
        sliderExag.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                prefs.putFloat(KEY_EXAGGERATION, exaggeration)
                // trees and boulders are baked for one exaggeration (they must not be stretched)
                edit?.rebuild()
            }
        })
        sliderSize.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            pointSize = value.coerceIn(1f, 10f)
            renderer?.pointSize = pointSize
            updateSettingLabels()
            glView?.requestRender()
        })
        sliderSize.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                prefs.putFloat(KEY_POINT_SIZE, pointSize)
            }
        })
        val switchPoints: MaterialSwitch = findViewById(R.id.viewer_switch_points)
        switchPoints.isChecked = showPoints
        switchPoints.setOnCheckedChangeListener { _, checked ->
            if (checked == showPoints) return@setOnCheckedChangeListener
            showPoints = checked
            prefs.putBoolean(KEY_SHOW_POINTS, showPoints)
            renderer?.showPoints = showPoints
            updatePointsUi()
            if (showPoints) {
                // the fixes are only kept in memory while the layer is on: stream them now
                loader?.emitPoints = true
                setLoadingUi()
                val wantFiltered = !showAll
                runLoad { loader?.load(wantFiltered, null, true) }
            } else {
                loader?.emitPoints = false
                val gen = loader?.generation?.get() ?: 0
                val r = renderer
                if (r != null) glView?.queueEvent { r.resetPoints(gen) }
                updateStatus(false)
            }
            glView?.requestRender()
        }
        updatePointsUi()
        switchResort = findViewById<MaterialSwitch>(R.id.viewer_switch_resort).also { sw ->
            sw.setOnCheckedChangeListener { _, checked ->
                if (checked == resortOn || resortScene == null) return@setOnCheckedChangeListener
                // an explicit choice is remembered (for every resort); the same frame is loaded again
                // because the layer also changes what counts as "the area" and the surface itself
                val mode = if (checked) PointLoader.RESORT_ON else PointLoader.RESORT_OFF
                prefs.putInt(KEY_RESORT_LAYER, mode)
                loader?.resortMode = mode
                setLoadingUi()
                val wantFiltered = !showAll
                runLoad { loader?.load(wantFiltered, null, true) }
            }
        }
        switchAll.isChecked = showAll
        switchAll.setOnCheckedChangeListener { _, checked ->
            if (checked == showAll) return@setOnCheckedChangeListener
            showAll = checked
            prefs.putBoolean(KEY_SHOW_ALL, showAll)
            setLoadingUi()
            val wantFiltered = !showAll
            runLoad { loader?.load(wantFiltered, null, true) }
        }
    }

    private fun updateColorButton() {
        val name = getString(
            when (colorMode) {
                1 -> R.string.viewer_color_device
                2 -> R.string.viewer_color_speed
                else -> R.string.viewer_color_altitude
            }
        )
        btnColor.text = getString(R.string.viewer_btn_color, name)
    }

    /** The colour-mode button and the point-size slider only make sense while the raw points are shown. */
    private fun updatePointsUi() {
        findViewById<View>(R.id.viewer_points_options).visibility = if (showPoints) View.VISIBLE else View.GONE
    }

    private fun showSettings(show: Boolean) {
        Ux.showSheet(panelSettings, show)
        findViewById<View>(R.id.viewer_btn_more).isSelected = show
        if (show) setTopOpen(false)
    }

    /** The pill at the top: closed = how many skiers, open = the list of them (tap a name to fly there). */
    private fun setTopOpen(open: Boolean) {
        if (open == topOpen) return
        topOpen = open
        if (open) {
            showSettings(false)
            topBody.alpha = 0f
            topBody.visibility = View.VISIBLE
            topBody.animate().alpha(1f).setDuration(160L).start()
        } else {
            topBody.animate().cancel()
            topBody.visibility = View.GONE
        }
        findViewById<View>(R.id.viewer_top_chevron).animate().rotation(if (open) 180f else 0f).setDuration(160L).start()
    }

    /** The colour key: open = dots with their names, folded = just the dots. */
    private fun setLegendOpen(open: Boolean) {
        legendOpen = open
        for (v in legendLabels) v.visibility = if (open) View.VISIBLE else View.GONE
    }

    /** A single tap on a character (or on its name chip) flies to it. */
    private fun tapSkier(x: Float, y: Float): Boolean {
        if (destroyed || edit?.editMode == true || stats?.runMode == true) return false
        val r = renderer ?: return false
        val rects = r.hitRects
        val ids = r.hitIds
        val slop = 4f * resources.displayMetrics.density
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in ids.indices) {
            val q = i * 4
            if (q + 3 >= rects.size) break
            if (rects[q + 2] <= rects[q]) continue
            if (x < rects[q] - slop || x > rects[q + 2] + slop || y < rects[q + 1] - slop || y > rects[q + 3] + slop) continue
            val d = hypot(x - (rects[q] + rects[q + 2]) / 2f, y - (rects[q + 1] + rects[q + 3]) / 2f)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        if (best < 0) {
            // a tap on the open map puts the card of a skier away
            stats?.hideSkier()
            return false
        }
        val id = ids[best]
        val a = avatars.firstOrNull { it.deviceId == id } ?: return false
        Ux.confirm(glView)
        if (r.hitKinds.getOrElse(best) { PeopleGl.KIND_PERSON } == PeopleGl.KIND_CLUSTER) {
            // several people under one bubble: go closer, until they come apart
            val z = ((a.z - r.z0) * exaggeration).toDouble()
            camera.flyTo(a.x.toDouble(), a.y.toDouble(), z, (camera.goalDistance() * 0.4).coerceAtLeast(AVATAR_VIEW_M), Double.NaN, Double.NaN)
            glView?.requestRender()
            return true
        }
        // (its card covers the lower third of the map: the skier goes to the upper part of the picture)
        flyToAvatar(a, 0.2)
        stats?.showSkier(id)
        return true
    }

    /** Colour key of the surface: piste types by difficulty, lifts and slow areas. */
    private fun buildPisteLegend() {
        val box = pisteLegend
        box.removeAllViews()
        legendLabels.clear()
        val d = resources.displayMetrics.density
        val rows = arrayOf(
            MapPalette.argb(MapPalette.BLUE) to R.string.viewer_piste_easy,
            MapPalette.argb(MapPalette.RED) to R.string.viewer_piste_medium,
            MapPalette.argb(MapPalette.BLACK) to R.string.viewer_piste_hard,
            MapPalette.argb(MapPalette.LIFT) to R.string.viewer_piste_lift,
            MapPalette.argb(MapPalette.SLOW) to R.string.viewer_piste_flat,
        )
        for ((color, label) in rows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val dot = View(this)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(max(1, (1.2f * d).toInt()), 0xCCFFFFFF.toInt())
            }
            row.addView(dot, LinearLayout.LayoutParams((12 * d).toInt(), (12 * d).toInt()))
            val tv = TextView(this)
            tv.setText(label)
            tv.textSize = 12.5f
            tv.setTextColor(ContextCompat.getColor(this, R.color.skiin_text))
            tv.maxLines = 1
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = (8 * d).toInt()
            row.addView(tv, lp)
            legendLabels.add(tv)
            row.setPadding((18 * d).toInt(), (4 * d).toInt(), (18 * d).toInt(), (4 * d).toInt())
            box.addView(row)
        }
        // the first time it is shown with the names for a few seconds, then it folds away by itself
        val known = prefs.getBoolean(KEY_LEGEND_SEEN, false)
        setLegendOpen(if (known) prefs.getBoolean(KEY_LEGEND_OPEN, false) else true)
        if (!known) {
            prefs.putBoolean(KEY_LEGEND_SEEN, true)
            main.postDelayed({ if (!destroyed && legendOpen) setLegendOpen(false) }, 7000L)
        }
    }

    // ------------------------------------------------------------------ terrain surface

    /**
     * Asks for a rebuild of the surface. Builds are serialised on the terrain thread and throttled:
     * [immediate] (a finished load) builds as soon as the thread is free; everything else (pages of a
     * running load, fixes appended every few seconds) waits until [terrainMinGapMs] have passed since
     * the previous build started. Nothing is built when the grid did not change.
     */
    private fun scheduleTerrain(immediate: Boolean) {
        if (destroyed) return
        if (terrainBuilding) {
            terrainQueued = true
            if (immediate) terrainUrgent = true
            return
        }
        val now = SystemClock.elapsedRealtime()
        var due = if (immediate) now else max(now, terrainLastStart + terrainMinGapMs)
        // while loading: a first interim surface early on, then one per throttle interval
        if (!immediate && loading) due = max(due, loadStartMs + FIRST_PARTIAL_MS)
        if (due >= terrainDueAt) return
        terrainDueAt = due
        main.removeCallbacks(terrainRunnable)
        main.postDelayed(terrainRunnable, due - now)
    }

    private val terrainRunnable = Runnable {
        terrainDueAt = Long.MAX_VALUE
        startTerrainBuild()
    }

    private fun startTerrainBuild() {
        if (destroyed || terrainBuilding) return
        val hf = heightField
        val overlay = wantedOverlay
        val scene = if (resortOn) resortScene else null
        val sig = scene?.signature ?: 0L
        if (hf.version == terrainBuiltVersion && hf.epoch == terrainBuiltEpoch && overlay.signature == builtOverlay.signature &&
            sig == builtResortSig
        ) {
            return
        }
        terrainBuilding = true
        terrainLastStart = SystemClock.elapsedRealtime()
        if (hf.version != terrainFailVersion) terrainFails = 0
        // after a failed build (out of memory on a huge area): the same again with a coarser mesh
        val minCell = if (terrainFails > 0) hf.cell * (1 shl terrainFails.coerceAtMost(4)) else 0f
        val ok = submit(terrainExec) {
            var snap: GridSnapshot? = null
            var mesh: TerrainMesh? = null
            var failed = false
            var geo: ResortScene.Geometry? = null
            try {
                snap = hf.snapshot()
                mesh = if (scene != null) {
                    TerrainBuilder.build(snap, overlay, minCell, scene.seeds, sig)
                } else {
                    TerrainBuilder.build(snap, overlay, minCell)
                }
                // the official lines are draped over exactly this surface
                if (scene != null && mesh != null) {
                    geo = try {
                        scene.geometry(mesh.surface, mesh.officialBias, mesh)
                    } catch (t: Throwable) {
                        Log.w(GlUtil.TAG, "resort layer failed: $t")
                        null
                    }
                }
            } catch (t: Throwable) {
                failed = true
                Log.e(GlUtil.TAG, "terrain build failed", t)
            }
            val s = snap
            main.post { onTerrainBuilt(s, mesh, overlay, failed, geo, sig) }
            // (after the surface is on its way to the screen) the crowd follows the map: the recorded pistes are traced out of the new piste field (only
            // when that changed), the official lines are taken as they lie on the new surface
            if (mesh != null) {
                try {
                    var key = mesh.texHash * 31L + mesh.liftLines.size
                    for (l in mesh.liftLines) if (l.size >= 3) key = key * 31L + Math.round(l[0] + l[1] * 3f + l[2] * 0.5f)
                    var src = ambTraceSrc
                    if (src == null || key != ambTraceKey) {
                        val t0 = SystemClock.elapsedRealtime()
                        src = AmbientTrace.fromTerrain(mesh)
                        ambTraceSrc = src
                        ambTraceKey = key
                        Log.i(GlUtil.TAG, "ambient trace: ${src.pistes.size} recorded pistes, ${src.lifts.size} lifts in ${SystemClock.elapsedRealtime() - t0} ms")
                    }
                    ambientHub?.setTerrain(src)
                    ambientHub?.setResort(
                        if (scene != null) AmbientTrace.fromResort(scene, mesh.surface, mesh.officialBias, mesh) else AmbSource.EMPTY
                    )
                } catch (t: Throwable) {
                    Log.w(GlUtil.TAG, "ambient lines failed: $t")
                }
            }
        }
        if (!ok) terrainBuilding = false
    }

    private fun onTerrainBuilt(
        snap: GridSnapshot?, mesh: TerrainMesh?, overlay: HeightOverlay, failed: Boolean,
        geo: ResortScene.Geometry? = null, resortSig: Long = 0L,
    ) {
        terrainBuilding = false
        if (destroyed) return
        // (whatever came out of it: the "building the resort" notice must not outlive the build)
        if (!loading) loadingBox.visibility = View.GONE
        val hf = heightField
        if (failed) {
            // keep showing the previous surface; try again a few times, coarser each time
            terrainFailVersion = hf.version
            terrainFails++
            if (terrainFails <= MAX_TERRAIN_RETRIES) {
                Log.w(GlUtil.TAG, "terrain build failed, retry $terrainFails of $MAX_TERRAIN_RETRIES")
                terrainQueued = false
                terrainUrgent = false
                terrainDueAt = Long.MAX_VALUE
                main.removeCallbacks(terrainRunnable)
                main.postDelayed(terrainRunnable, TERRAIN_RETRY_MS)
            } else {
                // give up until the data changes: remember this state as built so nothing loops
                if (snap != null) {
                    terrainBuiltVersion = snap.version
                    terrainBuiltEpoch = snap.epoch
                }
                builtOverlay = overlay
                builtResortSig = resortSig
            }
            return
        }
        if (snap != null && snap.epoch == hf.epoch) {
            terrainBuiltVersion = snap.version
            terrainBuiltEpoch = snap.epoch
            builtOverlay = overlay
            builtResortSig = resortSig
            val r = renderer
            val gl = glView
            if (mesh != null) {
                hf.surface = mesh.surface
                // what the editor's magnets hold on to: the lift lines found in the data and the runs
                liftTraces = snap.lifts
                pisteMesh = mesh
                // the camera stays over the map: the drawn surface (it reaches beyond the recorded
                // data, also to where suggestions were placed) plus the strip in which one may still edit
                val sf = mesh.surface
                val m = EDIT_REACH_M.toDouble()
                camera.setBounds(sf.x0 - m, sf.y0 - m, sf.x0 + sf.nx * sf.cell + m, sf.y0 + sf.ny * sf.cell + m)
            }
            if (r != null && gl != null) {
                // the preview must change in the very frame that shows the new mesh, or the bump would
                // be there twice (or not at all) for a frame
                val p = edit?.preview(overlay)
                gl.queueEvent {
                    r.setTerrain(mesh)
                    r.setTerrainPreview(p)
                    r.setResort(geo)
                }
                if (geo != null && resortSig != resortLabelSig) {
                    // (the labels hang on the resort, not on the surface: painted once per resort)
                    resortLabelSig = resortSig
                    r.setResortLabels(geo.labels)
                }
                gl.requestRender()
            }
            if (mesh != null) {
                terrainMinGapMs = max(TERRAIN_MIN_GAP_MS, mesh.buildMs * 12L)
                val sinceLoad = SystemClock.elapsedRealtime() - loadStartMs
                Log.i(
                    GlUtil.TAG,
                    "terrain: ${mesh.buildMs} ms, ${mesh.cells} cells -> ${mesh.vertCount} verts, ${mesh.triCount} tris, " +
                        "${mesh.tiles.size} tiles, mesh cell ${mesh.surface.cell.toInt()} m (${mesh.surface.nx}x${mesh.surface.ny}), " +
                        "texture ${mesh.texW}x${mesh.texH} @${mesh.texCell.toInt()} m, ${mesh.liftCount} lifts, " +
                        "${overlay.sources.size} height edits, ${overlay.seeds.size / 2} seeds" +
                        (if (resortSig != 0L) ", official layer: ${(geo?.floats ?: 0) / (RibbonBuilder.STRIDE * 6)} segments, ${geo?.labels?.size ?: 0} labels, bias ${mesh.officialBias}" else "") +
                        (if (firstSurfacePending) ", FIRST surface $sinceLoad ms after load start" else "") +
                        (if (loading) " (still loading)" else ""),
                )
                firstSurfacePending = false
                if (!loading) loadingBox.visibility = View.GONE
                // everything the users suggested sits on the surface: follow its new shape
                edit?.rebuild()
                // a run that was waiting for the map
                stats?.onMapReady()
            }
        }
        if (terrainQueued || hf.version != terrainBuiltVersion || hf.epoch != terrainBuiltEpoch ||
            wantedOverlay.signature != builtOverlay.signature || (if (resortOn) resortScene?.signature ?: 0L else 0L) != builtResortSig
        ) {
            val urgent = terrainUrgent
            terrainQueued = false
            terrainUrgent = false
            scheduleTerrain(urgent)
        }
    }

    // ------------------------------------------------------------------ debug camera (debuggable builds only)

    /**
     * Desk testing over adb, e.g.
     * `adb shell am broadcast -p app.skiin -a app.skiin.debug.VIEWER_CAM --ef dist 900 --ef tilt 70 --ef az 30 --es at demo`
     * ("at" = a device id, "me" or "fit"; omitted = keep the current target).
     */
    private fun registerDebugCamera() {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        val rc = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null || destroyed) return
                try {
                    when (intent.action) {
                        ACTION_DEBUG_STRESS -> debugStress(intent)
                        ACTION_DEBUG_EDITS -> debugEdits(intent)
                        else -> debugCamera(intent)
                    }
                } catch (t: Throwable) {
                    Log.w(GlUtil.TAG, "debug camera failed: $t")
                }
            }
        }
        try {
            val filter = IntentFilter(ACTION_DEBUG_CAM)
            filter.addAction(ACTION_DEBUG_STRESS)
            filter.addAction(ACTION_DEBUG_EDITS)
            ContextCompat.registerReceiver(this, rc, filter, ContextCompat.RECEIVER_EXPORTED)
            debugReceiver = rc
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "debug camera not available: $t")
        }
    }

    /**
     * Benchmark without touching the database:
     * `adb shell am broadcast -p app.skiin -a app.skiin.debug.VIEWER_STRESS --ei n 1000000 --ef size 10000`
     * builds the surface of a synthetic resort from n fixes, logs the timings and shows it;
     * `--ei n 0` goes back to the real data.
     */
    private fun debugStress(intent: Intent) {
        val n = intent.getIntExtra("n", 1_000_000)
        val size = intent.getFloatExtra("size", 10_000f)
        if (n <= 0) {
            terrainBuiltVersion = -1L
            scheduleTerrain(true)
            fit(false)
            return
        }
        submit(terrainExec) {
            val t0 = SystemClock.elapsedRealtime()
            val hf = TerrainStress.fill(n, size)
            val t1 = SystemClock.elapsedRealtime()
            val mesh = TerrainBuilder.build(hf.snapshot())
            val t2 = SystemClock.elapsedRealtime()
            val again = TerrainBuilder.build(hf.snapshot())
            val t3 = SystemClock.elapsedRealtime()
            val rt = Runtime.getRuntime()
            Log.i(
                GlUtil.TAG,
                "stress: $n fixes over ${size.toInt()} m -> ${hf.cellCount()} cells in ${t1 - t0} ms (generator included), " +
                    "build ${t2 - t1} ms, rebuild ${t3 - t2} ms, ${mesh?.vertCount} verts, ${mesh?.triCount} tris, " +
                    "${mesh?.tiles?.size} tiles, mesh cell ${mesh?.surface?.cell?.toInt()} m, texture ${mesh?.texW}x${mesh?.texH} " +
                    "@${mesh?.texCell?.toInt()} m, ${mesh?.liftCount} lifts, java heap ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} MB",
            )
            if (again == null) return@submit
            main.post {
                if (destroyed) return@post
                val r = renderer ?: return@post
                heightField.surface = again.surface
                glView?.queueEvent { r.setTerrain(again) }
                val z = (again.surface.sampleAny(0f, 0f) - r.z0) * exaggeration
                camera.jump(0.0, 0.0, z.toDouble(), (size * 1.6f).toDouble(), 0.0, 55.0)
                glView?.requestRender()
            }
        }
    }

    /**
     * Desk testing of the map edits:
     * `adb shell am broadcast -p app.skiin -a app.skiin.debug.VIEWER_EDITS --es cmd friends`
     * adds recommendations of two made-up other devices around the camera target (through the import
     * path); `--es cmd summary` logs what is on the map.
     */
    private fun debugEdits(intent: Intent) {
        val e = edit ?: return
        when (intent.getStringExtra("cmd")) {
            "friends" -> {
                val tgt = DoubleArray(3)
                camera.goalTarget(tgt)
                e.debugFriends(tgt[0].toFloat(), tgt[1].toFloat())
            }
            "unfriend" -> e.debugUnfriend()
            // many recommendations of a made-up device around the middle of the screen (performance check)
            "stress" -> {
                val tgt = DoubleArray(3)
                camera.goalTarget(tgt)
                e.debugStress(tgt[0].toFloat(), tgt[1].toFloat(), intent.getIntExtra("n", 3000), intent.getIntExtra("kinds", 15))
            }
            "unstress" -> e.debugUnstress()
            // shows the guide again (it is otherwise seen once per installation, or after a tap on "?")
            "coach" -> e.debugCoach(intent.getIntExtra("step", 0))
            // example buildings of the made-up device "demo" (never exported or synced) / away with them
            "buildings" -> e.debugBuildings()
            "unbuild" -> e.debugUnbuild()
            // withdraws what THIS device recommended in the last N minutes (cleaning up after a desk test)
            "droprecent" -> Log.i(GlUtil.TAG, "edits: withdrew " + e.debugDropRecent(intent.getIntExtra("minutes", 0)) + " recent rows of this device")
            else -> Log.i(GlUtil.TAG, "edits: " + e.debugSummary())
        }
    }

    private fun debugCamera(intent: Intent) {
        val r = renderer ?: return
        // statistics on the map: --es live <device> (readout as if that device were mine and moving),
        // --es card <device> (its card), --es run <device> --ei n 3 (its 3rd run of its last day), --es run off
        if (intent.hasExtra("live") || intent.hasExtra("card") || intent.hasExtra("run")) {
            debugStats(intent)
            return
        }
        intent.getStringExtra("ambient")?.let {
            Log.i(GlUtil.TAG, "ambient: " + debugAmbient(it))
            return
        }
        val at = intent.getStringExtra("at")
        if (at == "fit") {
            fit(false)
            return
        }
        val tgt = DoubleArray(3)
        camera.goalTarget(tgt)
        if (at != null) {
            val a = avatars.firstOrNull { if (at == "me") it.isSelf else it.deviceId == at }
            if (a != null) {
                val g = heightField.ground(a.x, a.y, 0)
                tgt[0] = a.x.toDouble()
                tgt[1] = a.y.toDouble()
                tgt[2] = (((if (g.isNaN()) a.z else g) - r.z0) * exaggeration).toDouble()
            }
        }
        val dx = intent.getFloatExtra("dx", 0f)
        val dy = intent.getFloatExtra("dy", 0f)
        if (dx != 0f || dy != 0f) {
            tgt[0] += dx
            tgt[1] += dy
            val g = heightField.nearest(tgt[0].toFloat(), tgt[1].toFloat())
            if (!g.isNaN()) tgt[2] = ((g - r.z0) * exaggeration).toDouble()
        }
        val dist = intent.getFloatExtra("dist", camera.goalDistance().toFloat()).toDouble()
        val tilt = intent.getFloatExtra("tilt", 52f).toDouble()
        val az = intent.getFloatExtra("az", 0f).toDouble()
        camera.jump(tgt[0], tgt[1], tgt[2], dist, az, tilt)
        Log.i(GlUtil.TAG, "debug camera: at=$at dist=$dist tilt=$tilt az=$az")
        hud.postInvalidateOnAnimation()
        glView?.requestRender()
    }

    /** Test hook, see [ViewerDebug.Access.ambient]. */
    private fun debugAmbient(cmd: String): String {
        val r = renderer ?: return ""
        when (cmd) {
            "freeze" -> r.ambientFrozen = true
            "run" -> r.ambientFrozen = false
            "lines" -> r.ambientShowLines = !r.ambientShowLines
            // (for measurements; the switch in the display sheet is the persistent one)
            "off" -> r.ambientOn = false
            "on" -> r.ambientOn = true
            // made-up friends around this phone (see handleAvatars); they appear with the next refresh
            "friends" -> main.post {
                debugFriends = !debugFriends
                runLoad { loader?.tick() }
            }
        }
        if (cmd == "bench") {
            val w0 = ambientHub?.world ?: return "no world"
            val st = AmbState()
            var best = Long.MAX_VALUE
            var sum = 0f
            for (round in 0 until 30) {
                val t0 = System.nanoTime()
                for (i in 0 until w0.skierCount) {
                    w0.skier(i, 1000.0 + round * 0.37, st)
                    sum += st.x
                }
                best = min(best, System.nanoTime() - t0)
            }
            val surf = heightField.surface
            var bestS = Long.MAX_VALUE
            if (surf != null) {
                for (round in 0 until 30) {
                    val t0 = System.nanoTime()
                    for (i in 0 until w0.skierCount) sum += surf.sample(i * 3f, i * 2f).let { if (it.isNaN()) 0f else it }
                    bestS = min(bestS, System.nanoTime() - t0)
                }
            }
            glView?.queueEvent { Log.i(GlUtil.TAG, "ambient bench: " + r.benchCrowd()) }
            glView?.requestRender()
            return "bench: ${best / max(1, w0.skierCount)} ns per skier, ${bestS / max(1, w0.skierCount)} ns per ground sample ($sum)"
        }
        // "goto 12" / "goto 12 40": the camera jumps to ambient skier number 12 (40 m away), "lift 0": to the middle of lift 0
        val parts = cmd.split(' ', '_')
        val world = ambientHub?.world
        if (world != null && parts.size >= 2 && (parts[0] == "goto" || parts[0] == "lift")) {
            val st = AmbState()
            val n = parts[1].toIntOrNull() ?: 0
            var ok = false
            if (parts[0] == "goto" && world.skierCount > 0) {
                var i = n.coerceIn(0, world.skierCount - 1)
                // (a negative number: the first skier who is in leg type -n right now, e.g. -3 = riding a lift)
                if (n < 0) {
                    for (k in 0 until world.skierCount) {
                        world.skier(k, r.ambientClock, st)
                        if (st.legType == -n && !st.hidden && st.alpha > 0.9f) { i = k; break }
                    }
                }
                world.skier(i, r.ambientClock, st)
                ok = true
            } else if (parts[0] == "lift" && world.liftCount > 0) {
                val p = world.paths[world.lifts[n.coerceIn(0, world.liftCount - 1)]]
                p.at(p.length * 0.5f, 0f, st)
                ok = true
            }
            if (ok) {
                val g = heightField.nearest(st.x, st.y)
                val z = if (g.isNaN()) 0.0 else ((g - r.z0) * exaggeration).toDouble()
                camera.jump(st.x.toDouble(), st.y.toDouble(), z, (parts.getOrNull(2)?.toDoubleOrNull() ?: 40.0), (parts.getOrNull(3)?.toDoubleOrNull() ?: 20.0), (parts.getOrNull(4)?.toDoubleOrNull() ?: 62.0))
                glView?.requestRender()
                return "at ${st.x.toInt()},${st.y.toInt()} leg=${st.legType} alpha=${st.alpha} hidden=${st.hidden} aerial=${st.aerial}"
            }
        }
        glView?.requestRender()
        val w = ambientHub?.world
        val i = r.ambientInfo
        return "skiers=${w?.skierCount ?: 0} lifts=${w?.liftCount ?: 0} lines=${(w?.paths?.size ?: 0) - (w?.liftCount ?: 0)} " +
            "pisteKm=${"%.1f".format(Locale.US, (w?.pisteLengthM ?: 0f) / 1000f)} frozen=${r.ambientFrozen} on=${r.ambientOn} " +
            "drawn=${i[0].toInt()} specks=${i[1].toInt()} carriers=${i[2].toInt()} biggest=${i[3].toInt()},${i[4].toInt()},${i[5].toInt()}px " +
            "cpu=${"%.2f".format(Locale.US, i[6])}ms/frame"
    }

    private fun debugStats(intent: Intent) {
        val st = stats ?: return
        intent.getStringExtra("live")?.let {
            st.debugLiveId = if (it == "off") null else it
            st.tick()
        }
        intent.getStringExtra("card")?.let { if (it == "off") st.hideSkier() else st.showSkier(it) }
        val run = intent.getStringExtra("run") ?: return
        if (run == "off") {
            st.closeRun()
            return
        }
        val n = intent.getIntExtra("n", 1)
        val ctx = applicationContext
        StatsRepo.exec.execute {
            val p = AppDatabase.get(ctx).points().lastPointForDevice(run) ?: return@execute
            val dayStart = StatsRepo.dayStartOf(p.timeMs)
            val runs = StatsRepo.day(ctx, run, dayStart).runs
            val s = runs.getOrNull(n - 1) ?: return@execute
            main.post { if (!destroyed) st.showRun(run, dayStart, s.startMs, s.endMs, n) }
        }
    }

    private fun updateSettingLabels() {
        txtExag.text = getString(R.string.viewer_exaggeration, String.format(Locale.US, "%.1f", exaggeration))
        txtSize.text = getString(R.string.viewer_point_size, String.format(Locale.US, "%.0f", pointSize))
    }

    private fun setLoadingUi() {
        loading = true
        loadStartMs = SystemClock.elapsedRealtime()
        firstSurfacePending = true
        loadingBox.visibility = View.VISIBLE
        txtEmpty.visibility = View.GONE
        txtLoading.setText(R.string.viewer_loading)
    }

    private fun updateStatus(checkMemory: Boolean) {
        val i = info ?: return
        if (loading) return
        // (set only when changed: a text that is set again asks for a new layout of the whole overlay)
        val points = getString(R.string.viewer_points_count, fmt(i.shown.toLong()))
        if (txtPoints.text.toString() != points) txtPoints.text = points
        val sb = StringBuilder()
        if (showPoints && i.stride > 1) {
            sb.append(getString(R.string.viewer_status_stride, fmt(i.totalRows), i.stride)).append('\n')
        }
        sb.append(getString(if (i.filtered) R.string.viewer_status_filtered else R.string.viewer_status_all))
        if (i.areas.size > 1) {
            sb.append('\n').append(getString(R.string.viewer_status_areas, i.areaIndex + 1, i.areas.size))
        }
        val held = renderer?.pointCount ?: 0
        if (showPoints && checkMemory && held > 0 && held * i.stride.toLong() + 100_000 < i.shown) {
            sb.append('\n').append(getString(R.string.viewer_status_memory))
        }
        if (txtStatus.text.toString() != sb.toString()) txtStatus.text = sb
    }

    /** The list of skiers in the top pill, its title, the stack of colour dots and the name chips on the map. */
    private fun updateLegend() {
        // This runs every few seconds (the point counts change all the time). The views are rebuilt
        // only when the list itself changed; otherwise just the numbers are updated in place, so the
        // screen is not laid out again in the middle of a gesture.
        val key = StringBuilder()
        for (e in legend) {
            key.append(e.deviceId).append('|').append(e.name).append('|').append(e.colorIndex).append('|').append(e.isSelf).append('|')
                .append(avatars.firstOrNull { it.deviceId == e.deviceId }?.config?.jacket ?: 0).append(';')
        }
        if (key.toString() == legendSignature && legendCounts.size == minOf(legend.size, 8)) {
            for (i in legendCounts.indices) {
                val text = fmt(legend[i].count)
                if (legendCounts[i].text.toString() != text) legendCounts[i].text = text
            }
            return
        }
        legendSignature = key.toString()
        legendCounts.clear()
        legendBox.removeAllViews()
        topDots.removeAllViews()
        val d = resources.displayMetrics.density
        val textColor = ContextCompat.getColor(this, R.color.skiin_text)
        val dimColor = ContextCompat.getColor(this, R.color.skiin_text_dim)
        val specs = ArrayList<PeopleGl.Spec>()
        val sig = StringBuilder()
        var shown = 0
        for (e in legend) {
            // one colour per person everywhere: the jacket of his character (the marker on the map,
            // the dots in the pill and in this list); the device colour only until a character is known
            val color = avatars.firstOrNull { it.deviceId == e.deviceId }?.config?.jacket
                ?: ViewerShaders.DEVICE_COLORS[e.colorIndex.coerceIn(0, ViewerShaders.DEVICE_COLORS.size - 1)]
            if (specs.size < PeopleGl.MAX) {
                specs.add(PeopleGl.Spec(e.deviceId, e.name, color, e.isSelf))
                sig.append(e.deviceId).append('|').append(e.name).append('|').append(color).append('|').append(e.isSelf).append(';')
            }
            if (shown < 4) {
                val dot = View(this)
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke((1.5f * d).toInt(), 0xFF0C1424.toInt())
                }
                val lp = LinearLayout.LayoutParams((13 * d).toInt(), (13 * d).toInt())
                if (shown > 0) lp.marginStart = (-4 * d).toInt()
                topDots.addView(dot, lp)
            }
            if (shown++ >= 8) continue
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumHeight = (48 * d).toInt()
            row.setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            row.setBackgroundResource(R.drawable.viewer_row_bg)
            val dot = View(this)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            row.addView(dot, LinearLayout.LayoutParams((10 * d).toInt(), (10 * d).toInt()))
            val name = TextView(this)
            name.text = if (e.isSelf) getString(R.string.viewer_legend_me, e.name) else e.name
            name.textSize = 15f
            name.setTextColor(textColor)
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            name.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            val nlp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            nlp.marginStart = (10 * d).toInt()
            row.addView(name, nlp)
            val count = TextView(this)
            count.text = fmt(e.count)
            count.textSize = 12f
            count.setTextColor(dimColor)
            count.maxLines = 1
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.marginStart = (14 * d).toInt()
            // (wide enough for any count: a changing number must not change the width of the list)
            count.minWidth = (52 * d).toInt()
            count.gravity = Gravity.END
            row.addView(count, clp)
            legendCounts.add(count)
            val id = e.deviceId
            row.setOnClickListener {
                val a = avatars.firstOrNull { it.deviceId == id }
                if (a != null) {
                    Ux.tick(row)
                    setTopOpen(false)
                    flyToAvatar(a)
                }
            }
            legendBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        topDots.visibility = if (legend.isEmpty()) View.GONE else View.VISIBLE
        txtCount.text = when {
            // a resort opened from the browser that nobody recorded yet: the skiers in the list are elsewhere
            info?.resortOn == true && info?.areaPoints == 0L -> getString(R.string.viewer_resort_nobody)
            legend.isEmpty() -> getString(R.string.title_viewer)
            else -> resources.getQuantityString(R.plurals.viewer_people_count, legend.size, legend.size)
        }
        val signature = sig.toString()
        if (signature != labelSignature) {
            labelSignature = signature
            val r = renderer
            // (painting the chips takes a few milliseconds: off the UI thread)
            if (r != null) runEdit { r.setPeople(specs) }
        }
    }

    private fun fmt(n: Long): String = String.format(Locale.US, "%,d", n)

    private fun toast(resId: Int) {
        try {
            Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------ camera actions

    /** Viewing distance from which the whole current area fits the screen. */
    private fun fitDistance(i: LoadInfo): Double {
        val gl = glView
        val radius = max(60.0, 0.5 * hypot((i.maxX - i.minX).toDouble(), (i.maxY - i.minY).toDouble()))
        val aspect = if (gl != null && gl.width > 0 && gl.height > 0) gl.width.toDouble() / gl.height else 0.5
        val th = tan(Math.toRadians(ViewerCamera.FOV_DEG / 2.0))
        return radius / th * 1.05 / min(1.0, aspect)
    }

    /** Frames the whole current area. [intro] starts from higher up for a short swoop-in. */
    private fun fit(intro: Boolean) {
        val i = info ?: return
        if (i.empty) return
        val r = renderer ?: return
        val gl = glView ?: return
        val cx = (i.minX + i.maxX) / 2.0
        val cy = (i.minY + i.maxY) / 2.0
        val dist = fitDistance(i)
        val z = ((i.zLo + i.zHi) / 2.0 - r.z0) * exaggeration
        // zooming out ends a little beyond the whole area: the resort never becomes a speck
        camera.setMaxDistance(dist * MAX_ZOOM_OUT)
        if (intro) {
            camera.jump(cx, cy, z, dist, 0.0, 52.0)
            camera.offsetCurrent(2.0, 12.0)
            camera.flyTo(cx, cy, z, dist, 0.0, 52.0)
        } else {
            camera.flyTo(cx, cy, z, dist, 0.0, 52.0)
        }
        gl.requestRender()
    }

    /** "Fit" shows the whole area; pressing it again within a few seconds jumps to the next area with data. */
    private fun onFitPressed() {
        val i = info ?: return
        val now = SystemClock.elapsedRealtime()
        if (!loading && i.areas.size > 1 && now - lastFitMs < 4000L) {
            val next = (i.areaIndex + 1) % i.areas.size
            lastFitMs = 0L
            try {
                Toast.makeText(this, getString(R.string.viewer_area_switched, next + 1, i.areas.size), Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
            val origin = i.areas[next]
            val wantFiltered = !showAll
            setLoadingUi()
            runLoad { loader?.load(wantFiltered, origin, false) }
        } else {
            lastFitMs = now
            fit(false)
        }
    }

    /** [raise] > 0 looks at a point that many viewing distances in front of the skier, so he ends up above the centre. */
    private fun flyToAvatar(a: AvatarInst, raise: Double = 0.0) {
        val r = renderer ?: return
        // feet on the drawn snow (the fix's own altitude only where there is no surface)
        val g = heightField.ground(a.x, a.y, 0)
        val z = (((if (g.isNaN()) a.z else g) - r.z0) * exaggeration).toDouble()
        // true scale: a person is 1.75 m, so "at the skier" means a few dozen metres away, where the
        // figure is about a tenth of the screen high (and never further out than the view already is)
        // First a view with context: far enough to see the piste, the lift and the houses around the
        // skier, and from the side (the steep "everything" view would show a helmet from above on bare
        // snow). The character keeps its minimum size on screen there. A second tap on the same skier,
        // or a view that is already this close, goes right up to the figure.
        val tgt = DoubleArray(3)
        camera.goalTarget(tgt)
        val now = camera.goalDistance()
        val onHim = Math.hypot(tgt[0] - a.x, tgt[1] - a.y) < now * 0.5 + 6.0
        val dist = if (now > AVATAR_CONTEXT_M * 1.25 || !onHim) Math.min(now, AVATAR_CONTEXT_M).coerceAtLeast(ViewerCamera.MIN_DIST)
        else now.coerceIn(ViewerCamera.MIN_DIST, AVATAR_VIEW_M)
        val tilt = if (camera.goalTilt() < AVATAR_TILT_DEG) AVATAR_TILT_DEG else Double.NaN
        val h = Math.toRadians(camera.currentHeading().toDouble())
        camera.flyTo(a.x - Math.sin(h) * dist * raise, a.y - Math.cos(h) * dist * raise, z, dist, Double.NaN, tilt)
        glView?.requestRender()
    }

    // ------------------------------------------------------------------ picking

    /** Ground point under a screen pixel: x, y (frame metres) and true altitude. Null above the horizon. */
    private fun pickGround(px: Float, py: Float): FloatArray? {
        val r = renderer ?: return null
        val o = DoubleArray(3)
        val d = DoubleArray(3)
        val tgt = DoubleArray(3)
        camera.pickRay(px, py, o, d)
        camera.goalTarget(tgt)
        val dist = camera.goalDistance()
        val z0 = r.z0
        val planeS = if (d[2] < -1e-3) (tgt[2] - o[2]) / d[2] else -1.0
        // the drawn terrain: the camera's own pick (marched, then bisected to the centimetre), so a
        // brush stroke lands exactly under the finger at any tilt
        val hit = DoubleArray(3)
        if (camera.pickGoal(px, py, hit)) {
            val x = hit[0].toFloat()
            val y = hit[1].toFloat()
            val g = heightField.ground(x, y, 1)
            return floatArrayOf(x, y, if (g.isNaN()) (hit[2] / exaggeration + z0).toFloat() else g)
        }
        // Unknown terrain (nobody skied here yet). The suggestion will be DRAWN at heightField.nearest()
        // (see EditModel.build), so pick against that very same height, otherwise the object would not
        // appear under the finger: intersect the ray with a horizontal plane at that altitude and refine
        // a few times. With no height data at all: the plane through the camera target.
        if (d[2] >= -1e-3) return null
        val targetAlt = (tgt[2] / exaggeration + z0).toFloat()
        var s = planeS
        var alt = targetAlt
        for (i in 0 until 5) {
            if (!(s > 0.0 && s < dist * 40.0)) break
            val near = heightField.nearest((o[0] + d[0] * s).toFloat(), (o[1] + d[1] * s).toFloat())
            alt = if (near.isNaN()) targetAlt else near
            val next = ((alt - z0) * exaggeration - o[2]) / d[2]
            if (kotlin.math.abs(next - s) < 0.5) {
                s = next
                break
            }
            s = next
        }
        if (s > 0.0 && s < dist * 40.0) {
            return floatArrayOf((o[0] + d[0] * s).toFloat(), (o[1] + d[1] * s).toFloat(), alt)
        }
        return null
    }

    /**
     * True when (x, y) is on the drawn mountain or within [EDIT_REACH_M] of it: a suggestion placed
     * further away would be invisible from the resort (a stray tap on the empty background).
     */
    private fun nearMap(x: Float, y: Float): Boolean {
        if (!heightField.ground(x, y, 1).isNaN()) return true
        if (heightField.surface == null) return true
        var ring = 1
        while (ring <= 3) {
            val rr = EDIT_REACH_M * ring / 3f
            for (k in 0 until 12) {
                val a = k * Math.PI / 6.0
                if (!heightField.ground(x + (Math.cos(a) * rr).toFloat(), y + (Math.sin(a) * rr).toFloat(), 0).isNaN()) return true
            }
            ring++
        }
        return false
    }

    private companion object {
        const val TICK_MS = 5000L
        const val KEY_COLOR_MODE = "viewer_color_mode"
        const val KEY_EXAGGERATION = "viewer_exaggeration"
        const val KEY_POINT_SIZE = "viewer_point_size"
        const val KEY_SHOW_ALL = "viewer_show_all"
        const val KEY_SHOW_POINTS = "viewer_show_points"
        const val KEY_SHOW_EDITS = "viewer_show_edits"
        const val KEY_SHOW_LABELS = "viewer_show_labels"
        const val KEY_SHOW_AMBIENT = "viewer_show_ambient"

        /** Viewing distance after flying to a skier, metres: the 1.75 m figure is about 70 dp tall. */
        const val AVATAR_VIEW_M = 26.0
        /** The first flight to a skier stops this far out, where the pistes and lifts around him are in the picture ... */
        const val AVATAR_CONTEXT_M = 280.0
        /** ... and looks at him at least this much from the side (degrees from straight down). */
        const val AVATAR_TILT_DEG = 66.0
        /** Intent extra: open on this resort (id of the world index) and show its official map. */
        const val EXTRA_RESORT_ID = Resorts.EXTRA_RESORT_ID
        const val KEY_RESORT_LAYER = "viewer_resort_layer"
        const val KEY_LEGEND_OPEN = "viewer_legend_open"
        const val KEY_LEGEND_SEEN = "viewer_legend_seen"
        const val ACTION_DEBUG_EDITS = "app.skiin.debug.VIEWER_EDITS"
        const val ACTION_DEBUG_CAM = "app.skiin.debug.VIEWER_CAM"
        const val ACTION_DEBUG_STRESS = "app.skiin.debug.VIEWER_STRESS"

        /** At most one surface rebuild per this many milliseconds while fixes keep arriving. */
        const val TERRAIN_MIN_GAP_MS = 4000L
        const val TERRAIN_RETRY_MS = 2500L
        const val MAX_TERRAIN_RETRIES = 3

        /** Furthest zoom-out as a multiple of the distance that shows the whole area. */
        const val MAX_ZOOM_OUT = 1.6

        /** An object just placed that is smaller than this on screen (dp) makes the camera fly in until it is [REVEAL_DP] tall. */
        const val REVEAL_MIN_DP = 44f
        const val REVEAL_DP = 120f

        /** A map suggestion may be placed this far (metres) from the drawn mountain, not further. */
        const val EDIT_REACH_M = 300f
        const val FIRST_PARTIAL_MS = 400L
    }
}

/** Intent extras of the 3D map that other screens may set. */
object ViewerExtras {
    /** Boolean: open the map editor on its "what do you add?" picker as soon as the map is there. */
    const val OPEN_EDIT = "app.skiin.extra.OPEN_EDIT"
}
