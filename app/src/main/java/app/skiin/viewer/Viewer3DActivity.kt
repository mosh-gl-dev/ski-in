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
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.Prefs
import app.skiin.sync.RemoteDevices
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
    private lateinit var txtGrid: TextView
    private lateinit var txtEmpty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var legendBox: LinearLayout
    private lateinit var panelSettings: View
    private lateinit var panelButtons: View
    private lateinit var txtExag: TextView
    private lateinit var txtSize: TextView
    private lateinit var btnColor: MaterialButton
    private lateinit var btnEdit: MaterialButton
    private var edit: EditController? = null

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
        txtGrid = findViewById(R.id.viewer_txt_grid)
        txtEmpty = findViewById(R.id.viewer_txt_empty)
        progress = findViewById(R.id.viewer_progress)
        legendBox = findViewById(R.id.viewer_legend)
        panelSettings = findViewById(R.id.viewer_panel_settings)
        panelButtons = findViewById(R.id.viewer_panel_buttons)
        txtExag = findViewById(R.id.viewer_txt_exag)
        txtSize = findViewById(R.id.viewer_txt_size)
        btnColor = findViewById(R.id.viewer_btn_color)
        btnEdit = findViewById(R.id.viewer_btn_edit)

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
        r.density = resources.displayMetrics.density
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
                avatars = { avatars },
            )
            ViewerDebug.current = debugAccess
        }
        hud.headingProvider = { camera.currentHeading() }
        loader = PointLoader(this, heightField, sink).also { it.emitPoints = showPoints }

        edit = EditController(this, camera, heightField, editHost).also { it.setShowEdits(prefs.getBoolean(KEY_SHOW_EDITS, true)) }
        // "back" leaves the edit mode first (its palette hides the on-screen back button)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val e = edit
                    // first what is being drawn (kept when it is a complete shape), then the edit mode
                    if (e != null && e.editMode) {
                        if (!e.onBack()) e.setEditMode(false)
                    } else {
                        finish()
                    }
                }
            },
        )
        setupControls()
        buildPisteLegend()
        registerDebugCamera()
        setLoadingUi()
        val wantFiltered = !showAll
        runLoad { loader?.load(wantFiltered, null, false) }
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
        glView?.requestRender()
    }

    override fun onPause() {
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
            main.post { showGridStep(stepM) }
        }

        override fun onCameraMoved() {
            hud.postInvalidateOnAnimation()
        }
    }

    private val touchHost = object : ViewerTouch.Host {
        override fun requestRender() {
            glView?.requestRender()
        }

        override fun onTap(x: Float, y: Float): Boolean {
            edit?.onTap(x, y)
            return true
        }

        override fun tapsAreEdits(): Boolean = edit?.editMode == true

        override fun paintActive(): Boolean = edit?.paintActive() == true

        override fun onPaint(phase: Int, x: Float, y: Float) {
            edit?.onPaint(phase, x, y)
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

        override fun onEditModeChanged(on: Boolean) {
            if (on) panelSettings.visibility = View.GONE
            // the palette takes the place of the main buttons, and the map gets the whole screen: the
            // counters and the colour key would only swallow taps meant for the map
            panelButtons.visibility = if (on) View.GONE else View.VISIBLE
            findViewById<View>(R.id.viewer_panel_top).visibility = if (on) View.GONE else View.VISIBLE
            findViewById<View>(R.id.viewer_piste_legend).visibility = if (on) View.GONE else View.VISIBLE
            if (prefs.getBoolean(KEY_SHOW_EDITS, true) != (edit?.showEdits != false)) {
                prefs.putBoolean(KEY_SHOW_EDITS, edit?.showEdits != false)
            }
        }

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
                    txtCount.text = getString(R.string.viewer_loading_pct, pct)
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
        if (wasLoading) {
            Log.i(GlUtil.TAG, "loaded ${i.totalRows} rows (${heightField.cellCount()} cells) in ${SystemClock.elapsedRealtime() - loadStartMs} ms")
        }
        // a finished load shows its surface at once; live appends wait for the throttle
        scheduleTerrain(wasLoading || first || i.refit)
        renderer?.zLo = i.zLo
        renderer?.zHi = i.zHi
        progress.visibility = View.GONE
        if (i.empty) {
            txtEmpty.setText(if (i.hiddenByFilter) R.string.viewer_empty_filtered else R.string.viewer_empty)
            txtEmpty.visibility = View.VISIBLE
        } else {
            txtEmpty.visibility = View.GONE
        }
        updateStatus(false)
        updateLegend()
        if (!i.empty) {
            camera.setBounds(i.minX.toDouble(), i.minY.toDouble(), i.maxX.toDouble(), i.maxY.toDouble())
            if (!i.refit) camera.setMaxDistance(fitDistance(i) * MAX_ZOOM_OUT)
        }
        if (i.refit && !i.empty) fit(true)
        // (new GPS rows alone change nothing about the suggestions: they are rebuilt when their rows,
        // the frame or the surface change - see EditController.rebuild)
        if (first || i.refit) {
            edit?.reload()
            edit?.rebuild()
        }
        glView?.requestRender()
    }

    private fun handleAvatars(list: List<AvatarInst>, newLegend: List<LegendEntry>) {
        if (destroyed) return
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
        val pad = (10 * resources.displayMetrics.density).toInt()
        overlay.setPadding(pad, pad, pad, pad)
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left + pad, b.top + pad, b.right + pad, b.bottom + pad)
            insets
        }
    }

    private fun setupControls() {
        findViewById<View>(R.id.viewer_btn_back).setOnClickListener { finish() }
        hud.setOnClickListener {
            camera.northUp()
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
        findViewById<View>(R.id.viewer_btn_fit).setOnClickListener { onFitPressed() }
        findViewById<View>(R.id.viewer_btn_me).setOnClickListener {
            val me = avatars.firstOrNull { it.isSelf }
            if (me == null) toast(R.string.viewer_me_unknown) else flyToAvatar(me)
        }
        findViewById<View>(R.id.viewer_btn_more).setOnClickListener {
            val show = panelSettings.visibility != View.VISIBLE
            panelSettings.visibility = if (show) View.VISIBLE else View.GONE
        }
        btnEdit.setOnClickListener { edit?.let { it.setEditMode(!it.editMode) } }
        findViewById<MaterialSwitch>(R.id.viewer_switch_edits2).setOnClickListener {
            prefs.putBoolean(KEY_SHOW_EDITS, edit?.showEdits != false)
        }
        findViewById<MaterialSwitch>(R.id.viewer_switch_edits).setOnClickListener {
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
        btnColor.visibility = if (showPoints) View.VISIBLE else View.GONE
        val v = if (showPoints) View.VISIBLE else View.GONE
        txtSize.visibility = v
        findViewById<View>(R.id.viewer_slider_size).visibility = v
    }

    /** Colour key of the surface: piste types by difficulty, lifts and slow areas. */
    private fun buildPisteLegend() {
        val box: LinearLayout = findViewById(R.id.viewer_piste_legend)
        box.removeAllViews()
        val d = resources.displayMetrics.density
        val rows = arrayOf(
            0xFF1F73F2.toInt() to R.string.viewer_piste_easy,
            0xFFE62429.toInt() to R.string.viewer_piste_medium,
            0xFF17171C.toInt() to R.string.viewer_piste_hard,
            0xFFFFBD14.toInt() to R.string.viewer_piste_lift,
            0xFF8F969F.toInt() to R.string.viewer_piste_flat,
        )
        for ((color, label) in rows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            val dot = View(this)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(max(1, d.toInt()), 0xB0FFFFFF.toInt())
            }
            val lp = LinearLayout.LayoutParams((11 * d).toInt(), (11 * d).toInt())
            lp.marginEnd = (6 * d).toInt()
            row.addView(dot, lp)
            val tv = TextView(this)
            tv.setText(label)
            tv.textSize = 12f
            tv.setTextColor(ContextCompat.getColor(this, R.color.skiin_text))
            tv.maxLines = 1
            row.addView(tv)
            row.setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
            box.addView(row)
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
        if (hf.version == terrainBuiltVersion && hf.epoch == terrainBuiltEpoch && overlay.signature == builtOverlay.signature) return
        terrainBuilding = true
        terrainLastStart = SystemClock.elapsedRealtime()
        if (hf.version != terrainFailVersion) terrainFails = 0
        // after a failed build (out of memory on a huge area): the same again with a coarser mesh
        val minCell = if (terrainFails > 0) hf.cell * (1 shl terrainFails.coerceAtMost(4)) else 0f
        val ok = submit(terrainExec) {
            var snap: GridSnapshot? = null
            var mesh: TerrainMesh? = null
            var failed = false
            try {
                snap = hf.snapshot()
                mesh = TerrainBuilder.build(snap, overlay, minCell)
            } catch (t: Throwable) {
                failed = true
                Log.e(GlUtil.TAG, "terrain build failed", t)
            }
            val s = snap
            main.post { onTerrainBuilt(s, mesh, overlay, failed) }
        }
        if (!ok) terrainBuilding = false
    }

    private fun onTerrainBuilt(snap: GridSnapshot?, mesh: TerrainMesh?, overlay: HeightOverlay, failed: Boolean) {
        terrainBuilding = false
        if (destroyed) return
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
            }
            return
        }
        if (snap != null && snap.epoch == hf.epoch) {
            terrainBuiltVersion = snap.version
            terrainBuiltEpoch = snap.epoch
            builtOverlay = overlay
            val r = renderer
            val gl = glView
            if (mesh != null) hf.surface = mesh.surface
            if (r != null && gl != null) {
                // the preview must change in the very frame that shows the new mesh, or the bump would
                // be there twice (or not at all) for a frame
                val p = edit?.preview(overlay)
                gl.queueEvent {
                    r.setTerrain(mesh)
                    r.setTerrainPreview(p)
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
                        (if (firstSurfacePending) ", FIRST surface $sinceLoad ms after load start" else "") +
                        (if (loading) " (still loading)" else ""),
                )
                firstSurfacePending = false
                // everything the users suggested sits on the surface: follow its new shape
                edit?.rebuild()
            }
        }
        if (terrainQueued || hf.version != terrainBuiltVersion || hf.epoch != terrainBuiltEpoch ||
            wantedOverlay.signature != builtOverlay.signature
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
            else -> Log.i(GlUtil.TAG, "edits: " + e.debugSummary())
        }
    }

    private fun debugCamera(intent: Intent) {
        val r = renderer ?: return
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

    private fun updateSettingLabels() {
        txtExag.text = getString(R.string.viewer_exaggeration, String.format(Locale.US, "%.1f", exaggeration))
        txtSize.text = getString(R.string.viewer_point_size, String.format(Locale.US, "%.0f", pointSize))
    }

    private fun setLoadingUi() {
        loading = true
        loadStartMs = SystemClock.elapsedRealtime()
        firstSurfacePending = true
        progress.visibility = View.VISIBLE
        txtEmpty.visibility = View.GONE
        txtCount.setText(R.string.viewer_loading)
    }

    private fun updateStatus(checkMemory: Boolean) {
        val i = info ?: return
        if (loading) return
        txtCount.text = getString(R.string.viewer_points_count, fmt(i.shown.toLong()))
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
        txtStatus.text = sb
    }

    private fun updateLegend() {
        legendBox.removeAllViews()
        val density = resources.displayMetrics.density
        var shown = 0
        for (e in legend) {
            if (shown++ >= 8) break
            val name = if (e.isSelf) getString(R.string.viewer_legend_me, e.name) else e.name
            val text = SpannableString("● " + getString(R.string.viewer_legend_row, name, fmt(e.count)))
            val color = ViewerShaders.DEVICE_COLORS[e.colorIndex.coerceIn(0, ViewerShaders.DEVICE_COLORS.size - 1)]
            text.setSpan(ForegroundColorSpan(color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val tv = TextView(this)
            tv.text = text
            tv.textSize = 13f
            tv.setTextColor(ContextCompat.getColor(this, R.color.skiin_text))
            tv.setPadding(0, (3 * density).toInt(), 0, (3 * density).toInt())
            tv.maxLines = 1
            val id = e.deviceId
            tv.setOnClickListener {
                val a = avatars.firstOrNull { it.deviceId == id }
                if (a != null) flyToAvatar(a)
            }
            legendBox.addView(tv)
        }
    }

    private fun showGridStep(stepM: Float) {
        if (destroyed) return
        val size = if (stepM >= 1000f) {
            val km = stepM / 1000f
            getString(R.string.viewer_unit_km, if (km >= 10f || km == km.toInt().toFloat()) km.toInt().toString() else String.format(Locale.US, "%.1f", km))
        } else {
            getString(R.string.viewer_unit_m, max(1, stepM.roundToInt()))
        }
        txtGrid.text = getString(R.string.viewer_grid_cell, size)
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

    private fun flyToAvatar(a: AvatarInst) {
        val r = renderer ?: return
        val z = ((a.z - r.z0) * exaggeration).toDouble()
        val dist = camera.goalDistance().coerceIn(120.0, 900.0)
        camera.flyTo(a.x.toDouble(), a.y.toDouble(), z, dist, Double.NaN, Double.NaN)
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
        const val ACTION_DEBUG_EDITS = "app.skiin.debug.VIEWER_EDITS"
        const val ACTION_DEBUG_CAM = "app.skiin.debug.VIEWER_CAM"
        const val ACTION_DEBUG_STRESS = "app.skiin.debug.VIEWER_STRESS"

        /** At most one surface rebuild per this many milliseconds while fixes keep arriving. */
        const val TERRAIN_MIN_GAP_MS = 4000L
        const val TERRAIN_RETRY_MS = 2500L
        const val MAX_TERRAIN_RETRIES = 3

        /** Furthest zoom-out as a multiple of the distance that shows the whole area. */
        const val MAX_ZOOM_OUT = 1.6

        /** A map suggestion may be placed this far (metres) from the drawn mountain, not further. */
        const val EDIT_REACH_M = 300f
        const val FIRST_PARTIAL_MS = 400L
    }
}
