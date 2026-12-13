package app.skiin.viewer

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import app.skiin.R
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.MapEditEntity
import app.skiin.data.Prefs
import app.skiin.sync.SyncEngine
import app.skiin.ui.Ux
import app.skiin.viewer.EditOverlayView.Handle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The map edit mode of the viewer. UI thread only (except where a block is handed to the edit thread).
 *
 * Every change is a RECOMMENDATION: one row in map_edits under this device's id and the current time
 * ([EditKind] describes how each kind is stored). Changing a row writes it again with a new time,
 * withdrawing it writes a tombstone, so both travel through export, import and sync. Agreeing or
 * disagreeing with somebody else's recommendation is a row of its own (VOTE). What the map shows is
 * always the combination of all authors ([EditConsensus]).
 *
 * How it is used (the whole point of this class: nobody should need instructions):
 *  - The way in is the floating "add to the map" button of the normal map (or a long press on the
 *    map, or the card on the main screen). It opens the picker: twelve big illustrated tiles (tree,
 *    forest, house, hut, hotel, lift station, lift, piste, rock, cliff, valley, stream) and the
 *    categories with everything else.
 *  - Pick a tile, tap the map: the object stands there, the camera flies in until it is big enough to
 *    see ([Host.reveal] - at true scale a tree is a few pixels when the whole mountain is in view), and
 *    it stays selected with its handles. Trees and rocks keep the tool armed (tap, tap, tap); a
 *    building or a place is placed once, and "one more" next to "undo" arms the tool again.
 *  - One bar at the bottom: the armed tool (opens the picker), undo, redo, list, done. A one-line hint
 *    at the top always says what to do next; a finger taps "here" on the map until the first tap.
 *  - Tap = place with the armed tool. A tap ON something selects it instead, whatever tool is armed.
 *  - Long press = "what is here?": with the hand tool a quick menu opens around the finger; with a
 *    placing tool the finger steers the exact spot under a magnifier and the object lands on release.
 *  - A building ([BuildingSpec]) has handles to move, turn and resize it and a row of options
 *    (floors, roof, colours) while it is selected.
 *  - "?" (top corner) replays the three-step guide with the real gestures ([EditGuideView]).
 *  - A selected object of mine carries handles (drag to move / resize / raise / reshape, the terrain
 *    follows live) and a small action bar next to it (type, name, duplicate, delete). Somebody else's
 *    object gets "right / wrong" with the count of supporters.
 *  - Brush tools paint with one finger (two fingers always move the map), show their size as a ring,
 *    close a loop into a filled area, extend the stroke they touch instead of piling up blobs, and have
 *    an eraser for one's own paint.
 *  - A lift is two taps (bottom, top); stations snap to the lift lines found in the GPS data.
 *  - Every action is saved at once and answered by "added forest - undo".
 */
internal class EditController(
    private val act: AppCompatActivity,
    private val camera: ViewerCamera,
    private val height: HeightField,
    private val host: Host,
) {

    interface Host {
        val ownId: String
        fun frame(): Enu?
        /** Ground point under a screen pixel: x, y (frame metres), true altitude; null above the horizon. */
        fun pickGround(px: Float, py: Float): FloatArray?
        /** True when (x, y) is on the drawn mountain or close enough to it for a suggestion to be seen. */
        fun nearMap(x: Float, y: Float): Boolean
        fun runEdit(block: () -> Unit): Boolean
        /** Runs [block] on the GL thread and asks for a frame. */
        fun queueGl(block: (ViewerRenderer) -> Unit)
        fun z0(): Float
        fun exaggeration(): Float
        /** The height changes that the terrain should contain changed (or only the live preview did). */
        fun onOverlay(overlay: HeightOverlay)
        fun onEditModeChanged(on: Boolean)
        fun flyTo(x: Float, y: Float, spanM: Float)
        /** Lift lines detected in the GPS data (x, y, z triples, base first), for the station magnet. */
        fun liftTraces(): List<FloatArray> = emptyList()
        /** How strongly recorded runs cover (x, y): 0..1, largest on the centre line; NaN = unknown. */
        fun pisteField(x: Float, y: Float): Float = Float.NaN
        /** Metres of ground per pixel in the middle of the screen. */
        fun metresPerPx(): Float = 1f
        /** The GL surface (the magnifier copies from it). */
        fun surface(): SurfaceView? = null
        /**
         * Flies the camera in until something [sizeM] metres big at (x, y) is comfortable to see.
         * Does nothing when it already is - unless the spot lies under the panels of the editor (or
         * within [clearBottomDp] above them: the room the options of the object will take), then the
         * camera moves over it at the same distance.
         */
        fun reveal(x: Float, y: Float, sizeM: Float, clearBottomDp: Float = 0f) {}
        /** False while a long press on the normal map must not open the editor (a run is on show ...). */
        fun canQuickAdd(): Boolean = true
    }

    private enum class Mode { HAND, POINT, BUMP, AREA, LINE, PISTE }

    /** [short] = the label on a tile when the full [label] is too long for it. */
    private class Tool(
        val id: String, val group: Int, val mode: Mode, val kind: String, val sub: String, val label: Int,
        val viewId: Int = View.NO_ID, val short: Int = label,
    ) {
        val icon: String get() = if (mode == Mode.HAND) "hand" else EditIcons.key(kind, sub)
    }

    /** What the scene on screen was built from: an unchanged key means there is nothing to rebuild. */
    private class SceneKey(
        val rows: List<MapEditEntity>, val frame: Enu, val surface: TerrainSurface?, val exag: Float,
        val selectedId: String?, val outlines: Boolean, val show: Boolean,
    ) {
        fun same(o: SceneKey?): Boolean = o != null && rows === o.rows && frame === o.frame && surface === o.surface &&
            exag == o.exag && selectedId == o.selectedId && outlines == o.outlines && show == o.show
    }

    private class ShapeEntry(val row: MapEditEntity, val frame: Enu, val shape: Shape?)

    /** One changed row: before and after (null = it did not exist). */
    private class Change(val before: MapEditEntity?, val after: MapEditEntity?)

    /** One step of the undo history: usually one row, several for an eraser stroke. */
    private class Op(val changes: List<Change>) {
        constructor(before: MapEditEntity?, after: MapEditEntity?) : this(listOf(Change(before, after)))
    }

    private val main = Handler(Looper.getMainLooper())
    private val app = act.applicationContext
    private val prefs = Prefs.get(app)
    private val density = act.resources.displayMetrics.density
    private val buildSeq = AtomicInteger(0)

    private val panel: View = act.findViewById(R.id.viewer_panel_edit)
    private val overlay: EditOverlayView = act.findViewById(R.id.viewer_edit_overlay)
    private val txtHint: TextView = act.findViewById(R.id.viewer_txt_edit_hint)
    private val card: View = act.findViewById(R.id.viewer_edit_card)
    private val txtCard: TextView = act.findViewById(R.id.viewer_txt_card)
    private val cardActions: LinearLayout = act.findViewById(R.id.viewer_edit_card_actions)
    private val snackBox: View = act.findViewById(R.id.viewer_edit_snack)
    private val txtSnack: TextView = act.findViewById(R.id.viewer_txt_snack)
    private val btnSnack: TextView = act.findViewById(R.id.viewer_btn_snack)
    private val options: View = act.findViewById(R.id.viewer_edit_options)
    private val modesRow: LinearLayout = act.findViewById(R.id.viewer_edit_modes)
    private val rowRadius: View = act.findViewById(R.id.viewer_slider_radius_row)
    private val txtRadius: TextView = act.findViewById(R.id.viewer_txt_radius)
    private val sliderRadius: Slider = act.findViewById(R.id.viewer_slider_radius)
    private val actionsRow: View = act.findViewById(R.id.viewer_edit_actions)
    private val btnShapeDone: MaterialButton = act.findViewById(R.id.viewer_btn_shape_done)
    private val sheet: LinearLayout = act.findViewById(R.id.viewer_edit_sheet)
    private val btnTool: View = act.findViewById(R.id.viewer_btn_tool)
    private val imgTool: ImageView = act.findViewById(R.id.viewer_img_tool)
    private val txtTool: TextView = act.findViewById(R.id.viewer_txt_tool)
    private val btnUndo: ImageButton = act.findViewById(R.id.viewer_btn_undo)
    private val btnRedo: ImageButton = act.findViewById(R.id.viewer_btn_redo)
    private val switchEdits2: MaterialSwitch = act.findViewById(R.id.viewer_switch_edits2)
    private val btnSnack2: TextView = act.findViewById(R.id.viewer_btn_snack2)
    private val buildRow: LinearLayout = act.findViewById(R.id.viewer_edit_build)
    private val btnHelp: View = act.findViewById(R.id.viewer_btn_help)
    private val scaleBar: View = act.findViewById(R.id.viewer_scale)
    private var coach: View? = null

    private val colText = ContextCompat.getColor(act, R.color.skiin_text)
    private val colDim = ContextCompat.getColor(act, R.color.skiin_text_dim)
    private val colPrimary = ContextCompat.getColor(act, R.color.skiin_primary)
    private val colOnPrimary = ContextCompat.getColor(act, R.color.skiin_on_primary)
    private val colBad = ContextCompat.getColor(act, R.color.skiin_bad)
    private val colOk = ContextCompat.getColor(act, R.color.skiin_ok)

    private val tools = ArrayList<Tool>()
    private val handTool = Tool("hand", GROUP_HAND, Mode.HAND, "", "", R.string.viewer_tool_hand, R.id.viewer_tool_hand)
    private var tool = handTool
    private var sheetOpen = false
    private var sheetGroup = -1
    private var recents = ArrayList<String>()

    /** The armed tool stays armed after it placed something (trees: tap, tap, tap). */
    private var repeat = true
    /** The first tap with the armed tool is still to come: the "tap here" finger is shown. */
    private var hintUsed = false
    /** The picker was opened for this spot (frame x, y): what is picked lands there. */
    private var pendingSpot: FloatArray? = null
    /** Edit mode was entered by a long press on the normal map: left again when nothing is chosen. */
    private var autoEntered = false
    /** The snackbar stays until the selection changes ("added: house - one more - undo"). */
    private var snackSticky = false
    /** Page of the options row of a selected building: 0 = overview, 1 = roof, 2 = walls, 3 = roof colour. */
    private var buildPage = 0
    private var buildRowKey = ""
    /** The last shape given to a building of each type: the next one of that type starts like it. */
    private val buildSpecs = HashMap<String, BuildingSpec>()

    /**
     * Set by the gesture test harness: no camera flight after a placement, no first-run guide, and a
     * long press on the normal map does nothing (its scenarios measure the camera under the fingers;
     * the scenarios of these features switch it off).
     */
    var harness = false

    var editMode = false
        private set

    /** All active rows (mine and other authors'), votes included. */
    var rows: List<MapEditEntity> = emptyList()
        private set

    /** The latest merge of the rows on the map (set a moment after they change). */
    var merged: Merged = Merged.EMPTY
        private set

    var showEdits = true
        private set

    private var nicknames: Map<String, String> = emptyMap()
    private var selected: MapEditEntity? = null
    private var previewId: String? = null
    private var localVersion = 0
    private val undoStack = ArrayList<Op>()
    private val redoStack = ArrayList<Op>()
    private var sceneKey: SceneKey? = null
    private val shapeCache = HashMap<String, ShapeEntry>()

    /** Whose recommendations the map shows while editing: 0 = everybody's, 1 = mine, 2 = the others'. */
    private var filter = 0
    private var filterRows: List<MapEditEntity>? = null
    private var filterOf = -1
    private var filtered: List<MapEditEntity> = emptyList()

    // the latest merge and what it was made from (edit thread only): a change of the selection or of
    // the surface re-bakes the scene without merging thousands of rows again
    private var mergeRows: List<MapEditEntity>? = null
    private var mergeFrame: Enu? = null
    private var mergeResult: Merged = Merged.EMPTY

    // tool settings
    private var areaMode = AREA_BRUSH
    private var stationRole = "bottom"
    private var difficulty = "blue"
    private var bumpHeight = 20f
    private var bumpRadius = 60f
    private var brushRadius = 20f
    private var streamRadius = 4f
    private var valleyDepth = 8f
    private var pisteHalf = 12f

    // the shape being drawn
    private var draft = FloatArray(64)
    private var draftN = 0
    private var painting = false
    private var erasing = false
    private var draftPosted = false
    /** The stroke stays on screen until the scene that contains it arrives (no blink when the finger lifts). */
    private var draftHeld = false
    private var liftSnapped = false

    // a handle being dragged
    private var grab: Handle? = null
    private var grabBefore: MapEditEntity? = null
    private var grabDx = 0f
    private var grabDy = 0f
    private var grabPy0 = 0f
    private var grabH0 = 0f
    private var grabX0 = 0f
    private var grabY0 = 0f
    private var grabChanged = false
    private var grabSnap = false
    private var grabMenu = false
    private var grabRot0 = 0f
    private var grabAng0 = 0f
    private var grabSize0 = 0f
    private var grabDist0 = 1f

    // a long press
    private var holdMenu = false
    private var holdPlace = false
    private var holdMoved = false
    private var holdPx = 0f
    private var holdPy = 0f
    private var menuX = 0f
    private var menuY = 0f
    /** The items of the open quick menu; null = "more ..." (opens the picker for that spot). */
    private var menuTools: List<Tool?> = emptyList()

    private var snackHide: Runnable? = null
    private val tmp = FloatArray(3)
    private val tmp2 = FloatArray(3)
    private var anchor: FloatArray? = null
    private var roofY = Float.NaN

    val count: Int get() = rows.size

    init {
        EditConsensus.onBadRecord = { id, t -> Log.w(GlUtil.TAG, "map suggestion $id skipped: $t") }
        buildTools()
        recents = ArrayList(prefs.getString(KEY_RECENTS, "").split(',').filter { id -> tools.any { it.id == id } })
        overlay.projector = EditOverlayView.Projector { x, y, z, out ->
            camera.project(x.toDouble(), y.toDouble(), ((z - host.z0()) * host.exaggeration()).toDouble(), out)
        }
        overlay.onProjected = { placeCard() }
        overlay.loupeSource = host.surface()
        sliderRadius.labelBehavior = LabelFormatter.LABEL_GONE
        sliderRadius.addOnChangeListener(Slider.OnChangeListener { _, _, fromUser ->
            if (fromUser) onSliderMoved()
            updateSliderLabel()
        })
        btnUndo.setImageDrawable(EditIcons.drawable("undo", colText, dp(24f)))
        btnRedo.setImageDrawable(EditIcons.drawable("redo", colText, dp(24f)))
        val btnList: ImageButton = act.findViewById(R.id.viewer_btn_list)
        btnList.setImageDrawable(EditIcons.drawable("list", colText, dp(24f)))
        btnUndo.setOnClickListener { undo() }
        btnRedo.setOnClickListener { redo() }
        btnList.setOnClickListener {
            Ux.tick(it)
            showList()
        }
        btnTool.setOnClickListener {
            Ux.tick(it)
            if (sheetOpen && sheetGroup < 0) showSheet(false) else openSheet(-1)
        }
        act.findViewById<View>(R.id.viewer_btn_edit_done).setOnClickListener {
            Ux.tick(it)
            setEditMode(false)
        }
        btnShapeDone.setOnClickListener { finishShape() }
        btnHelp.setOnClickListener {
            Ux.tick(it)
            if (coach != null) hideCoach(true) else showCoach(0)
        }
        switchEdits2.setOnCheckedChangeListener { _, c -> setShowEdits(c) }
        updateToolButton()
        updateUndoButtons()
    }

    // ------------------------------------------------------------------ catalogue of tools

    private fun buildTools() {
        fun area(group: Int, sub: String, viewId: Int = View.NO_ID) {
            val c = EditCatalog.AREAS.first { it.sub == sub }
            tools.add(Tool("area:$sub", group, Mode.AREA, EditKind.AREA, sub, c.label, viewId))
        }
        fun place(group: Int, sub: String, viewId: Int = View.NO_ID) {
            val c = EditCatalog.PLACES.first { it.sub == sub }
            val short = when (sub) {
                "aid" -> R.string.viewer_poi_aid_short
                "school" -> R.string.viewer_poi_school_short
                "meet" -> R.string.viewer_poi_meet_short
                "rental" -> R.string.viewer_poi_rental_short
                "hazard_rocks" -> R.string.viewer_poi_hazard_rocks_short
                "hazard_ice" -> R.string.viewer_poi_hazard_ice_short
                "hazard_avalanche" -> R.string.viewer_poi_hazard_avalanche_short
                else -> c.label
            }
            tools.add(Tool("poi:$sub", group, Mode.POINT, EditKind.POI, sub, c.label, viewId, short))
        }
        area(GROUP_AREA, AreaSub.FOREST, R.id.viewer_tool_forest)
        tools.add(Tool("TREE", GROUP_AREA, Mode.POINT, EditKind.TREE, "", R.string.viewer_tool_tree, R.id.viewer_tool_tree))
        area(GROUP_AREA, AreaSub.STREAM)
        area(GROUP_AREA, AreaSub.CLIFF)
        area(GROUP_AREA, AreaSub.VALLEY)
        area(GROUP_AREA, AreaSub.ROCK)
        tools.add(Tool("ROCK", GROUP_AREA, Mode.POINT, EditKind.ROCK, "", R.string.viewer_tool_rock, R.id.viewer_tool_rock))
        area(GROUP_AREA, AreaSub.SNOW)

        tools.add(Tool("HILL", GROUP_HEIGHT, Mode.BUMP, EditKind.HILL, "", R.string.viewer_tool_hill, R.id.viewer_tool_hill))
        tools.add(Tool("VALLEY", GROUP_HEIGHT, Mode.BUMP, EditKind.VALLEY, "", R.string.viewer_tool_valley, R.id.viewer_tool_valley))

        for (c in EditCatalog.LIFTS) {
            tools.add(Tool("lift:" + c.sub, GROUP_LIFTS, Mode.LINE, EditKind.LIFT, c.sub, c.label, if (c.sub == "chair") R.id.viewer_tool_chair else View.NO_ID))
        }
        tools.add(Tool("PYLON", GROUP_LIFTS, Mode.POINT, EditKind.PYLON, "", R.string.viewer_tool_pylon))

        val buildIds = intArrayOf(R.id.viewer_tool_house, R.id.viewer_tool_hut, R.id.viewer_tool_hotel, R.id.viewer_tool_station, R.id.viewer_tool_shed)
        for ((k, c) in EditCatalog.BUILDINGS.withIndex()) {
            tools.add(Tool("build:" + c.sub, GROUP_BUILD, Mode.POINT, EditKind.BUILDING, c.sub, c.label, buildIds[k]))
        }

        place(GROUP_PLACES, "restaurant", R.id.viewer_tool_restaurant)
        for (s in arrayOf("wc", "aid", "parking", "school", "meet", "rental", "view", "park", "webcam")) place(GROUP_PLACES, s)
        tools.add(Tool("NOTE", GROUP_PLACES, Mode.POINT, EditKind.NOTE, "", R.string.viewer_poi_note))

        tools.add(Tool("PISTE", GROUP_PISTE, Mode.PISTE, EditKind.PISTE, "", R.string.viewer_tool_piste, R.id.viewer_tool_piste))
        for (s in arrayOf(AreaSub.ICE, AreaSub.MOGULS, AreaSub.POWDER, AreaSub.CLOSED, AreaSub.SLOW)) area(GROUP_PISTE, s)
        for (s in arrayOf("hazard_rocks", "hazard_ice", "hazard_closed", "hazard_avalanche")) place(GROUP_PISTE, s)
    }

    private fun dp(v: Float): Int = (v * density).toInt()

    private fun groupColor(g: Int): Int = when (g) {
        GROUP_AREA -> 0xFF8BE3A9.toInt()
        GROUP_HEIGHT -> 0xFFFFB84D.toInt()
        GROUP_LIFTS -> 0xFFFFD166.toInt()
        GROUP_PLACES -> 0xFFFF9E7A.toInt()
        GROUP_PISTE -> 0xFF8FD4FF.toInt()
        GROUP_BUILD -> 0xFFF0C9A0.toInt()
        else -> colText
    }

    private fun groupLabel(g: Int): Int = when (g) {
        GROUP_AREA -> R.string.viewer_tab_area
        GROUP_HEIGHT -> R.string.viewer_tab_height
        GROUP_LIFTS -> R.string.viewer_tab_lifts
        GROUP_PLACES -> R.string.viewer_tab_places
        GROUP_BUILD -> R.string.viewer_tab_build
        else -> R.string.viewer_tab_piste
    }

    private fun groupIcon(g: Int): String = when (g) {
        GROUP_AREA -> "area:forest"
        GROUP_HEIGHT -> "HILL"
        GROUP_LIFTS -> "lift:gondola"
        GROUP_PLACES -> "pin"
        GROUP_BUILD -> "build:hotel"
        else -> "PISTE"
    }

    private fun groupViewId(g: Int): Int = when (g) {
        GROUP_AREA -> R.id.viewer_tab_area
        GROUP_HEIGHT -> R.id.viewer_tab_height
        GROUP_LIFTS -> R.id.viewer_tab_lifts
        GROUP_PLACES -> R.id.viewer_tab_places
        GROUP_BUILD -> R.id.viewer_tab_build
        else -> R.id.viewer_tab_piste
    }

    /** A tool that places ONE thing and then lets go (the next tap must not drop a second hotel). */
    private fun singleShot(t: Tool): Boolean = t.kind == EditKind.BUILDING || t.kind == EditKind.POI || t.kind == EditKind.NOTE

    private fun toolById(id: String): Tool? = if (id == "hand") handTool else tools.firstOrNull { it.id == id }

    // ------------------------------------------------------------------ the tool sheet

    /** A big tile: a picture (or a drawn icon) over a label. [big] = a tile of the picker's first page. */
    private fun tile(icon: String, label: String, tint: Int, heightDp: Float, iconDp: Float, id: Int, big: Boolean = false, onClick: () -> Unit): View {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        box.setBackgroundResource(if (big) R.drawable.viewer_art_tile_bg else R.drawable.viewer_tile_bg)
        box.setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        box.isClickable = true
        box.isFocusable = true
        if (id != View.NO_ID) box.id = id
        box.contentDescription = label
        val i = ImageView(act)
        i.setImageDrawable(EditArt.drawable(icon, tint, dp(iconDp)))
        box.addView(i, LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)))
        val t = TextView(act)
        t.text = label
        t.maxLines = 1
        t.gravity = Gravity.CENTER
        t.setTextColor(colText)
        if (big) t.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        // the tile has the width of its grid cell: a long label shrinks a little instead of being cut
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(t, 9, if (big) 14 else 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (big) 20f else 19f))
        lp.topMargin = dp(if (big) 3f else 4f)
        box.addView(t, lp)
        box.setOnClickListener {
            Ux.tick(it)
            onClick()
        }
        box.minimumHeight = dp(heightDp)
        return box
    }

    private fun grid(parent: LinearLayout, cols: Int, views: List<View>) {
        var row: LinearLayout? = null
        for (k in views.indices) {
            if (k % cols == 0) {
                row = LinearLayout(act)
                row.orientation = LinearLayout.HORIZONTAL
                val rp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (k > 0) rp.topMargin = dp(6f)
                parent.addView(row, rp)
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (k % cols > 0) lp.marginStart = dp(6f)
            row!!.addView(views[k], lp)
        }
        val n = views.size
        if (n % cols != 0 && row != null) {
            for (k in n % cols until cols) {
                val lp = LinearLayout.LayoutParams(0, 1, 1f)
                lp.marginStart = dp(6f)
                row.addView(View(act), lp)
            }
        }
    }

    private fun sheetHeader(title: String, back: Boolean) {
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        fun round(icon: String, id: Int, desc: Int, onClick: () -> Unit): ImageButton {
            val b = ImageButton(act)
            b.id = id
            b.setImageDrawable(EditIcons.drawable(icon, colDim, dp(22f)))
            b.setBackgroundResource(android.R.color.transparent)
            b.contentDescription = act.getString(desc)
            b.setOnClickListener {
                Ux.tick(it)
                onClick()
            }
            return b
        }
        if (back) {
            // (the chevron points "back" in a right-to-left layout: towards the start edge)
            val b = round("back_rtl", R.id.viewer_sheet_back, R.string.viewer_back) { openSheet(-1) }
            row.addView(b, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        }
        val t = TextView(act)
        t.text = title
        t.textSize = 16f
        t.setTextColor(colText)
        t.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.marginStart = dp(if (back) 2f else 6f)
        row.addView(t, lp)
        row.addView(round("close", R.id.viewer_sheet_close, R.string.viewer_edit_close) { showSheet(false) }, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        sheet.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
    }

    private fun sheetCaption(text: Int, topDp: Float = 2f) {
        val t = TextView(act)
        t.setText(text)
        t.textSize = 12f
        t.setTextColor(colDim)
        t.setPadding(dp(6f), dp(topDp), dp(6f), dp(6f))
        sheet.addView(t)
    }

    /** Height of a tile of the picker, dp: as big as the screen allows with [rows] rows next to [fixedDp] of other things. */
    private fun sheetTileDp(rows: Int, fixedDp: Float): Float {
        val root: View = act.findViewById(R.id.viewer_overlay)
        val avail = (root.height - root.paddingTop - root.paddingBottom) / density
        if (avail <= 0f) return 76f
        return ((avail - fixedDp) / rows - 6f).coerceIn(52f, 82f)
    }

    /**
     * Opens the picker: on its first page ([g] < 0: the twelve things people add most, as big pictures,
     * and under them the categories with everything else) or on the tools of one category.
     */
    private fun openSheet(g: Int) {
        settleDraft()
        sheetGroup = g
        sheet.removeAllViews()
        if (g < 0) {
            sheetHeader(act.getString(if (pendingSpot != null) R.string.viewer_edit_hint_spot else R.string.viewer_edit_sheet_title), false)
            val h = sheetTileDp(4, 374f)
            val art = (h * 0.58f).coerceIn(30f, 46f)
            val main = MAIN_TILES.mapNotNull { toolById(it) }
            grid(sheet, 3, main.map { t ->
                tile(t.icon, act.getString(t.short), groupColor(t.group), h, art, t.viewId, true) { pickTool(t) }.also { it.isSelected = t === tool }
            })
            sheetCaption(R.string.viewer_edit_more_tools, 10f)
            val views = ArrayList<View>()
            for (k in GROUP_ORDER) {
                views.add(tile(groupIcon(k), act.getString(groupLabel(k)), groupColor(k), 56f, 26f, groupViewId(k)) { openSheet(k) })
            }
            views.add(tile("hand", act.getString(R.string.viewer_tool_hand), colText, 56f, 24f, R.id.viewer_tool_hand) { pickTool(handTool) }.also { it.isSelected = tool === handTool })
            grid(sheet, 4, views)
        } else {
            sheetHeader(act.getString(groupLabel(g)), true)
            val list = ArrayList(tools.filter { it.group == g })
            // (the station building belongs to the lifts as much as to the buildings)
            if (g == GROUP_LIFTS) toolById("build:station")?.let { list.add(4.coerceAtMost(list.size), it) }
            val cols = if (list.size <= 3) max(2, list.size) else if (list.size == 5 || list.size == 6) 3 else 4
            grid(sheet, cols, list.map { t ->
                tile(t.icon, act.getString(t.short), groupColor(t.group), 76f, 34f, t.viewId, true) { pickTool(t) }.also { it.isSelected = t === tool }
            })
        }
        showSheet(true)
    }

    private fun showSheet(show: Boolean) {
        if (show) {
            select(null)
            hideSnack()
        } else {
            pendingSpot = null
        }
        // (the open picker reaches up to the top row: the scale bar would sit on the "?" button)
        scaleBar.visibility = if (show) View.INVISIBLE else View.VISIBLE
        sheetOpen = show
        Ux.showSheet(sheet, show)
        updateOptions()
        updateHint()
    }

    private fun pickTool(t: Tool) {
        val spot = pendingSpot
        val frame = host.frame()
        if (spot != null && frame != null && (t.mode == Mode.POINT || t.mode == Mode.BUMP)) {
            // picked for the spot of a long press: it lands right there
            showSheet(false)
            pushRecent(t)
            Ux.confirm(panel)
            placeChosen(t, frame, spot[0], spot[1])
            return
        }
        setTool(t)
        showSheet(false)
    }

    private fun pushRecent(t: Tool) {
        if (t === handTool) return
        recents.remove(t.id)
        recents.add(0, t.id)
        while (recents.size > 4) recents.removeAt(recents.size - 1)
        prefs.putString(KEY_RECENTS, recents.joinToString(","))
    }

    private fun setTool(t: Tool) {
        if (t !== tool) settleDraft()
        tool = t
        // trees and rocks, brushes and lines stay in the hand; a building or a place is put down once
        repeat = !singleShot(t)
        hintUsed = false
        autoEntered = false
        erasing = false
        if (areaMode == AREA_ERASE) areaMode = AREA_BRUSH
        if (t.mode == Mode.AREA) {
            // a brush about as wide as a fingertip at this zoom: 40 m across is a dab when the whole
            // mountain is in view and a whole forest when one stands between the trees
            val finger = host.metresPerPx() * 26f * density
            if (finger > 0f && !finger.isNaN()) {
                brushRadius = EditSnap.nice(finger.coerceIn(4f, 60f))
                streamRadius = EditSnap.nice((finger * 0.3f).coerceIn(2f, 10f))
            }
        }
        pushRecent(t)
        select(null)
        updateToolButton()
        updateOptions()
        updateHint()
        updateMagnets()
        rebuild()
    }

    private fun updateToolButton() {
        // with nothing armed the button is the way in: "add to the map"
        val hand = tool === handTool
        imgTool.setImageDrawable(EditIcons.drawable(if (hand) "plus" else tool.icon, colOnPrimary, dp(26f)))
        txtTool.setText(if (hand) R.string.viewer_edit_add_button else tool.label)
        btnTool.contentDescription = act.getString(R.string.viewer_edit_tool_button, act.getString(tool.label))
    }

    /** The detected lift lines are shown (as magnet targets) while a lift or a station is being placed. */
    private fun updateMagnets() {
        val on = editMode && showEdits && (tool.mode == Mode.LINE || tool.kind == EditKind.STATION)
        overlay.traces = if (on) host.liftTraces().takeIf { it.isNotEmpty() } else null
    }

    // ------------------------------------------------------------------ options of the armed tool

    private fun modeChip(icon: String?, dot: Int, label: String, selected: Boolean, id: Int, compact: Boolean = false, onClick: () -> Unit): View {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER
        box.setBackgroundResource(R.drawable.viewer_chip_bg)
        box.isSelected = selected
        box.isClickable = true
        box.isFocusable = true
        box.id = id
        box.contentDescription = label
        if (icon != null) {
            val i = ImageView(act)
            i.setImageDrawable(EditIcons.drawable(icon, colText, dp(20f)))
            box.addView(i, LinearLayout.LayoutParams(dp(20f), dp(20f)))
        } else if (dot != 0) {
            val v = View(act)
            val g = android.graphics.drawable.GradientDrawable()
            g.shape = android.graphics.drawable.GradientDrawable.OVAL
            g.setColor(dot)
            g.setStroke(dp(1.5f), 0xCCFFFFFF.toInt())
            v.background = g
            box.addView(v, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        }
        if (!compact) {
            val tv = TextView(act)
            tv.text = label
            tv.maxLines = 1
            tv.setTextColor(colText)
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(tv, 9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(20f))
            lp.marginStart = dp(6f)
            tv.gravity = Gravity.CENTER_VERTICAL
            box.addView(tv, lp)
        }
        box.setOnClickListener {
            Ux.tick(it)
            onClick()
        }
        return box
    }

    /**
     * The mode chips of the armed tool. [compact]: icons only, as wide as a finger, so that the size
     * slider fits next to them in the same row (the editor must not grow over the map it edits).
     */
    private fun setModes(icons: List<String?>, dots: List<Int>, labels: List<String>, current: Int, compact: Boolean, onPick: (Int) -> Unit) {
        modesRow.removeAllViews()
        val ids = intArrayOf(R.id.viewer_opt_0, R.id.viewer_opt_1, R.id.viewer_opt_2, R.id.viewer_opt_3)
        for (i in labels.indices) {
            val v = modeChip(icons.getOrNull(i), dots.getOrElse(i) { 0 }, labels[i], i == current, ids[i.coerceAtMost(3)], compact) {
                onPick(i)
                updateOptions()
                updateHint()
            }
            val lp = if (compact) {
                LinearLayout.LayoutParams(dp(if (labels.size > 3) 40f else 46f), ViewGroup.LayoutParams.MATCH_PARENT)
            } else {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            if (i > 0) lp.marginStart = dp(if (compact) 4f else 6f)
            modesRow.addView(v, lp)
        }
        val mlp = modesRow.layoutParams as LinearLayout.LayoutParams
        mlp.width = if (compact) ViewGroup.LayoutParams.WRAP_CONTENT else 0
        mlp.weight = if (compact) 0f else 1f
        modesRow.layoutParams = mlp
        modesRow.visibility = View.VISIBLE
    }

    private fun rgb(c: FloatArray): Int =
        0xFF000000.toInt() or ((c[0] * 255).toInt().coerceIn(0, 255) shl 16) or ((c[1] * 255).toInt().coerceIn(0, 255) shl 8) or (c[2] * 255).toInt().coerceIn(0, 255)

    private fun updateOptions() {
        modesRow.visibility = View.GONE
        var showR = false
        var showActions = false
        if (!sheetOpen && editMode) {
            when {
                tool.mode == Mode.AREA -> {
                    setModes(
                        listOf("brush", "eraser", "polygon"), emptyList(),
                        listOf(act.getString(R.string.viewer_edit_brush), act.getString(R.string.viewer_edit_eraser), act.getString(R.string.viewer_edit_polygon)),
                        areaMode, true,
                    ) { i ->
                        if (i != areaMode) settleDraft()
                        areaMode = i
                        select(null)
                    }
                    if (areaMode != AREA_POLYGON) {
                        showR = true
                        setRange(2f, 120f, if (tool.sub == AreaSub.STREAM) streamRadius else brushRadius)
                    } else {
                        showActions = true
                    }
                }
                tool.mode == Mode.LINE -> {
                    val lifts = tools.filter { it.mode == Mode.LINE }
                    setModes(lifts.map { it.icon }, emptyList(), lifts.map { act.getString(it.label).substringAfter(' ').ifEmpty { act.getString(it.label) } }, lifts.indexOf(tool), false) { i ->
                        // (changing the type in the middle of a line keeps the station already tapped)
                        tool = lifts[i]
                        pushRecent(tool)
                        updateToolButton()
                        updateDraft()
                    }
                }
                tool.kind == EditKind.STATION -> setModes(
                    EditCatalog.STATIONS.map { null }, EditCatalog.STATIONS.map { c -> if (c.sub == "top") 0xFFD9412B.toInt() else if (c.sub == "mid") 0xFFF28C1B.toInt() else 0xFF1B9E5A.toInt() },
                    listOf(act.getString(R.string.viewer_station_bottom_short), act.getString(R.string.viewer_station_mid_short), act.getString(R.string.viewer_station_top_short)),
                    EditCatalog.STATIONS.indexOfFirst { it.sub == stationRole }, false,
                ) { i -> stationRole = EditCatalog.STATIONS[i].sub }
                tool.mode == Mode.PISTE -> {
                    setModes(
                        emptyList(), EditCatalog.DIFFICULTIES.map { rgb(EditModel.pisteColor(it.sub)) },
                        EditCatalog.DIFFICULTIES.map { act.getString(it.label) }, EditCatalog.DIFFICULTIES.indexOfFirst { it.sub == difficulty }, true,
                    ) { i ->
                        difficulty = EditCatalog.DIFFICULTIES[i].sub
                        updateDraft()
                    }
                    showActions = draftN >= 2 && !painting
                    showR = !showActions
                    setRange(4f, 40f, pisteHalf)
                }
            }
        }
        rowRadius.visibility = if (showR) View.VISIBLE else View.GONE
        actionsRow.visibility = if (showActions) View.VISIBLE else View.GONE
        if (showActions) {
            btnShapeDone.text = if (tool.mode == Mode.AREA) {
                act.getString(R.string.viewer_edit_shape_done_n, draftN)
            } else {
                act.getString(R.string.viewer_edit_line_done)
            }
            btnShapeDone.isEnabled = if (tool.mode == Mode.AREA) draftN >= 3 else draftN >= 2
            btnShapeDone.alpha = if (btnShapeDone.isEnabled) 1f else 0.45f
        }
        options.visibility = if (modesRow.visibility == View.VISIBLE || showR || showActions) View.VISIBLE else View.GONE
        updateSliderLabel()
        updateBuildRow()
    }

    private fun setRange(lo: Float, hi: Float, value: Float) {
        val s = sliderRadius
        val v = if (value.isNaN()) lo else value.coerceIn(lo, hi)
        s.valueFrom = min(s.valueFrom, lo)
        s.valueTo = max(s.valueTo, hi)
        s.value = v
        s.valueFrom = lo
        s.valueTo = hi
    }

    private fun updateSliderLabel() {
        txtRadius.text = act.getString(R.string.viewer_scale_m, sliderRadius.value.roundToInt() * 2)
    }

    private fun onSliderMoved() {
        when (tool.mode) {
            Mode.AREA -> if (tool.sub == AreaSub.STREAM) streamRadius = sliderRadius.value else brushRadius = sliderRadius.value
            Mode.PISTE -> pisteHalf = sliderRadius.value
            else -> {}
        }
        // the size of the brush, shown where the eyes are: on the map
        overlay.metresPerPx = host.metresPerPx()
        overlay.flashRing(sliderRadius.value, areaMode == AREA_ERASE && tool.mode == Mode.AREA)
    }

    private fun updateHint() {
        if (!editMode) {
            txtHint.visibility = View.GONE
            return
        }
        val name = act.getString(tool.label)
        val sel = selected
        var icon = tool.icon
        val text: String = when {
            !showEdits -> act.getString(R.string.viewer_edit_layer_off)
            overlay.menuOpen -> {
                icon = "pin"
                act.getString(R.string.viewer_edit_menu_hint)
            }
            sheetOpen -> act.getString(R.string.viewer_edit_hint_sheet)
            // (tree, tree, tree: the next tap adds another one, whatever is selected right now)
            sel != null && tool !== handTool && tool.mode == Mode.POINT && repeat && sel.kind == tool.kind ->
                act.getString(R.string.viewer_edit_hint_place_more, name)
            sel != null && sel.deviceId == host.ownId -> {
                icon = "move"
                act.getString(
                    if (EditKind.isBump(sel.kind)) R.string.viewer_edit_hint_handles_bump
                    else if (sel.kind == EditKind.BUILDING) R.string.viewer_edit_hint_building
                    else R.string.viewer_edit_hint_handles
                )
            }
            sel != null -> {
                icon = "people"
                act.getString(R.string.viewer_edit_hint_vote)
            }
            tool.mode == Mode.HAND -> act.getString(R.string.viewer_edit_hint_hand)
            tool.mode == Mode.BUMP -> act.getString(R.string.viewer_edit_hint_bump, name)
            tool.mode == Mode.AREA -> when (areaMode) {
                AREA_ERASE -> {
                    icon = "eraser"
                    act.getString(R.string.viewer_edit_hint_eraser, name)
                }
                AREA_POLYGON -> act.getString(if (draftN == 0) R.string.viewer_edit_hint_polygon else R.string.viewer_edit_hint_polygon_more)
                else -> act.getString(R.string.viewer_edit_hint_brush, name)
            }
            tool.mode == Mode.LINE -> act.getString(if (draftN == 0) R.string.viewer_edit_hint_lift else R.string.viewer_edit_hint_lift_top, name)
            tool.mode == Mode.PISTE -> act.getString(R.string.viewer_edit_hint_piste)
            else -> act.getString(if (hintUsed && repeat) R.string.viewer_edit_hint_place_more else R.string.viewer_edit_hint_place, name)
        }
        updateTapHint()
        txtHint.text = text
        val d = EditIcons.drawable(icon, colPrimary, dp(20f))
        d.setBounds(0, 0, dp(20f), dp(20f))
        txtHint.setCompoundDrawablesRelative(d, null, null, null)
        txtHint.visibility = View.VISIBLE
    }

    /** The finger that taps "here" on the map: while a placing tool waits for its first tap. */
    private fun updateTapHint() {
        val on = editMode && showEdits && !sheetOpen && !overlay.menuOpen && selected == null && draftN == 0 && !hintUsed && coach == null &&
            tool !== handTool && (tool.mode == Mode.POINT || tool.mode == Mode.BUMP || tool.mode == Mode.LINE)
        if (on && !overlay.tapHint) {
            locateBars()
            overlay.tapHintText = act.getString(R.string.viewer_edit_tap_here)
        }
        overlay.tapHint = on
    }

    // ------------------------------------------------------------------ snackbar

    /**
     * "Added forest" with an action (usually "undo"); goes away by itself. With a second action
     * ("one more") it stays until the selection changes: it belongs to the object just placed.
     */
    private fun snack(text: String, action: Int = 0, action2: Int = 0, onAction2: (() -> Unit)? = null, onAction: (() -> Unit)? = null) {
        if (!editMode) return
        txtSnack.text = text
        if (action != 0 && onAction != null) {
            btnSnack.setText(action)
            btnSnack.visibility = View.VISIBLE
            btnSnack.setOnClickListener {
                Ux.tick(it)
                hideSnack()
                onAction()
            }
        } else {
            btnSnack.visibility = View.GONE
        }
        if (action2 != 0 && onAction2 != null) {
            btnSnack2.setText(action2)
            btnSnack2.visibility = View.VISIBLE
            btnSnack2.setOnClickListener {
                Ux.tick(it)
                hideSnack()
                onAction2()
            }
        } else {
            btnSnack2.visibility = View.GONE
        }
        (txtSnack.layoutParams as LinearLayout.LayoutParams).marginEnd = if (btnSnack.visibility == View.VISIBLE) 0 else dp(12f)
        if (snackBox.visibility != View.VISIBLE) {
            snackBox.visibility = View.VISIBLE
            snackBox.alpha = 0f
            snackBox.translationY = dp(10f).toFloat()
            snackBox.animate().alpha(1f).translationY(0f).setDuration(140L).start()
        }
        snackHide?.let { main.removeCallbacks(it) }
        snackHide = null
        snackSticky = onAction2 != null
        if (!snackSticky) {
            val r = Runnable { hideSnack() }
            snackHide = r
            main.postDelayed(r, if (onAction != null) 4500L else 2600L)
        }
    }

    private fun snack(text: Int) = snack(act.getString(text))

    private fun snackUndo(text: String) = snack(text, R.string.viewer_edit_undo_short) { undo() }

    private fun toast(resId: Int) = snack(resId)

    private fun hideSnack() {
        snackHide?.let { main.removeCallbacks(it) }
        snackHide = null
        snackSticky = false
        snackBox.animate().cancel()
        snackBox.visibility = View.GONE
    }

    private fun nameOf(e: MapEditEntity): String = act.getString(EditCatalog.label(e.kind, EditMeta.parse(e.note).sub))

    // ------------------------------------------------------------------ mode

    /** [quiet]: entered by a long press on the map - no picker, no guide; the quick menu follows. */
    fun setEditMode(on: Boolean, quiet: Boolean = false) {
        if (on && host.frame() == null) {
            try {
                android.widget.Toast.makeText(act, R.string.viewer_edit_no_data, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
            return
        }
        if (on == editMode) return
        // leaving in the middle of a shape: a complete one is kept (it can be undone), never dropped silently
        if (!on) {
            endGrab(true)
            settleDraft()
        }
        editMode = on
        panel.visibility = if (on) View.VISIBLE else View.GONE
        cancelDraft()
        overlay.closeMenu()
        overlay.clearTarget()
        overlay.clearRing()
        btnHelp.visibility = if (on) View.VISIBLE else View.GONE
        pendingSpot = null
        autoEntered = false
        repeat = true
        hintUsed = false
        if (on) {
            if (!showEdits) setShowEdits(true)
            tool = handTool
            areaMode = AREA_BRUSH
            updateToolButton()
            if (!quiet) {
                // the way in: "what do you want to add?" (the map itself stays free: a tap on it closes the sheet)
                openSheet(-1)
                if (!harness && !prefs.getBoolean(KEY_COACH_DONE, false)) showCoach(0)
            }
        } else {
            select(null)
            sheetOpen = false
            scaleBar.visibility = View.VISIBLE
            sheet.visibility = View.GONE
            buildRow.visibility = View.GONE
            overlay.tapHint = false
            hideSnack()
            hideCoach(false)
            if (filter != 0) {
                filter = 0
                sceneKey = null
            }
        }
        host.onEditModeChanged(on)
        updateHint()
        updateOptions()
        updateMagnets()
        rebuild()
    }

    fun setShowEdits(show: Boolean) {
        if (switchEdits2.isChecked != show) switchEdits2.isChecked = show
        if (show == showEdits) return
        showEdits = show
        host.queueGl { it.showEdits = show }
        if (!show) select(null)
        updateHint()
        updateMagnets()
        rebuild()
    }

    /**
     * "Back" while something is in progress: closes the coach, the quick menu or the tool sheet, ends
     * the shape being drawn (kept when complete), or lets go of the selection.
     * @return false when there was nothing to end (the caller then leaves the edit mode).
     */
    fun onBack(): Boolean {
        if (coach != null) {
            hideCoach(true)
            return true
        }
        if (overlay.menuOpen) {
            closeMenu()
            return true
        }
        if (draftN > 0 && !painting) {
            settleDraft()
            updateOptions()
            updateHint()
            return true
        }
        if (sheetOpen) {
            if (sheetGroup >= 0) openSheet(-1) else showSheet(false)
            return true
        }
        if (selected != null) {
            select(null)
            return true
        }
        return false
    }

    /**
     * The shape made of taps that is still open: saved when it is complete (a polygon with three
     * corners, a line with two points), otherwise dropped - and the user is told which.
     */
    private fun settleDraft() {
        if (draftN == 0 || painting) {
            cancelDraft()
            return
        }
        val complete = when (tool.mode) {
            Mode.AREA -> areaMode == AREA_POLYGON && draftN >= 3
            Mode.LINE, Mode.PISTE -> draftN >= 2
            else -> false
        }
        if (complete) {
            finishShape()
        } else {
            snack(R.string.viewer_edit_draft_dropped)
        }
        cancelDraft()
    }

    /** One finger draws instead of panning (brush tools). */
    fun paintActive(): Boolean =
        editMode && showEdits && !sheetOpen && !overlay.menuOpen && ((tool.mode == Mode.AREA && areaMode != AREA_POLYGON) || tool.mode == Mode.PISTE)

    // ------------------------------------------------------------------ touch: taps

    /** A fingertip on the ground, metres: grows with the distance of the camera (about 21 dp on screen). */
    private fun tolerance(): Float = max(2.0, camera.goalDistance() * 0.035).toFloat()

    private fun groundZ(x: Float, y: Float): Float {
        var g = height.ground(x, y, 0)
        if (g.isNaN()) g = height.nearest(x, y)
        if (g.isNaN()) {
            val tgt = DoubleArray(3)
            camera.goalTarget(tgt)
            g = (tgt[2] / host.exaggeration() + host.z0()).toFloat()
        }
        return g
    }

    /** True when the row is drawn under the current "whose" filter. */
    private fun visible(e: MapEditEntity): Boolean = filter == 0 || (filter == 1) == (e.deviceId == host.ownId)

    fun onTap(px: Float, py: Float) {
        if (!editMode) return
        if (coach != null) {
            // (the guide is in front: a tap beside it puts it away, nothing lands on the map)
            hideCoach(true)
            return
        }
        if (overlay.menuOpen) {
            closeMenu()
            return
        }
        if (sheetOpen) {
            showSheet(false)
            return
        }
        val frame = host.frame()
        if (frame == null) {
            snack(R.string.viewer_edit_no_data)
            return
        }
        if (!showEdits) {
            snack(act.getString(R.string.viewer_edit_layer_off), R.string.viewer_edit_layer_show) { setShowEdits(true) }
            return
        }
        val hit = host.pickGround(px, py)
        if (hit == null) {
            snack(R.string.viewer_edit_no_ground)
            return
        }
        val x = hit[0]
        val y = hit[1]
        val tol = tolerance()
        val sel = selected
        val drafting = draftN > 0 && !painting
        if (!drafting) {
            // a tap ON something selects it, whatever tool is armed (with a placing tool only a tap right
            // on a single object does, so that things can still be put next to each other)
            val tight = tool.mode == Mode.POINT || tool.mode == Mode.LINE || (tool.mode == Mode.AREA && areaMode == AREA_POLYGON)
            var near = findNear(frame, x, y, if (tight) tol * 0.55f else tol) { visible(it) }
            if (tight && near != null && near.kind == EditKind.BUILDING) {
                // with something to place in the hand a building is only "touched" on its footprint (plus
                // a finger's edge): from far away its neighbourhood must stay free for the next object
                val b = BuildingSpec.fromRow(near)
                if (!b.covers(frame.east(near.lon).toFloat(), frame.north(near.lat).toFloat(), x, y, min(tol * 0.25f, 4f))) near = null
            }
            val take = when (tool.mode) {
                Mode.HAND -> near
                Mode.POINT -> near?.takeIf { EditKind.isPoint(it.kind) }
                // (a lift starts and ends AT stations: a tap on a station building is the end of the line, not a selection)
                Mode.LINE -> near?.takeIf {
                    EditKind.isPoint(it.kind) && it.kind != EditKind.STATION &&
                        !(it.kind == EditKind.BUILDING && EditMeta.parse(it.note).sub == BuildingType.STATION)
                }
                Mode.BUMP -> near?.takeIf { EditKind.isBump(it.kind) }
                Mode.AREA -> if (areaMode == AREA_POLYGON) near?.takeIf { EditKind.isPoint(it.kind) } else if (areaMode == AREA_ERASE) null else near
                Mode.PISTE -> near
            }
            if (take != null) {
                if (take.editId != sel?.editId) {
                    Ux.tick(panel)
                    // (a tree is a few pixels when the whole mountain is in view: go and look at what was touched)
                    revealRow(take)
                }
                select(take)
                return
            }
            if (tool.mode == Mode.HAND) {
                if (sel != null) select(null) else snack(R.string.viewer_edit_hint_hand_empty)
                return
            }
            if (tool.mode == Mode.BUMP && sel != null) {
                // a tap elsewhere only lets go of the one being shaped; the next tap makes a new one
                select(null)
                return
            }
        }
        if (!host.nearMap(x, y)) {
            // a tap on the empty background far from the mountain would make an invisible record
            snack(R.string.viewer_edit_off_map)
            return
        }
        hintUsed = true
        placeAt(frame, x, y, tol)
    }

    /** Puts what the armed tool makes at (x, y). */
    private fun placeAt(frame: Enu, x0: Float, y0: Float, tol: Float) {
        var x = x0
        var y = y0
        when (tool.mode) {
            Mode.HAND -> {}
            Mode.POINT -> {
                val t = tool
                var snapped = false
                var rot = Float.NaN
                if (t.kind == EditKind.STATION || (t.kind == EditKind.BUILDING && t.sub == BuildingType.STATION)) {
                    val s = snapToLift(x, y, tol)
                    if (s != null) {
                        x = s.x; y = s.y
                        snapped = true
                        rot = alongTrace(s)
                    }
                }
                val single = !repeat && singleShot(t)
                val e = placeObject(t, frame, x, y, rot, if (single) t else null)
                if (single) disarm()
                if (snapped) Ux.confirm(panel)
                if (t.kind == EditKind.NOTE) showDetails(e)
                updateHint()
            }
            Mode.BUMP -> placeObject(tool, frame, x, y)
            Mode.AREA -> if (areaMode == AREA_POLYGON) {
                // a tap on the first corner closes the polygon
                if (draftN >= 3 && hypot(x - draft[0], y - draft[1]) <= tol * 0.6f) finishShape() else addDraftPoint(x, y)
                updateHint()
            } else if (areaMode == AREA_BRUSH) {
                draftN = 0
                addDraftPoint(x, y)
                commitStroke(frame)
            }
            Mode.LINE -> {
                val s = snapToLift(x, y, tol)
                if (s != null) {
                    x = s.x; y = s.y
                    liftSnapped = true
                    Ux.confirm(panel)
                } else {
                    Ux.tick(panel)
                }
                if (draftN >= 1 && hypot(x - draft[draftN * 2 - 2], y - draft[draftN * 2 - 1]) < 8f) {
                    snack(R.string.viewer_edit_lift_too_short)
                    return
                }
                addDraftPoint(x, y)
                overlay.pop(x, y, groundZ(x, y))
                // bottom station, top station - done (bends and pylons are added later with the handles)
                if (draftN >= 2) finishShape()
                updateHint()
            }
            Mode.PISTE -> {
                Ux.tick(panel)
                addDraftPoint(x, y)
            }
        }
    }

    /**
     * One object of a point or height tool at (x, y); it stays selected so its handles are right there.
     * [rot]: the bearing a building should face (NaN = down the slope, towards whoever looks at it);
     * [again]: the tool that "one more" in the snackbar arms (a single-shot placement).
     */
    private fun placeObject(t: Tool, frame: Enu, x: Float, y: Float, rot: Float = Float.NaN, again: Tool? = null): MapEditEntity {
        val e = if (t.mode == Mode.BUMP) {
            val r = bumpRadius.toDouble()
            val h = min(bumpHeight, maxBumpHeight(bumpRadius)).toDouble()
            newRow(t.kind, frame, x, y, r, if (t.kind == EditKind.HILL) h else -h, "", "")
        } else if (t.kind == EditKind.BUILDING) {
            val base = buildSpecs[t.sub] ?: BuildingSpec.preset(t.sub)
            val spec = base.copy(type = t.sub, rotationDeg = if (rot.isNaN()) facing(x, y) else rot, name = "")
            spec.applyTo(newRow(t.kind, frame, x, y, null, null, "", ""))
        } else {
            val sub = if (t.kind == EditKind.STATION) stationRole else t.sub
            newRow(t.kind, frame, x, y, null, null, "", EditMeta(sub = sub).encode())
        }
        add(e, null, true, again)
        return e
    }

    /** Places [t] at a spot that was chosen before the tool was (quick menu, picker opened for a spot). */
    private fun placeChosen(t: Tool, frame: Enu, x0: Float, y0: Float) {
        var x = x0
        var y = y0
        var rot = Float.NaN
        if (t.kind == EditKind.BUILDING && t.sub == BuildingType.STATION) {
            val s = snapToLift(x, y, tolerance())
            if (s != null) {
                x = s.x; y = s.y
                rot = alongTrace(s)
            }
        }
        autoEntered = false
        hintUsed = true
        val e = placeObject(t, frame, x, y, rot, if (singleShot(t)) t else null)
        if (t.kind == EditKind.NOTE) showDetails(e)
        updateHint()
    }

    /** Lets go of a single-shot tool after it placed its object (which stays selected). */
    private fun disarm() {
        tool = handTool
        repeat = true
        updateToolButton()
        updateOptions()
        updateMagnets()
    }

    /** "One more": the tool is armed again and now stays armed. */
    private fun armAgain(t: Tool) {
        setTool(t)
        repeat = true
        updateHint()
    }

    /**
     * Which way a new building faces: down the slope when there is one (a chalet looks into the
     * valley), otherwise towards the camera, so that its front is what the user sees. Whole 5 degrees.
     */
    private fun facing(x: Float, y: Float): Float {
        val d = 12f
        val gx = groundZ(x + d, y) - groundZ(x - d, y)
        val gy = groundZ(x, y + d) - groundZ(x, y - d)
        val slope = hypot(gx, gy) / (2f * d)
        var deg = if (!slope.isNaN() && slope > 0.05f) {
            Math.toDegrees(kotlin.math.atan2(-gx.toDouble(), -gy.toDouble())).toFloat()
        } else {
            camera.currentHeading() + 180f
        }
        deg = (deg / 5f).roundToInt() * 5f
        deg %= 360f
        if (deg < 0f) deg += 360f
        return deg
    }

    /** The bearing from the end of a detected lift line that [hit] snapped to along that line (NaN when unknown). */
    private fun alongTrace(hit: EditSnap.Hit): Float {
        val p = host.liftTraces().getOrNull(hit.trace) ?: return Float.NaN
        val n = p.size / 3
        if (n < 2) return Float.NaN
        // from the nearer end towards the other one
        val d0 = hypot(hit.x - p[0], hit.y - p[1])
        val d1 = hypot(hit.x - p[(n - 1) * 3], hit.y - p[(n - 1) * 3 + 1])
        val from = if (d0 <= d1) 0 else n - 1
        val to = if (d0 <= d1) n - 1 else 0
        val deg = Math.toDegrees(kotlin.math.atan2((p[to * 3] - p[from * 3]).toDouble(), (p[to * 3 + 1] - p[from * 3 + 1]).toDouble())).toFloat()
        return if (deg < 0f) deg + 360f else deg
    }

    private fun snapToLift(x: Float, y: Float, tol: Float): EditSnap.Hit? {
        val traces = host.liftTraces()
        if (traces.isEmpty()) return null
        return EditSnap.toTraces(traces, 3, x, y, max(20f, tol * 1.1f))
    }

    // ------------------------------------------------------------------ touch: long press

    /**
     * The finger rests on the map. With the hand tool: "what is here?" - the quick menu opens around
     * the finger (slide to an item or lift and tap one). With a placing tool: the finger now steers the
     * exact spot under the magnifier and the object lands when it lifts.
     */
    fun holdStart(px: Float, py: Float): Boolean {
        if (coach != null) return false
        if (!editMode) {
            // a long press on the NORMAL map: "add something here" - the editor opens on its quick menu
            if (harness || !host.canQuickAdd()) return false
            host.frame() ?: return false
            val h0 = host.pickGround(px, py) ?: return false
            if (!host.nearMap(h0[0], h0[1])) return false
            setEditMode(true, true)
            if (!editMode) return false
            autoEntered = true
        }
        if (!editMode || !showEdits || sheetOpen || overlay.menuOpen || painting) return false
        if (paintActive()) return false
        val frame = host.frame() ?: return false
        val hit = host.pickGround(px, py) ?: return false
        val x = hit[0]
        val y = hit[1]
        if (!host.nearMap(x, y)) {
            snack(R.string.viewer_edit_off_map)
            return false
        }
        hintUsed = true
        overlay.tapHint = false
        if (tool.mode == Mode.HAND) {
            // a long press on something is just a (firm) way to select it. Coming from the normal map
            // ("add something here") only a press right on a thing that can be seen does that: with the
            // whole mountain in view nearly every spot is "near" some tree too small to see
            val fresh = autoEntered
            val near = findNear(frame, x, y, tolerance() * (if (fresh) 0.45f else 1f)) { visible(it) }?.takeIf { !fresh || seen(it) }
            if (near != null) {
                Ux.confirm(panel)
                autoEntered = false
                revealRow(near)
                select(near)
                return false
            }
            Ux.confirm(panel)
            openQuickMenu(px, py, x, y)
            holdMenu = true
            holdPlace = false
            holdMoved = false
            holdPx = px
            holdPy = py
            return true
        }
        Ux.confirm(panel)
        holdMenu = false
        holdPlace = true
        select(null)
        steer(px, py)
        return true
    }

    fun onHold(phase: Int, px: Float, py: Float) {
        if (holdMenu) {
            when (phase) {
                ViewerTouch.PAINT_MOVE -> {
                    // (an item may lie right under the resting finger when the ring had to move away
                    // from the edge of the screen: only a finger that travelled chooses)
                    if (hypot(px - holdPx, py - holdPy) > 16f * density) holdMoved = true
                    val i = if (holdMoved) overlay.menuHit(px, py) else -1
                    if (i != overlay.menuHighlight) {
                        overlay.menuHighlight = i
                        if (i >= 0) Ux.tick(panel)
                    }
                }
                ViewerTouch.PAINT_END -> {
                    holdMenu = false
                    val i = if (holdMoved) overlay.menuHit(px, py) else -1
                    // lifting on an item picks it; lifting where the finger pressed leaves the menu open for a tap
                    if (i >= 0) chooseMenu(i) else overlay.menuHighlight = -1
                }
                else -> {
                    holdMenu = false
                    closeMenu()
                }
            }
            return
        }
        if (!holdPlace) return
        when (phase) {
            ViewerTouch.PAINT_MOVE -> steer(px, py)
            ViewerTouch.PAINT_END -> {
                holdPlace = false
                overlay.clearTarget()
                val frame = host.frame() ?: return
                val hit = host.pickGround(px, py) ?: return
                if (!host.nearMap(hit[0], hit[1])) {
                    snack(R.string.viewer_edit_off_map)
                    return
                }
                placeAt(frame, hit[0], hit[1], tolerance())
            }
            else -> {
                holdPlace = false
                overlay.clearTarget()
            }
        }
    }

    /** The magnifier for the spot under a resting finger (snapped to a lift line when that applies). */
    private fun steer(px: Float, py: Float) {
        var tx = px
        var ty = py
        var snapped = false
        if (tool.mode == Mode.LINE || tool.kind == EditKind.STATION) {
            val hit = host.pickGround(px, py)
            if (hit != null) {
                val s = snapToLift(hit[0], hit[1], tolerance())
                if (s != null && overlay.projector?.project(s.x, s.y, groundZ(s.x, s.y), tmp) == true) {
                    tx = tmp[0]; ty = tmp[1]
                    snapped = true
                }
            }
        }
        if (snapped && !grabSnap) Ux.tick(panel)
        grabSnap = snapped
        overlay.setTarget(tx, ty, px, py, tool.icon, snapped)
    }

    private fun openQuickMenu(px: Float, py: Float, x: Float, y: Float) {
        menuX = x
        menuY = y
        // always the same ring, so that the thumb learns it: the things one drops on a spot, and "more"
        val list = ArrayList<Tool?>()
        for (id in QUICK_MENU) toolById(id)?.let { list.add(it) }
        list.add(null)
        menuTools = list
        select(null)
        locateBars()
        overlay.openMenu(
            px, py,
            menuTools.map { t ->
                if (t == null) EditOverlayView.MenuItem("more", "more", act.getString(R.string.viewer_edit_more), colText)
                else EditOverlayView.MenuItem(t.id, t.icon, act.getString(t.short), groupColor(t.group))
            },
        )
        hideSnack()
        updateHint()
    }

    /** Closes the quick menu without a choice. An editor that only opened for it (long press on the map) closes too. */
    private fun closeMenu() {
        overlay.closeMenu()
        if (autoEntered) {
            autoEntered = false
            setEditMode(false)
            return
        }
        updateHint()
    }

    private fun chooseMenu(i: Int) {
        if (i !in menuTools.indices) {
            closeMenu()
            return
        }
        val t = menuTools[i]
        overlay.closeMenu()
        autoEntered = false
        val frame = host.frame()
        if (frame == null) {
            updateHint()
            return
        }
        if (t == null) {
            // "more ...": the whole picker, for this very spot
            Ux.tick(panel)
            pendingSpot = floatArrayOf(menuX, menuY)
            openSheet(-1)
            return
        }
        Ux.confirm(panel)
        pushRecent(t)
        placeChosen(t, frame, menuX, menuY)
    }

    // ------------------------------------------------------------------ touch: handles

    /** A finger landed: true when it is on a handle of the selected object (or the quick menu is open). */
    fun grabStart(px: Float, py: Float): Boolean {
        if (!editMode) return false
        if (overlay.menuOpen) {
            grabMenu = true
            overlay.menuHighlight = overlay.menuHit(px, py)
            return true
        }
        if (sheetOpen || !showEdits) return false
        val s = selected ?: return false
        if (s.deviceId != host.ownId) return false
        val h = overlay.hitHandle(px, py) ?: return false
        if (!overlay.screenOf(h, tmp)) return false
        grab = h
        grabBefore = s
        // the handle keeps its place relative to the finger: nothing jumps when it is touched
        grabDx = tmp[0] - px
        grabDy = tmp[1] + h.lift - py
        grabPy0 = py
        grabX0 = h.x
        grabY0 = h.y
        grabH0 = when {
            EditKind.isBump(s.kind) -> EditConsensus.signedHeightOf(s)
            else -> (s.heightDeltaM ?: -valleyDepth.toDouble()).toFloat()
        }
        if (s.kind == EditKind.BUILDING) {
            val frame = host.frame()
            if (frame != null) {
                grabRot0 = BuildingSpec.fromRow(s).rotationDeg
                grabAng0 = Math.toDegrees(kotlin.math.atan2((h.x - frame.east(s.lon)), (h.y - frame.north(s.lat)))).toFloat()
            }
        }
        if (s.kind == EditKind.TREE || s.kind == EditKind.ROCK) {
            val frame = host.frame()
            if (frame != null) {
                grabSize0 = propSize(s)
                grabDist0 = max(0.5f, hypot(h.x - frame.east(s.lon).toFloat(), h.y - frame.north(s.lat).toFloat()))
            }
        }
        buildRow.visibility = View.GONE
        grabChanged = false
        grabSnap = false
        overlay.activeHandle = h
        overlay.handleLabel = null
        card.visibility = View.GONE
        hideSnack()
        Ux.tick(panel)
        overlay.invalidate()
        return true
    }

    fun onGrab(phase: Int, px: Float, py: Float) {
        if (grabMenu) {
            when (phase) {
                ViewerTouch.PAINT_MOVE -> overlay.menuHighlight = overlay.menuHit(px, py)
                ViewerTouch.PAINT_END -> {
                    grabMenu = false
                    val i = overlay.menuHit(px, py)
                    if (i >= 0) chooseMenu(i) else closeMenu()
                }
                else -> {
                    grabMenu = false
                    closeMenu()
                }
            }
            return
        }
        val h = grab ?: return
        when (phase) {
            ViewerTouch.PAINT_MOVE -> try {
                dragHandle(h, px, py)
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "handle drag failed", t)
            }
            ViewerTouch.PAINT_END -> endGrab(true)
            else -> endGrab(false)
        }
    }

    /** Ends a handle drag: [keep] saves what it did as one undo step, otherwise the object goes back. */
    private fun endGrab(keep: Boolean) {
        val h = grab ?: return
        val before = grabBefore
        grab = null
        grabBefore = null
        overlay.activeHandle = null
        overlay.clearTarget()
        val now = selected
        if (before != null && now != null && now.editId == before.editId && grabChanged) {
            if (keep) {
                val label = overlay.handleLabel
                apply(Op(before, now), true)
                snackUndo(label ?: act.getString(R.string.viewer_edit_changed))
                Ux.tick(panel)
            } else {
                replaceLocal(before)
            }
        }
        overlay.handleLabel = null
        if (h.type == EditOverlayView.H_HEIGHT || h.type == EditOverlayView.H_RADIUS) {
            // sizes of the next thing made with this tool follow the last one shaped
            val s = selected
            if (s != null && EditKind.isBump(s.kind)) {
                bumpHeight = abs(EditConsensus.signedHeightOf(s))
                bumpRadius = EditConsensus.radiusOf(s)
            }
            if (s != null && s.kind == EditKind.BUILDING) BuildingSpec.fromRow(s).let { buildSpecs[it.type] = it }
        }
        // (dropped under the panels, or grown over the edge of the screen: the camera makes room)
        if (keep && grabChanged) selected?.let { if (it.kind == EditKind.BUILDING || h.type == EditOverlayView.H_MOVE) revealRow(it) }
        refreshSelection()
    }

    /** Swaps the live copy of a row while it is being dragged (written to the database when the drag ends). */
    private fun replaceLocal(n: MapEditEntity) {
        rows = rows.map { if (it.editId == n.editId) n else it }
        selected = n
        localVersion++
        if (EditKind.isBump(n.kind)) {
            // the surface follows the handle at once (shader preview); the mesh catches up
            previewId = n.editId
            host.onOverlay(if (showEdits) merged.heights else HeightOverlay.EMPTY)
        }
        rebuild()
    }

    private fun dragHandle(h0: Handle, px: Float, py: Float) {
        var h = h0
        val frame = host.frame() ?: return
        val cur = selected ?: return
        val type = h.type
        var next: MapEditEntity? = null
        var label: String? = null
        if (type == EditOverlayView.H_HEIGHT) {
            // pixels of finger travel -> metres, by the scale of the picture at the object
            val gz = groundZ(h.x, h.y)
            var perM = 0f
            val pr = overlay.projector
            if (pr != null && pr.project(h.x, h.y, gz, tmp) && pr.project(h.x, h.y, gz + 10f, tmp2)) perM = abs(tmp2[1] - tmp[1]) / 10f
            val flat = 1f / max(0.01f, host.metresPerPx())
            perM = max(perM, flat * 0.5f)
            val up = (grabPy0 - py) / max(0.05f, perM)
            if (EditKind.isBump(cur.kind)) {
                val sign = if (grabH0 < 0f) -1f else 1f
                val limit = maxBumpHeight(EditConsensus.radiusOf(cur))
                val mag = EditSnap.nice((abs(grabH0) + up * sign).coerceIn(2f, limit))
                next = cur.copy(heightDeltaM = (mag * sign).toDouble())
                label = act.getString(if (sign > 0f) R.string.viewer_edit_height_up else R.string.viewer_edit_height_down, mag.roundToInt())
                // (a bump is never a needle: say how to get more instead of just stopping)
                if (abs(grabH0) + up * sign > limit + 3f) label += " · " + act.getString(R.string.viewer_edit_height_limit)
            } else {
                // the depth of a valley
                val mag = EditSnap.nice((abs(grabH0) - up).coerceIn(2f, 100f))
                valleyDepth = mag
                next = cur.copy(heightDeltaM = -mag.toDouble())
                label = act.getString(R.string.viewer_edit_height_down, mag.roundToInt())
            }
        } else {
            val tx = px + grabDx
            val ty = py + grabDy
            val hit = host.pickGround(tx, ty) ?: return
            var x = hit[0]
            var y = hit[1]
            if (!host.nearMap(x, y)) {
                overlay.handleLabel = act.getString(R.string.viewer_edit_off_map_short)
                overlay.invalidate()
                return
            }
            var snapped = false
            when (type) {
                EditOverlayView.H_MOVE -> {
                    if (cur.kind == EditKind.STATION) {
                        val s = snapToLift(x, y, tolerance())
                        if (s != null) {
                            x = s.x; y = s.y
                            snapped = true
                        }
                    }
                    // the handle sits on a reference point of the object: move the whole object by its travel
                    next = shifted(cur, frame, x - h.x, y - h.y)
                    val d = hypot(x - grabX0, y - grabY0)
                    label = act.getString(R.string.viewer_edit_moved_m, d.roundToInt())
                }
                EditOverlayView.H_ROTATE -> {
                    // the building turns with the finger around its middle, in steps of five degrees
                    val cx = frame.east(cur.lon).toFloat()
                    val cy = frame.north(cur.lat).toFloat()
                    if (hypot(x - cx, y - cy) < 0.5f) return
                    val ang = Math.toDegrees(kotlin.math.atan2((x - cx).toDouble(), (y - cy).toDouble())).toFloat()
                    var rot = (((grabRot0 + ang - grabAng0) / 5f).roundToInt() * 5f) % 360f
                    if (rot < 0f) rot += 360f
                    next = BuildingSpec.fromRow(cur).copy(rotationDeg = rot).applyTo(cur)
                    label = act.getString(R.string.viewer_edit_rotated, rot.roundToInt())
                }
                EditOverlayView.H_RADIUS -> {
                    if (cur.kind == EditKind.BUILDING) {
                        // the side walls (knob 0) or the back wall (knob 1) follow the finger; the middle stays
                        val s = BuildingSpec.fromRow(cur)
                        val dx = x - frame.east(cur.lon).toFloat()
                        val dy = y - frame.north(cur.lat).toFloat()
                        val v = if (h.index == 0) abs(dx * s.rightX() + dy * s.rightY()) else abs(dx * s.frontX() + dy * s.frontY())
                        val side = ((v * 2f) * 2f).roundToInt() / 2f
                        val n = (if (h.index == 0) s.copy(widthM = side) else s.copy(lengthM = side)).sanitized()
                        next = n.applyTo(cur)
                        label = act.getString(R.string.viewer_edit_size_m, sizeText(n.widthM), sizeText(n.lengthM))
                    } else if (cur.kind == EditKind.TREE || cur.kind == EditKind.ROCK) {
                        // the knob is pulled away from the object: it grows by as much as the finger went
                        val d = hypot(x - frame.east(cur.lon).toFloat(), y - frame.north(cur.lat).toFloat())
                        val rock = cur.kind == EditKind.ROCK
                        val raw = (grabSize0 * d / grabDist0).coerceIn(if (rock) 1f else 3f, if (rock) 30f else 45f)
                        val size = (raw * 2f).roundToInt() / 2f
                        next = cur.copy(radiusM = size.toDouble())
                        label = act.getString(R.string.viewer_edit_prop_size, sizeText(size))
                    } else if (EditKind.isBump(cur.kind)) {
                        val cx = frame.east(cur.lon).toFloat()
                        val cy = frame.north(cur.lat).toFloat()
                        val r = EditSnap.nice(hypot(x - cx, y - cy).coerceIn(10f, 500f))
                        val hgt = EditConsensus.signedHeightOf(cur)
                        val lim = maxBumpHeight(r)
                        next = cur.copy(radiusM = r.toDouble(), heightDeltaM = (if (abs(hgt) > lim) (if (hgt < 0f) -lim else lim) else hgt).toDouble())
                        label = act.getString(R.string.viewer_edit_radius, (r * 2f).roundToInt())
                    } else {
                        val s = EditConsensus.shapeOf(cur, frame) ?: return
                        val lo = if (cur.kind == EditKind.PISTE) 4f else 2f
                        val hi = if (cur.kind == EditKind.PISTE) 40f else 120f
                        val r = EditSnap.nice(s.lineDist(x, y).coerceIn(lo, hi))
                        next = cur.copy(radiusM = r.toDouble())
                        label = act.getString(R.string.viewer_edit_radius, (r * 2f).roundToInt())
                    }
                }
                EditOverlayView.H_MID, EditOverlayView.H_VERTEX -> {
                    var pts = GeoCodec.toLocal(frame, cur.geometry)
                    var index = h.index
                    if (type == EditOverlayView.H_MID) {
                        // dragging the "+" between two corners makes a new corner there
                        pts = StrokeOps.insertCorner(pts, h.index, x, y)
                        index = h.index + 1
                    }
                    if (index < 0 || index * 2 + 1 >= pts.size) return
                    if (cur.kind == EditKind.LIFT) {
                        val s = snapToLift(x, y, tolerance())
                        if (s != null) {
                            x = s.x; y = s.y
                            snapped = true
                        }
                    }
                    pts[index * 2] = x
                    pts[index * 2 + 1] = y
                    next = withGeometry(cur, frame, pts)
                    if (type == EditOverlayView.H_MID) {
                        // from now on the finger holds that new corner
                        h = Handle(EditOverlayView.H_VERTEX, index, x, y, groundZ(x, y))
                        grab = h
                    }
                    label = null
                }
            }
            if (snapped && !grabSnap) Ux.confirm(panel)
            grabSnap = snapped
            // the exact spot, magnified next to the finger
            if (overlay.projector?.project(x, y, groundZ(x, y), tmp) == true) {
                val icon = if (type == EditOverlayView.H_MOVE && EditKind.isPoint(cur.kind)) EditIcons.key(cur.kind, EditMeta.parse(cur.note).sub) else null
                // (a building is its own cursor: no magnifier over it)
                if (type != EditOverlayView.H_RADIUS && type != EditOverlayView.H_ROTATE && cur.kind != EditKind.BUILDING) {
                    overlay.setTarget(tmp[0], tmp[1], px, py, icon, snapped)
                }
            }
        }
        val n = next ?: return
        if (n == cur) return
        grabChanged = true
        replaceLocal(n)
        // the handles follow in the same frame (the 3D object a moment later)
        val list = buildHandles(n)
        val active = list.firstOrNull { it.type == h.type && it.index == h.index } ?: h
        grab = active
        overlay.activeHandle = active
        overlay.handleLabel = label
        overlay.handles = list
    }

    /** The size of a single tree (its height) or rock (its width) in metres. */
    private fun propSize(e: MapEditEntity): Float {
        val s = EditConsensus.propSizeOf(e)
        return if (s > 0f) s else if (e.kind == EditKind.ROCK) EditModel.ROCK_M else EditModel.TREE_M
    }

    private fun sizeText(v: Float): String = if (v == kotlin.math.floor(v)) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

    /** The row moved by (dx, dy) metres; a shape moves as a whole. */
    private fun shifted(e: MapEditEntity, frame: Enu, dx: Float, dy: Float): MapEditEntity {
        val ox = frame.east(e.lon).toFloat()
        val oy = frame.north(e.lat).toFloat()
        var geometry = e.geometry
        // (the geometry of a building is its description, not a list of points)
        if (geometry.isNotEmpty() && e.kind != EditKind.BUILDING) {
            val pts = GeoCodec.toLocal(frame, geometry)
            var i = 0
            while (i + 1 < pts.size) {
                pts[i] += dx
                pts[i + 1] += dy
                i += 2
            }
            geometry = GeoCodec.fromLocal(frame, pts)
        }
        return e.copy(lat = frame.lat((oy + dy).toDouble()), lon = frame.lon((ox + dx).toDouble()), geometry = geometry)
    }

    /** The row with new corner points (its reference point follows: first point of a line, centre of an area). */
    private fun withGeometry(e: MapEditEntity, frame: Enu, pts: FloatArray): MapEditEntity {
        var rx = pts[0]
        var ry = pts[1]
        if (e.kind == EditKind.AREA) {
            val s = Shape(pts, (e.radiusM ?: 0.0).toFloat())
            rx = s.centreX(); ry = s.centreY()
        }
        return e.copy(lat = frame.lat(ry.toDouble()), lon = frame.lon(rx.toDouble()), geometry = GeoCodec.fromLocal(frame, pts))
    }

    /** The middle of a polyline by length, and the direction of the line there. out: x, y, dirX, dirY */
    private fun midOf(pts: FloatArray, out: FloatArray) {
        val n = pts.size / 2
        out[0] = pts[0]; out[1] = pts[1]; out[2] = 1f; out[3] = 0f
        if (n < 2) return
        val half = StrokeOps.length(pts, n) / 2f
        var run = 0f
        for (i in 1 until n) {
            val dx = pts[i * 2] - pts[i * 2 - 2]
            val dy = pts[i * 2 + 1] - pts[i * 2 - 1]
            val len = hypot(dx, dy)
            if (run + len >= half && len > 1e-3f) {
                val u = (half - run) / len
                out[0] = pts[i * 2 - 2] + dx * u
                out[1] = pts[i * 2 - 1] + dy * u
                out[2] = dx / len
                out[3] = dy / len
                return
            }
            run += len
        }
    }

    /** The handles of one of my rows (none for somebody else's: that one can only be voted on). */
    private fun buildHandles(e: MapEditEntity): List<Handle> {
        if (e.deviceId != host.ownId) return emptyList()
        val frame = host.frame() ?: return emptyList()
        val out = ArrayList<Handle>()
        val x = frame.east(e.lon).toFloat()
        val y = frame.north(e.lat).toFloat()
        val head = Math.toRadians(camera.currentHeading().toDouble())
        val rx = cos(head).toFloat()
        val ry = -sin(head).toFloat()
        val lift = 78f * density
        try {
            when {
                EditKind.isBump(e.kind) -> {
                    val r = EditConsensus.radiusOf(e)
                    out.add(Handle(EditOverlayView.H_MOVE, 0, x, y, groundZ(x, y)))
                    out.add(Handle(EditOverlayView.H_RADIUS, 0, x + rx * r, y + ry * r, groundZ(x + rx * r, y + ry * r)))
                    out.add(Handle(EditOverlayView.H_HEIGHT, 0, x, y, groundZ(x, y), lift))
                }
                e.kind == EditKind.AREA || e.kind == EditKind.PISTE || e.kind == EditKind.LIFT -> {
                    val pts = GeoCodec.toLocal(frame, e.geometry)
                    val n = pts.size / 2
                    if (n == 0) return out
                    val polygon = e.kind == EditKind.AREA && (e.radiusM ?: 0.0) <= 0.0
                    if (polygon || e.kind == EditKind.LIFT) {
                        if (polygon) {
                            var cx = 0f
                            var cy = 0f
                            for (i in 0 until n) {
                                cx += pts[i * 2]; cy += pts[i * 2 + 1]
                            }
                            cx /= n; cy /= n
                            out.add(Handle(EditOverlayView.H_MOVE, 0, cx, cy, groundZ(cx, cy)))
                        }
                        if (n <= MAX_CORNER_HANDLES) {
                            for (i in 0 until n) out.add(Handle(EditOverlayView.H_VERTEX, i, pts[i * 2], pts[i * 2 + 1], groundZ(pts[i * 2], pts[i * 2 + 1])))
                            val last = if (polygon) n else n - 1
                            for (i in 0 until last) {
                                val j = (i + 1) % n
                                val mx = (pts[i * 2] + pts[j * 2]) / 2f
                                val my = (pts[i * 2 + 1] + pts[j * 2 + 1]) / 2f
                                out.add(Handle(EditOverlayView.H_MID, i, mx, my, groundZ(mx, my)))
                            }
                        }
                    } else {
                        // a brush stroke: move it by its middle, widen it by the knob on its edge
                        val m = FloatArray(4)
                        midOf(pts, m)
                        val r = max(2f, (e.radiusM ?: EditConsensus.DEFAULT_PISTE_HALF_M.toDouble()).toFloat())
                        out.add(Handle(EditOverlayView.H_MOVE, 0, m[0], m[1], groundZ(m[0], m[1])))
                        // (on the side of the line that faces "screen right")
                        var nx = m[3]
                        var ny = -m[2]
                        if (nx * rx + ny * ry < 0f) {
                            nx = -nx; ny = -ny
                        }
                        out.add(Handle(EditOverlayView.H_RADIUS, 0, m[0] + nx * r, m[1] + ny * r, groundZ(m[0] + nx * r, m[1] + ny * r)))
                        if (e.kind == EditKind.AREA && EditMeta.parse(e.note).sub == AreaSub.VALLEY) {
                            out.add(Handle(EditOverlayView.H_HEIGHT, 0, m[0], m[1], groundZ(m[0], m[1]), lift))
                        }
                    }
                }
                e.kind == EditKind.BUILDING -> {
                    // move: in front of the door; width: the right wall; length: the back wall;
                    // turn: off the front-left corner
                    val s = BuildingSpec.fromRow(e)
                    val fx = s.frontX(); val fy = s.frontY()
                    val sx = s.rightX(); val sy = s.rightY()
                    val hw = s.widthM / 2f
                    val hl = s.lengthM / 2f
                    val out2 = max(3f, min(8f, host.metresPerPx() * 30f * density))
                    fun at(type: Int, index: Int, px: Float, py: Float) = out.add(Handle(type, index, px, py, groundZ(px, py)))
                    at(EditOverlayView.H_MOVE, 0, x + fx * (hl + out2), y + fy * (hl + out2))
                    at(EditOverlayView.H_RADIUS, 0, x + sx * hw, y + sy * hw)
                    at(EditOverlayView.H_RADIUS, 1, x - fx * hl, y - fy * hl)
                    at(EditOverlayView.H_ROTATE, 0, x - sx * (hw + out2) + fx * (hl + out2), y - sy * (hw + out2) + fy * (hl + out2))
                }
                // a single object: the grip hangs just under its foot, so the object itself stays in view
                else -> {
                    out.add(Handle(EditOverlayView.H_MOVE, 0, x, y, groundZ(x, y), -22f * density))
                    // (not while the tree / rock tool is still in the hand: the knob would swallow the tap
                    // that puts the next one right beside this one)
                    val placing = tool !== handTool && tool.mode == Mode.POINT && repeat
                    if ((e.kind == EditKind.TREE || e.kind == EditKind.ROCK) && !placing) {
                        // a tree and a rock can be made bigger or smaller: a knob beside it, never on top of the grip
                        // (close to the thing it belongs to: just outside its ring, and far enough from the grip under it)
                        val d = max(propSize(e) * 0.5f, host.metresPerPx() * 36f * density)
                        out.add(Handle(EditOverlayView.H_RADIUS, 0, x + rx * d, y + ry * d, groundZ(x + rx * d, y + ry * d)))
                    }
                }
            }
        } catch (t: Throwable) {
            EditConsensus.badRecord(e.editId, t)
        }
        return out
    }

    // ------------------------------------------------------------------ touch: painting

    fun onPaint(phase: Int, px: Float, py: Float) {
        val frame = host.frame() ?: return
        when (phase) {
            ViewerTouch.PAINT_START -> {
                draftN = 0
                painting = true
                erasing = tool.mode == Mode.AREA && areaMode == AREA_ERASE
                select(null)
                hideSnack()
                val head = Math.toRadians(camera.currentHeading().toDouble())
                overlay.rightX = cos(head).toFloat()
                overlay.rightY = -sin(head).toFloat()
                val hit = host.pickGround(px, py)
                if (hit != null) {
                    if (host.nearMap(hit[0], hit[1])) {
                        addDraftPoint(hit[0], hit[1])
                        overlay.setRing(hit[0], hit[1], hit[2], sliderRadius.value, erasing)
                    } else {
                        painting = false
                        snack(R.string.viewer_edit_off_map)
                    }
                }
            }

            ViewerTouch.PAINT_MOVE -> {
                if (!painting) return
                val hit = host.pickGround(px, py) ?: return
                if (!host.nearMap(hit[0], hit[1])) return
                overlay.setRing(hit[0], hit[1], hit[2], sliderRadius.value, erasing)
                val step = max(1.5f, tolerance() * 0.12f)
                if (draftN > 0 && hypot(hit[0] - draft[draftN * 2 - 2], hit[1] - draft[draftN * 2 - 1]) < step) return
                if (draftN >= MAX_STROKE_POINTS) return
                addDraftPoint(hit[0], hit[1])
            }

            ViewerTouch.PAINT_END -> {
                overlay.clearRing()
                if (!painting) return
                painting = false
                if (draftN >= 1) {
                    if (erasing) commitErase(frame) else commitStroke(frame)
                } else {
                    cancelDraft()
                }
                updateOptions()
            }

            else -> {
                overlay.clearRing()
                painting = false
                cancelDraft()
            }
        }
    }

    private fun addDraftPoint(x: Float, y: Float) {
        if (draftN * 2 + 2 > draft.size) draft = draft.copyOf(draft.size * 2)
        draft[draftN * 2] = x
        draft[draftN * 2 + 1] = y
        draftN++
        updateUndoButtons()
        if (painting) {
            // at most one rebuild of the stroke per frame, however many samples the screen delivers
            if (!draftPosted) {
                draftPosted = true
                main.post {
                    draftPosted = false
                    if (painting) updateDraft()
                }
            }
        } else {
            updateDraft()
            updateOptions()
        }
    }

    private fun cancelDraft() {
        if (draftN == 0 && !painting) return
        draftN = 0
        painting = false
        liftSnapped = false
        updateDraft()
        updateUndoButtons()
    }

    private fun currentBrush(): Float = when {
        tool.mode == Mode.PISTE -> if (painting) sliderRadius.value else 0f
        tool.mode == Mode.AREA && areaMode != AREA_POLYGON -> sliderRadius.value
        else -> 0f
    }

    private fun draftColor(): FloatArray = when {
        erasing -> floatArrayOf(1f, 0.42f, 0.42f)
        tool.mode == Mode.PISTE -> EditModel.pisteColor(difficulty)
        tool.mode == Mode.LINE -> EditModel.liftColor(tool.sub)
        tool.mode == Mode.AREA -> EditModel.areaColor(tool.sub)
        else -> floatArrayOf(1f, 0.22f, 0.62f)
    }

    private fun updateDraft() {
        val d = if (draftN == 0) {
            EditModel.NO_DRAFT
        } else {
            try {
                EditModel.draft(height, groundZ(draft[0], draft[1]), draft, draftN, currentBrush(), tool.mode == Mode.AREA && areaMode == AREA_POLYGON, draftColor())
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "draft mesh failed", t)
                EditModel.NO_DRAFT
            }
        }
        draftHeld = false
        host.queueGl { it.setDraft(d) }
        // the corners of a shape made of taps, as dots that are easy to hit ("tap the first one to close")
        if (draftN > 0 && !painting && currentBrush() <= 0f) {
            val dots = FloatArray(draftN * 3)
            for (i in 0 until draftN) {
                dots[i * 3] = draft[i * 2]
                dots[i * 3 + 1] = draft[i * 2 + 1]
                dots[i * 3 + 2] = groundZ(draft[i * 2], draft[i * 2 + 1])
            }
            overlay.draftDots = dots
        } else if (overlay.draftDots != null) {
            overlay.draftDots = null
        }
    }

    /** The finger lifted: the painted stroke becomes an area or a piste. */
    private fun commitStroke(frame: Enu) {
        val radius = sliderRadius.value
        var pts = distinct(Shape.simplify(draft, draftN, max(0.8f, radius * 0.12f)), false)
        val n = pts.size / 2
        val own = host.ownId
        if (tool.mode == Mode.PISTE) {
            if (n < 2) {
                cancelDraft()
                return
            }
            pisteHalf = radius
            // the magnet: where runs were recorded, the line settles on their centre
            val moved = IntArray(1)
            val dense = StrokeOps.resample(pts, n, 12f)
            val snapped = EditSnap.toRidge(dense, dense.size / 2, 18f, 3f, 0.25f, { x, y -> host.pisteField(x, y) }, moved)
            if (moved[0] > 0) pts = distinct(Shape.simplify(snapped, snapped.size / 2, 1.5f), false)
            val e = newRow(EditKind.PISTE, frame, pts[0], pts[1], radius.toDouble(), null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = difficulty).encode())
            holdDraft()
            add(e, if (moved[0] > 0) act.getString(R.string.viewer_edit_added_snapped, nameOf(e)) else null, false)
            if (moved[0] > 0) Ux.confirm(panel)
            return
        }
        if (tool.sub == AreaSub.STREAM) streamRadius = radius else brushRadius = radius
        val depth = if (tool.sub == AreaSub.VALLEY) -valleyDepth.toDouble() else null
        val meta = EditMeta(sub = tool.sub).encode()
        // a loop that came back to its start means "all of this": one filled shape
        if (tool.sub != AreaSub.STREAM && StrokeOps.closesLoop(pts, n, radius)) {
            val poly = distinct(StrokeOps.loopPolygon(pts, n, radius), true)
            if (poly.size >= 6) {
                val shape = Shape(poly, 0f)
                val e = newRow(EditKind.AREA, frame, shape.centreX(), shape.centreY(), null, depth, GeoCodec.fromLocal(frame, poly), meta)
                holdDraft()
                add(e, act.getString(R.string.viewer_edit_filled, nameOf(e)), false)
                return
            }
        }
        // my own strokes of this kind: painting over one adds nothing, touching the end of one extends it
        val mine = rows.filter {
            it.deviceId == own && it.kind == EditKind.AREA && (it.radiusM ?: 0.0) > 0.0 && EditMeta.parse(it.note).sub == tool.sub
        }
        val minePolys = rows.filter {
            it.deviceId == own && it.kind == EditKind.AREA && (it.radiusM ?: 0.0) <= 0.0 && EditMeta.parse(it.note).sub == tool.sub
        }
        for (o in mine + minePolys) {
            val s = EditConsensus.shapeOf(o, frame) ?: continue
            if (StrokeOps.covered(pts, n, radius, s)) {
                draftN = 0
                updateDraft()
                snack(act.getString(R.string.viewer_edit_already, nameOf(o)))
                return
            }
        }
        for (o in mine) {
            val r = (o.radiusM ?: 0.0).toFloat()
            if (abs(r - radius) > max(r, radius) * 0.3f) continue
            val old = GeoCodec.toLocal(frame, o.geometry)
            val joined = StrokeOps.join(old, pts, max(r, radius) * 1.3f, MAX_STROKE_POINTS) ?: continue
            val all = distinct(Shape.simplify(joined, joined.size / 2, max(0.8f, r * 0.12f)), false)
            val next = withGeometry(o, frame, all)
            holdDraft()
            apply(Op(o, next), true)
            Ux.tick(panel)
            snackUndo(act.getString(R.string.viewer_edit_joined, nameOf(o)))
            return
        }
        val shape = Shape(pts, radius)
        val e = newRow(EditKind.AREA, frame, shape.centreX(), shape.centreY(), radius.toDouble(), depth, GeoCodec.fromLocal(frame, pts), meta)
        holdDraft()
        add(e, null, false)
    }

    /** The stroke just painted stays on screen until the rebuilt scene (which contains it) is there. */
    private fun holdDraft() {
        draftN = 0
        draftHeld = true
        overlay.draftDots = null
    }

    /** The eraser lifted: every brush stroke of mine of this kind it went over is cut (one undo step). */
    private fun commitErase(frame: Enu) {
        val er = sliderRadius.value
        val path = draft.copyOf(draftN * 2)
        val n = draftN
        draftN = 0
        erasing = false
        updateDraft()
        val own = host.ownId
        val changes = ArrayList<Change>()
        for (o in rows) {
            if (o.deviceId != own || o.kind != EditKind.AREA || EditMeta.parse(o.note).sub != tool.sub) continue
            val r = (o.radiusM ?: 0.0).toFloat()
            if (r <= 0f) {
                // a filled shape cannot be nibbled at: it goes when the eraser starts inside it
                val s = EditConsensus.shapeOf(o, frame) ?: continue
                if (s.contains(path[0], path[1])) changes.add(Change(o, o.copy(deleted = true)))
                continue
            }
            val pieces = StrokeOps.erase(GeoCodec.toLocal(frame, o.geometry), r, path, n, er) ?: continue
            val keep = pieces.filter { it.size >= 2 }
            if (keep.isEmpty()) {
                changes.add(Change(o, o.copy(deleted = true)))
                continue
            }
            changes.add(Change(o, withGeometry(o, frame, keep[0])))
            for (k in 1 until keep.size) {
                val s = Shape(keep[k], r)
                changes.add(Change(null, newRow(EditKind.AREA, frame, s.centreX(), s.centreY(), o.radiusM, o.heightDeltaM, GeoCodec.fromLocal(frame, keep[k]), o.note)))
            }
        }
        if (changes.isEmpty()) {
            snack(act.getString(R.string.viewer_edit_erase_nothing, act.getString(tool.label)))
            return
        }
        apply(Op(changes), true)
        Ux.tick(panel)
        snackUndo(act.getString(R.string.viewer_edit_erased))
    }

    /** "Close shape" / "finish line": the tapped corners become a polygon area, a lift or a piste. */
    private fun finishShape() {
        val frame = host.frame() ?: return
        val pts = distinct(draft.copyOf(draftN * 2), tool.mode == Mode.AREA)
        val e: MapEditEntity
        var text: String? = null
        when (tool.mode) {
            Mode.AREA -> {
                if (pts.size < 6) {
                    snack(R.string.viewer_edit_shape_need3)
                    return
                }
                val shape = Shape(pts, 0f)
                val depth = if (tool.sub == AreaSub.VALLEY) -valleyDepth.toDouble() else null
                e = newRow(EditKind.AREA, frame, shape.centreX(), shape.centreY(), null, depth, GeoCodec.fromLocal(frame, pts), EditMeta(sub = tool.sub).encode())
            }
            Mode.LINE, Mode.PISTE -> {
                if (pts.size < 4) {
                    snack(R.string.viewer_edit_line_need2)
                    return
                }
                e = if (tool.mode == Mode.LINE) {
                    newRow(EditKind.LIFT, frame, pts[0], pts[1], null, null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = tool.sub).encode())
                } else {
                    newRow(EditKind.PISTE, frame, pts[0], pts[1], sliderRadius.value.toDouble(), null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = difficulty).encode())
                }
                if (tool.mode == Mode.LINE && liftSnapped) text = act.getString(R.string.viewer_edit_added_snapped, nameOf(e))
            }
            else -> return
        }
        liftSnapped = false
        holdDraft()
        add(e, text)
        updateOptions()
        updateHint()
    }

    /**
     * The points without those that (nearly) coincide with the one before them ([closed]: also the last
     * with the first): two taps on the same spot are one corner, not a shape of zero length.
     */
    private fun distinct(pts: FloatArray, closed: Boolean): FloatArray {
        val n = pts.size / 2
        val out = FloatArray(pts.size)
        var m = 0
        for (i in 0 until n) {
            val x = pts[i * 2]
            val y = pts[i * 2 + 1]
            if (m > 0 && hypot(x - out[m * 2 - 2], y - out[m * 2 - 1]) < MIN_POINT_GAP_M) continue
            out[m * 2] = x
            out[m * 2 + 1] = y
            m++
        }
        if (closed && m > 1 && hypot(out[0] - out[m * 2 - 2], out[1] - out[m * 2 - 1]) < MIN_POINT_GAP_M) m--
        return out.copyOf(m * 2)
    }

    /** A bump is never a needle: its height is limited by its width. */
    private fun maxBumpHeight(radius: Float): Float = max(4f, radius * 0.6f)

    /** [EditConsensus.findNear] over the current rows, with the decoded shapes cached between taps. */
    private fun findNear(frame: Enu, x: Float, y: Float, tol: Float, filter: ((MapEditEntity) -> Boolean)?): MapEditEntity? {
        if (shapeCache.size > rows.size * 2 + 64) shapeCache.clear()
        val shapes = { e: MapEditEntity ->
            val c = shapeCache[e.editId]
            if (c != null && c.row === e && c.frame === frame) {
                c.shape
            } else {
                val s = EditConsensus.shapeOf(e, frame)
                shapeCache[e.editId] = ShapeEntry(e, frame, s)
                s
            }
        }
        return EditConsensus.findNear(rows, frame, x, y, tol, shapes, filter)
    }

    // ------------------------------------------------------------------ rows

    private fun newRow(kind: String, frame: Enu, x: Float, y: Float, radiusM: Double?, heightM: Double?, geometry: String, note: String): MapEditEntity =
        MapEditEntity(
            editId = UUID.randomUUID().toString(),
            deviceId = host.ownId,
            timeMs = System.currentTimeMillis(),
            kind = kind,
            lat = frame.lat(y.toDouble()),
            lon = frame.lon(x.toDouble()),
            radiusM = radiusM,
            heightDeltaM = heightM,
            geometry = geometry,
            note = note,
        )

    /**
     * A new row of mine: saved, popped, selected with its handles, shown (the camera flies in when it
     * would be too small to see) and announced: "added: house - one more - undo".
     */
    private fun add(e: MapEditEntity, text: String? = null, grab: Boolean = true, again: Tool? = null) {
        apply(Op(null, e), true)
        val frame = host.frame()
        if (frame != null) {
            val x = frame.east(e.lon).toFloat()
            val y = frame.north(e.lat).toFloat()
            if (EditKind.isPoint(e.kind) || EditKind.isBump(e.kind)) {
                overlay.pop(x, y, groundZ(x, y))
                // A tree or a rock with its tool still in the hand: the next one follows somewhere else on
                // the slope, so the view stays exactly as it is (tree, tree, tree along a run). From afar
                // the new tree shows as its green dot. A house, a place: placed once, the camera goes to it.
                val more = again == null && (e.kind == EditKind.TREE || e.kind == EditKind.ROCK) && tool.kind == e.kind
                if (grab && !more) revealRow(e)
            }
        }
        Ux.tick(panel)
        // what was just made is selected: its handles are right there to adjust it (not after a brush
        // stroke: there the next stroke follows, and a tap on the paint selects it when wanted)
        if (grab) select(rows.firstOrNull { it.editId == e.editId })
        val said = text ?: act.getString(R.string.viewer_edit_added, nameOf(e))
        if (again != null) {
            snack(said, R.string.viewer_edit_undo_short, R.string.viewer_edit_another, { armAgain(again) }) { undo() }
        } else {
            snackUndo(said)
        }
    }

    /** How big the thing of a row stands in the world, metres (0 = a marker of constant size on screen). */
    private fun worldSize(e: MapEditEntity): Float = when (e.kind) {
        EditKind.BUILDING -> BuildingSpec.fromRow(e).let { max(max(it.widthM, it.lengthM), it.heightM) }
        EditKind.TREE -> propSize(e)
        EditKind.ROCK -> propSize(e) * 1.8f
        EditKind.PYLON, EditKind.STATION -> EditModel.PYLON_M
        else -> 0f
    }

    /** True when the thing of a row is big enough on screen to be recognised (markers always are). */
    private fun seen(e: MapEditEntity): Boolean {
        val size = worldSize(e)
        return size <= 0f || size / max(0.001f, host.metresPerPx()) >= 14f * density
    }

    /**
     * Brings an object of true size into view: the camera flies in until it can be seen and grabbed, and
     * moves over it when it stands under the panels of the editor.
     */
    private fun revealRow(e: MapEditEntity) {
        if (harness) return
        val frame = host.frame() ?: return
        val size = worldSize(e)
        if (size <= 0f) return
        host.reveal(frame.east(e.lon).toFloat(), frame.north(e.lat).toFloat(), size, if (e.kind == EditKind.BUILDING) 150f else 64f)
    }

    /**
     * Applies one step: for every change puts "after" in place of "before" (a deleted or missing
     * "after" removes the row), writes it to the database with a fresh time and, when [record] is set,
     * remembers the step for undo.
     */
    private fun apply(op: Op, record: Boolean) {
        val now = System.currentTimeMillis()
        val map = LinkedHashMap<String, MapEditEntity>(rows.size * 2)
        for (r in rows) map[r.editId] = r
        var sel = selected
        for (c in op.changes) {
            val id = (c.after ?: c.before ?: continue).editId
            val after = c.after
            val stored: MapEditEntity
            if (after == null || after.deleted) {
                stored = (after ?: c.before!!).copy(deleted = true, timeMs = now)
                map.remove(id)
                if (sel?.editId == id) sel = null
            } else {
                stored = after.copy(deleted = false, timeMs = now)
                map[id] = stored
                if (sel?.editId == id) sel = stored
            }
            if (EditKind.isBump(stored.kind)) previewId = id
            persist(stored)
        }
        rows = ArrayList(map.values)
        if (record) {
            undoStack.add(op)
            if (undoStack.size > 200) undoStack.removeAt(0)
            redoStack.clear()
        }
        localVersion++
        if (sel == null && selected != null) select(null) else selected = sel
        updateUndoButtons()
        refreshSelection()
        rebuild()
    }

    private fun updateUndoButtons() {
        btnUndo.isEnabled = undoStack.isNotEmpty() || draftN > 0
        btnRedo.isEnabled = redoStack.isNotEmpty()
        btnUndo.alpha = if (btnUndo.isEnabled) 1f else 0.3f
        btnRedo.alpha = if (btnRedo.isEnabled) 1f else 0.3f
    }

    private fun undo() {
        Ux.tick(panel)
        if (draftN > 0 && !painting) {
            // first undo what is being drawn
            draftN--
            updateDraft()
            updateOptions()
            updateHint()
            updateUndoButtons()
            return
        }
        if (undoStack.isEmpty()) return
        val op = undoStack.removeAt(undoStack.size - 1)
        redoStack.add(op)
        apply(Op(op.changes.asReversed().map { Change(it.after, it.before ?: it.after!!.copy(deleted = true)) }), false)
        snack(act.getString(R.string.viewer_edit_undone), R.string.viewer_edit_redo_short) { redo() }
    }

    private fun redo() {
        Ux.tick(panel)
        if (redoStack.isEmpty()) return
        val op = redoStack.removeAt(redoStack.size - 1)
        undoStack.add(op)
        apply(Op(op.changes.map { Change(it.before, it.after ?: it.before!!.copy(deleted = true)) }), false)
        snack(act.getString(R.string.viewer_edit_redone), R.string.viewer_edit_undo_short) { undo() }
    }

    /** Writes one row (new row id every time, so id-cursor based sync picks the change up). */
    private fun persist(e: MapEditEntity) {
        val row = e.copy(id = 0)
        val ok = host.runEdit {
            try {
                AppDatabase.get(app).mapEdits().upsert(row)
                try {
                    SyncEngine.kick(app)
                } catch (_: Throwable) {
                }
            } catch (t: Throwable) {
                EventLog.error(app, "EditController.persist", t)
                main.post { toast(R.string.viewer_edit_failed) }
            }
        }
        if (!ok) toast(R.string.viewer_edit_failed)
    }

    /** Re-reads all active rows (mine and other authors', e.g. after an import or a sync pull). */
    fun reload() {
        val version = localVersion
        host.runEdit {
            val list: List<MapEditEntity>
            val names = HashMap<String, String>()
            try {
                val db = AppDatabase.get(app)
                list = db.mapEdits().allActive()
                for (d in db.devices().all()) if (d.nickname.isNotBlank()) names[d.deviceId] = d.nickname
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "map edits load failed", t)
                return@runEdit
            }
            main.post {
                nicknames = names
                // drop the answer if the user changed something meanwhile; the next tick retries
                if (version != localVersion || grab != null || painting) return@post
                if (list != rows) {
                    rows = list
                    val s = selected
                    if (s != null) selected = list.firstOrNull { it.editId == s.editId }
                    if (editMode) refreshSelection()
                    rebuild()
                }
            }
        }
    }

    /** The rows the map shows: all of them, or (while editing with a filter) mine / the others' - votes always. */
    private fun sceneRows(): List<MapEditEntity> {
        val f = if (editMode) filter else 0
        if (f == 0) return rows
        if (filterRows === rows && filterOf == f) return filtered
        val own = host.ownId
        filtered = rows.filter { it.kind == EditKind.VOTE || (f == 1) == (it.deviceId == own) }
        filterRows = rows
        filterOf = f
        return filtered
    }

    /** Merges all rows and rebuilds what is drawn, off the UI thread. */
    fun rebuild() {
        val frame = host.frame()
        if (frame == null) {
            buildSeq.incrementAndGet()
            sceneKey = null
            host.queueGl { it.setEdits(EditModel.EMPTY) }
            return
        }
        val snapshot = sceneRows()
        val selectedId = if (editMode) selected?.editId else null
        val outlines = editMode
        val tgt = DoubleArray(3)
        camera.goalTarget(tgt)
        val exag = host.exaggeration()
        val fallbackZ = (tgt[2] / exag + host.z0()).toFloat()
        val own = host.ownId
        val show = showEdits
        val clearDraft = draftHeld
        // nothing that the scene shows changed (a tool was picked, new GPS rows arrived ...): keep it
        val key = SceneKey(snapshot, frame, height.surface, exag, selectedId, outlines, show)
        if (key.same(sceneKey)) {
            if (clearDraft) {
                draftHeld = false
                host.queueGl { it.setDraft(EditModel.NO_DRAFT) }
            }
            return
        }
        sceneKey = key
        draftHeld = false
        val seq = buildSeq.incrementAndGet()
        val queued = host.runEdit {
            if (seq != buildSeq.get()) {
                if (clearDraft) main.post { draftHeld = true }
                return@runEdit
            }
            val tm = android.os.SystemClock.elapsedRealtime()
            val m = if (mergeRows === snapshot && mergeFrame === frame) mergeResult else try {
                EditConsensus.merge(snapshot, frame, own).also {
                    mergeRows = snapshot
                    mergeFrame = frame
                    mergeResult = it
                    val ms = android.os.SystemClock.elapsedRealtime() - tm
                    if (ms >= 25) Log.i(GlUtil.TAG, "edit merge: $ms ms for ${snapshot.size} rows")
                }
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "edit merge failed", t)
                Merged.EMPTY
            }
            val t0 = android.os.SystemClock.elapsedRealtime()
            val scene = if (!show) EditModel.EMPTY else try {
                EditModel.build(m, snapshot, frame, height, fallbackZ, selectedId, outlines, exag, own)
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "edit scene failed", t)
                EditModel.EMPTY
            }
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            if (ms >= 25) {
                Log.i(
                    GlUtil.TAG,
                    "edit scene: $ms ms for ${snapshot.size} rows -> ${scene.patchFloats / 7} patch verts, " +
                        "${scene.forestFloats / 7 / scene.treeVerts} trees, ${scene.solidFloats / 7} prop verts, " +
                        "${scene.ribbonFloats / RibbonBuilder.STRIDE} ribbon verts, ${scene.objects.size} objects, ${scene.pinCount} pins",
                )
            }
            host.queueGl {
                it.setEdits(scene)
                // the stroke that was held on screen is in this scene now
                if (clearDraft) it.setDraft(EditModel.NO_DRAFT)
            }
            main.post {
                merged = m
                host.onOverlay(if (show) m.heights else HeightOverlay.EMPTY)
                if (editMode) refreshCard()
            }
        }
        if (!queued) {
            sceneKey = null
            if (clearDraft) host.queueGl { it.setDraft(EditModel.NO_DRAFT) }
        }
    }

    /**
     * Preview bumps for the terrain shader (see TerrainGl.setPreview): the height suggestion the user
     * touched last as it is now, minus what the mesh built with [baked] already contains of it.
     * Null = nothing to preview.
     */
    fun preview(baked: HeightOverlay): FloatArray? {
        val id = previewId ?: return null
        if (!showEdits) return null
        val live = rows.firstOrNull { it.editId == id && EditKind.isBump(it.kind) }
        val old = baked.source(id)
        val frame = host.frame() ?: return null
        val out = FloatArray(8)
        var any = false
        if (live != null) {
            val h = EditConsensus.signedHeightOf(live)
            val r = EditConsensus.radiusOf(live)
            val x = frame.east(live.lon).toFloat()
            val y = frame.north(live.lat).toFloat()
            if (old != null && old.shape == null && abs(old.h - h) < 0.01f && abs(old.r - r) < 0.01f && abs(old.x - x) < 0.01f && abs(old.y - y) < 0.01f) {
                return null
            }
            out[0] = x; out[1] = y; out[2] = 1f / (r * r); out[3] = h
            any = h != 0f
        }
        if (old != null && old.shape == null) {
            out[4] = old.x; out[5] = old.y; out[6] = 1f / (old.r * old.r); out[7] = -old.h
            any = true
        }
        return if (any) out else null
    }

    /** The screen is being left in the middle of a drag: that change still counts. */
    fun flush() {
        endGrab(true)
    }

    // ------------------------------------------------------------------ selection

    private fun select(e: MapEditEntity?) {
        val changed = selected?.editId != e?.editId
        if (changed && snackSticky) hideSnack()
        if (changed) buildPage = 0
        selected = e
        if (e != null && EditKind.isBump(e.kind)) previewId = e.editId
        if (e != null && sheetOpen) {
            sheetOpen = false
            scaleBar.visibility = View.VISIBLE
            sheet.visibility = View.GONE
            updateOptions()
        }
        refreshSelection(changed)
        updateHint()
        if (changed) rebuild()
    }

    /** Handles and action bar of the selected row, from its present state. */
    private fun refreshSelection(animate: Boolean = false) {
        val e = selected
        updateBuildRow()
        if (e == null || !editMode) {
            anchor = null
            overlay.setHandles(emptyList(), false)
            overlay.handleLabel = null
            card.visibility = View.GONE
            return
        }
        val frame = host.frame()
        if (grab == null) overlay.setHandles(buildHandles(e), animate)
        if (frame != null) {
            // where the action bar hangs: over the object
            var x = frame.east(e.lon).toFloat()
            var y = frame.north(e.lat).toFloat()
            if (e.kind == EditKind.LIFT || e.kind == EditKind.PISTE || (e.kind == EditKind.AREA && (e.radiusM ?: 0.0) > 0.0)) {
                val pts = GeoCodec.toLocal(frame, e.geometry)
                if (pts.size >= 2) {
                    val m = FloatArray(4)
                    midOf(pts, m)
                    x = m[0]; y = m[1]
                }
            }
            anchor = floatArrayOf(x, y, groundZ(x, y))
        }
        refreshCard()
    }

    // ------------------------------------------------------------------ options of a selected building

    private fun swatch(color: Int, sizeDp: Float): View {
        val v = View(act)
        val g = android.graphics.drawable.GradientDrawable()
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setColor(0xFF000000.toInt() or color)
        g.setStroke(dp(1.5f), 0xCCFFFFFF.toInt())
        v.background = g
        v.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return v
    }

    /** A chip of the building row: a picture ([icon]) or a colour dot, and a label. */
    private fun buildChip(icon: String?, color: Int, label: String?, desc: String, selected: Boolean, id: Int, weight: Float, onClick: () -> Unit) {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER
        box.setBackgroundResource(R.drawable.viewer_chip_bg)
        box.isSelected = selected
        box.isClickable = true
        box.isFocusable = true
        if (id != View.NO_ID) box.id = id
        box.contentDescription = desc
        if (icon != null) {
            val i = ImageView(act)
            i.setImageDrawable(EditIcons.drawable(icon, colText, dp(22f)))
            box.addView(i, LinearLayout.LayoutParams(dp(22f), dp(22f)))
        } else {
            box.addView(swatch(color, if (label == null) 26f else 20f))
        }
        if (label != null) {
            val tv = TextView(act)
            tv.text = label
            tv.maxLines = 1
            tv.setTextColor(colText)
            tv.gravity = Gravity.CENTER_VERTICAL
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(tv, 9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(20f))
            lp.marginStart = dp(6f)
            box.addView(tv, lp)
        }
        box.setOnClickListener {
            Ux.tick(it)
            onClick()
        }
        val lp = if (weight > 0f) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight) else LinearLayout.LayoutParams(dp(44f), ViewGroup.LayoutParams.MATCH_PARENT)
        if (buildRow.childCount > 0) lp.marginStart = dp(5f)
        buildRow.addView(box, lp)
    }

    private fun roofLabel(roof: String): Int = when (roof) {
        RoofType.HIP -> R.string.viewer_roof_hip
        RoofType.FLAT -> R.string.viewer_roof_flat
        RoofType.SHED -> R.string.viewer_roof_shed
        else -> R.string.viewer_roof_gable
    }

    /**
     * The options of the selected building of mine, in one row above the bar: floors (- n +), the
     * roof, the colour of the walls and of the roof. A tap on one of the last three swaps the row for
     * its choices; picking one comes back. Every change is one undo step.
     */
    private fun updateBuildRow() {
        val e = selected
        val show = editMode && !sheetOpen && grab == null && e != null && e.kind == EditKind.BUILDING && e.deviceId == host.ownId
        if (!show) {
            if (buildRow.visibility != View.GONE) buildRow.visibility = View.GONE
            buildRowKey = ""
            return
        }
        val s = BuildingSpec.fromRow(e!!)
        val key = e.editId + "/" + buildPage + "/" + s.floors + s.roof + s.wallColor + "/" + s.roofColor
        if (key == buildRowKey && buildRow.visibility == View.VISIBLE) return
        buildRowKey = key
        buildRow.removeAllViews()
        fun back() = buildChip("back_rtl", 0, null, act.getString(R.string.viewer_back), false, R.id.viewer_build_back, 0f) {
            buildPage = 0
            updateBuildRow()
        }
        when (buildPage) {
            1 -> {
                back()
                for ((k, r) in RoofType.ALL.withIndex()) {
                    val name = act.getString(roofLabel(r))
                    buildChip("roof:$r", 0, name, name, r == s.roof, intArrayOf(R.id.viewer_opt_0, R.id.viewer_opt_1, R.id.viewer_opt_2, R.id.viewer_opt_3)[k], 1f) {
                        buildPage = 0
                        changeBuilding(act.getString(R.string.viewer_edit_changed_to, name)) { it.copy(roof = r) }
                    }
                }
            }
            2, 3 -> {
                back()
                val walls = buildPage == 2
                for (c in if (walls) BuildingSpec.WALL_COLORS else BuildingSpec.ROOF_COLORS) {
                    val on = c == (if (walls) s.wallColor else s.roofColor)
                    buildChip(null, c, null, BuildingSpec.hex(c), on, View.NO_ID, 1f) {
                        buildPage = 0
                        changeBuilding(act.getString(R.string.viewer_edit_changed)) { if (walls) it.copy(wallColor = c) else it.copy(roofColor = c) }
                    }
                }
            }
            else -> {
                // floors: - n +
                val step = LinearLayout(act)
                step.orientation = LinearLayout.HORIZONTAL
                step.gravity = Gravity.CENTER
                step.setBackgroundResource(R.drawable.viewer_chip_bg)
                fun knob(icon: String, id: Int, desc: Int, delta: Int): ImageButton {
                    val b = ImageButton(act)
                    b.id = id
                    b.setImageDrawable(EditIcons.drawable(icon, colText, dp(20f)))
                    b.setBackgroundResource(android.R.color.transparent)
                    b.contentDescription = act.getString(desc)
                    val can = s.floors + delta in BuildingSpec.MIN_FLOORS..BuildingSpec.MAX_FLOORS
                    b.alpha = if (can) 1f else 0.3f
                    b.setOnClickListener {
                        Ux.tick(it)
                        if (can) {
                            val n = s.floors + delta
                            changeBuilding(if (n == 1) act.getString(R.string.viewer_build_floors_1) else act.getString(R.string.viewer_build_floors_n, n)) { it.copy(floors = n) }
                        }
                    }
                    return b
                }
                step.addView(knob("minus", R.id.viewer_build_minus, R.string.viewer_build_floor_less, -1), LinearLayout.LayoutParams(dp(42f), ViewGroup.LayoutParams.MATCH_PARENT))
                val tv = TextView(act)
                tv.text = if (s.floors == 1) act.getString(R.string.viewer_build_floors_1) else act.getString(R.string.viewer_build_floors_n, s.floors)
                tv.setTextColor(colText)
                tv.textSize = 13f
                tv.gravity = Gravity.CENTER
                tv.maxLines = 1
                step.addView(tv, LinearLayout.LayoutParams(dp(60f), ViewGroup.LayoutParams.WRAP_CONTENT))
                step.addView(knob("plus", R.id.viewer_build_plus, R.string.viewer_build_floor_more, 1), LinearLayout.LayoutParams(dp(42f), ViewGroup.LayoutParams.MATCH_PARENT))
                buildRow.addView(step, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
                val roofName = act.getString(R.string.viewer_build_roof)
                buildChip("roof:" + s.roof, 0, roofName, roofName + ": " + act.getString(roofLabel(s.roof)), false, R.id.viewer_build_roof, 1f) {
                    buildPage = 1
                    updateBuildRow()
                }
                val wallName = act.getString(R.string.viewer_build_walls)
                buildChip(null, s.wallColor, wallName, wallName, false, R.id.viewer_build_wall, 1.1f) {
                    buildPage = 2
                    updateBuildRow()
                }
                val tilesName = act.getString(R.string.viewer_build_tiles)
                buildChip(null, s.roofColor, tilesName, tilesName, false, R.id.viewer_build_tiles, 1.1f) {
                    buildPage = 3
                    updateBuildRow()
                }
            }
        }
        buildRow.visibility = View.VISIBLE
    }

    /** One change of the selected building of mine (one undo step); the next building of its type starts like it. */
    private fun changeBuilding(said: String, change: (BuildingSpec) -> BuildingSpec) {
        val cur = selected ?: return
        if (cur.kind != EditKind.BUILDING || cur.deviceId != host.ownId) return
        val s = BuildingSpec.fromRow(cur)
        val n = change(s).sanitized()
        if (n == s) {
            updateBuildRow()
            return
        }
        buildSpecs[n.type] = n
        val next = n.applyTo(cur)
        apply(Op(cur, next), true)
        revealRow(next)
        snackUndo(said)
    }

    private fun describe(e: MapEditEntity): String {
        val meta = EditMeta.parse(e.note)
        val sb = StringBuilder(act.getString(EditCatalog.label(e.kind, meta.sub)))
        if (e.kind == EditKind.PISTE) sb.append(' ').append(act.getString(EditCatalog.DIFFICULTIES.firstOrNull { it.sub == meta.sub }?.label ?: R.string.viewer_piste_blue))
        if (meta.name.isNotBlank()) sb.append(" · ").append(isolate(meta.name))
        return sb.toString()
    }

    /** Wraps free text (often Latin letters inside a Hebrew line) so it cannot reorder what is around it. */
    private fun isolate(s: String): String = FSI + s + PDI

    private fun authorName(e: MapEditEntity): String =
        if (e.deviceId == host.ownId) act.getString(R.string.viewer_edit_mine)
        else act.getString(R.string.viewer_edit_by, isolate(nicknames[e.deviceId] ?: DeviceIdentity.shortOf(e.deviceId)))

    /** How many people stand behind a recommendation: its author, those who drew the same thing, and the "right" votes. */
    private fun supporters(e: MapEditEntity): Int {
        val tally = merged.tallyOf(e.editId)
        var authors = 1
        for (p in merged.points) if (p.ids.contains(e.editId)) authors = max(authors, p.authors)
        for (l in merged.lifts) if (l.ids.contains(e.editId)) authors = max(authors, l.support)
        return authors + tally.up
    }

    /** Second line of a card / list row: who said it, when (optional), and what the others think of it. */
    private fun byLine(e: MapEditEntity, time: String?): String {
        val tally = merged.tallyOf(e.editId)
        val sb = StringBuilder(authorName(e))
        if (time != null) sb.append(" · ").append(isolate(time))
        val n = supporters(e)
        if (n > 1) sb.append(" · ").append(act.getString(R.string.viewer_edit_supporters, n))
        if (tally.down > 0) sb.append(" · ").append(act.getString(R.string.viewer_edit_disputers, tally.down))
        if (tally.rejected) sb.append(" · ").append(act.getString(R.string.viewer_edit_rejected))
        return sb.toString()
    }

    private fun cardButton(icon: String, id: Int, desc: Int, tint: Int, count: Int, selected: Boolean, onClick: () -> Unit) {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER
        box.id = id
        box.isClickable = true
        box.isFocusable = true
        box.contentDescription = act.getString(desc)
        box.setBackgroundResource(R.drawable.viewer_chip_bg)
        box.isSelected = selected
        val i = ImageView(act)
        i.setImageDrawable(EditIcons.drawable(icon, tint, dp(22f)))
        box.addView(i, LinearLayout.LayoutParams(dp(22f), dp(22f)))
        if (count >= 0) {
            val t = TextView(act)
            t.text = count.toString()
            t.textSize = 14f
            t.setTextColor(colText)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginStart = dp(5f)
            box.addView(t, lp)
        }
        box.setOnClickListener {
            Ux.tick(it)
            onClick()
        }
        val lp = LinearLayout.LayoutParams(if (count >= 0) dp(62f) else dp(44f), dp(40f))
        lp.marginStart = dp(4f)
        cardActions.addView(box, lp)
    }

    private fun refreshCard() {
        val e = selected
        if (e == null || !editMode || grab != null) {
            card.visibility = View.GONE
            return
        }
        val meta = EditMeta.parse(e.note)
        val tally = merged.tallyOf(e.editId)
        val mine = e.deviceId == host.ownId
        val sb = StringBuilder(describe(e))
        sb.append('\n').append(byLine(e, null))
        txtCard.text = sb
        cardActions.removeAllViews()
        if (mine) {
            if (EditCatalog.choices(e.kind) != null) {
                cardButton("swap", R.id.viewer_card_type, R.string.viewer_edit_field_type, colText, -1, false) { showTypes(e) }
            }
            if (e.kind != EditKind.TREE && e.kind != EditKind.ROCK && e.kind != EditKind.PYLON) {
                cardButton("pencil", R.id.viewer_card_details, R.string.viewer_edit_details, colText, -1, meta.name.isNotBlank() || meta.text.isNotBlank()) { showDetails(e) }
            }
            cardButton("copy", R.id.viewer_card_copy, R.string.viewer_edit_duplicate, colText, -1, false) { duplicate() }
            cardButton("trash", R.id.viewer_card_delete, R.string.viewer_edit_delete, colBad, -1, false) { deleteSelected() }
        } else {
            cardButton("thumb_up", R.id.viewer_card_up, R.string.viewer_edit_vote_up, colOk, tally.up, tally.mine > 0) { vote(1) }
            cardButton("thumb_down", R.id.viewer_card_down, R.string.viewer_edit_vote_down, colBad, tally.down, tally.mine < 0) { vote(-1) }
        }
        if (card.visibility != View.VISIBLE) {
            card.visibility = View.VISIBLE
            card.alpha = 0f
            card.animate().alpha(1f).setDuration(120L).start()
        }
        overlay.invalidate()
    }

    /** Where the panels are (pixels of the overlay): the quick menu, the loupe and the action bar keep clear of them. */
    private fun locateBars() {
        val a = IntArray(2)
        val b = IntArray(2)
        overlay.getLocationInWindow(a)
        var top = 96f * density
        if (txtHint.visibility == View.VISIBLE && txtHint.height > 0) {
            txtHint.getLocationInWindow(b)
            top = (b[1] - a[1] + txtHint.height).toFloat() + 6f * density
        }
        var bottom = 90f * density
        if (panel.visibility == View.VISIBLE && panel.height > 0) {
            panel.getLocationInWindow(b)
            bottom = (a[1] + overlay.height - b[1]).toFloat() + 6f * density
        }
        overlay.safeTop = top
        overlay.safeBottom = bottom
    }

    /** Called after every frame of the overlay: keeps the action bar next to the selected object. */
    private fun placeCard() {
        val p = anchor
        if (card.visibility != View.VISIBLE || p == null || card.width == 0) return
        locateBars()
        // (a building is tall on screen: its bar goes above the roof, not across the walls)
        val sb = selected
        if (sb != null && sb.kind == EditKind.BUILDING) {
            val spec = BuildingSpec.fromRow(sb)
            val pr0 = overlay.projector
            if (pr0 != null && pr0.project(p[0], p[1], p[2] + spec.heightM / host.exaggeration().coerceAtLeast(1f), tmp2)) roofY = tmp2[1] else roofY = Float.NaN
        } else {
            roofY = Float.NaN
        }
        val pr = overlay.projector ?: return
        var ax = overlay.width / 2f
        var ay = overlay.height / 2f
        if (pr.project(p[0], p[1], p[2], tmp)) {
            ax = tmp[0]; ay = tmp[1]
        }
        // clear of the handles: above the highest of them, or below the lowest when there is no room
        var top = if (roofY.isNaN()) ay else min(ay, roofY)
        var bottom = ay
        for (h in overlay.handles) {
            if (h.sx.isNaN()) continue
            top = min(top, h.sy)
            bottom = max(bottom, h.sy)
        }
        val w = card.width.toFloat()
        val hgt = card.height.toFloat()
        val m = 8f * density
        // (a pin, a tree or a station stands on its point: the bar goes above the object, not across it)
        val s = selected
        val tall = if (s != null && s.kind == EditKind.BUILDING) 0f else if (s != null && EditKind.isPoint(s.kind)) 52f * density else 0f
        var y = top - hgt - 30f * density - tall
        if (y < overlay.safeTop) y = bottom + 30f * density
        y = y.coerceIn(overlay.safeTop, max(overlay.safeTop, overlay.height - overlay.safeBottom - hgt))
        val x = (ax - w / 2f).coerceIn(m, max(m, overlay.width - w - m))
        if (abs(card.x - x) > 0.5f) card.x = x
        if (abs(card.y - y) > 0.5f) card.y = y
    }

    /** Agree (+1) or disagree (-1) with the selected recommendation of somebody else; again = take it back. */
    private fun vote(sign: Int) {
        val e = selected ?: return
        if (e.deviceId == host.ownId) return
        val id = EditConsensus.voteId(host.ownId, e.editId)
        val old = rows.firstOrNull { it.editId == id }
        val oldSign = if (old == null) 0 else if ((old.heightDeltaM ?: 1.0) < 0.0) -1 else 1
        if (old != null && oldSign == sign) {
            apply(Op(old, old.copy(deleted = true)), true)
            snackUndo(act.getString(R.string.viewer_edit_vote_removed))
            return
        }
        val v = MapEditEntity(
            editId = id, deviceId = host.ownId, timeMs = System.currentTimeMillis(), kind = EditKind.VOTE,
            lat = e.lat, lon = e.lon, heightDeltaM = sign.toDouble(), note = EditMeta(target = e.editId).encode(),
        )
        apply(Op(old, v), true)
        Ux.confirm(panel)
        snackUndo(act.getString(if (sign > 0) R.string.viewer_edit_voted_up else R.string.viewer_edit_voted_down))
    }

    private fun deleteSelected() {
        val s = selected ?: return
        if (s.deviceId != host.ownId) return
        val name = nameOf(s)
        apply(Op(s, s.copy(deleted = true)), true)
        Ux.confirm(panel)
        snackUndo(act.getString(R.string.viewer_edit_deleted, name))
    }

    /** A copy of the selected row a little to the side, selected and ready to be dragged into place. */
    private fun duplicate() {
        val s = selected ?: return
        val frame = host.frame() ?: return
        if (s.deviceId != host.ownId) return
        val head = Math.toRadians(camera.currentHeading().toDouble())
        val step = max(12f, tolerance() * 1.6f)
        val copy = shifted(s, frame, cos(head).toFloat() * step, -sin(head).toFloat() * step)
            .copy(editId = UUID.randomUUID().toString(), id = 0, timeMs = System.currentTimeMillis())
        add(copy, act.getString(R.string.viewer_edit_duplicated, nameOf(s)))
    }

    // ------------------------------------------------------------------ dialogs

    private fun field(hint: Int, value: String, lines: Int): EditText {
        val et = EditText(act)
        et.setHint(hint)
        et.setText(value)
        et.textSize = 16f
        et.inputType = InputType.TYPE_CLASS_TEXT or (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        et.maxLines = lines
        return et
    }

    /** The type of one of my rows, picked from pictures. */
    private fun showTypes(e: MapEditEntity) {
        val choices = EditCatalog.choices(e.kind) ?: return
        val meta = EditMeta.parse(e.note)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(16f), dp(8f), dp(16f), 0)
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val views = choices.map { c ->
            val key = when (e.kind) {
                EditKind.PISTE -> "PISTE"
                EditKind.STATION -> "STATION"
                else -> EditIcons.key(e.kind, c.sub)
            }
            val tint = if (e.kind == EditKind.PISTE) rgb(EditModel.pisteColor(c.sub)).let { if (c.sub == "black") 0xFFB8C2D6.toInt() else it } else colText
            // (line icons here: a piste is told apart by its colour, which a picture would not show)
            tile(if (e.kind == EditKind.BUILDING) key else "line:$key", act.getString(c.label), tint, 72f, 30f, View.NO_ID) {
                dialog?.dismiss()
                val cur = rows.firstOrNull { it.editId == e.editId } ?: return@tile
                var next = cur.copy(note = meta.copy(sub = c.sub).encode())
                if (cur.kind == EditKind.BUILDING) {
                    val old = BuildingSpec.fromRow(cur)
                    next = (buildSpecs[c.sub] ?: BuildingSpec.preset(c.sub)).copy(type = c.sub, rotationDeg = old.rotationDeg, name = old.name).applyTo(cur)
                }
                // an area that becomes a valley gets a depth, one that stops being a valley loses it
                if (cur.kind == EditKind.AREA) {
                    next = if (c.sub == AreaSub.VALLEY) next.copy(heightDeltaM = cur.heightDeltaM ?: -valleyDepth.toDouble()) else next.copy(heightDeltaM = null)
                }
                if (next != cur) {
                    apply(Op(cur, next), true)
                    snackUndo(act.getString(R.string.viewer_edit_changed_to, act.getString(c.label)))
                }
            }.also { it.isSelected = c.sub == meta.sub }
        }
        grid(box, if (views.size <= 4) views.size else 4, views)
        dialog = MaterialAlertDialogBuilder(act)
            .setTitle(R.string.viewer_edit_field_type)
            .setView(box)
            .setNegativeButton(R.string.viewer_edit_cancel, null)
            .show()
    }

    /** Name and note of one of my rows. */
    private fun showDetails(e: MapEditEntity) {
        if (e.deviceId != host.ownId) return
        val meta = EditMeta.parse(e.note)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20f), dp(8f), dp(20f), 0)
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val named = e.kind != EditKind.NOTE && !EditKind.isBump(e.kind) && e.kind != EditKind.TREE && e.kind != EditKind.ROCK && e.kind != EditKind.PYLON
        val name = field(R.string.viewer_edit_field_name, meta.name, 1)
        if (named) box.addView(name)
        val note = field(R.string.viewer_edit_field_note, meta.text, 3)
        box.addView(note)
        MaterialAlertDialogBuilder(act)
            .setTitle(describe(e))
            .setView(box)
            .setNegativeButton(R.string.viewer_edit_cancel, null)
            .setPositiveButton(R.string.viewer_edit_save) { _, _ ->
                val cur = rows.firstOrNull { it.editId == e.editId } ?: return@setPositiveButton
                val m = EditMeta.parse(cur.note).copy(name = if (named) name.text.toString().trim() else meta.name, text = note.text.toString().trim())
                var next = cur.copy(note = m.encode())
                // (the name of a building is also part of its description)
                if (cur.kind == EditKind.BUILDING) next = BuildingSpec.fromRow(cur).copy(name = m.name).applyTo(next)
                if (next != cur) {
                    apply(Op(cur, next), true)
                    snackUndo(act.getString(R.string.viewer_edit_changed))
                }
            }
            .show()
            .also { d ->
                // (Hebrew order of the buttons also on a phone set to English)
                d.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
                // ready to type: the cursor in the first field and the keyboard up
                try {
                    val first = if (named) name else note
                    first.requestFocus()
                    first.setSelection(first.text.length)
                    d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                } catch (_: Throwable) {
                }
            }
    }

    /** All recommendations, mine or the others', newest first; a tap flies there and selects it. */
    private fun showList() {
        settleDraft()
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(12f), dp(4f), dp(12f), 0)
        val list = ListView(act)
        val empty = TextView(act)
        empty.setText(R.string.viewer_edit_list_empty)
        empty.setTextColor(colDim)
        empty.setPadding(dp(8f), dp(24f), dp(8f), dp(24f))
        empty.gravity = Gravity.CENTER
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.US)
        var shown: List<MapEditEntity> = emptyList()
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(position: Int): Any = shown[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val tv = (convertView as? TextView) ?: TextView(act).apply {
                    textSize = 15f
                    setTextColor(colText)
                    setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
                    setLineSpacing(0f, 1.15f)
                    compoundDrawablePadding = dp(12f)
                    gravity = Gravity.CENTER_VERTICAL
                }
                val e = shown[position]
                val meta = EditMeta.parse(e.note)
                val sb = StringBuilder(describe(e))
                sb.append('\n').append(byLine(e, fmt.format(Date(e.timeMs))))
                if (meta.text.isNotBlank()) sb.append('\n').append(meta.text)
                tv.text = sb
                val d = EditIcons.drawable(EditIcons.key(e.kind, meta.sub).let { if (e.kind == EditKind.PISTE) "PISTE" else if (e.kind == EditKind.STATION) "STATION" else it }, colPrimary, dp(26f))
                d.setBounds(0, 0, dp(26f), dp(26f))
                tv.setCompoundDrawablesRelative(d, null, null, null)
                return tv
            }
        }
        list.adapter = adapter
        list.divider = null
        val own = host.ownId
        var tab = filter
        val tabViews = ArrayList<View>()
        fun fill() {
            shown = rows.filter { it.kind != EditKind.VOTE && (tab == 0 || (tab == 1) == (it.deviceId == own)) }.sortedByDescending { it.timeMs }
            adapter.notifyDataSetChanged()
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            for (i in tabViews.indices) tabViews[i].isSelected = i == tab
        }
        val nMine = rows.count { it.kind != EditKind.VOTE && it.deviceId == own }
        val nOther = rows.count { it.kind != EditKind.VOTE && it.deviceId != own }
        val labels = arrayOf(
            act.getString(R.string.viewer_edit_everyone) + " (" + (nMine + nOther) + ")",
            act.getString(R.string.viewer_edit_mine) + " ($nMine)",
            act.getString(R.string.viewer_edit_others) + " ($nOther)",
        )
        val icons = arrayOf("people", "person", "people")
        val tabs = LinearLayout(act)
        tabs.orientation = LinearLayout.HORIZONTAL
        val ids = intArrayOf(R.id.viewer_opt_0, R.id.viewer_opt_1, R.id.viewer_opt_2)
        for (i in labels.indices) {
            val v = modeChip(if (i == 0) null else icons[i], 0, labels[i], false, ids[i], false) {
                tab = i
                // the same choice filters the map: only mine, only the others', or everything
                setFilter(i)
                fill()
            }
            val lp = LinearLayout.LayoutParams(0, dp(44f), if (i == 2) 1.25f else 1f)
            if (i > 0) lp.marginStart = dp(6f)
            tabs.addView(v, lp)
            tabViews.add(v)
        }
        box.addView(tabs)
        val cap = TextView(act)
        cap.setText(R.string.viewer_edit_filter_note)
        cap.textSize = 12f
        cap.setTextColor(colDim)
        cap.setPadding(dp(8f), dp(6f), dp(8f), dp(2f))
        box.addView(cap)
        box.addView(empty)
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360f)))
        val builder = MaterialAlertDialogBuilder(act)
            .setTitle(R.string.viewer_edit_list_title)
            .setView(box)
            .setPositiveButton(R.string.viewer_edit_close, null)
        if (nMine > 0) builder.setNeutralButton(R.string.viewer_edit_delete_all) { _, _ -> confirmDeleteAllMine() }
        val dialog = builder.create()
        list.setOnItemClickListener { _, _, position, _ ->
            val e = shown.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            jumpTo(e)
        }
        fill()
        dialog.show()
    }

    private fun setFilter(f: Int) {
        if (f == filter) return
        filter = f
        val s = selected
        if (s != null && !visible(s)) select(null)
        rebuild()
    }

    /** Withdraws every recommendation and vote of this device (after asking: the one destructive bulk action). */
    private fun confirmDeleteAllMine() {
        val own = host.ownId
        val n = rows.count { it.deviceId == own && it.kind != EditKind.VOTE }
        MaterialAlertDialogBuilder(act)
            .setTitle(R.string.viewer_edit_delete_all)
            .setMessage(act.getString(R.string.viewer_edit_delete_all_confirm, n))
            .setNegativeButton(R.string.viewer_edit_cancel, null)
            .setPositiveButton(R.string.viewer_edit_delete) { _, _ -> deleteAllMine() }
            .show()
    }

    private fun deleteAllMine() {
        val own = host.ownId
        val mine = rows.filter { it.deviceId == own }
        if (mine.isEmpty()) return
        // (still one undo step: a slip of the finger in the dialog must not cost a day of work)
        apply(Op(mine.map { Change(it, it.copy(deleted = true)) }), true)
        previewId = null
        snackUndo(act.getString(R.string.viewer_edit_deleted_all, mine.count { it.kind != EditKind.VOTE }))
    }

    private fun jumpTo(e: MapEditEntity) {
        val frame = host.frame() ?: return
        var x = frame.east(e.lon).toFloat()
        var y = frame.north(e.lat).toFloat()
        var span = 160f
        val shape = EditConsensus.shapeOf(e, frame)
        if (shape != null) {
            x = shape.centreX()
            y = shape.centreY()
            span = max(span, max(shape.maxX - shape.minX, shape.maxY - shape.minY) * 1.4f)
        } else if (EditKind.isBump(e.kind)) {
            span = max(span, EditConsensus.radiusOf(e) * 3f)
        }
        // a thing of true size is framed like after a tap on it (about 120 dp tall, clear of the panels);
        // a fixed span would leave a house a speck under its own handles. Areas and lines: all of them in view.
        if (shape == null && !harness && worldSize(e) > 0f) {
            if (sheetOpen) showSheet(false)
            select(rows.firstOrNull { it.editId == e.editId })
            revealRow(e)
            return
        }
        host.flyTo(x, y, span)
        if (sheetOpen) showSheet(false)
        select(rows.firstOrNull { it.editId == e.editId })
    }

    // ------------------------------------------------------------------ the guide ("how do I edit the map?")

    /**
     * Three cards with a moving picture of the real gesture each ([EditGuideView]): pick what to add,
     * tap the map, drag the handles. Shown the first time the editor opens and whenever "?" is tapped;
     * "skip", the last "got it", "back" or a tap beside it put it away.
     */
    private fun showCoach(step: Int) {
        val titles = intArrayOf(R.string.viewer_coach_1_title, R.string.viewer_coach_2_title, R.string.viewer_coach_3_title)
        val texts = intArrayOf(R.string.viewer_coach_1, R.string.viewer_coach_2, R.string.viewer_coach_3)
        if (step !in titles.indices) {
            hideCoach(true)
            return
        }
        hideCoach(false)
        if (sheetOpen) showSheet(false)
        val root: FrameLayout = act.findViewById(R.id.viewer_overlay)
        val box = LinearLayout(act)
        box.id = R.id.viewer_coach
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setBackgroundResource(R.drawable.viewer_picker_bg)
        box.setPadding(dp(14f), dp(14f), dp(14f), dp(8f))
        box.elevation = dp(8f).toFloat()
        val head = LinearLayout(act)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val kicker = TextView(act)
        kicker.setText(R.string.viewer_guide_title)
        kicker.textSize = 12.5f
        kicker.setTextColor(colPrimary)
        kicker.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        head.addView(kicker, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.marginStart = dp(4f) })
        // where we are: three dots
        for (k in titles.indices) {
            val dot = View(act)
            val g = android.graphics.drawable.GradientDrawable()
            g.shape = android.graphics.drawable.GradientDrawable.OVAL
            g.setColor(if (k == step) colPrimary else 0x55FFFFFF)
            dot.background = g
            head.addView(dot, LinearLayout.LayoutParams(dp(if (k == step) 9f else 7f), dp(if (k == step) 9f else 7f)).also { it.marginStart = dp(6f) })
        }
        box.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24f)))
        val picture = EditGuideView(act)
        picture.step = step
        picture.contentDescription = act.getString(titles[step])
        box.addView(picture, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(8f) })
        val title = TextView(act)
        // (no "1 / 3" in front of it: next to Hebrew it is laid out as "3 / 1"; the dots say where we are)
        title.text = act.getString(titles[step])
        title.textSize = 18f
        title.setTextColor(colText)
        title.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        box.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.topMargin = dp(12f)
            it.marginStart = dp(4f)
        })
        val body = TextView(act)
        body.setText(texts[step])
        body.textSize = 14.5f
        body.setTextColor(colDim)
        body.setLineSpacing(0f, 1.2f)
        body.minLines = 2
        box.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also {
            it.topMargin = dp(4f)
            it.marginStart = dp(4f)
            it.marginEnd = dp(4f)
        })
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        fun link(id: Int, text: Int, primary: Boolean, onClick: () -> Unit): TextView {
            val t = TextView(act)
            t.id = id
            t.setText(text)
            t.textSize = 15.5f
            t.setTextColor(if (primary) colOnPrimary else colDim)
            t.gravity = Gravity.CENTER
            t.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            t.setPadding(dp(22f), 0, dp(22f), 0)
            t.isClickable = true
            t.isFocusable = true
            t.setBackgroundResource(if (primary) R.drawable.viewer_tool_btn_bg else R.drawable.viewer_chip_bg)
            t.setOnClickListener {
                Ux.tick(it)
                onClick()
            }
            return t
        }
        val last = step == titles.size - 1
        if (!last) row.addView(link(R.id.viewer_coach_skip, R.string.viewer_coach_skip, false) { hideCoach(true) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46f)))
        row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(link(R.id.viewer_coach_next, if (last) R.string.viewer_coach_done else R.string.viewer_coach_next, true) { if (last) hideCoach(true) else showCoach(step + 1) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46f)))
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(12f) })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
        lp.marginStart = dp(10f)
        lp.marginEnd = dp(10f)
        lp.bottomMargin = dp(40f)
        root.addView(box, lp)
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(160L).start()
        coach = box
        updateTapHint()
    }

    private fun hideCoach(forGood: Boolean) {
        val c = coach
        coach = null
        if (c != null) (c.parent as? ViewGroup)?.removeView(c)
        if (forGood) {
            prefs.putBoolean(KEY_COACH_DONE, true)
            // back to where the guide interrupted: with nothing in the hand that is the picker
            if (c != null && editMode && tool === handTool && selected == null && !sheetOpen && !overlay.menuOpen) openSheet(-1)
        }
        if (c != null && editMode) updateTapHint()
    }

    // ------------------------------------------------------------------ desk testing (debuggable builds)

    /**
     * Recommendations of two made-up other devices around ([x], [y]), written through the very path an
     * import or a sync pull uses (CSV line -> decode -> upsertMapEditIfNewer): a forest two of them
     * agree on against one who says "stones", a lift both drew slightly differently, places, and votes
     * for and against this device's own rows. Their ids start with "demo-", so they are never exported.
     */
    fun debugFriends(x: Float, y: Float) {
        val frame = host.frame() ?: return
        val now = System.currentTimeMillis()
        val a = "demo-friend1"
        val b = "demo-friend2"
        val out = ArrayList<MapEditEntity>()
        fun row(dev: String, id: String, kind: String, px: Float, py: Float, r: Double?, h: Double?, pts: FloatArray?, meta: EditMeta) {
            out.add(
                MapEditEntity(
                    editId = "dbg-$dev-$id", deviceId = dev, timeMs = now + out.size, kind = kind,
                    lat = frame.lat((y + py).toDouble()), lon = frame.lon((x + px).toDouble()), radiusM = r, heightDeltaM = h,
                    geometry = if (pts == null) "" else GeoCodec.fromLocal(frame, FloatArray(pts.size) { i -> pts[i] + (if (i % 2 == 0) x else y) }),
                    note = meta.encode(),
                )
            )
        }
        val square = floatArrayOf(-260f, 40f, -120f, 40f, -120f, 190f, -260f, 190f)
        row(a, "forest", EditKind.AREA, -190f, 115f, null, null, square, EditMeta(sub = AreaSub.FOREST))
        row(b, "forest", EditKind.AREA, -180f, 120f, null, null, floatArrayOf(-250f, 50f, -110f, 50f, -110f, 200f, -250f, 200f), EditMeta(sub = AreaSub.FOREST))
        row(a, "lift", EditKind.LIFT, 120f, -200f, null, null, floatArrayOf(120f, -200f, 330f, 120f), EditMeta(sub = "gondola", name = "Friends Express"))
        row(b, "lift", EditKind.LIFT, 135f, -190f, null, null, floatArrayOf(135f, -190f, 350f, 135f), EditMeta(sub = "gondola"))
        row(a, "hut", EditKind.POI, 60f, 60f, null, null, null, EditMeta(sub = "restaurant", name = "Friend's hut", text = "good soup, closed on Monday"))
        row(b, "hut", EditKind.POI, 70f, 66f, null, null, null, EditMeta(sub = "restaurant", name = "Friend's hut"))
        row(b, "aval", EditKind.POI, -40f, -160f, null, null, null, EditMeta(sub = "hazard_avalanche"))
        row(a, "hill", EditKind.HILL, 220f, 260f, 70.0, 30.0, null, EditMeta.EMPTY)
        row(b, "hill", EditKind.HILL, 220f, 260f, 70.0, 50.0, null, EditMeta.EMPTY)
        row(a, "ice", EditKind.AREA, -40f, -60f, 18.0, null, floatArrayOf(-80f, -60f, -40f, -40f, 0f, -70f), EditMeta(sub = AreaSub.ICE))
        // votes on what this device drew: the oldest row gets a voice for, the newest two against (rejected)
        val mine = rows.filter { it.deviceId == host.ownId && it.kind != EditKind.VOTE }.sortedBy { it.timeMs }
        fun vote(dev: String, target: MapEditEntity, sign: Double) {
            out.add(
                MapEditEntity(
                    editId = EditConsensus.voteId(dev, target.editId), deviceId = dev, timeMs = now + 50 + out.size, kind = EditKind.VOTE,
                    lat = target.lat, lon = target.lon, heightDeltaM = sign, note = EditMeta(target = target.editId).encode(),
                )
            )
        }
        if (mine.isNotEmpty()) vote(a, mine.first(), 1.0)
        if (mine.size > 1) {
            vote(a, mine.last(), -1.0)
            vote(b, mine.last(), -1.0)
        }
        host.runEdit {
            var changed = 0
            val db = AppDatabase.get(app)
            for (e in out) {
                val line = CsvFormat.mapEditLine(e)
                val rec = CsvFormat.decode(line)
                if (rec is CsvFormat.Record.MapEdit && db.upsertMapEditIfNewer(rec.edit)) changed++
            }
            Log.i(GlUtil.TAG, "debug friends: ${out.size} records through the CSV path, $changed changed the database")
            main.post { reload() }
        }
    }

    /**
     * Removes everything [debugFriends] wrote, rows and tombstones alike (they are test data of made-up
     * devices: neither the export nor the sync ever sends them, so nothing has to be withdrawn elsewhere).
     */
    fun debugUnfriend() {
        host.runEdit {
            val db = AppDatabase.get(app)
            var n = 0
            for (dev in arrayOf("demo-friend1", "demo-friend2")) n += db.mapEdits().deleteByDevice(dev)
            Log.i(GlUtil.TAG, "debug friends: $n records deleted")
            main.post { reload() }
        }
    }

    /** Diagnostics for logcat: how many rows of each kind are active and what the merge made of them. */
    fun debugSummary(): String {
        val byKind = rows.groupingBy { it.kind }.eachCount().toSortedMap()
        val m = merged
        return "rows=${rows.size} $byKind merged: points=${m.points.size} areas=${m.areas.size} lifts=${m.lifts.size} " +
            "pistes=${m.pistes.size} heights=${m.heights.sources.size} seeds=${m.heights.seeds.size / 2} rejected=${m.rejected.size} " +
            "tool=${tool.id} selected=${selected?.kind} draft=$draftN"
    }

    /**
     * State for the gesture test harness, "key=value" pairs separated by ';': the armed tool, the
     * selected row (kind, owner, position in the frame, radius, height, number of points), the handles
     * (type:index:px:py, in view pixels), the quick menu (centres of its items) and the counters.
     */
    fun debugInfo(): String {
        val sb = StringBuilder()
        val own = host.ownId
        sb.append("tool=").append(tool.id)
        sb.append(";sheet=").append(if (sheetOpen) 1 else 0)
        sb.append(";coach=").append(if (coach != null) 1 else 0)
        sb.append(";draft=").append(draftN)
        sb.append(";mine=").append(rows.count { it.deviceId == own && it.kind != EditKind.VOTE })
        sb.append(";votes=").append(rows.count { it.deviceId == own && it.kind == EditKind.VOTE })
        sb.append(";undo=").append(undoStack.size)
        sb.append(";areaMode=").append(areaMode)
        sb.append(";repeat=").append(if (repeat) 1 else 0)
        sb.append(";hint=").append(if (overlay.tapHint) 1 else 0)
        sb.append(";snack=").append(if (snackBox.visibility == View.VISIBLE) 1 else 0)
        val s = selected
        val frame = host.frame()
        if (s != null && frame != null) {
            sb.append(";sel=").append(s.kind)
            sb.append(";selSub=").append(EditMeta.parse(s.note).sub)
            sb.append(";selMine=").append(if (s.deviceId == own) 1 else 0)
            sb.append(";selX=").append(frame.east(s.lon).toFloat())
            sb.append(";selY=").append(frame.north(s.lat).toFloat())
            sb.append(";selR=").append(s.radiusM ?: 0.0)
            sb.append(";selH=").append(s.heightDeltaM ?: 0.0)
            sb.append(";selN=").append(GeoCodec.decode(s.geometry).size / 2)
            if (s.kind == EditKind.BUILDING) {
                val b = BuildingSpec.fromRow(s)
                sb.append(";selRot=").append(b.rotationDeg).append(";selW=").append(b.widthM).append(";selL=").append(b.lengthM)
                sb.append(";selFloors=").append(b.floors).append(";selRoof=").append(b.roof)
            }
            val t = merged.tallyOf(s.editId)
            sb.append(";selUp=").append(t.up).append(";selDown=").append(t.down).append(";selVote=").append(t.mine)
        }
        val hs = StringBuilder()
        for (h in overlay.handles) {
            if (!overlay.screenOf(h, tmp)) continue
            if (hs.isNotEmpty()) hs.append(',')
            hs.append(h.type).append(':').append(h.index).append(':').append(tmp[0]).append(':').append(tmp[1])
        }
        sb.append(";handles=").append(hs)
        if (overlay.menuOpen) {
            val ms = StringBuilder()
            var i = 0
            while (overlay.menuItem(i) != null) {
                overlay.menuItemCentre(i, tmp)
                if (ms.isNotEmpty()) ms.append(',')
                ms.append(overlay.menuItem(i)!!.id.replace(':', '_')).append(':').append(tmp[0]).append(':').append(tmp[1])
                i++
            }
            sb.append(";menu=").append(ms)
        }
        return sb.toString()
    }

    /**
     * [n] recommendations of the made-up device "demo-stress" on the drawn mountain around ([x], [y]): single trees
     * and rocks, places, short brush strokes of every area kind and a few lifts. For checking that the
     * editor stays fluid with thousands of records; "unstress" removes them again.
     */
    fun debugStress(x: Float, y: Float, n: Int, kinds: Int = 15) {
        val frame = host.frame() ?: return
        val now = System.currentTimeMillis()
        val rnd = java.util.Random(42)
        val out = ArrayList<MapEditEntity>(n)
        val subs = arrayOf(AreaSub.FOREST, AreaSub.ROCK, AreaSub.ICE, AreaSub.MOGULS, AreaSub.POWDER, AreaSub.SNOW, AreaSub.SLOW)
        val pois = arrayOf("restaurant", "wc", "aid", "meet", "view", "hazard_rocks", "webcam")
        var tries = 0
        var i = -1
        while (out.size < n && tries++ < n * 40) {
            val px = x + (rnd.nextFloat() - 0.5f) * 5000f
            val py = y + (rnd.nextFloat() - 0.5f) * 5000f
            // only on the mountain as it is drawn now: the test must not make the snow surface itself bigger
            if (height.ground(px, py, 0).isNaN() || height.ground(px + 150f, py + 200f, 0).isNaN()) continue
            i++
            val k = i % 20
            // [kinds]: 1 = single trees and rocks, 2 = places, 4 = painted areas, 8 = lifts
            val bit = if (k < 9) 1 else if (k < 13) 2 else if (k < 19) 4 else 8
            if (kinds and bit == 0) continue
            var kind = EditKind.TREE
            var r: Double? = null
            var geometry = ""
            var meta = EditMeta.EMPTY
            when {
                k < 9 -> kind = if (k % 3 == 0) EditKind.ROCK else EditKind.TREE
                k < 13 -> {
                    kind = EditKind.POI
                    meta = EditMeta(sub = pois[i % pois.size])
                }
                k < 19 -> {
                    kind = EditKind.AREA
                    meta = EditMeta(sub = subs[i % subs.size])
                    r = 8.0 + rnd.nextInt(14)
                    val a = rnd.nextFloat() * 6.28f
                    val pts = FloatArray(8)
                    for (j in 0 until 4) {
                        pts[j * 2] = px + cos(a) * 30f * j + (rnd.nextFloat() - 0.5f) * 16f
                        pts[j * 2 + 1] = py + sin(a) * 30f * j + (rnd.nextFloat() - 0.5f) * 16f
                    }
                    geometry = GeoCodec.fromLocal(frame, pts)
                }
                else -> {
                    kind = EditKind.LIFT
                    meta = EditMeta(sub = if (i % 2 == 0) "chair" else "tbar")
                    geometry = GeoCodec.fromLocal(frame, floatArrayOf(px, py, px + 150f, py + 200f))
                }
            }
            out.add(
                MapEditEntity(
                    editId = "dbg-stress-$i", deviceId = "demo-stress", timeMs = now + i, kind = kind,
                    lat = frame.lat(py.toDouble()), lon = frame.lon(px.toDouble()), radiusM = r, geometry = geometry, note = meta.encode(),
                )
            )
        }
        host.runEdit {
            val db = AppDatabase.get(app)
            db.runInTransaction { for (e in out) db.upsertMapEditIfNewer(e) }
            Log.i(GlUtil.TAG, "debug stress: ${out.size} records written")
            main.post { reload() }
        }
    }

    /** Removes everything [debugStress] wrote. */
    fun debugUnstress() {
        host.runEdit {
            val n = AppDatabase.get(app).mapEdits().deleteByDevice("demo-stress")
            Log.i(GlUtil.TAG, "debug stress: $n records deleted")
            main.post { reload() }
        }
    }

    /**
     * Withdraws (through the normal path: tombstones, one undo step) everything this device recommended
     * in the last [minutes] minutes. For cleaning up after trying the editor at the desk.
     */
    fun debugDropRecent(minutes: Int): Int {
        if (minutes <= 0) return 0
        val since = System.currentTimeMillis() - minutes * 60_000L
        val own = host.ownId
        val mine = rows.filter { it.deviceId == own && it.timeMs >= since }
        if (mine.isEmpty()) return 0
        apply(Op(mine.map { Change(it, it.copy(deleted = true)) }), true)
        return mine.size
    }

    /** Shows the guide (for looking at it; it stays "seen"). */
    fun debugCoach(step: Int = 0) {
        if (editMode) showCoach(step)
    }

    /**
     * Example buildings of the made-up device "demo" (never exported, never synced) at plausible places
     * of the mountain on screen: a lift station at the foot of the lowest detected lift, a hotel and a
     * chalet beside it, a hut where the highest lift arrives. Writing them again only refreshes them.
     */
    fun debugBuildings() {
        val frame = host.frame() ?: return
        val traces = host.liftTraces().filter { it.size >= 6 }
        if (traces.isEmpty()) {
            Log.i(GlUtil.TAG, "demo buildings: no lift line detected, nothing written")
            return
        }
        val low = traces.minByOrNull { it[2] }!!
        val high = traces.maxByOrNull { it[it.size - 1] }!!
        val now = System.currentTimeMillis()
        val out = ArrayList<MapEditEntity>()
        fun bearing(dx: Float, dy: Float): Float = ((Math.toDegrees(kotlin.math.atan2(dx.toDouble(), dy.toDouble())) + 360.0) % 360.0).toFloat()
        // off the pistes when possible: the candidate with the least run traffic under it
        fun spot(x: Float, y: Float, ux: Float, uy: Float, dists: FloatArray): FloatArray {
            var best = floatArrayOf(x + ux * dists[0], y + uy * dists[0])
            var bestF = Float.MAX_VALUE
            for (side in floatArrayOf(1f, -1f)) for (d in dists) {
                val px = x + ux * d * side
                val py = y + uy * d * side
                if (height.ground(px, py, 0).isNaN()) continue
                val f = host.pisteField(px, py).let { if (it.isNaN()) 0.5f else it }
                if (f < bestF - 0.01f) {
                    bestF = f
                    best = floatArrayOf(px, py)
                }
            }
            return best
        }
        fun add(id: String, spec: BuildingSpec, x: Float, y: Float) {
            val row = MapEditEntity(
                editId = "dbg-demo-$id", deviceId = DeviceIdentity.DEMO_DEVICE_ID, timeMs = now + out.size, kind = EditKind.BUILDING,
                lat = frame.lat(y.toDouble()), lon = frame.lon(x.toDouble()),
            )
            out.add(spec.applyTo(row))
        }
        // the valley station of the lowest lift, its hall towards the line
        val n = low.size / 3
        val bx = low[0]; val by = low[1]
        var dx = low[(n - 1) * 3] - bx
        var dy = low[(n - 1) * 3 + 1] - by
        val len = max(1f, hypot(dx, dy))
        dx /= len; dy /= len
        val st = BuildingSpec.preset(BuildingType.STATION).copy(rotationDeg = bearing(dx, dy), name = "Talstation")
        add("station", st, bx - dx * st.lengthM * 0.5f, by - dy * st.lengthM * 0.5f)
        // beside it, away from the line: the hotel, and a chalet a little further
        val sx = dy; val sy = -dx
        val h = spot(bx - dx * 25f, by - dy * 25f, sx, sy, floatArrayOf(55f, 75f, 95f))
        add("hotel", BuildingSpec.preset(BuildingType.HOTEL).copy(rotationDeg = facing(h[0], h[1]), name = "Hotel Alpenblick"), h[0], h[1])
        val c = spot(h[0] - dx * 45f, h[1] - dy * 45f, sx, sy, floatArrayOf(0f, 25f, 45f))
        add("chalet", BuildingSpec.preset(BuildingType.HOUSE).copy(rotationDeg = facing(c[0], c[1]), name = "Chalet Anna"), c[0], c[1])
        // the hut at the top of the highest lift
        val m = high.size / 3
        val tx = high[(m - 1) * 3]; val ty = high[(m - 1) * 3 + 1]
        var ex = tx - high[0]; var ey = ty - high[1]
        val el = max(1f, hypot(ex, ey))
        ex /= el; ey /= el
        val t = spot(tx + ex * 10f, ty + ey * 10f, ey, -ex, floatArrayOf(30f, 45f, 60f))
        add("hut", BuildingSpec.preset(BuildingType.HUT).copy(rotationDeg = facing(t[0], t[1]), name = "Gipfelhütte"), t[0], t[1])
        host.runEdit {
            val db = AppDatabase.get(app)
            var changed = 0
            for (e in out) {
                // (through the very path an import uses)
                val rec = CsvFormat.decode(CsvFormat.mapEditLine(e))
                if (rec is CsvFormat.Record.MapEdit && db.upsertMapEditIfNewer(rec.edit)) changed++
            }
            Log.i(GlUtil.TAG, "demo buildings: ${out.size} records, $changed changed the database")
            main.post { reload() }
        }
    }

    /** Removes the example buildings again. */
    fun debugUnbuild() {
        host.runEdit {
            val db = AppDatabase.get(app)
            val gone = db.mapEdits().allActive().filter { it.editId.startsWith("dbg-demo-") }
            for (e in gone) db.upsertMapEditIfNewer(e.copy(id = 0, deleted = true, timeMs = System.currentTimeMillis()))
            Log.i(GlUtil.TAG, "demo buildings: ${gone.size} withdrawn")
            main.post { reload() }
        }
    }

    /** Test harness: the first-run coach must not sit in the way of scripted taps. */
    fun debugCoachOff() {
        hideCoach(true)
    }

    private companion object {
        const val GROUP_AREA = 0
        const val GROUP_HEIGHT = 1
        const val GROUP_LIFTS = 2
        const val GROUP_PLACES = 3
        const val GROUP_PISTE = 4
        const val GROUP_HAND = 5
        const val GROUP_BUILD = 6

        /** The categories of the picker, in the order they are shown. */
        val GROUP_ORDER = intArrayOf(GROUP_AREA, GROUP_BUILD, GROUP_HEIGHT, GROUP_LIFTS, GROUP_PLACES, GROUP_PISTE)

        /** The first page of the picker: what people add most, three to a row. */
        val MAIN_TILES = arrayOf(
            "TREE", "area:forest", "build:house",
            "build:hut", "build:hotel", "build:station",
            "lift:chair", "PISTE", "ROCK",
            "area:cliff", "area:valley", "area:stream",
        )

        /** The ring of a long press (a sixth item, "more", opens the picker for that spot). */
        val QUICK_MENU = arrayOf("TREE", "build:house", "build:hut", "ROCK", "HILL")
        const val AREA_BRUSH = 0
        const val AREA_ERASE = 1
        const val AREA_POLYGON = 2
        const val MAX_STROKE_POINTS = 1500
        const val MAX_CORNER_HANDLES = 24
        const val KEY_RECENTS = "viewer_edit_recents"
        const val KEY_COACH_DONE = "viewer_edit_coach_done"

        /** Points of a shape closer than this (metres) are one point. */
        const val MIN_POINT_GAP_M = 0.3f

        /** Unicode "first strong isolate" / "pop directional isolate". */
        const val FSI = "⁨"
        const val PDI = "⁩"
    }
}
