package app.skiin.stats

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import app.skiin.R
import app.skiin.resorts.Resorts
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import app.skiin.viewer.Viewer3DActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Calendar
import kotlin.math.max

/**
 * The statistics screen: what a skier wants to see after (and during) a ski day.
 *
 * Whose numbers (any device that has points on this phone: this one, imported files, synced friends),
 * which day (or "all time"), then: top speed as the hero with vertical / distance / runs, a grid of
 * the other numbers, speed and altitude over the day ([StatsChartView]), the list of runs (a tap shows
 * the run on the 3D map and can replay it), a comparison between the skiers, and personal records.
 *
 * Everything is computed from the recorded fixes by [StatsRepo] / [SkiStats] on a background thread.
 *
 * Open it with [Ux.openStats]. Extras: [EXTRA_DEVICE] (whose numbers to show first), [EXTRA_FOR_RESULT]
 * (the 3D map opened it: a chosen run is handed back as the result instead of opening a second map).
 */
class StatsActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var index: StatsIndex? = null
    private var sums: Map<String, List<DaySummary>> = emptyMap()
    private var deviceId = ""
    private var dayStart = ALL
    private var day: DayStats? = null
    private var metric = 0
    private var loadSeq = 0
    private var firstLoad = true

    private lateinit var content: View
    private lateinit var progress: View
    private lateinit var daysBox: LinearLayout
    private lateinit var tiles: LinearLayout
    private lateinit var runsBox: LinearLayout
    private lateinit var board: LinearLayout
    private lateinit var boardMetrics: LinearLayout
    private lateinit var records: LinearLayout
    private lateinit var chart: StatsChartView
    private lateinit var empty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
        } catch (_: Throwable) {
        }
        Ui.forceRtl(this)
        setContentView(R.layout.activity_stats)
        Ui.applySystemBarInsets(findViewById(R.id.stats_root))

        content = findViewById(R.id.stats_content)
        progress = findViewById(R.id.stats_progress)
        daysBox = findViewById(R.id.stats_days)
        tiles = findViewById(R.id.stats_tiles)
        runsBox = findViewById(R.id.stats_runs)
        board = findViewById(R.id.stats_board)
        boardMetrics = findViewById(R.id.stats_board_metrics)
        records = findViewById(R.id.stats_records)
        chart = findViewById(R.id.stats_chart)
        empty = findViewById(R.id.stats_empty)

        deviceId = savedInstanceState?.getString(STATE_DEVICE) ?: intent.getStringExtra(EXTRA_DEVICE) ?: ""
        dayStart = savedInstanceState?.getLong(STATE_DAY, UNSET) ?: UNSET
        metric = savedInstanceState?.getInt(STATE_METRIC, 0) ?: 0

        findViewById<View>(R.id.stats_btn_back).setOnClickListener {
            Ux.tick(it)
            finish()
        }
        findViewById<View>(R.id.stats_device).setOnClickListener {
            Ux.tick(it)
            pickDevice()
        }
        buildLegend()
        buildMetricChips()
        content.visibility = View.INVISIBLE
        progress.visibility = View.VISIBLE
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DEVICE, deviceId)
        outState.putLong(STATE_DAY, dayStart)
        outState.putInt(STATE_METRIC, metric)
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ loading

    /** Devices, days and the summary of every day of every device (cached: only new days cost anything). */
    private fun load() {
        val seq = ++loadSeq
        val app = applicationContext
        StatsRepo.exec.execute {
            val idx = StatsRepo.index(app)
            val all = HashMap<String, List<DaySummary>>()
            for (d in idx.devices) all[d.deviceId] = StatsRepo.summaries(app, idx, d.deviceId)
            main.post {
                if (destroyed || seq != loadSeq) return@post
                index = idx
                sums = all
                chooseDefaults(idx)
                firstLoad = false
                renderFrame()
                loadDay()
            }
        }
    }

    private fun chooseDefaults(idx: StatsIndex) {
        fun active(id: String) = sums[id]?.any { it.active } == true
        if (idx.device(deviceId) == null) {
            // this phone when it has skied; else whoever has (a phone that only imported its friends)
            deviceId = when {
                idx.ownId.isNotEmpty() && active(idx.ownId) -> idx.ownId
                else -> idx.devices.firstOrNull { active(it.deviceId) }?.deviceId ?: idx.devices.firstOrNull()?.deviceId ?: ""
            }
        }
        val list = sums[deviceId] ?: emptyList()
        if (dayStart == UNSET || (dayStart != ALL && list.none { it.dayStartMs == dayStart })) {
            dayStart = (list.firstOrNull { it.active } ?: list.firstOrNull())?.dayStartMs ?: ALL
        }
    }

    private fun loadDay() {
        val seq = loadSeq
        val id = deviceId
        val ds = dayStart
        if (ds == ALL || id.isEmpty()) {
            day = null
            renderBody()
            return
        }
        val cached = day
        if (cached == null || cached.deviceId != id || cached.summary.dayStartMs != ds) progress.visibility = View.VISIBLE
        val app = applicationContext
        StatsRepo.exec.execute {
            val d = StatsRepo.day(app, id, ds)
            main.post {
                if (destroyed || seq != loadSeq || id != deviceId || ds != dayStart) return@post
                day = d
                renderBody()
            }
        }
    }

    // ------------------------------------------------------------------ the frame: device, days

    private fun renderFrame() {
        val idx = index ?: return
        val dev = idx.device(deviceId)
        findViewById<TextView>(R.id.stats_device_name).text =
            if (dev == null) getString(R.string.ui_dash) else if (dev.isSelf) getString(R.string.stats_me, dev.name) else dev.name
        findViewById<View>(R.id.stats_device_dot).background = dot(dev?.color ?: 0)
        findViewById<View>(R.id.stats_device).visibility = if (idx.devices.size > 1) View.VISIBLE else View.INVISIBLE

        daysBox.removeAllViews()
        val list = sums[deviceId] ?: emptyList()
        val shown = list.filter { it.active || it.dayStartMs == dayStart }
        for (s in shown) daysBox.addView(chip(StatsFmt.day(this, s.dayStartMs), s.dayStartMs == dayStart) { selectDay(s.dayStartMs) })
        if (shown.isNotEmpty()) daysBox.addView(chip(getString(R.string.stats_all_time), dayStart == ALL) { selectDay(ALL) })
        findViewById<View>(R.id.stats_days_scroll).visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun selectDay(ds: Long) {
        if (ds == dayStart) return
        dayStart = ds
        loadSeq++
        renderFrame()
        loadDay()
    }

    private fun selectDevice(id: String) {
        if (id == deviceId) return
        deviceId = id
        val list = sums[id] ?: emptyList()
        // the same day when that skier was out too, else the last day he skied
        if (dayStart != ALL && list.none { it.dayStartMs == dayStart && it.active }) {
            dayStart = (list.firstOrNull { it.active } ?: list.firstOrNull())?.dayStartMs ?: ALL
        }
        loadSeq++
        renderFrame()
        loadDay()
        findViewById<View>(R.id.stats_scroll).scrollTo(0, 0)
    }

    /** Whose numbers: a short list in the look of the app (colour of the skier, name, a tick on the current one). */
    private fun pickDevice() {
        val idx = index ?: return
        if (idx.devices.isEmpty()) return
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.setPadding(dp(12), dp(4), dp(12), dp(12))
        val dlg = MaterialAlertDialogBuilder(this).setTitle(R.string.stats_pick_device).setView(box).create()
        for (dev in idx.devices) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumHeight = dp(54)
            row.setBackgroundResource(R.drawable.bg_stats_row)
            row.setPaddingRelative(dp(14), 0, dp(12), 0)
            val dotView = View(this)
            dotView.background = dot(dev.color)
            row.addView(dotView, LinearLayout.LayoutParams(dp(12), dp(12)))
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val name = TextView(this, null, 0, R.style.SkiIn_Text_Subtitle)
            name.text = if (dev.isSelf) getString(R.string.stats_me, dev.name) else dev.name
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            col.addView(name)
            val t = SkiStats.allTime(sums[dev.deviceId] ?: emptyList())
            val sub = TextView(this, null, 0, R.style.SkiIn_Text_Label)
            sub.text = if (t.days == 0) getString(R.string.stats_board_none)
            else getString(R.string.stats_day_line, StatsFmt.int(t.runs), StatsFmt.int(t.vertM.toFloat()))
            col.addView(sub)
            val clp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            clp.marginStart = dp(14)
            clp.topMargin = dp(7)
            clp.bottomMargin = dp(7)
            row.addView(col, clp)
            if (dev.deviceId == deviceId) {
                val tick = ImageView(this)
                tick.setImageResource(R.drawable.ic_check)
                tick.setColorFilter(ContextCompat.getColor(this, R.color.skiin_primary))
                row.addView(tick, LinearLayout.LayoutParams(dp(22), dp(22)))
            }
            val id = dev.deviceId
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener {
                Ux.tick(it)
                dlg.dismiss()
                selectDevice(id)
            }
            box.addView(row)
        }
        dlg.show()
        Ui.rtl(dlg)
    }

    // ------------------------------------------------------------------ the body

    private fun renderBody() {
        progress.visibility = View.GONE
        content.visibility = View.VISIBLE
        val idx = index ?: return
        val list = sums[deviceId] ?: emptyList()
        val all = SkiStats.allTime(list)
        val d = day
        val isAll = dayStart == ALL
        val s: DaySummary? = if (isAll) null else d?.summary ?: list.firstOrNull { it.dayStartMs == dayStart }

        val heroValue: TextView = findViewById(R.id.stats_hero_value)
        val heroSub: TextView = findViewById(R.id.stats_hero_sub)
        val heroLabel: TextView = findViewById(R.id.stats_hero_label)
        val badge: View = findViewById(R.id.stats_hero_badge)
        val a: View = findViewById(R.id.stats_hero_a)
        val b: View = findViewById(R.id.stats_hero_b)
        val c: View = findViewById(R.id.stats_hero_c)
        stat(a, R.string.stats_vertical)
        stat(b, R.string.stats_distance)
        stat(c, R.string.stats_runs)
        badge.visibility = View.GONE
        tiles.removeAllViews()

        val hasData = if (isAll) all.days > 0 else s?.active == true
        if (!hasData) {
            heroLabel.setText(if (isAll) R.string.stats_top_speed_all else R.string.stats_top_speed)
            heroValue.text = getString(R.string.ui_dash)
            heroSub.text = ""
            heroSub.visibility = View.GONE
            empty.setText(if (idx.devices.isEmpty()) R.string.stats_empty_none else if (isAll || all.days == 0) R.string.stats_empty_all else R.string.stats_empty_day)
            empty.visibility = View.VISIBLE
            // (a card of dashes says nothing: the explanation stands alone)
            findViewById<View>(R.id.stats_hero).visibility = View.GONE
            findViewById<View>(R.id.stats_chart_block).visibility = View.GONE
            findViewById<View>(R.id.stats_runs_block).visibility = View.GONE
        } else {
            empty.visibility = View.GONE
            findViewById<View>(R.id.stats_hero).visibility = View.VISIBLE
            heroSub.visibility = View.VISIBLE
            if (isAll) {
                heroLabel.setText(R.string.stats_top_speed_all)
                heroValue.text = StatsFmt.kmh1(all.top?.topMs ?: 0f)
                heroSub.text = resources.getQuantityString(R.plurals.stats_hero_sub_all, all.days, StatsFmt.int(all.days), StatsFmt.span(this, all.skiMs))
                stat(a, R.string.stats_vertical, "↓ " + StatsFmt.metres(this, all.vertM.toFloat()))
                stat(b, R.string.stats_distance, StatsFmt.dist(this, all.distM.toFloat()))
                stat(c, R.string.stats_runs, StatsFmt.int(all.runs))
                tileRow(
                    Tile(R.drawable.ic_flag, StatsFmt.int(all.days), R.string.stats_days),
                    Tile(R.drawable.ic_lift, StatsFmt.int(all.lifts), R.string.stats_lifts),
                    Tile(R.drawable.ic_clock, StatsFmt.span(this, all.skiMs), R.string.stats_time_ski),
                )
                tileRow(
                    Tile(R.drawable.ic_up, StatsFmt.metres(this, all.highest?.maxAlt ?: Float.NaN), R.string.stats_max_alt),
                    Tile(R.drawable.ic_slope, StatsFmt.dist(this, all.longestRun?.longestRunM ?: 0f), R.string.stats_longest_run),
                    Tile(R.drawable.ic_mountain, StatsFmt.degrees(all.steepest?.steepest ?: 0f), R.string.stats_steepest),
                )
            } else if (s != null) {
                heroLabel.setText(R.string.stats_top_speed)
                heroValue.text = StatsFmt.kmh1(s.topMs)
                heroSub.text = getString(R.string.stats_hero_sub, StatsFmt.kmh1(s.avgMs))
                if (all.days > 1 && all.top?.dayStartMs == s.dayStartMs) badge.visibility = View.VISIBLE
                stat(a, R.string.stats_vertical, "↓ " + StatsFmt.metres(this, s.vertM))
                stat(b, R.string.stats_distance, StatsFmt.dist(this, s.distM))
                stat(c, R.string.stats_runs, StatsFmt.int(s.runs))
                tileRow(
                    Tile(R.drawable.ic_clock, StatsFmt.span(this, s.skiMs), R.string.stats_time_ski),
                    Tile(R.drawable.ic_lift, StatsFmt.span(this, s.liftMs), R.string.stats_time_lift),
                    Tile(R.drawable.ic_pause, StatsFmt.span(this, s.restMs), R.string.stats_time_rest),
                )
                tileRow(
                    Tile(R.drawable.ic_slope, StatsFmt.dist(this, s.longestRunM), R.string.stats_longest_run),
                    Tile(R.drawable.ic_mountain, StatsFmt.degrees(s.steepest), R.string.stats_steepest),
                    Tile(R.drawable.ic_lift, StatsFmt.int(s.lifts), R.string.stats_lifts),
                )
                tileRow(
                    Tile(R.drawable.ic_up, StatsFmt.metres(this, s.maxAlt), R.string.stats_max_alt),
                    Tile(R.drawable.ic_down, StatsFmt.metres(this, s.minAlt), R.string.stats_min_alt),
                    Tile(R.drawable.ic_speed, getString(R.string.stats_val_kmh, StatsFmt.kmh1(s.avgMs)), R.string.stats_avg_speed),
                )
                tileRow(
                    Tile(R.drawable.ic_play, StatsFmt.time(s.firstLiftMs), R.string.stats_first_lift),
                    Tile(R.drawable.ic_flag, StatsFmt.time(s.lastRunMs), R.string.stats_last_run),
                    Tile(R.drawable.ic_clock, StatsFmt.span(this, s.skiMs + s.liftMs + s.restMs), R.string.stats_time_total),
                )
            }
            // ---- chart
            val showChart = !isAll && d != null && d.summary.active
            findViewById<View>(R.id.stats_chart_block).visibility = if (showChart) View.VISIBLE else View.GONE
            chart.setDay(if (showChart) d else null)
            // ---- runs of the day / days of the trip
            findViewById<View>(R.id.stats_runs_block).visibility = View.VISIBLE
            findViewById<TextView>(R.id.stats_runs_title).setText(if (isAll) R.string.stats_sec_days else R.string.stats_sec_runs)
            findViewById<View>(R.id.stats_runs_hint).visibility = if (isAll) View.GONE else View.VISIBLE
            runsBox.removeAllViews()
            if (isAll) renderDays(list) else if (d != null) renderRuns(d)
        }
        renderBoard(idx)
        renderRecords(all)
    }

    private fun stat(v: View, label: Int, value: String? = null) {
        v.findViewById<TextView>(R.id.label).setText(label)
        v.findViewById<TextView>(R.id.value).text = value ?: getString(R.string.ui_dash)
    }

    private class Tile(val icon: Int, val value: String, val label: Int)

    private fun tileRow(vararg items: Tile) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.isBaselineAligned = false
        val gap = resources.getDimensionPixelSize(R.dimen.space_s)
        for ((k, t) in items.withIndex()) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_stats_tile, row, false)
            v.findViewById<ImageView>(R.id.icon).setImageResource(t.icon)
            v.findViewById<TextView>(R.id.value).text = t.value
            v.findViewById<TextView>(R.id.label).setText(t.label)
            (v.layoutParams as LinearLayout.LayoutParams).marginStart = if (k == 0) 0 else gap
            row.addView(v)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = if (tiles.childCount == 0) resources.getDimensionPixelSize(R.dimen.space_m) else gap
        tiles.addView(row, lp)
    }

    // ------------------------------------------------------------------ runs, days

    private fun renderRuns(d: DayStats) {
        var k = 0
        val inflater = LayoutInflater.from(this)
        val named = ArrayList<Pair<Segment, TextView>>()
        for (s in d.segments) {
            if (s.type == SkiStats.LIFT) {
                val tv = TextView(this, null, 0, R.style.SkiIn_Text_Label)
                tv.text = getString(R.string.stats_lift_line, StatsFmt.time(s.startMs), StatsFmt.int(s.vertM), StatsFmt.clockDur(s.durationMs))
                tv.textSize = 12.5f
                tv.setTextColor(ContextCompat.getColor(this, R.color.skiin_text_faint))
                tv.setCompoundDrawablesRelativeWithIntrinsicBounds(liftMark(), null, null, null)
                tv.compoundDrawablePadding = dp(14)
                tv.gravity = Gravity.CENTER_VERTICAL
                tv.setPaddingRelative(dp(22), dp(5), dp(8), dp(5))
                runsBox.addView(tv)
                named.add(s to tv)
                continue
            }
            if (s.type != SkiStats.RUN) continue
            k++
            val number = k
            val v = inflater.inflate(R.layout.item_stats_run, runsBox, false)
            val badge: TextView = v.findViewById(R.id.badge)
            badge.text = StatsFmt.int(number)
            badge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(StatsFmt.difficultyColor(s.difficulty))
                setStroke(dp(1) + 1, 0x99FFFFFF.toInt())
            }
            val title = v.findViewById<TextView>(R.id.title)
            title.text = StatsFmt.time(s.startMs) + "  ·  " + StatsFmt.difficultyName(this, s.difficulty)
            named.add(s to title)
            v.findViewById<TextView>(R.id.line).text =
                getString(R.string.stats_run_line, StatsFmt.dist(this, s.distM), StatsFmt.int(s.vertM), StatsFmt.clockDur(s.durationMs))
            v.findViewById<TextView>(R.id.speed).text = getString(R.string.stats_val_kmh, StatsFmt.kmh(s.maxMs))
            v.findViewById<TextView>(R.id.avg).text = getString(R.string.stats_run_avg, StatsFmt.kmh(s.avgMs))
            v.contentDescription = getString(R.string.stats_run_show, number)
            v.setOnClickListener {
                Ux.confirm(it)
                showOnMap(d, s, number)
            }
            runsBox.addView(v)
        }
        nameSegments(d, named)
    }

    /**
     * Official names: which piste a run followed and which lift a ride was on, where the track
     * matches the official map of the resort (resorts.ResortMatcher: nearest line + direction).
     * Looked up in the background; the rows get their names when they are known.
     */
    private fun nameSegments(d: DayStats, rows: List<Pair<Segment, TextView>>) {
        if (rows.isEmpty() || d.n < 3) return
        val app = applicationContext
        try {
            StatsRepo.exec.execute {
                val out = ArrayList<String?>(rows.size)
                try {
                    val first = rows[0].first
                    val mid = ((first.i0 + first.i1) / 2).coerceIn(0, d.n - 1)
                    val resort = Resorts.detailedAt(app, d.lat[mid], d.lon[mid], 3000.0) ?: return@execute
                    val m = Resorts.matcher(app, resort.id) ?: return@execute
                    for ((seg, _) in rows) {
                        val names = m.name(d.lat, d.lon, seg.i0.coerceIn(0, d.n), (seg.i1 + 1).coerceIn(0, d.n), seg.type == SkiStats.LIFT)
                        out.add(if (names.isEmpty()) null else names.joinToString(" \u2192 "))
                    }
                } catch (t: Throwable) {
                    android.util.Log.w("SkiInStats", "naming failed: $t")
                    return@execute
                }
                runOnUiThread {
                    if (isDestroyed || day !== d) return@runOnUiThread
                    for (i in rows.indices) {
                        val name = out.getOrNull(i) ?: continue
                        val tv = rows[i].second
                        // (names are Latin text inside a right-to-left line: isolate them)
                        tv.text = tv.text.toString() + "  ·  \u2068" + name + "\u2069"
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** A small amber tick that ties the lift rows to the colour of the lifts on the map and in the chart. */
    private fun liftMark(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(2).toFloat()
        setColor(ContextCompat.getColor(this@StatsActivity, R.color.skiin_secondary))
        setSize(dp(12), dp(3))
    }

    private fun renderDays(list: List<DaySummary>) {
        val inflater = LayoutInflater.from(this)
        val cal = Calendar.getInstance()
        for (s in list) {
            if (!s.active) continue
            val v = inflater.inflate(R.layout.item_stats_run, runsBox, false)
            val badge: TextView = v.findViewById(R.id.badge)
            cal.timeInMillis = s.dayStartMs + 12 * 3_600_000L
            badge.text = StatsFmt.int(cal.get(Calendar.DAY_OF_MONTH))
            badge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(this@StatsActivity, R.color.skiin_surface_top))
            }
            v.findViewById<TextView>(R.id.title).text = StatsFmt.day(this, s.dayStartMs)
            v.findViewById<TextView>(R.id.line).text =
                getString(R.string.stats_day_line, StatsFmt.int(s.runs), StatsFmt.int(s.vertM))
            v.findViewById<TextView>(R.id.speed).text = getString(R.string.stats_val_kmh, StatsFmt.kmh(s.topMs))
            v.findViewById<TextView>(R.id.avg).text = getString(R.string.stats_run_avg, StatsFmt.kmh(s.avgMs))
            v.findViewById<ImageView>(R.id.go).setImageResource(R.drawable.ic_back)
            v.findViewById<ImageView>(R.id.go).rotation = 180f
            v.findViewById<ImageView>(R.id.go).setColorFilter(ContextCompat.getColor(this, R.color.skiin_text_faint))
            val ds = s.dayStartMs
            v.setOnClickListener {
                Ux.tick(it)
                selectDay(ds)
                findViewById<View>(R.id.stats_scroll).scrollTo(0, 0)
            }
            runsBox.addView(v)
        }
    }

    private fun showOnMap(d: DayStats, s: Segment, number: Int) {
        val data = Intent()
            .putExtra(EXTRA_RUN_DEVICE, d.deviceId)
            .putExtra(EXTRA_RUN_DAY, d.summary.dayStartMs)
            .putExtra(EXTRA_RUN_START, s.startMs)
            .putExtra(EXTRA_RUN_END, s.endMs)
            .putExtra(EXTRA_RUN_NUMBER, number)
        if (intent.getBooleanExtra(EXTRA_FOR_RESULT, false)) {
            setResult(RESULT_OK, data)
            finish()
        } else {
            startActivity(Intent(this, Viewer3DActivity::class.java).putExtras(data))
        }
    }

    // ------------------------------------------------------------------ comparison

    private fun buildMetricChips() {
        boardMetrics.removeAllViews()
        val names = intArrayOf(R.string.stats_board_speed, R.string.stats_board_vert, R.string.stats_board_runs, R.string.stats_board_dist)
        for (k in names.indices) {
            boardMetrics.addView(
                chip(getString(names[k]), k == metric) {
                    metric = k
                    for (i in 0 until boardMetrics.childCount) boardMetrics.getChildAt(i).isSelected = i == k
                    index?.let { renderBoard(it) }
                },
            )
        }
    }

    private fun renderBoard(idx: StatsIndex) {
        val block: View = findViewById(R.id.stats_board_block)
        board.removeAllViews()
        if (idx.devices.size < 2) {
            block.visibility = View.GONE
            return
        }
        class Row(val dev: StatsDevice, val value: Float, val text: String)

        val isAll = dayStart == ALL
        val rows = ArrayList<Row>()
        for (dev in idx.devices) {
            val list = sums[dev.deviceId] ?: emptyList()
            val v: Float
            if (isAll) {
                val t = SkiStats.allTime(list)
                v = when (metric) {
                    0 -> t.top?.topMs ?: 0f
                    1 -> t.vertM.toFloat()
                    2 -> t.runs.toFloat()
                    else -> t.distM.toFloat()
                }
            } else {
                val s = list.firstOrNull { it.dayStartMs == dayStart }
                v = if (s == null || !s.active) 0f else when (metric) {
                    0 -> s.topMs
                    1 -> s.vertM
                    2 -> s.runs.toFloat()
                    else -> s.distM
                }
            }
            val text = if (v <= 0f) getString(R.string.stats_board_none) else when (metric) {
                0 -> getString(R.string.stats_val_kmh, StatsFmt.kmh1(v))
                1 -> "↓ " + StatsFmt.metres(this, v)
                2 -> StatsFmt.int(v)
                else -> StatsFmt.dist(this, v)
            }
            rows.add(Row(dev, v, text))
        }
        if (rows.none { it.value > 0f }) {
            block.visibility = View.GONE
            return
        }
        block.visibility = View.VISIBLE
        findViewById<TextView>(R.id.stats_board_title).text =
            getString(R.string.stats_sec_board, if (isAll) getString(R.string.stats_all_time) else StatsFmt.day(this, dayStart))
        rows.sortByDescending { it.value }
        val best = max(1e-6f, rows[0].value)
        val textColor = ContextCompat.getColor(this, R.color.skiin_text)
        val dim = ContextCompat.getColor(this, R.color.skiin_text_dim)
        val track = ContextCompat.getColor(this, R.color.skiin_surface_high)
        for ((k, r) in rows.withIndex()) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setBackgroundResource(R.drawable.bg_stats_row)
            row.setPaddingRelative(dp(10), dp(9), dp(10), dp(9))
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL
            top.gravity = Gravity.CENTER_VERTICAL
            val rank = TextView(this)
            rank.text = StatsFmt.int(k + 1)
            rank.textSize = 13f
            rank.setTextColor(if (k == 0 && r.value > 0f) ContextCompat.getColor(this, R.color.skiin_secondary) else dim)
            rank.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            top.addView(rank, LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
            val dotView = View(this)
            dotView.background = dot(r.dev.color)
            top.addView(dotView, LinearLayout.LayoutParams(dp(10), dp(10)))
            val name = TextView(this)
            name.text = if (r.dev.isSelf) getString(R.string.stats_me, r.dev.name) else r.dev.name
            name.textSize = 15f
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            name.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            name.setTextColor(textColor)
            if (r.dev.deviceId == deviceId) name.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            val nlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            nlp.marginStart = dp(8)
            top.addView(name, nlp)
            val value = TextView(this)
            value.text = r.text
            value.textSize = 15f
            value.maxLines = 1
            value.setTextColor(if (r.value > 0f) textColor else dim)
            value.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            top.addView(value)
            row.addView(top)
            // the bar: thin, in the colour of the skier, on a quiet track
            val bar = LinearLayout(this)
            bar.orientation = LinearLayout.HORIZONTAL
            bar.background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(track)
            }
            val f = (r.value / best).coerceIn(0f, 1f)
            val fillView = View(this)
            fillView.background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(r.dev.color)
            }
            if (f > 0f) bar.addView(fillView, LinearLayout.LayoutParams(0, dp(6), max(0.02f, f)))
            bar.addView(View(this), LinearLayout.LayoutParams(0, dp(6), 1f - f))
            val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6))
            blp.topMargin = dp(7)
            blp.marginStart = dp(20)
            row.addView(bar, blp)
            val id = r.dev.deviceId
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener {
                Ux.tick(it)
                selectDevice(id)
            }
            board.addView(row)
        }
    }

    // ------------------------------------------------------------------ records

    private fun renderRecords(all: AllTime) {
        val block: View = findViewById(R.id.stats_records_block)
        records.removeAllViews()
        if (all.days == 0) {
            block.visibility = View.GONE
            return
        }
        block.visibility = View.VISIBLE
        fun row(label: Int, value: String, s: DaySummary?) {
            if (s == null) return
            val v = LayoutInflater.from(this).inflate(R.layout.item_stat_row, records, false)
            v.findViewById<TextView>(R.id.label).setText(label)
            v.findViewById<TextView>(R.id.value).text = value + "  ·  " + StatsFmt.day(this, s.dayStartMs)
            if (records.childCount > 0) {
                val line = View(this)
                line.setBackgroundColor(ContextCompat.getColor(this, R.color.skiin_outline_soft))
                records.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            }
            val ds = s.dayStartMs
            v.setBackgroundResource(R.drawable.bg_stats_row)
            v.setOnClickListener {
                Ux.tick(it)
                selectDay(ds)
                findViewById<View>(R.id.stats_scroll).scrollTo(0, 0)
            }
            records.addView(v)
        }
        row(R.string.stats_rec_top, getString(R.string.stats_val_kmh, StatsFmt.kmh1(all.top?.topMs ?: 0f)), all.top)
        row(R.string.stats_rec_vert, "↓ " + StatsFmt.metres(this, all.mostVert?.vertM ?: 0f), all.mostVert)
        row(R.string.stats_rec_runs, StatsFmt.int(all.mostRuns?.runs ?: 0), all.mostRuns)
        row(R.string.stats_rec_dist, StatsFmt.dist(this, all.mostDist?.distM ?: 0f), all.mostDist)
        row(R.string.stats_rec_long, StatsFmt.dist(this, all.longestRun?.longestRunM ?: 0f), all.longestRun)
        row(R.string.stats_rec_steep, StatsFmt.degrees(all.steepest?.steepest ?: 0f), all.steepest)
        row(R.string.stats_rec_high, StatsFmt.metres(this, all.highest?.maxAlt ?: Float.NaN), all.highest)
    }

    // ------------------------------------------------------------------ small pieces

    private fun buildLegend() {
        val box: LinearLayout = findViewById(R.id.stats_chart_legend)
        val items = arrayOf(
            R.color.skiin_primary to R.string.stats_leg_run,
            R.color.skiin_secondary to R.string.stats_leg_lift,
            R.color.skiin_text_faint to R.string.stats_leg_rest,
        )
        for ((k, it) in items.withIndex()) {
            val dotView = View(this)
            dotView.background = dot(ContextCompat.getColor(this, it.first))
            val lp = LinearLayout.LayoutParams(dp(9), dp(9))
            if (k > 0) lp.marginStart = dp(16)
            box.addView(dotView, lp)
            val tv = TextView(this, null, 0, R.style.SkiIn_Text_Label)
            tv.setText(it.second)
            tv.setTextColor(ContextCompat.getColor(this, R.color.skiin_text))
            val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            tlp.marginStart = dp(6)
            box.addView(tv, tlp)
        }
    }

    private fun chip(text: String, selected: Boolean, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 14f
        tv.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        tv.setTextColor(ContextCompat.getColorStateList(this, R.color.skiin_stats_chip_text))
        tv.setBackgroundResource(R.drawable.bg_stats_chip)
        tv.gravity = Gravity.CENTER
        tv.minHeight = dp(40)
        tv.minWidth = dp(64)
        tv.setPadding(dp(16), 0, dp(16), 0)
        tv.isSelected = selected
        tv.isClickable = true
        tv.isFocusable = true
        tv.setOnClickListener {
            Ux.tick(it)
            onClick()
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = dp(8)
        tv.layoutParams = lp
        return tv
    }

    private fun dot(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** Device whose numbers are shown first (default: this phone, or whoever has skied). */
        const val EXTRA_DEVICE = "app.skiin.stats.DEVICE"
        /** Opened by the 3D map: a chosen run comes back as the activity result. */
        const val EXTRA_FOR_RESULT = "app.skiin.stats.FOR_RESULT"

        /** A run to show on the 3D map (result of this screen / extras of [Viewer3DActivity]). */
        const val EXTRA_RUN_DEVICE = "app.skiin.stats.RUN_DEVICE"
        const val EXTRA_RUN_DAY = "app.skiin.stats.RUN_DAY"
        const val EXTRA_RUN_START = "app.skiin.stats.RUN_START"
        const val EXTRA_RUN_END = "app.skiin.stats.RUN_END"
        const val EXTRA_RUN_NUMBER = "app.skiin.stats.RUN_NUMBER"

        private const val ALL = Long.MIN_VALUE
        private const val UNSET = Long.MIN_VALUE + 1
        private const val STATE_DEVICE = "device"
        private const val STATE_DAY = "day"
        private const val STATE_METRIC = "metric"

        fun intent(context: Context, deviceId: String? = null, forResult: Boolean = false): Intent =
            Intent(context, StatsActivity::class.java).apply {
                if (deviceId != null) putExtra(EXTRA_DEVICE, deviceId)
                if (forResult) putExtra(EXTRA_FOR_RESULT, true)
            }
    }
}
