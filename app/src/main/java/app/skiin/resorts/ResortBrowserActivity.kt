package app.skiin.resorts

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.skiin.R
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.databinding.ResortActivityBinding
import app.skiin.databinding.ResortItemBinding
import app.skiin.databinding.ResortSheetBinding
import app.skiin.ui.Ui
import app.skiin.ui.Ux
import app.skiin.viewer.MapPalette
import app.skiin.viewer.Viewer3DActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The ski sites of the world ([SiteCatalog]): search by name (any name of the site, a village, a
 * ski pass, Hebrew too), the nearest first when this phone knows where it is, a geographic group
 * filter, destinations that open into their sites, and a card per site (kilometres of runs by
 * difficulty, lifts, altitude range) that opens the 3D map on it.
 * Data: OpenSkiMap.org / OpenStreetMap contributors (ODbL).
 */
class ResortBrowserActivity : AppCompatActivity() {

    private lateinit var b: ResortActivityBinding
    private val main = Handler(Looper.getMainLooper())
    private val bg: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-resorts-ui").apply { isDaemon = true } }
    private var index: ResortIndex? = null
    private var catalog: SiteCatalog? = null
    private val expanded = HashSet<String>()
    private var lastWords: List<String> = emptyList()
    private var hereLat = Double.NaN
    private var hereLon = Double.NaN
    /** Id of the chosen geographic group, "" = the world. */
    private var country = ""
    private var nearFirst = false
    private val adapter = Adapter()
    private var sheet: BottomSheetDialog? = null
    private val chipViews = ArrayList<TextView>()
    private val searchRunnable = Runnable { refresh() }

    private var forEdit = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.forceRtl(this)
        b = ResortActivityBinding.inflate(layoutInflater)
        setContentView(b.root)
        Ui.applySystemBarInsets(b.root)
        b.toolbar.setNavigationOnClickListener { finish() }
        forEdit = intent?.getBooleanExtra(EXTRA_PICK_FOR_EDIT, false) == true
        if (forEdit) b.toolbar.setTitle(R.string.resort_title_edit)
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.list.itemAnimator = null
        b.count.setText(R.string.resort_loading)
        country = savedInstanceState?.getString(STATE_COUNTRY) ?: ""

        b.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                b.clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                main.removeCallbacks(searchRunnable)
                main.postDelayed(searchRunnable, 120L)
            }
        })
        b.search.setOnEditorActionListener { v, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else {
                false
            }
        }
        b.clear.setOnClickListener { b.search.setText("") }

        val app = applicationContext
        bg.execute {
            val idx = Resorts.index(app)
            val cat = Resorts.sites(app)
            // where this phone last was (its own newest fix), for "nearest first"
            var lat = Double.NaN
            var lon = Double.NaN
            try {
                val p = AppDatabase.get(app).points().lastPointForDevice(DeviceIdentity.deviceId(app))
                if (p != null) { lat = p.lat; lon = p.lon }
            } catch (t: Throwable) {
                Log.w(TAG, "no last position: $t")
            }
            main.post {
                if (isDestroyed || isFinishing) return@post
                index = idx
                catalog = cat
                hereLat = lat
                hereLon = lon
                if (idx == null || cat == null) {
                    b.count.text = ""
                    b.empty.setText(R.string.resort_unavailable)
                    b.empty.visibility = View.VISIBLE
                    return@post
                }
                // near a resort (a drive away): the nearest first is what one wants; at home, the famous ones
                nearFirst = savedInstanceState?.getBoolean(STATE_NEAR)
                    ?: (!lat.isNaN() && idx.search("", "", lat, lon, 1).firstOrNull()?.let { it.centreDistanceM(lat, lon) < 150_000.0 } == true)
                if (country.isNotEmpty() && cat.group(country) == null) country = ""
                buildChips(cat)
                refresh()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_COUNTRY, country)
        outState.putBoolean(STATE_NEAR, nearFirst)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        try {
            sheet?.dismiss()
        } catch (_: Throwable) {
        }
        bg.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ chips

    private fun buildChips(cat: SiteCatalog) {
        b.chips.removeAllViews()
        chipViews.clear()
        if (!hereLat.isNaN()) addChip(getString(R.string.resort_chip_near), TAG_NEAR)
        addChip(getString(R.string.resort_chip_all), "")
        // where people fly to from here first, then the rest of the world in its own order
        val order = FAVOURITES.mapNotNull { cat.group(it) } + cat.groups.filter { it.id !in FAVOURITES }
        for (g in order) addChip(g.he.ifEmpty { g.en }, g.id)
        styleChips()
        // (a horizontal scroller does not start at the start in a right-to-left layout by itself)
        b.chipScroll.post { b.chipScroll.fullScroll(if (b.chipScroll.layoutDirection == View.LAYOUT_DIRECTION_RTL) View.FOCUS_RIGHT else View.FOCUS_LEFT) }
    }

    private fun addChip(text: String, tag: String) {
        val d = resources.displayMetrics.density
        val v = TextView(this).apply {
            this.text = text
            this.tag = tag
            textSize = 14.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = (40 * d).toInt()
            minWidth = (48 * d).toInt()
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            setBackgroundResource(R.drawable.bg_chip)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                Ux.tick(it)
                if (tag == TAG_NEAR) {
                    nearFirst = !nearFirst
                } else {
                    country = tag
                }
                expanded.clear()
                styleChips()
                refresh()
                b.list.scrollToPosition(0)
            }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = (8 * d).toInt()
        b.chips.addView(v, lp)
        chipViews.add(v)
    }

    private fun styleChips() {
        val on = ContextCompat.getColor(this, R.color.skiin_on_primary)
        val off = ContextCompat.getColor(this, R.color.skiin_text)
        for (v in chipViews) {
            val tag = v.tag as String
            val sel = if (tag == TAG_NEAR) nearFirst else tag == country
            v.setBackgroundResource(if (sel) R.drawable.viewer_dock_accent_bg else R.drawable.bg_chip)
            v.setTextColor(if (sel) on else off)
        }
    }

    // ------------------------------------------------------------------ list

    private fun refresh() {
        val cat = catalog ?: return
        val q = b.search.text?.toString()?.trim().orEmpty()
        val near = nearFirst && !hereLat.isNaN()
        val found = try {
            cat.search(q, country, if (near) hereLat else Double.NaN, if (near) hereLon else Double.NaN, LIMIT)
        } catch (t: Throwable) {
            Log.w(TAG, "search failed: $t")
            emptyList()
        }
        lastWords = Resort.fold(q).split(' ', ',', '/', '-').filter { it.isNotEmpty() }
        // an open destination shows its sites right under it
        val list = ArrayList<SiteRow>(found.size + 8)
        for (r in found) {
            list.add(r)
            val d = r.dest
            if (d != null && d.id in expanded) for (m in d.members) list.add(SiteRow(null, m, child = true))
        }
        adapter.submit(list)
        val n = String.format(Locale.US, "%,d", found.size)
        b.count.text = when {
            found.isEmpty() -> ""
            found.size == 1 -> getString(R.string.resort_count_one)
            found.size >= LIMIT -> getString(R.string.resort_count_more, n)
            near -> getString(R.string.resort_count_near, n)
            else -> getString(R.string.resort_count, n)
        }
        if (found.isEmpty()) {
            b.empty.setText(R.string.resort_none)
            b.empty.visibility = View.VISIBLE
        } else {
            b.empty.visibility = View.GONE
        }
    }

    /** The area of the world index that stands for a site (its outline, difficulty mix, detail pack). */
    private fun primary(s: SkiSite): Resort? {
        val idx = index ?: return null
        for (id in s.areas) idx.byId(id)?.let { return it }
        return null
    }

    /** Latin names are isolated so that they keep their order inside a Hebrew line. */
    private fun shown(name: String): String = if (name.any { it in '\u0590'..'\u05FF' }) name else ISO + name + POP

    /**
     * The line under the name: the country (in the world list), then the other names of the row -
     * the sites of a destination, the areas merged into a site, villages - a name the search hit first.
     */
    private fun subOf(r: SiteRow): String {
        val names = r.subNames
        val hit = if (lastWords.isEmpty()) emptyList() else names.filter { n -> val f = Resort.fold(n); lastWords.any { f.contains(it) } }
        val order = (hit + names).distinct().take(6)
        val parts = ArrayList<String>()
        if (country.isEmpty() && !r.child) {
            val cc = r.site.countries.mapNotNull { HEBREW[it] }
            if (cc.isNotEmpty()) parts.add(cc.joinToString(" / "))
        }
        if (order.isNotEmpty()) parts.add(order.joinToString(", ") { shown(it) })
        return parts.joinToString(" · ")
    }

    private fun awayText(r: SiteRow): String? {
        if (hereLat.isNaN()) return null
        val p = if (r.dest == null) primary(r.site) else null
        val d = p?.distanceM(hereLat, hereLon) ?: r.distanceM(hereLat, hereLon)
        if (d <= 0.0) return getString(R.string.resort_here)
        val km = d / 1000.0
        return getString(R.string.resort_away, if (km < 10) String.format(Locale.US, "%.1f", km) else String.format(Locale.US, "%,.0f", km))
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private var items: List<SiteRow> = emptyList()

        fun submit(list: List<SiteRow>) {
            items = list
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ResortItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val r = items[position]
            val d = resources.displayMetrics.density
            val name = if (r.he.isNotEmpty()) r.he else LTR + r.title
            val dest = r.dest
            h.b.name.text = if (dest != null) getString(R.string.resort_dest_name, name, dest.members.size) else name
            val away = awayText(r)
            val place = subOf(r)
            h.b.place.text = if (away != null && nearFirst && !r.child) listOf(place, away).filter { it.isNotEmpty() }.joinToString(" · ") else place
            h.b.place.visibility = if (h.b.place.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            h.b.km.text = if (r.km >= 0.5f) getString(R.string.resort_km, fmtKm(r.km)) else getString(R.string.ui_dash)
            h.b.lifts.text = if (r.lifts > 0) getString(R.string.resort_lifts, r.lifts) else ""
            val mix = FloatArray(4)
            for (m in dest?.members ?: listOf(r.site)) {
                val p = primary(m) ?: continue
                mix[0] += (p.diff[Difficulty.NOVICE - 1] + p.diff[Difficulty.EASY - 1]).toFloat()
                mix[1] += p.diff[Difficulty.INTERMEDIATE - 1].toFloat()
                mix[2] += (p.diff[Difficulty.ADVANCED - 1] + p.diff[Difficulty.EXPERT - 1] + p.diff[Difficulty.EXTREME - 1]).toFloat()
                mix[3] += p.diff[Difficulty.FREERIDE - 1].toFloat()
            }
            h.b.bar.set(mix[0], mix[1], mix[2], mix[3])
            // a site inside an open destination sits a step in
            (h.b.root.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.marginStart = if (r.child) (22 * d).toInt() else 0
                h.b.root.layoutParams = it
            }
            h.b.root.setOnClickListener {
                Ux.tick(it)
                if (dest != null) {
                    if (!expanded.add(dest.id)) expanded.remove(dest.id)
                    refresh()
                } else {
                    showCard(r.site)
                }
            }
        }
    }

    private class Holder(val b: ResortItemBinding) : RecyclerView.ViewHolder(b.root)

    // ------------------------------------------------------------------ card

    private fun showCard(site: SkiSite) {
        val r = primary(site)
        if (r == null) {
            Ui.toast(this, getString(R.string.resort_unavailable))
            return
        }
        try {
            sheet?.dismiss()
        } catch (_: Throwable) {
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(b.search.windowToken, 0)
        val s = ResortSheetBinding.inflate(layoutInflater)
        val d = BottomSheetDialog(this)
        d.setContentView(s.root)
        // (the sheet draws its own rounded background)
        (s.root.parent as? View)?.setBackgroundColor(0)
        s.name.text = if (site.he.isNotEmpty()) site.he else LTR + site.title
        val row = SiteRow(null, site)
        val away = awayText(row)
        val cc = site.countries.mapNotNull { HEBREW[it] }.joinToString(" / ")
        val names = row.subNames.take(8).joinToString(", ") { shown(it) }
        s.place.text = listOfNotNull(cc.takeIf { it.isNotEmpty() }, names.takeIf { it.isNotEmpty() }, away).joinToString(" · ")
        s.statKm.label.setText(R.string.resort_lbl_km)
        s.statLifts.label.setText(R.string.resort_lbl_lifts)
        s.statAlt.label.setText(R.string.resort_lbl_alt)
        // one area may stand for a site made of several: then the numbers of the whole site, not of the part
        val whole = site.areas.size == 1 || r.km >= site.km * 0.8f
        val km = if (site.km > 0f) site.km else r.km
        val lifts = if (site.lifts > 0) site.lifts else r.lifts
        val lo = if (site.minEl != Resort.NO_ELE) site.minEl else r.minEl
        val hi = if (site.maxEl != Resort.NO_ELE) site.maxEl else r.maxEl
        s.statKm.value.text = if (km >= 0.5f) fmtKm(km) else getString(R.string.ui_dash)
        s.statLifts.value.text = if (lifts > 0) lifts.toString() else getString(R.string.ui_dash)
        s.statAlt.value.text = if (lo != Resort.NO_ELE && hi != Resort.NO_ELE) {
            LTR + String.format(Locale.US, "%,d – %,d", lo, hi)
        } else {
            getString(R.string.ui_dash)
        }
        // counts are in the index; the kilometres per difficulty need the runs themselves
        fillGrades(
            s, null,
            intArrayOf(
                r.diff[Difficulty.NOVICE - 1] + r.diff[Difficulty.EASY - 1], r.diff[Difficulty.INTERMEDIATE - 1],
                r.diff[Difficulty.ADVANCED - 1] + r.diff[Difficulty.EXPERT - 1] + r.diff[Difficulty.EXTREME - 1], r.diff[Difficulty.FREERIDE - 1],
            ),
        )
        s.note.setText(if (r.hasDetail) R.string.resort_note_detail else R.string.resort_note_no_detail)
        if (forEdit) s.open3d.setText(R.string.resort_open_edit)
        s.open3d.setOnClickListener {
            Ux.confirm(it)
            try {
                startActivity(Intent(this, Viewer3DActivity::class.java).putExtra(Resorts.EXTRA_RESORT_ID, r.id).putExtra(app.skiin.viewer.ViewerExtras.OPEN_EDIT, forEdit))
            } catch (t: Throwable) {
                Log.w(TAG, "cannot open the map", t)
            }
            d.dismiss()
        }
        if (r.web.startsWith("http")) {
            s.web.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.web)))
                } catch (_: Throwable) {
                    Ui.toast(this, getString(R.string.ui_cannot_open))
                }
            }
        } else {
            s.web.visibility = View.GONE
        }
        d.setOnDismissListener { if (sheet === d) sheet = null }
        sheet = d
        d.show()
        d.behavior.skipCollapsed = true
        d.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED

        if (r.hasDetail) {
            val app = applicationContext
            try {
                bg.execute {
                    val detail = Resorts.detail(app, r.id) ?: return@execute
                    val byGrade = detail.kmByGrade
                    main.post {
                        if (sheet !== d || isDestroyed) return@post
                        fillGrades(s, byGrade, null)
                        if (whole && detail.operatingLifts > 0) s.statLifts.value.text = detail.operatingLifts.toString()
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** The rows "easy / intermediate / advanced / freeride" with a bar each: kilometres when known, else run counts. */
    private fun fillGrades(s: ResortSheetBinding, km: FloatArray?, counts: IntArray?) {
        val values = FloatArray(4)
        if (km != null) {
            values[0] = km[Grade.EASY.ordinal]; values[1] = km[Grade.INTERMEDIATE.ordinal]
            values[2] = km[Grade.ADVANCED.ordinal]; values[3] = km[Grade.FREERIDE.ordinal]
        } else if (counts != null) {
            for (i in 0 until 4) values[i] = counts[i].toFloat()
        }
        val total = values.sum()
        s.grades.removeAllViews()
        if (total <= 0f) {
            s.gradesTitle.visibility = View.GONE
            return
        }
        s.gradesTitle.visibility = View.VISIBLE
        val names = intArrayOf(R.string.resort_grade_easy, R.string.resort_grade_mid, R.string.resort_grade_hard, R.string.resort_grade_free)
        val d = resources.displayMetrics.density
        val max = values.max()
        for (i in 0 until 4) {
            if (values[i] <= 0f) continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (38 * d).toInt()
            }
            val name = TextView(this).apply {
                setTextAppearance(R.style.SkiIn_Text_Body)
                setText(names[i])
            }
            row.addView(name, LinearLayout.LayoutParams((84 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            val bar = GradeBarView(this)
            bar.setSingle(i, values[i] / max)
            row.addView(bar, LinearLayout.LayoutParams(0, (8 * d).toInt(), 1f))
            val value = TextView(this).apply {
                setTextAppearance(R.style.SkiIn_Text_Subtitle)
                textSize = 14.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_END
                text = if (km != null) getString(R.string.resort_grade_km, fmtKm(values[i])) else getString(R.string.resort_grade_count, values[i].toInt())
            }
            row.addView(value, LinearLayout.LayoutParams((104 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            s.grades.addView(row)
        }
    }

    private fun fmtKm(km: Float): String = if (km < 10f) String.format(Locale.US, "%.1f", km) else String.format(Locale.US, "%,.0f", km)

    companion object {
        private const val TAG = "SkiInResorts"
        /** Opened to choose a site for editing: the chosen site opens in the 3D map with its editor. */
        const val EXTRA_PICK_FOR_EDIT = "app.skiin.resorts.PICK_FOR_EDIT"
        private const val STATE_COUNTRY = "country"
        private const val STATE_NEAR = "near"
        private const val TAG_NEAR = "~near"
        private const val LIMIT = 300

        /** First-strong isolate / pop: keeps a Latin run together inside a Hebrew line. */
        private const val ISO = "\u2068"
        private const val POP = "\u2069"

        /** Left-to-right mark: resort names are Latin text inside a right-to-left screen. */
        private const val LTR = "‎"

        /** Group ids (tools/resort_groups.json) shown first. */
        private val FAVOURITES = listOf("at", "fr", "it", "ch", "iberia", "balkan_e", "caucasus", "de")

        /** Hebrew names of the countries with ski areas worth a chip. */
        val HEBREW: Map<String, String> = linkedMapOf(
            "AT" to "אוסטריה", "FR" to "צרפת", "IT" to "איטליה", "CH" to "שווייץ", "AD" to "אנדורה", "BG" to "בולגריה",
            "GE" to "גאורגיה", "DE" to "גרמניה", "ES" to "ספרד", "US" to "ארה״ב", "CA" to "קנדה", "JP" to "יפן",
            "NO" to "נורווגיה", "SE" to "שוודיה", "FI" to "פינלנד", "CZ" to "צ׳כיה", "SK" to "סלובקיה", "PL" to "פולין",
            "SI" to "סלובניה", "RO" to "רומניה", "TR" to "טורקיה", "GR" to "יוון", "CY" to "קפריסין", "IL" to "ישראל",
            "LB" to "לבנון", "RU" to "רוסיה", "UA" to "אוקראינה", "GB" to "בריטניה", "RS" to "סרביה", "BA" to "בוסניה",
            "HR" to "קרואטיה", "ME" to "מונטנגרו", "MK" to "מקדוניה הצפונית", "LI" to "ליכטנשטיין", "IS" to "איסלנד",
            "CN" to "סין", "KR" to "קוריאה", "AU" to "אוסטרליה", "NZ" to "ניו זילנד", "CL" to "צ׳ילה", "AR" to "ארגנטינה",
            "AM" to "ארמניה", "AZ" to "אזרבייג׳ן", "KZ" to "קזחסטן", "IN" to "הודו", "IR" to "איראן",
        )
    }
}

/**
 * A thin bar of the difficulty mix: blue / red / black / freeride (hatched amber) shares, in the
 * colours of the map. [setSingle] draws one class only, as a share of the track.
 */
class GradeBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val v = FloatArray(4)
    private var single = -1
    private var share = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val colors = intArrayOf(MapPalette.argb(MapPalette.BLUE), MapPalette.argb(MapPalette.RED), 0xFF05070C.toInt(), 0xFFB98A2E.toInt())

    fun set(easy: Float, mid: Float, hard: Float, free: Float) {
        v[0] = easy; v[1] = mid; v[2] = hard; v[3] = free
        single = -1
        invalidate()
    }

    fun setSingle(grade: Int, share: Float) {
        single = grade
        this.share = share.coerceIn(0.02f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val r = h / 2f
        val d = resources.displayMetrics.density
        // track
        paint.style = Paint.Style.FILL
        paint.color = 0x1FFFFFFF
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)
        if (single >= 0) {
            val len = w * share
            if (rtl) rect.set(w - len, 0f, w, h) else rect.set(0f, 0f, len, h)
            segment(canvas, single, r, d)
            return
        }
        val total = v[0] + v[1] + v[2] + v[3]
        if (total <= 0f) return
        var x = 0f
        val gap = d
        for (i in 0 until 4) {
            if (v[i] <= 0f) continue
            val len = w * v[i] / total
            val a = x
            val bx = (x + len - gap).coerceAtLeast(a + 1f)
            if (rtl) rect.set(w - bx, 0f, w - a, h) else rect.set(a, 0f, bx, h)
            segment(canvas, i, r, d)
            x += len
        }
    }

    private fun segment(canvas: Canvas, i: Int, r: Float, d: Float) {
        paint.style = Paint.Style.FILL
        paint.color = colors[i]
        canvas.drawRoundRect(rect, r, r, paint)
        if (i == 2) {
            // black on a dark screen: a light hairline keeps it readable
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = 0x8CFFFFFF.toInt()
            rect.inset(d / 2f, d / 2f)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}
