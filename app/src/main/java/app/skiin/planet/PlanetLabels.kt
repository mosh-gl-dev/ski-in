package app.skiin.planet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * The names over the planet. From far it names the destinations (Arlberg, Zillertal...), closer
 * the sites themselves; the bigger a site, the earlier its name gets a place, and names never
 * cover each other. Drawn on the UI thread with the view of the last GL frame.
 */
internal class PlanetLabels @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var planet: Planet? = null
    private var order: List<PlanetSite> = emptyList()
    private val pending = PlanetView()
    private val view = PlanetView()
    private var has = false
    private val dp = resources.displayMetrics.density

    /** Pixels at the bottom that the card of the chosen site covers: no names there. */
    var covered = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        setShadowLayer(3.5f * dp, 0f, 1f * dp, 0xE6081226.toInt())
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3081226.toInt()
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeWidth = 3f * dp
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF14244A.toInt() }

    private class Placed(val site: PlanetSite, val box: RectF)

    private val placed = ArrayList<Placed>()
    private val pool = ArrayList<RectF>()
    private val px = FloatArray(2)
    private val usedDest = HashSet<String>()

    /** A small label of a site that is known in detail: a lift, the number of a run, a peak, a hut... */
    private class Detail(val text: String, val kind: Int, val x: Float, val y: Float, val z: Float, val colour: Int)

    private var details: Map<PlanetSite, List<Detail>> = emptyMap()
    private val boxes = ArrayList<RectF>()
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmpBox = RectF()

    fun setPlanet(p: Planet) {
        planet = p
        order = p.sites.sortedByDescending { it.km }
        // the labels of the sites that are known in detail, the important kinds first
        val start = IntArray(p.lineCnt.size + 1)
        for (l in p.lineCnt.indices) start[l + 1] = start[l] + p.lineCnt[l]
        val map = HashMap<PlanetSite, List<Detail>>()
        for (s in p.sites) {
            if (s.liftNames.isEmpty() && s.runNames.isEmpty() && s.places.isEmpty() && s.parts.isEmpty()) continue
            val out = ArrayList<Detail>()
            fun mid(rel: Int, liftKm: Float, kind: Int, text: String, colour: Int) {
                val l = s.line0 + rel
                if (l < 0 || l >= p.lineCnt.size || p.lineCnt[l] < 2 || text.isBlank()) return
                val o = (start[l] + p.lineCnt[l] / 2) * 3
                val x = p.linePts[o]; val y = p.linePts[o + 1]; val z = p.linePts[o + 2]
                val r = kotlin.math.sqrt(x * x + y * y + z * z)
                val k = (r + liftKm) / r
                out.add(Detail(text, kind, x * k, y * k, z * k, colour))
            }
            for (q in s.parts) {
                val rr = p.radiusKm + q.hKm + 0.06f
                // ("Val Gardena – Selva": on the map the first of its names is enough)
                out.add(Detail(q.title.substringBefore(" – ").substringBefore(" ("), K_PART, q.p[0] * rr, q.p[1] * rr, q.p[2] * rr, 0))
            }
            for (q in s.places) {
                val rr = p.radiusKm + q.hKm + 0.03f
                val kind = when (q.kind) { 0 -> K_PEAK; 1 -> K_FOOD; 2 -> K_VILLAGE; else -> K_MARK }
                out.add(Detail(q.nameHe.ifEmpty { q.name }, kind, q.p[0] * rr, q.p[1] * rr, q.p[2] * rr, 0))
            }
            for (q in s.liftNames) {
                val l = s.line0 + q.line
                val t = if (l in p.lineTint.indices) p.lineTint[l] else 0
                // the tint is r, g, b, a in memory order: turn it into a colour of the canvas
                val colour = if (t == 0) 0 else (0xFF000000.toInt() or ((t and 0xff) shl 16) or (t and 0xff00) or ((t shr 16) and 0xff))
                // (a rope tow or a carpet of the children is named only where one stands next to it)
                val small = l in p.lineKind.indices && p.lineKind[l].toInt() in 7..8
                mid(q.line, 0.03f, if (small) K_TOW else if (l in p.lineKind.indices && (p.lineKind[l].toInt() in 3..6 || p.lineKind[l] >= PlanetRenderer.LIFT_RAIL)) K_CABIN else K_LIFT, (q.ref + " " + q.nameHe.ifEmpty { q.name }).trim(), colour)
            }
            for (q in s.runNames) {
                val l = s.line0 + q.line
                val colour = when (if (l in p.lineCls.indices) p.lineCls[l].toInt() else 0) {
                    0 -> if (p.greenRun(l)) 0xFF1E9E4E.toInt() else 0xFF2A78EE.toInt(); 1 -> 0xFFE62B33.toInt(); 2 -> 0xFF15171C.toInt(); 3 -> 0xFFF79E1F.toInt(); else -> 0xFF7C879C.toInt()
                }
                mid(q.line, 0.012f, K_RUN, q.ref, colour)
            }
            map[s] = out.sortedBy { RANK[it.kind] }
        }
        details = map
    }

    /**
     * From close, what a site that is known in detail is made of: the names of its lifts, the
     * numbers of its runs in the colour of the run, its peaks, huts and hamlets. Each kind appears
     * at the zoom where there is room for it; nothing covers anything else.
     */
    private fun drawDetails(canvas: Canvas, p: Planet, v: PlanetView) {
        boxes.clear()
        for (q in placed) boxes.add(q.box)
        var count = 0
        val far = v.kmPerPx > DETAIL_KM_PX
        for ((s, list) in details) {
            val c = s.centre
            val reach = (s.radiusKm + v.kmPerPx * maxOf(width, height)) / p.radiusKm
            if (c[0] * v.focus[0] + c[1] * v.focus[1] + c[2] * v.focus[2] < kotlin.math.cos(minOf(3.1f, reach))) continue
            for (d in list) {
                // (from far only the ski areas of a big site, and they come first in the list)
                if (far && d.kind != K_PART) break
                if (v.kmPerPx > SHOW_KM_PX[d.kind] || d.kind == K_PART && v.kmPerPx < PART_LEAST) continue
                if (d.x * d.x + d.y * d.y + d.z * d.z >= d.x * v.eye[0] + d.y * v.eye[1] + d.z * v.eye[2]) continue
                if (!v.project(d.x, d.y, d.z, px)) continue
                if (px[0] < 0f || px[0] > width || px[1] < 70f * dp || px[1] > height - maxOf(30f * dp, covered)) continue
                val size = SIZE_DP[d.kind] * dp
                small.textSize = size
                val text = if (d.kind == K_PEAK) "▲ " + d.text else d.text
                val w = maxOf(small.measureText(text), if (d.kind == K_RUN) size * 0.9f else 0f)
                val padX = (if (d.kind == K_RUN) 3.5f else 5f) * dp; val padY = 2.5f * dp
                tmpBox.set(px[0] - w / 2f - padX, px[1] - size / 2f - padY, px[0] + w / 2f + padX, px[1] + size / 2f + padY)
                var free = tmpBox.left >= 2f * dp && tmpBox.right <= width - 2f * dp
                if (free) for (b in boxes) if (b.left < tmpBox.right + 3f * dp && tmpBox.left < b.right + 3f * dp && b.top < tmpBox.bottom + 2f * dp && tmpBox.top < b.bottom + 2f * dp) {
                    free = false; break
                }
                if (!free) continue
                boxes.add(RectF(tmpBox))
                val base = px[1] + size * 0.36f
                when (d.kind) {
                    K_RUN -> {
                        fill.color = d.colour
                        canvas.drawRoundRect(tmpBox, size, size, fill)
                        fill.color = 0xD9FFFFFF.toInt(); fill.style = Paint.Style.STROKE; fill.strokeWidth = 1f * dp
                        canvas.drawRoundRect(tmpBox, size, size, fill)
                        fill.style = Paint.Style.FILL
                        small.color = 0xFFFFFFFF.toInt(); small.clearShadowLayer()
                        canvas.drawText(text, px[0], base, small)
                    }
                    K_LIFT, K_TOW, K_CABIN -> {
                        fill.color = 0xE6FFFFFF.toInt()
                        canvas.drawRoundRect(tmpBox, 5f * dp, 5f * dp, fill)
                        if (d.colour != 0) {
                            // the colour of its cabins, as a stripe under the name
                            fill.color = d.colour
                            canvas.drawRoundRect(tmpBox.left + 3f * dp, tmpBox.bottom - 3f * dp, tmpBox.right - 3f * dp, tmpBox.bottom - 0.8f * dp, 1f * dp, 1f * dp, fill)
                        }
                        small.color = 0xFF14244A.toInt(); small.clearShadowLayer()
                        canvas.drawText(text, px[0], base - (if (d.colour != 0) 1f * dp else 0f), small)
                    }
                    else -> {
                        small.color = when (d.kind) { K_FOOD -> 0xFFFFE9C4.toInt(); K_MARK -> 0xFFFFE27A.toInt(); else -> 0xFFFFFFFF.toInt() }
                        small.setShadowLayer(3f * dp, 0f, 1f * dp, 0xF0081226.toInt())
                        canvas.drawText(text, px[0], base, small)
                        canvas.drawText(text, px[0], base, small)
                    }
                }
                if (++count >= 90) return
            }
        }
    }

    // ---- this phone
    private var meTo: FloatArray? = null
    private val meNow = FloatArray(3)
    private var meFresh = true
    private val mePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val meWord = context.getString(app.skiin.R.string.viewer_me_short)

    /** Where this phone is (a unit direction), null when it is not on this planet; not [fresh] = an old position. */
    fun setMe(dir: FloatArray?, fresh: Boolean) {
        if (dir != null && meTo == null) System.arraycopy(dir, 0, meNow, 0, 3)
        meTo = dir; meFresh = fresh
        postInvalidateOnAnimation()
    }

    /** On top of everything, also when a mountain stands in front: this is what one looks for first. */
    private fun drawMe(canvas: Canvas, p: Planet, v: PlanetView) {
        val to = meTo ?: return
        if (v.riding) {
            // on a lift: the cabin is marked, nobody stands on the snow under it
            System.arraycopy(to, 0, meNow, 0, 3)
            drawRide(canvas, v)
            return
        }
        // from fix to fix it glides
        var gap = 0f
        for (i in 0..2) {
            val q = to[i] - meNow[i]
            gap = maxOf(gap, kotlin.math.abs(q) * p.radiusKm)
            meNow[i] += q * 0.12f
        }
        if (gap > 1.5f) System.arraycopy(to, 0, meNow, 0, 3)
        norm3(meNow)
        if (gap * 0.88f > v.kmPerPx * 0.3f && gap <= 1.5f) postInvalidateOnAnimation()
        val rr = p.radiusKm + p.heightKm(meNow[0], meNow[1], meNow[2]) + 0.004f
        val x = meNow[0] * rr; val y = meNow[1] * rr; val z = meNow[2] * rr
        if (rr * rr >= x * v.eye[0] + y * v.eye[1] + z * v.eye[2]) return
        if (!v.project(x, y, z, px)) return
        val colour = if (meFresh) 0xFF1E88FF.toInt() else 0xFF8C97AB.toInt()
        mePaint.color = (colour and 0xFFFFFF) or 0x3D000000
        canvas.drawCircle(px[0], px[1], 21f * dp, mePaint)
        mePaint.color = 0xFFFFFFFF.toInt()
        mePaint.setShadowLayer(3f * dp, 0f, 1f * dp, 0x99081226.toInt())
        canvas.drawCircle(px[0], px[1], 10f * dp, mePaint)
        mePaint.clearShadowLayer()
        mePaint.color = colour
        canvas.drawCircle(px[0], px[1], 7.2f * dp, mePaint)
        text.textSize = 13f * dp; halo.textSize = 13f * dp
        canvas.drawText(meWord, px[0], px[1] - 15f * dp, halo)
        canvas.drawText(meWord, px[0], px[1] - 15f * dp, text)
    }

    private var rideText = ""
    private val liftIcon = androidx.core.content.ContextCompat.getDrawable(context, app.skiin.R.drawable.ic_lift)?.mutate()
    private val tip = android.graphics.Path()

    /** The name of the lift this phone is riding ("" = not known). Where its cabin is comes with every frame. */
    fun setRide(name: String) {
        rideText = if (name.isEmpty()) context.getString(app.skiin.R.string.planet_me_lift) else context.getString(app.skiin.R.string.planet_me_lift_name, name)
    }

    /** A ring round the cabin this phone is in, and a flag over it with the name of the lift. */
    private fun drawRide(canvas: Canvas, v: PlanetView) {
        val x = v.cabin[0]; val y = v.cabin[1]; val z = v.cabin[2]
        if (x * x + y * y + z * z >= x * v.eye[0] + y * v.eye[1] + z * v.eye[2]) return
        if (!v.project(x, y, z, px)) return
        val colour = if (meFresh) 0xFF1E88FF.toInt() else 0xFF8C97AB.toInt()
        val r = maxOf(12f * dp, v.cabinPx * 0.8f)
        mePaint.style = Paint.Style.FILL
        mePaint.color = (colour and 0xFFFFFF) or 0x2E000000
        canvas.drawCircle(px[0], px[1], r + 5f * dp, mePaint)
        if (v.cabinPx < 6f * dp) {
            // too far away to see a cabin: a dot on the cable stands for it
            mePaint.color = colour
            canvas.drawCircle(px[0], px[1], 5f * dp, mePaint)
        }
        mePaint.style = Paint.Style.STROKE
        mePaint.color = 0xFFFFFFFF.toInt(); mePaint.strokeWidth = 5f * dp
        canvas.drawCircle(px[0], px[1], r, mePaint)
        mePaint.color = colour; mePaint.strokeWidth = 2.6f * dp
        canvas.drawCircle(px[0], px[1], r, mePaint)
        mePaint.style = Paint.Style.FILL

        // the flag: over the ring, under it where the bar at the top is in the way
        small.textSize = 13f * dp; small.clearShadowLayer(); small.color = 0xFFFFFFFF.toInt(); small.textAlign = Paint.Align.LEFT
        val icon = 18f * dp
        val tw = small.measureText(rideText)
        val w = tw + icon + 25f * dp; val h = 28f * dp
        val above = px[1] - r - 11f * dp - h > 64f * dp
        val top = if (above) px[1] - r - 11f * dp - h else px[1] + r + 11f * dp
        val left = if (w > width - 12f * dp) (width - w) / 2f else (px[0] - w / 2f).coerceIn(6f * dp, width - w - 6f * dp)
        tmpBox.set(left, top, left + w, top + h)
        mePaint.color = colour
        mePaint.setShadowLayer(4f * dp, 0f, 1.5f * dp, 0x80081226.toInt())
        canvas.drawRoundRect(tmpBox, h / 2f, h / 2f, mePaint)
        mePaint.clearShadowLayer()
        val foot = if (above) tmpBox.bottom - 1f * dp else tmpBox.top + 1f * dp
        val point = if (above) px[1] - r - 3.5f * dp else px[1] + r + 3.5f * dp
        val tx = px[0].coerceIn(tmpBox.left + h / 2f + 4f * dp, maxOf(tmpBox.left + h / 2f + 4f * dp, tmpBox.right - h / 2f - 4f * dp))
        tip.rewind()
        tip.moveTo(tx - 6f * dp, foot); tip.lineTo(tx + 6f * dp, foot); tip.lineTo(px[0], point); tip.close()
        canvas.drawPath(tip, mePaint)
        // (read from the right: the icon first)
        liftIcon?.let {
            val ix = tmpBox.right - 9f * dp - icon; val iy = top + (h - icon) / 2f
            it.setTint(0xFFFFFFFF.toInt())
            it.setBounds(ix.toInt(), iy.toInt(), (ix + icon).toInt(), (iy + icon).toInt())
            it.draw(canvas)
        }
        canvas.drawTextRun(rideText, 0, rideText.length, 0, rideText.length, left + 11f * dp, top + h / 2f + 4.6f * dp, true, small)
        small.textAlign = Paint.Align.CENTER
    }

    /** GL thread: this is what the frame was drawn with. */
    fun post(v: PlanetView) {
        synchronized(pending) {
            pending.copyFrom(v)
            has = true
        }
        postInvalidateOnAnimation()
    }

    /** The site whose name is under this pixel, if any. */
    fun hit(x: Float, y: Float): PlanetSite? {
        val m = 8f * dp
        for (p in placed) if (x >= p.box.left - m && x <= p.box.right + m && y >= p.box.top - m && y <= p.box.bottom + m + 14f * dp) return p.site
        return null
    }

    override fun onDraw(canvas: Canvas) {
        val p = planet ?: return
        synchronized(pending) {
            if (!has) return
            view.copyFrom(pending)
        }
        val v = view
        placed.clear()
        usedDest.clear()
        val far = v.kmPerPx > DEST_KM_PX
        val most = if (far) 10 else 14
        var used = 0
        for (s in order) {
            if (placed.size >= most) break
            // names of small sites wait until the site is big enough on the screen to be pointed at
            if (s.radiusKm / v.kmPerPx < (if (s.km >= 60f) 4f else 16f) * dp) continue
            val byDest = far && s.dest.isNotEmpty()
            if (byDest && s.dest in usedDest) continue
            val rr = p.radiusKm + s.topKm + 0.12f
            val x = s.top[0] * rr; val y = s.top[1] * rr; val z = s.top[2] * rr
            // on the side of the planet that faces the camera
            if (x * x + y * y + z * z >= x * v.eye[0] + y * v.eye[1] + z * v.eye[2]) continue
            if (!v.project(x, y, z, px)) continue
            if (px[0] < 0f || px[0] > width || px[1] < 70f * dp || px[1] > height - maxOf(30f * dp, covered)) continue
            var name = if (byDest) s.destTitle else s.title
            var cut = name.indexOf(" (")
            if (cut > 0) name = name.substring(0, cut)
            // from far there is room for the short name only: "Arlberg", not "Arlberg - St. Anton, Lech..."
            cut = name.indexOf(" – ")
            if (far && cut >= 4) name = name.substring(0, cut)
            val size = (if (s.km >= 150f) 14f else if (s.km >= 50f) 12.5f else 11.5f) * dp
            text.textSize = size
            val w = text.measureText(name)
            val box = if (used < pool.size) pool[used] else RectF().also { pool.add(it) }
            box.set(px[0] - w / 2f - 4f * dp, px[1] - 12f * dp - size, px[0] + w / 2f + 4f * dp, px[1] - 8f * dp)
            var free = box.left >= 2f * dp && box.right <= width - 2f * dp
            for (q in placed) if (RectF.intersects(q.box, box)) {
                free = false; break
            }
            if (!free) continue
            used++
            if (byDest) usedDest.add(s.dest)
            placed.add(Placed(s, box))
            halo.textSize = size
            canvas.drawCircle(px[0], px[1], 4.2f * dp, ring)
            canvas.drawCircle(px[0], px[1], 2.6f * dp, dot)
            canvas.drawText(name, px[0], box.bottom - 3f * dp, halo)
            canvas.drawText(name, px[0], box.bottom - 3f * dp, text)
        }
        if (v.kmPerPx < PART_KM_PX && details.isNotEmpty()) drawDetails(canvas, p, v)
        drawMe(canvas, p, v)
    }

    private companion object {
        /** Above this many km to a pixel the names are those of the destinations. */
        const val DEST_KM_PX = 0.028f
        /** Below this many km to a pixel the first small labels of a known site appear. */
        const val DETAIL_KM_PX = 0.013f
        const val K_VILLAGE = 0
        const val K_MARK = 1
        const val K_PEAK = 2
        const val K_LIFT = 3
        const val K_RUN = 4
        const val K_FOOD = 5
        const val K_TOW = 6
        const val K_CABIN = 7
        const val K_PART = 8
        /** Between these two scales the ski areas inside a big site have their names on the map; closer the villages have. */
        const val PART_KM_PX = 0.034f
        const val PART_LEAST = 0.0062f
        /** Who gets a place first when there is not room for all. */
        val RANK = intArrayOf(1, 2, 4, 5, 6, 7, 8, 3, 0)
        val SHOW_KM_PX = floatArrayOf(0.013f, 0.011f, 0.0075f, 0.0045f, 0.0036f, 0.00062f, 0.0005f, 0.0065f, PART_KM_PX)
        val SIZE_DP = floatArrayOf(12.5f, 11f, 10f, 10f, 9.5f, 9.5f, 9f, 10.5f, 13f)
    }
}
