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

    fun setPlanet(p: Planet) {
        planet = p
        order = p.sites.sortedByDescending { it.km }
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
    }

    private companion object {
        /** Above this many km to a pixel the names are those of the destinations. */
        const val DEST_KM_PX = 0.028f
    }
}
