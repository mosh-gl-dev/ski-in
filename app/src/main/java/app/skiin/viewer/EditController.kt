package app.skiin.viewer

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import app.skiin.R
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.MapEditEntity
import app.skiin.sync.SyncEngine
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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The map edit mode of the viewer: the tool palette at the bottom of the screen and everything the
 * user does with it. UI thread only (except where a block is handed to the edit thread).
 *
 * Every change is a RECOMMENDATION: one row in map_edits under this device's id and the current time
 * ([EditKind] describes how each kind is stored). Changing a row writes it again with a new time,
 * withdrawing it writes a tombstone, so both travel through export, import and sync. Agreeing or
 * disagreeing with somebody else's recommendation is a row of its own (VOTE). What the map shows is
 * always the combination of all authors ([EditConsensus]).
 *
 * Tools, in groups: areas (brush or polygon: forest, stream, cliff, valley, stones, snow; ice, moguls,
 * powder, closed, slow), heights (raise / lower with radius and height, previewed live on the snow
 * surface), lifts (a line from the base over optional pylons to the top; single stations and pylons),
 * places (restaurant, toilets, first aid ... hazards, notes), a hand-drawn piste with its difficulty,
 * and "select": tap a recommendation to move / edit / delete it (your own) or to vote on it.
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
    }

    private enum class Mode { SELECT, POINT, BUMP, AREA, LINE, PISTE }

    /** [short] = the label on the palette chip when the full [label] is too long for it. */
    private class Tool(
        val group: Int, val mode: Mode, val kind: String, val sub: String, val icon: String, val label: Int,
        val viewId: Int = View.NO_ID, val short: Int = label,
    )

    /** What the scene on screen was built from: an unchanged key means there is nothing to rebuild. */
    private class SceneKey(
        val rows: List<MapEditEntity>, val frame: Enu, val surface: TerrainSurface?, val exag: Float,
        val selectedId: String?, val outlines: Boolean, val show: Boolean,
    ) {
        fun same(o: SceneKey?): Boolean = o != null && rows === o.rows && frame === o.frame && surface === o.surface &&
            exag == o.exag && selectedId == o.selectedId && outlines == o.outlines && show == o.show
    }

    private class ShapeEntry(val row: MapEditEntity, val frame: Enu, val shape: Shape?)

    /** One step of the undo history: the row before and after (null = it did not exist). */
    private class Op(val before: MapEditEntity?, val after: MapEditEntity?)

    private val main = Handler(Looper.getMainLooper())
    private val app = act.applicationContext
    private val density = act.resources.displayMetrics.density
    private val buildSeq = AtomicInteger(0)

    private val panel: View = act.findViewById(R.id.viewer_panel_edit)
    private val txtHint: TextView = act.findViewById(R.id.viewer_txt_edit_hint)
    private val card: View = act.findViewById(R.id.viewer_edit_card)
    private val txtCard: TextView = act.findViewById(R.id.viewer_txt_card)
    private val btnVoteUp: MaterialButton = act.findViewById(R.id.viewer_btn_vote_up)
    private val btnVoteDown: MaterialButton = act.findViewById(R.id.viewer_btn_vote_down)
    private val btnMove: MaterialButton = act.findViewById(R.id.viewer_btn_move)
    private val btnDetails: MaterialButton = act.findViewById(R.id.viewer_btn_details)
    private val btnDelete: MaterialButton = act.findViewById(R.id.viewer_btn_delete)
    private val modesRow: LinearLayout = act.findViewById(R.id.viewer_edit_modes)
    private val panelSliders: View = act.findViewById(R.id.viewer_panel_terrain)
    private val rowHeight: View = act.findViewById(R.id.viewer_slider_height_row)
    private val rowRadius: View = act.findViewById(R.id.viewer_slider_radius_row)
    private val txtHeight: TextView = act.findViewById(R.id.viewer_txt_height)
    private val txtRadius: TextView = act.findViewById(R.id.viewer_txt_radius)
    private val sliderHeight: Slider = act.findViewById(R.id.viewer_slider_height)
    private val sliderRadius: Slider = act.findViewById(R.id.viewer_slider_radius)
    private val actionsRow: View = act.findViewById(R.id.viewer_edit_actions)
    private val btnShapeDone: MaterialButton = act.findViewById(R.id.viewer_btn_shape_done)
    private val txtShape: TextView = act.findViewById(R.id.viewer_txt_shape)
    private val toolsBox: LinearLayout = act.findViewById(R.id.viewer_edit_tools)
    private val groupsRow: LinearLayout = act.findViewById(R.id.viewer_edit_groups)
    private val switchEdits: MaterialSwitch = act.findViewById(R.id.viewer_switch_edits)
    private val switchEdits2: MaterialSwitch = act.findViewById(R.id.viewer_switch_edits2)

    private val tools = ArrayList<Tool>()
    private val selectTool = Tool(GROUP_SELECT, Mode.SELECT, "", "", "", R.string.viewer_tab_select)
    private var tool = selectTool
    private var group = GROUP_SELECT
    private val toolViews = ArrayList<Pair<Tool, View>>()
    private val groupViews = ArrayList<View>()

    var editMode = false
        private set

    /** All active rows (mine and other authors'), votes included. */
    var rows: List<MapEditEntity> = emptyList()
        private set

    /** The latest merge of [rows] (set a moment after they change). */
    var merged: Merged = Merged.EMPTY
        private set

    var showEdits = true
        private set

    private var nicknames: Map<String, String> = emptyMap()
    private var selected: MapEditEntity? = null
    private var previewId: String? = null
    private var sliderDragging = false
    private var sliderBefore: MapEditEntity? = null
    private var moveArmed = false
    private var localVersion = 0
    private val undoStack = ArrayList<Op>()
    private val redoStack = ArrayList<Op>()
    private var sceneKey: SceneKey? = null
    private val shapeCache = HashMap<String, ShapeEntry>()

    // the latest merge and what it was made from (edit thread only): a change of the selection or of
    // the surface re-bakes the scene without merging thousands of rows again
    private var mergeRows: List<MapEditEntity>? = null
    private var mergeFrame: Enu? = null
    private var mergeResult: Merged = Merged.EMPTY

    // tool settings
    private var areaPolygon = false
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

    val count: Int get() = rows.size

    init {
        EditConsensus.onBadRecord = { id, t -> Log.w(GlUtil.TAG, "map suggestion $id skipped: $t") }
        buildTools()
        buildGroups()
        for (s in arrayOf(sliderHeight, sliderRadius)) s.labelBehavior = LabelFormatter.LABEL_GONE
        val shapeListener = Slider.OnChangeListener { _, _, fromUser ->
            if (fromUser) onSliderMoved()
            updateSliderLabels()
        }
        val shapeTouch = object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                sliderDragging = true
                sliderBefore = selected
            }

            override fun onStopTrackingTouch(slider: Slider) {
                sliderDragging = false
                commitSliderChange()
            }
        }
        sliderHeight.addOnChangeListener(shapeListener)
        sliderRadius.addOnChangeListener(shapeListener)
        sliderHeight.addOnSliderTouchListener(shapeTouch)
        sliderRadius.addOnSliderTouchListener(shapeTouch)

        act.findViewById<View>(R.id.viewer_btn_undo).setOnClickListener { undo() }
        act.findViewById<View>(R.id.viewer_btn_redo).setOnClickListener { redo() }
        act.findViewById<View>(R.id.viewer_btn_list).setOnClickListener { showList() }
        act.findViewById<View>(R.id.viewer_btn_edit_done).setOnClickListener { setEditMode(false) }
        btnShapeDone.setOnClickListener { finishShape() }
        act.findViewById<View>(R.id.viewer_btn_shape_back).setOnClickListener {
            if (draftN > 0) {
                draftN--
                updateDraft()
                updateOptions()
            }
        }
        btnDelete.setOnClickListener {
            val s = selected ?: return@setOnClickListener
            if (s.deviceId != host.ownId) {
                toast(R.string.viewer_edit_not_yours)
            } else {
                apply(Op(s, s.copy(deleted = true)), true)
                toast(R.string.viewer_edit_removed)
            }
        }
        btnMove.setOnClickListener {
            val s = selected ?: return@setOnClickListener
            if (s.deviceId != host.ownId) {
                toast(R.string.viewer_edit_not_yours)
                return@setOnClickListener
            }
            moveArmed = !moveArmed
            btnMove.isSelected = moveArmed
            updateHint()
        }
        btnDetails.setOnClickListener { selected?.let { showDetails(it) } }
        btnVoteUp.setOnClickListener { vote(1) }
        btnVoteDown.setOnClickListener { vote(-1) }
        val layer = { checked: Boolean -> setShowEdits(checked) }
        switchEdits.setOnCheckedChangeListener { _, c -> layer(c) }
        switchEdits2.setOnCheckedChangeListener { _, c -> layer(c) }
        selectGroup(GROUP_SELECT)
    }

    // ------------------------------------------------------------------ palette

    private fun buildTools() {
        fun area(group: Int, sub: String) {
            val c = EditCatalog.AREAS.first { it.sub == sub }
            tools.add(Tool(group, Mode.AREA, EditKind.AREA, sub, EditCatalog.safeIcon(c.icon), c.label))
        }
        fun place(group: Int, sub: String) {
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
            tools.add(Tool(group, Mode.POINT, EditKind.POI, sub, EditCatalog.safeIcon(c.icon), c.label, View.NO_ID, short))
        }
        area(GROUP_AREA, AreaSub.FOREST)
        tools.add(Tool(GROUP_AREA, Mode.POINT, EditKind.TREE, "", EditCatalog.icon(EditKind.TREE, ""), R.string.viewer_tool_tree, R.id.viewer_tool_tree))
        area(GROUP_AREA, AreaSub.STREAM)
        area(GROUP_AREA, AreaSub.CLIFF)
        area(GROUP_AREA, AreaSub.VALLEY)
        area(GROUP_AREA, AreaSub.ROCK)
        tools.add(Tool(GROUP_AREA, Mode.POINT, EditKind.ROCK, "", "🗿", R.string.viewer_tool_rock, R.id.viewer_tool_rock))
        area(GROUP_AREA, AreaSub.SNOW)

        tools.add(Tool(GROUP_HEIGHT, Mode.BUMP, EditKind.HILL, "", EditCatalog.icon(EditKind.HILL, ""), R.string.viewer_tool_hill, R.id.viewer_tool_hill))
        tools.add(Tool(GROUP_HEIGHT, Mode.BUMP, EditKind.VALLEY, "", EditCatalog.icon(EditKind.VALLEY, ""), R.string.viewer_tool_valley, R.id.viewer_tool_valley))

        for (c in EditCatalog.LIFTS) tools.add(Tool(GROUP_LIFTS, Mode.LINE, EditKind.LIFT, c.sub, EditCatalog.safeIcon(c.icon), c.label))
        tools.add(Tool(GROUP_LIFTS, Mode.POINT, EditKind.STATION, "", "🏠", R.string.viewer_tool_station))
        tools.add(Tool(GROUP_LIFTS, Mode.POINT, EditKind.PYLON, "", EditCatalog.icon(EditKind.PYLON, ""), R.string.viewer_tool_pylon))

        for (s in arrayOf("restaurant", "wc", "aid", "parking", "school", "meet", "rental", "view", "park", "webcam")) place(GROUP_PLACES, s)
        tools.add(Tool(GROUP_PLACES, Mode.POINT, EditKind.NOTE, "", EditCatalog.icon(EditKind.NOTE, ""), R.string.viewer_poi_note))

        tools.add(Tool(GROUP_PISTE, Mode.PISTE, EditKind.PISTE, "", EditCatalog.icon(EditKind.PISTE, ""), R.string.viewer_tool_piste))
        for (s in arrayOf(AreaSub.ICE, AreaSub.MOGULS, AreaSub.POWDER, AreaSub.CLOSED, AreaSub.SLOW)) area(GROUP_PISTE, s)
        for (s in arrayOf("hazard_rocks", "hazard_ice", "hazard_closed", "hazard_avalanche")) place(GROUP_PISTE, s)
    }

    private fun dp(v: Float): Int = (v * density).toInt()

    private fun buildGroups() {
        val labels = intArrayOf(
            R.string.viewer_tab_area, R.string.viewer_tab_height, R.string.viewer_tab_lifts,
            R.string.viewer_tab_places, R.string.viewer_tab_piste, R.string.viewer_tab_select,
        )
        val ids = intArrayOf(
            R.id.viewer_tab_area, R.id.viewer_tab_height, R.id.viewer_tab_lifts,
            R.id.viewer_tab_places, R.id.viewer_tab_piste, R.id.viewer_tab_select,
        )
        groupsRow.removeAllViews()
        for (g in labels.indices) {
            val tv = TextView(act)
            tv.id = ids[g]
            tv.setText(labels[g])
            tv.textSize = 13f
            tv.gravity = Gravity.CENTER
            tv.maxLines = 1
            tv.setTextColor(ContextCompat.getColor(act, R.color.skiin_text))
            tv.setBackgroundResource(R.drawable.viewer_chip_bg)
            tv.isClickable = true
            tv.setOnClickListener { selectGroup(g) }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, if (g == GROUP_PISTE) 1.35f else 1f)
            if (g > 0) lp.marginStart = dp(4f)
            groupsRow.addView(tv, lp)
            groupViews.add(tv)
        }
    }

    private fun chip(icon: String, label: String, id: Int, onClick: () -> Unit): View {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.setBackgroundResource(R.drawable.viewer_chip_bg)
        box.setPadding(dp(2f), dp(2f), dp(2f), dp(4f))
        box.isClickable = true
        if (id != View.NO_ID) box.id = id
        box.contentDescription = label
        val i = TextView(act)
        i.text = icon
        i.textSize = 20f
        i.gravity = Gravity.CENTER
        i.setTextColor(0xFFFFFFFF.toInt())
        box.addView(i, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(29f)))
        val t = TextView(act)
        t.text = label
        t.maxLines = 1
        t.gravity = Gravity.CENTER
        t.setTextColor(ContextCompat.getColor(act, R.color.skiin_text))
        // the chip has the width of its grid cell: a long label shrinks a little instead of being cut
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(t, 8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        box.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(17f)))
        box.setOnClickListener { onClick() }
        return box
    }

    private fun selectGroup(g: Int) {
        group = g
        for (i in groupViews.indices) groupViews[i].isSelected = i == g
        // what was being drawn with the old tool is settled before its chips go away
        settleDraft()
        toolsBox.removeAllViews()
        toolViews.clear()
        if (g == GROUP_SELECT) {
            toolsBox.visibility = View.GONE
            setTool(selectTool)
            return
        }
        toolsBox.visibility = View.VISIBLE
        // every tool of the group is on screen at once: a grid of one or two rows, never a strip that
        // hides half of them beyond the edge
        val list = tools.filter { it.group == g }
        val n = list.size
        val cols = if (n <= 5) max(1, n) else min(6, (n + 1) / 2)
        var row: LinearLayout? = null
        for (k in list.indices) {
            val t = list[k]
            if (k % cols == 0) {
                row = LinearLayout(act)
                row.orientation = LinearLayout.HORIZONTAL
                val rp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (k > 0) rp.topMargin = dp(4f)
                toolsBox.addView(row, rp)
            }
            val v = chip(t.icon, act.getString(t.short), t.viewId) { setTool(t) }
            v.contentDescription = act.getString(t.label)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (k % cols > 0) lp.marginStart = dp(4f)
            row!!.addView(v, lp)
            toolViews.add(t to v)
        }
        if (n % cols != 0 && row != null) {
            for (k in n % cols until cols) {
                val lp = LinearLayout.LayoutParams(0, 1, 1f)
                lp.marginStart = dp(4f)
                row.addView(View(act), lp)
            }
        }
        // a group opens with its first tool, except when the current tool already belongs to it
        setTool(if (tool.group == g) tool else (list.firstOrNull() ?: selectTool))
    }

    private fun setTool(t: Tool) {
        if (t !== tool) settleDraft()
        tool = t
        moveArmed = false
        btnMove.isSelected = false
        for ((tt, v) in toolViews) v.isSelected = tt === t
        if (t.mode != Mode.SELECT) select(null, false)
        updateOptions()
        updateHint()
        rebuild()
    }

    private fun modeChip(label: String, selected: Boolean, onClick: () -> Unit): View {
        val tv = TextView(act)
        tv.text = label
        tv.textSize = 13f
        tv.gravity = Gravity.CENTER
        tv.maxLines = 1
        tv.setTextColor(ContextCompat.getColor(act, R.color.skiin_text))
        tv.setBackgroundResource(R.drawable.viewer_chip_bg)
        tv.isSelected = selected
        tv.isClickable = true
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun setModes(labels: List<String>, current: Int, onPick: (Int) -> Unit) {
        modesRow.removeAllViews()
        for (i in labels.indices) {
            val v = modeChip(labels[i], i == current) {
                onPick(i)
                updateOptions()
                updateHint()
            }
            val lp = LinearLayout.LayoutParams(0, dp(34f), 1f)
            if (i > 0) lp.marginStart = dp(4f)
            modesRow.addView(v, lp)
        }
        modesRow.visibility = View.VISIBLE
    }

    /** What the sliders currently control: the selected row of mine when it has a size, else the tool. */
    private fun sliderTarget(): MapEditEntity? {
        val s = selected ?: return null
        if (s.deviceId != host.ownId) return null
        return if (EditKind.isBump(s.kind) || s.kind == EditKind.AREA || s.kind == EditKind.PISTE) s else null
    }

    private fun updateOptions() {
        // ---- choice chips
        modesRow.visibility = View.GONE
        when {
            tool.mode == Mode.AREA -> setModes(
                listOf(act.getString(R.string.viewer_edit_brush), act.getString(R.string.viewer_edit_polygon)),
                if (areaPolygon) 1 else 0,
            ) { i ->
                if ((i == 1) != areaPolygon) settleDraft()
                areaPolygon = i == 1
            }
            tool.kind == EditKind.STATION -> setModes(
                EditCatalog.STATIONS.map { act.getString(it.label) }, EditCatalog.STATIONS.indexOfFirst { it.sub == stationRole },
            ) { i -> stationRole = EditCatalog.STATIONS[i].sub }
            tool.mode == Mode.PISTE -> setModes(
                EditCatalog.DIFFICULTIES.map { EditCatalog.safeIcon(it.icon) + " " + act.getString(it.label) },
                EditCatalog.DIFFICULTIES.indexOfFirst { it.sub == difficulty },
            ) { i ->
                difficulty = EditCatalog.DIFFICULTIES[i].sub
                updateDraft()
            }
        }
        // ---- sliders
        var showH = false
        var showR = false
        val t = sliderTarget()
        if (t != null) {
            when {
                EditKind.isBump(t.kind) -> {
                    showH = true; showR = true
                    setRange(sliderHeight, 2f, 300f, abs(EditConsensus.signedHeightOf(t)))
                    setRange(sliderRadius, 10f, 500f, EditConsensus.radiusOf(t))
                }
                t.kind == EditKind.AREA -> {
                    val r = t.radiusM
                    if (r != null && r > 0.0) {
                        showR = true
                        setRange(sliderRadius, 2f, 120f, r.toFloat())
                    }
                    if (EditMeta.parse(t.note).sub == AreaSub.VALLEY) {
                        showH = true
                        setRange(sliderHeight, 2f, 100f, abs((t.heightDeltaM ?: 0.0).toFloat()))
                    }
                }
                else -> {
                    showR = true
                    setRange(sliderRadius, 4f, 40f, (t.radiusM ?: EditConsensus.DEFAULT_PISTE_HALF_M.toDouble()).toFloat())
                }
            }
        } else {
            when (tool.mode) {
                Mode.BUMP -> {
                    showH = true; showR = true
                    setRange(sliderHeight, 2f, 300f, bumpHeight)
                    setRange(sliderRadius, 10f, 500f, bumpRadius)
                }
                Mode.AREA -> {
                    if (!areaPolygon) {
                        showR = true
                        setRange(sliderRadius, 2f, 120f, if (tool.sub == AreaSub.STREAM) streamRadius else brushRadius)
                    }
                    if (tool.sub == AreaSub.VALLEY) {
                        showH = true
                        setRange(sliderHeight, 2f, 100f, valleyDepth)
                    }
                }
                Mode.PISTE -> {
                    showR = true
                    setRange(sliderRadius, 4f, 40f, pisteHalf)
                }
                else -> {}
            }
        }
        rowHeight.visibility = if (showH) View.VISIBLE else View.GONE
        rowRadius.visibility = if (showR) View.VISIBLE else View.GONE
        panelSliders.visibility = if (showH || showR) View.VISIBLE else View.GONE
        updateSliderLabels()
        // ---- finishing a shape made of taps
        val tapShape = (tool.mode == Mode.AREA && areaPolygon) || tool.mode == Mode.LINE || (tool.mode == Mode.PISTE && draftN > 0 && !painting)
        actionsRow.visibility = if (tapShape) View.VISIBLE else View.GONE
        btnShapeDone.setText(if (tool.mode == Mode.AREA) R.string.viewer_edit_shape_done else R.string.viewer_edit_line_done)
        txtShape.text = if (draftN > 0) act.getString(R.string.viewer_edit_shape_points, draftN) else ""
    }

    private fun setRange(s: Slider, lo: Float, hi: Float, value: Float) {
        val v = if (value.isNaN()) lo else value.coerceIn(lo, hi)
        s.valueFrom = min(s.valueFrom, lo)
        s.valueTo = max(s.valueTo, hi)
        s.value = v
        s.valueFrom = lo
        s.valueTo = hi
    }

    private fun updateSliderLabels() {
        val t = sliderTarget()
        val kind = t?.kind ?: tool.kind
        val down = if (t != null) (t.kind == EditKind.VALLEY || (t.kind != EditKind.HILL && (t.heightDeltaM ?: 0.0) < 0.0)) else (tool.kind == EditKind.VALLEY || tool.mode == Mode.AREA)
        txtHeight.text = act.getString(if (down) R.string.viewer_edit_height_down else R.string.viewer_edit_height_up, sliderHeight.value.roundToInt())
        val r = sliderRadius.value.roundToInt()
        txtRadius.text = when (kind) {
            EditKind.AREA -> act.getString(R.string.viewer_edit_brush_radius, r * 2)
            EditKind.PISTE -> act.getString(R.string.viewer_edit_piste_width, r * 2)
            else -> act.getString(R.string.viewer_edit_radius, r * 2)
        }
    }

    private fun updateHint() {
        val id = when {
            !showEdits -> R.string.viewer_edit_layer_off
            moveArmed -> R.string.viewer_edit_hint_move
            tool.mode == Mode.SELECT -> R.string.viewer_edit_hint_select
            tool.mode == Mode.BUMP -> if (selected != null) R.string.viewer_edit_hint_selected else R.string.viewer_edit_hint_terrain
            tool.mode == Mode.AREA -> if (areaPolygon) R.string.viewer_edit_hint_polygon else R.string.viewer_edit_hint_brush
            tool.mode == Mode.LINE -> R.string.viewer_edit_hint_lift
            tool.mode == Mode.PISTE -> R.string.viewer_edit_hint_piste
            else -> R.string.viewer_edit_hint_object
        }
        val n = rows.count { it.kind != EditKind.VOTE }
        txtHint.text = if (n > 0 && tool.mode == Mode.SELECT && !moveArmed) {
            act.getString(id) + " · " + act.getString(R.string.viewer_edit_count, n)
        } else {
            act.getString(id)
        }
    }

    // ------------------------------------------------------------------ mode

    fun setEditMode(on: Boolean) {
        if (on && host.frame() == null) {
            toast(R.string.viewer_edit_no_data)
            return
        }
        if (on == editMode) return
        // leaving in the middle of a shape: a complete one is kept (it can be undone), never dropped silently
        if (!on) settleDraft()
        editMode = on
        panel.visibility = if (on) View.VISIBLE else View.GONE
        cancelDraft()
        if (on) {
            if (!showEdits) setShowEdits(true)
            selectGroup(GROUP_SELECT)
        } else {
            select(null, false)
            moveArmed = false
        }
        host.onEditModeChanged(on)
        updateHint()
        rebuild()
    }

    fun setShowEdits(show: Boolean) {
        if (switchEdits.isChecked != show) switchEdits.isChecked = show
        if (switchEdits2.isChecked != show) switchEdits2.isChecked = show
        if (show == showEdits) return
        showEdits = show
        host.queueGl { it.showEdits = show }
        updateHint()
        rebuild()
    }

    /**
     * "Back" while something is in progress: ends the shape being drawn (kept when complete) or the
     * armed move. @return false when there was nothing to end (the caller then leaves the edit mode).
     */
    fun onBack(): Boolean {
        if (draftN > 0 && !painting) {
            settleDraft()
            updateOptions()
            return true
        }
        if (moveArmed) {
            moveArmed = false
            btnMove.isSelected = false
            updateHint()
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
            Mode.AREA -> areaPolygon && draftN >= 3
            Mode.LINE, Mode.PISTE -> draftN >= 2
            else -> false
        }
        if (complete) {
            val before = rows.size
            finishShape()
            if (rows.size > before) toast(R.string.viewer_edit_draft_saved)
        } else {
            toast(R.string.viewer_edit_draft_dropped)
        }
        cancelDraft()
    }

    /** One finger draws instead of panning (brush tools). */
    fun paintActive(): Boolean =
        editMode && showEdits && !moveArmed && ((tool.mode == Mode.AREA && !areaPolygon) || tool.mode == Mode.PISTE)

    // ------------------------------------------------------------------ touch

    private fun tolerance(): Float = max(12.0, camera.goalDistance() * 0.035).toFloat()

    fun onTap(px: Float, py: Float) {
        if (!editMode) return
        val frame = host.frame()
        if (frame == null) {
            toast(R.string.viewer_edit_no_data)
            return
        }
        if (!showEdits) {
            toast(R.string.viewer_edit_layer_off)
            return
        }
        val hit = host.pickGround(px, py)
        if (hit == null) {
            toast(R.string.viewer_edit_no_ground)
            return
        }
        val x = hit[0]
        val y = hit[1]
        val tol = tolerance()
        val sel = selected
        val placing = tool.mode != Mode.SELECT || (moveArmed && sel != null)
        if (placing && !host.nearMap(x, y)) {
            // a tap on the empty background far from the mountain would make an invisible record
            toast(R.string.viewer_edit_off_map)
            return
        }
        if (moveArmed && sel != null) {
            moveTo(sel, frame, x, y)
            return
        }
        when (tool.mode) {
            Mode.SELECT -> select(findNear(frame, x, y, tol, null), false)

            Mode.POINT -> {
                val sub = when (tool.kind) {
                    EditKind.STATION -> stationRole
                    else -> tool.sub
                }
                val e = newRow(tool.kind, frame, x, y, null, null, "", EditMeta(sub = sub).encode())
                add(e)
                if (tool.kind == EditKind.NOTE) showDetails(e)
            }

            Mode.BUMP -> {
                val near = findNear(frame, x, y, tol) { EditKind.isBump(it.kind) }
                if (near != null && near.deviceId == host.ownId && near.kind == tool.kind) {
                    // tapping one of my own height suggestions selects it for reshaping
                    select(near, false)
                } else if (sel != null) {
                    // a tap elsewhere only lets go of the one being shaped; the next tap makes a new one
                    select(null, false)
                } else {
                    val r = sliderRadius.value.toDouble()
                    val h = min(sliderHeight.value.toDouble(), maxBumpHeight(r.toFloat()).toDouble())
                    add(newRow(tool.kind, frame, x, y, r, if (tool.kind == EditKind.HILL) h else -h, "", ""))
                }
            }

            Mode.AREA -> if (areaPolygon) {
                // a tap on the first corner closes the polygon
                if (draftN >= 3 && hypot(x - draft[0], y - draft[1]) <= tol * 0.6f) finishShape() else addDraftPoint(x, y)
            } else {
                draftN = 0
                addDraftPoint(x, y)
                commitStroke(frame)
            }

            Mode.LINE, Mode.PISTE -> addDraftPoint(x, y)
        }
    }

    fun onPaint(phase: Int, px: Float, py: Float) {
        val frame = host.frame() ?: return
        when (phase) {
            ViewerTouch.PAINT_START -> {
                draftN = 0
                painting = true
                val hit = host.pickGround(px, py)
                if (hit != null) {
                    if (host.nearMap(hit[0], hit[1])) {
                        addDraftPoint(hit[0], hit[1])
                    } else {
                        painting = false
                        toast(R.string.viewer_edit_off_map)
                    }
                }
            }

            ViewerTouch.PAINT_MOVE -> {
                if (!painting) return
                val hit = host.pickGround(px, py) ?: return
                if (!host.nearMap(hit[0], hit[1])) return
                val step = max(1.5f, tolerance() * 0.12f)
                if (draftN > 0 && hypot(hit[0] - draft[draftN * 2 - 2], hit[1] - draft[draftN * 2 - 1]) < step) return
                if (draftN >= MAX_STROKE_POINTS) return
                addDraftPoint(hit[0], hit[1])
            }

            ViewerTouch.PAINT_END -> {
                if (!painting) return
                painting = false
                if (draftN >= 1) commitStroke(frame) else cancelDraft()
            }

            else -> {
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
        updateDraft()
        if (!painting) updateOptions()
    }

    private fun cancelDraft() {
        if (draftN == 0 && !painting) return
        draftN = 0
        painting = false
        updateDraft()
    }

    private fun currentBrush(): Float = when {
        tool.mode == Mode.PISTE -> if (painting) sliderRadius.value else 0f
        tool.mode == Mode.AREA && !areaPolygon -> sliderRadius.value
        else -> 0f
    }

    private fun draftColor(): FloatArray = when (tool.mode) {
        Mode.PISTE -> EditModel.pisteColor(difficulty)
        Mode.LINE -> EditModel.liftColor(tool.sub)
        Mode.AREA -> EditModel.areaColor(tool.sub)
        else -> floatArrayOf(1f, 0.22f, 0.62f)
    }

    private fun updateDraft() {
        val d = if (draftN == 0) {
            EditModel.NO_DRAFT
        } else {
            val tgt = DoubleArray(3)
            camera.goalTarget(tgt)
            val fallbackZ = (tgt[2] / host.exaggeration() + host.z0()).toFloat()
            try {
                EditModel.draft(height, fallbackZ, draft, draftN, currentBrush(), tool.mode == Mode.AREA && areaPolygon, draftColor())
            } catch (t: Throwable) {
                Log.e(GlUtil.TAG, "draft mesh failed", t)
                EditModel.NO_DRAFT
            }
        }
        host.queueGl { it.setDraft(d) }
    }

    /** The finger lifted: the painted stroke becomes an area or a piste. */
    private fun commitStroke(frame: Enu) {
        val radius = sliderRadius.value
        val pts = distinct(Shape.simplify(draft, draftN, max(0.8f, radius * 0.12f)), false)
        val n = pts.size / 2
        val shape = Shape(pts, radius)
        val e = if (tool.mode == Mode.PISTE) {
            if (n < 2) {
                cancelDraft()
                return
            }
            pisteHalf = radius
            newRow(EditKind.PISTE, frame, pts[0], pts[1], radius.toDouble(), null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = difficulty).encode())
        } else {
            if (tool.sub == AreaSub.STREAM) streamRadius = radius else brushRadius = radius
            val depth = if (tool.sub == AreaSub.VALLEY) -sliderHeight.value.toDouble() else null
            newRow(
                EditKind.AREA, frame, shape.centreX(), shape.centreY(), radius.toDouble(), depth,
                GeoCodec.fromLocal(frame, pts), EditMeta(sub = tool.sub).encode(),
            )
        }
        draftN = 0
        updateDraft()
        add(e)
    }

    /** "Close shape" / "finish line": the tapped corners become a polygon area, a lift or a piste. */
    private fun finishShape() {
        val frame = host.frame() ?: return
        val pts = distinct(draft.copyOf(draftN * 2), tool.mode == Mode.AREA)
        val e: MapEditEntity
        when (tool.mode) {
            Mode.AREA -> {
                if (pts.size < 6) {
                    toast(R.string.viewer_edit_shape_need3)
                    return
                }
                val shape = Shape(pts, 0f)
                val depth = if (tool.sub == AreaSub.VALLEY) -sliderHeight.value.toDouble() else null
                e = newRow(EditKind.AREA, frame, shape.centreX(), shape.centreY(), null, depth, GeoCodec.fromLocal(frame, pts), EditMeta(sub = tool.sub).encode())
            }
            Mode.LINE, Mode.PISTE -> {
                if (pts.size < 4) {
                    toast(R.string.viewer_edit_line_need2)
                    return
                }
                e = if (tool.mode == Mode.LINE) {
                    newRow(EditKind.LIFT, frame, pts[0], pts[1], null, null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = tool.sub).encode())
                } else {
                    newRow(EditKind.PISTE, frame, pts[0], pts[1], sliderRadius.value.toDouble(), null, GeoCodec.fromLocal(frame, pts), EditMeta(sub = difficulty).encode())
                }
            }
            else -> return
        }
        draftN = 0
        updateDraft()
        add(e)
        updateOptions()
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

    private fun add(e: MapEditEntity) {
        apply(Op(null, e), true)
        // a new height suggestion stays selected so the sliders shape it; other things are just placed
        if (EditKind.isBump(e.kind)) select(rows.firstOrNull { it.editId == e.editId }, false)
    }

    /**
     * Applies one step: puts [Op.after] in place of [Op.before] (a deleted or missing "after" removes
     * the row), writes it to the database with a fresh time and, when [record] is set, remembers the
     * step for undo.
     */
    private fun apply(op: Op, record: Boolean) {
        val now = System.currentTimeMillis()
        val id = (op.after ?: op.before ?: return).editId
        val after = op.after
        val stored: MapEditEntity
        if (after == null || after.deleted) {
            val gone = (after ?: op.before!!).copy(deleted = true, timeMs = now)
            rows = rows.filter { it.editId != id }
            stored = gone
            if (selected?.editId == id) select(null, false)
        } else {
            val live = after.copy(deleted = false, timeMs = now)
            var replaced = false
            val list = ArrayList<MapEditEntity>(rows.size + 1)
            for (r in rows) {
                if (r.editId == id) {
                    list.add(live)
                    replaced = true
                } else {
                    list.add(r)
                }
            }
            if (!replaced) list.add(live)
            rows = list
            stored = live
            if (selected?.editId == id) selected = live
        }
        if (EditKind.isBump(stored.kind)) previewId = id
        if (record) {
            undoStack.add(op)
            if (undoStack.size > 200) undoStack.removeAt(0)
            redoStack.clear()
        }
        localVersion++
        persist(stored)
        updateHint()
        refreshCard()
        rebuild()
    }

    private fun undo() {
        if (draftN > 0) {
            // first undo what is being drawn
            draftN--
            updateDraft()
            updateOptions()
            return
        }
        if (undoStack.isEmpty()) {
            toast(R.string.viewer_edit_nothing_to_undo)
            return
        }
        val op = undoStack.removeAt(undoStack.size - 1)
        redoStack.add(op)
        apply(Op(op.after, op.before ?: op.after!!.copy(deleted = true)), false)
        toast(if (op.before == null) R.string.viewer_edit_removed else R.string.viewer_edit_restored)
    }

    private fun redo() {
        if (redoStack.isEmpty()) {
            toast(R.string.viewer_edit_nothing_to_redo)
            return
        }
        val op = redoStack.removeAt(redoStack.size - 1)
        undoStack.add(op)
        apply(Op(op.before, op.after ?: op.before!!.copy(deleted = true)), false)
        toast(R.string.viewer_edit_restored)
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
                if (version != localVersion || sliderDragging) return@post
                if (list != rows) {
                    rows = list
                    val s = selected
                    if (s != null) selected = list.firstOrNull { it.editId == s.editId }
                    if (editMode) {
                        updateHint()
                        refreshCard()
                    }
                    rebuild()
                }
            }
        }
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
        val snapshot = rows
        val selectedId = if (editMode) selected?.editId else null
        val outlines = editMode
        val tgt = DoubleArray(3)
        camera.goalTarget(tgt)
        val exag = host.exaggeration()
        val fallbackZ = (tgt[2] / exag + host.z0()).toFloat()
        val own = host.ownId
        val show = showEdits
        // nothing that the scene shows changed (a tool was picked, new GPS rows arrived ...): keep it
        val key = SceneKey(snapshot, frame, height.surface, exag, selectedId, outlines, show)
        if (key.same(sceneKey)) return
        sceneKey = key
        val seq = buildSeq.incrementAndGet()
        val queued = host.runEdit {
            if (seq != buildSeq.get()) return@runEdit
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
                EditModel.build(m, snapshot, frame, height, fallbackZ, selectedId, outlines, exag)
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
            host.queueGl { it.setEdits(scene) }
            main.post {
                merged = m
                host.onOverlay(if (show) m.heights else HeightOverlay.EMPTY)
                if (editMode) refreshCard()
            }
        }
        if (!queued) sceneKey = null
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

    // ------------------------------------------------------------------ sliders

    private fun onSliderMoved() {
        val t = sliderTarget()
        if (t == null) {
            // settings of the tool for the next thing placed
            when (tool.mode) {
                Mode.BUMP -> {
                    bumpRadius = sliderRadius.value
                    if (sliderHeight.value > maxBumpHeight(bumpRadius)) sliderHeight.value = maxBumpHeight(bumpRadius)
                    bumpHeight = sliderHeight.value
                }
                Mode.AREA -> {
                    if (!areaPolygon) {
                        if (tool.sub == AreaSub.STREAM) streamRadius = sliderRadius.value else brushRadius = sliderRadius.value
                    }
                    if (tool.sub == AreaSub.VALLEY) valleyDepth = sliderHeight.value
                }
                Mode.PISTE -> pisteHalf = sliderRadius.value
                else -> {}
            }
            return
        }
        // live reshaping of the selected row (saved when the finger lifts)
        var h = sliderHeight.value.toDouble()
        val r = sliderRadius.value.toDouble()
        if (EditKind.isBump(t.kind) && h > maxBumpHeight(r.toFloat())) {
            h = maxBumpHeight(r.toFloat()).toDouble()
            sliderHeight.value = h.toFloat().coerceIn(sliderHeight.valueFrom, sliderHeight.valueTo)
        }
        val n = when {
            EditKind.isBump(t.kind) -> {
                val signed = when (t.kind) {
                    EditKind.VALLEY -> -h
                    EditKind.HILL -> h
                    else -> if ((t.heightDeltaM ?: 0.0) < 0.0) -h else h
                }
                bumpHeight = h.toFloat()
                bumpRadius = r.toFloat()
                t.copy(radiusM = r, heightDeltaM = signed)
            }
            t.kind == EditKind.AREA -> t.copy(
                radiusM = if (t.radiusM != null) r else null,
                heightDeltaM = if (EditMeta.parse(t.note).sub == AreaSub.VALLEY) -h else t.heightDeltaM,
            )
            else -> t.copy(radiusM = r)
        }
        rows = rows.map { if (it.editId == n.editId) n else it }
        selected = n
        if (EditKind.isBump(n.kind)) previewId = n.editId
        localVersion++
        if (EditKind.isBump(n.kind)) {
            // the surface follows the slider at once (shader preview); the mesh catches up
            host.onOverlay(if (showEdits) merged.heights else HeightOverlay.EMPTY)
        }
        rebuild()
        // sliders moved without a touch sequence (keyboard / accessibility): save right away
        if (!sliderDragging) {
            sliderBefore = t
            commitSliderChange()
        }
    }

    private fun commitSliderChange() {
        val before = sliderBefore
        sliderBefore = null
        val now = selected ?: return
        if (before == null || before.editId != now.editId || now.deviceId != host.ownId) return
        if (before.radiusM == now.radiusM && before.heightDeltaM == now.heightDeltaM) return
        apply(Op(before, now), true)
    }

    /** The screen is being left in the middle of a slider drag: that change still counts. */
    fun flush() {
        if (sliderDragging) {
            sliderDragging = false
            commitSliderChange()
        }
    }

    // ------------------------------------------------------------------ selection

    private fun select(e: MapEditEntity?, announce: Boolean) {
        if (e == null && announce && selected == null) toast(R.string.viewer_edit_nothing_here)
        val changed = selected?.editId != e?.editId
        selected = e
        moveArmed = false
        btnMove.isSelected = false
        if (e != null && EditKind.isBump(e.kind)) previewId = e.editId
        refreshCard()
        updateOptions()
        updateHint()
        if (changed) rebuild()
    }

    private fun describe(e: MapEditEntity): String {
        val meta = EditMeta.parse(e.note)
        val sb = StringBuilder()
        sb.append(EditCatalog.icon(e.kind, meta.sub)).append(' ').append(act.getString(EditCatalog.label(e.kind, meta.sub)))
        if (meta.name.isNotBlank()) sb.append(" · ").append(isolate(meta.name))
        return sb.toString()
    }

    /** Wraps free text (often Latin letters inside a Hebrew line) so it cannot reorder what is around it. */
    private fun isolate(s: String): String = FSI + s + PDI

    private fun authorName(e: MapEditEntity): String =
        if (e.deviceId == host.ownId) act.getString(R.string.viewer_edit_mine)
        else act.getString(R.string.viewer_edit_by, isolate(nicknames[e.deviceId] ?: DeviceIdentity.shortOf(e.deviceId)))

    /** Second line of a card / list row: who said it, when (optional), and what the others think of it. */
    private fun byLine(e: MapEditEntity, time: String?): String {
        val tally = merged.tallyOf(e.editId)
        val sb = StringBuilder(authorName(e))
        if (time != null) sb.append(" · ").append(isolate(time))
        if (tally.up > 0 || tally.down > 0) {
            sb.append(" · ").append(isolate("👍 " + tally.up)).append(" · ").append(isolate("👎 " + tally.down))
        }
        if (tally.rejected) sb.append(" · ").append(act.getString(R.string.viewer_edit_rejected))
        return sb.toString()
    }

    private fun refreshCard() {
        val e = selected
        if (e == null || !editMode) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val meta = EditMeta.parse(e.note)
        val tally = merged.tallyOf(e.editId)
        val sb = StringBuilder(describe(e))
        // one line while nobody voted (keeps the panel low), the voices on a line of their own
        if (tally.up == 0 && tally.down == 0) sb.append(" · ").append(authorName(e)) else sb.append('\n').append(byLine(e, null))
        if (meta.text.isNotBlank()) sb.append('\n').append(meta.text)
        txtCard.text = sb
        val mine = e.deviceId == host.ownId
        btnVoteUp.visibility = if (mine) View.GONE else View.VISIBLE
        btnVoteDown.visibility = if (mine) View.GONE else View.VISIBLE
        btnMove.visibility = if (mine) View.VISIBLE else View.GONE
        btnDetails.visibility = if (mine) View.VISIBLE else View.GONE
        btnDelete.visibility = if (mine) View.VISIBLE else View.GONE
        btnVoteUp.isSelected = tally.mine > 0
        btnVoteDown.isSelected = tally.mine < 0
        btnVoteUp.alpha = if (tally.mine < 0) 0.55f else 1f
        btnVoteDown.alpha = if (tally.mine > 0) 0.55f else 1f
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
            toast(R.string.viewer_edit_vote_removed)
            return
        }
        val v = MapEditEntity(
            editId = id, deviceId = host.ownId, timeMs = System.currentTimeMillis(), kind = EditKind.VOTE,
            lat = e.lat, lon = e.lon, heightDeltaM = sign.toDouble(), note = EditMeta(target = e.editId).encode(),
        )
        apply(Op(old, v), true)
        toast(if (sign > 0) R.string.viewer_edit_voted_up else R.string.viewer_edit_voted_down)
    }

    /** Moves one of my rows so that its reference point lands on (x, y); a shape moves as a whole. */
    private fun moveTo(e: MapEditEntity, frame: Enu, x: Float, y: Float) {
        moveArmed = false
        btnMove.isSelected = false
        if (e.deviceId != host.ownId) return
        val ox = frame.east(e.lon).toFloat()
        val oy = frame.north(e.lat).toFloat()
        var geometry = e.geometry
        if (geometry.isNotEmpty()) {
            val pts = GeoCodec.toLocal(frame, geometry)
            var i = 0
            while (i + 1 < pts.size) {
                pts[i] += x - ox
                pts[i + 1] += y - oy
                i += 2
            }
            geometry = GeoCodec.fromLocal(frame, pts)
        }
        apply(Op(e, e.copy(lat = frame.lat(y.toDouble()), lon = frame.lon(x.toDouble()), geometry = geometry)), true)
        toast(R.string.viewer_edit_moved)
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

    /** Name, note and type of one of my rows. */
    private fun showDetails(e: MapEditEntity) {
        if (e.deviceId != host.ownId) {
            toast(R.string.viewer_edit_not_yours)
            return
        }
        val meta = EditMeta.parse(e.note)
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20f), dp(8f), dp(20f), 0)
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val choices = EditCatalog.choices(e.kind)
        var spinner: Spinner? = null
        if (choices != null) {
            val sp = Spinner(act)
            val labels = choices.map { EditCatalog.safeIcon(it.icon) + "  " + act.getString(it.label) }
            sp.adapter = ArrayAdapter(act, android.R.layout.simple_spinner_dropdown_item, labels)
            sp.setSelection(max(0, choices.indexOfFirst { it.sub == meta.sub }))
            box.addView(sp)
            spinner = sp
        }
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
                val sub = if (spinner != null && choices != null) choices[spinner.selectedItemPosition.coerceIn(0, choices.size - 1)].sub else meta.sub
                val m = meta.copy(sub = sub, name = if (named) name.text.toString().trim() else meta.name, text = note.text.toString().trim())
                var next = cur.copy(note = m.encode())
                // an area that becomes a valley gets a depth, one that stops being a valley loses it
                if (cur.kind == EditKind.AREA) {
                    next = if (sub == AreaSub.VALLEY) next.copy(heightDeltaM = cur.heightDeltaM ?: -valleyDepth.toDouble()) else next.copy(heightDeltaM = null)
                }
                if (next != cur) apply(Op(cur, next), true)
                updateOptions()
            }
            .show()
    }

    /** All recommendations, mine or the others', newest first; a tap flies there and selects it. */
    private fun showList() {
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(12f), dp(4f), dp(12f), 0)
        val tabs = LinearLayout(act)
        tabs.orientation = LinearLayout.HORIZONTAL
        val list = ListView(act)
        val empty = TextView(act)
        empty.setText(R.string.viewer_edit_list_empty)
        empty.setTextColor(ContextCompat.getColor(act, R.color.skiin_text_dim))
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
                    setTextColor(ContextCompat.getColor(act, R.color.skiin_text))
                    setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
                    setLineSpacing(0f, 1.15f)
                }
                val e = shown[position]
                val sb = StringBuilder(describe(e))
                sb.append('\n').append(byLine(e, fmt.format(Date(e.timeMs))))
                val text = EditMeta.parse(e.note).text
                if (text.isNotBlank()) sb.append('\n').append(text)
                tv.text = sb
                return tv
            }
        }
        list.adapter = adapter
        var mineTab = true
        val tabViews = ArrayList<View>()
        fun fill() {
            val own = host.ownId
            shown = rows.filter { it.kind != EditKind.VOTE && (it.deviceId == own) == mineTab }.sortedByDescending { it.timeMs }
            adapter.notifyDataSetChanged()
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            for (i in tabViews.indices) tabViews[i].isSelected = (i == 0) == mineTab
        }
        val own = host.ownId
        val nMine = rows.count { it.kind != EditKind.VOTE && it.deviceId == own }
        val nOther = rows.count { it.kind != EditKind.VOTE && it.deviceId != own }
        val labels = arrayOf(
            act.getString(R.string.viewer_edit_mine) + " ($nMine)",
            act.getString(R.string.viewer_edit_others) + " ($nOther)",
        )
        for (i in labels.indices) {
            val v = modeChip(labels[i], false) {
                mineTab = i == 0
                fill()
            }
            val lp = LinearLayout.LayoutParams(0, dp(38f), 1f)
            if (i > 0) lp.marginStart = dp(6f)
            tabs.addView(v, lp)
            tabViews.add(v)
        }
        box.addView(tabs)
        box.addView(empty)
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380f)))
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

    /** Withdraws every recommendation and vote of this device (after asking). */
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
        val now = System.currentTimeMillis()
        rows = rows.filter { it.deviceId != own }
        select(null, false)
        undoStack.clear()
        redoStack.clear()
        localVersion++
        for (e in mine) persist(e.copy(deleted = true, timeMs = now))
        previewId = null
        updateHint()
        rebuild()
        toast(R.string.viewer_edit_removed)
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
        host.flyTo(x, y, span)
        if (group != GROUP_SELECT) selectGroup(GROUP_SELECT)
        select(rows.firstOrNull { it.editId == e.editId }, false)
    }

    private fun toast(resId: Int) {
        try {
            Toast.makeText(act, resId, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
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
            "tool=${act.getString(tool.label)} selected=${selected?.kind} draft=$draftN"
    }

    private companion object {
        const val GROUP_AREA = 0
        const val GROUP_HEIGHT = 1
        const val GROUP_LIFTS = 2
        const val GROUP_PLACES = 3
        const val GROUP_PISTE = 4
        const val GROUP_SELECT = 5
        const val MAX_STROKE_POINTS = 1500

        /** Points of a shape closer than this (metres) are one point. */
        const val MIN_POINT_GAP_M = 0.3f

        /** Unicode "first strong isolate" / "pop directional isolate". */
        const val FSI = "\u2068"
        const val PDI = "\u2069"
    }
}
