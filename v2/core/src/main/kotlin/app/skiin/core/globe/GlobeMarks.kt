package app.skiin.core.globe

import app.skiin.core.sites.Site
import kotlin.math.floor

/**
 * One mark on "הגלובוס": a "סמן אתר" when it holds one site, a "סמן קבוצה" with a number when it holds more.
 * It stands where its lead site is on the screen.
 */
class GlobeMark(val x: Float, val y: Float, val members: IntArray) {
    /** The index (into the sites given to [GlobeMarks.cluster]) of the biggest site of the mark. */
    val lead: Int get() = members[0]
    val count: Int get() = members.size
}

/**
 * Turns the catalogue into the marks of one frame. Spec 11: "סמנים מתקבצים כשהמרחק ביניהם על המסך קטן מ-44
 * פיקסלים לוגיים". Greedy and deterministic: the sites with the most piste come first, and each one joins
 * the first mark whose lead is within the radius, or starts a mark of its own. So the big names stay on the
 * map while the globe turns, and a group mark never jumps between two leads of the same size.
 */
object GlobeMarks {
    /**
     * The marks of every site in [only] (indices into [sites]; null = all) that is on the near side of the
     * globe, in the order they were started (the biggest lead first). [radiusPx] is in screen pixels.
     * About 3,000 sites a frame: a screen grid of [radiusPx] cells keeps every lookup to nine cells.
     */
    fun cluster(cam: GlobeCamera, sites: List<Site>, only: IntArray?, radiusPx: Float): List<GlobeMark> {
        val view = GlobeCamera.View(cam)
        // biggest first; equal sizes keep the order they were given in. The order does not depend on the camera, so
        // it is sorted once per catalogue (and choice of sites) and not 90 times a second.
        val order = order(sites, only)
        val p = FloatArray(2)

        val r = radiusPx.coerceAtLeast(MIN_CELL_PX)
        val r2 = r * r
        val grid = HashMap<Long, IntList>()
        val leadX = FloatList()
        val leadY = FloatList()
        val members = ArrayList<IntList>()
        for (site in order) {
            val s = sites[site]
            if (!view.project(s.lat, s.lon, p, RIM)) continue
            val x = p[0]
            val y = p[1]
            val cx = floor(x / r).toInt()
            val cy = floor(y / r).toInt()
            var best = Int.MAX_VALUE
            for (gy in cy - 1..cy + 1) for (gx in cx - 1..cx + 1) {
                val cell = grid[key(gx, gy)] ?: continue
                for (j in 0 until cell.size) {
                    val m = cell[j]
                    if (m >= best) continue
                    val dx = leadX[m] - x
                    val dy = leadY[m] - y
                    if (dx * dx + dy * dy <= r2) best = m
                }
            }
            if (best != Int.MAX_VALUE) {
                members[best].add(site)
            } else {
                val m = members.size
                members.add(IntList().apply { add(site) })
                leadX.add(x); leadY.add(y)
                grid.getOrPut(key(cx, cy)) { IntList() }.add(m)
            }
        }
        return List(members.size) { GlobeMark(leadX[it], leadY[it], members[it].toArray()) }
    }

    /** The last order worked out, and what it was worked out for. Used from one thread (the UI's) at a time. */
    @Volatile private var cached: Order? = null

    private class Order(val sites: List<Site>, val size: Int, val only: IntArray?, val onlyHash: Int, val order: IntArray)

    /** Indices into [sites] of every site in [only] (null = all), the most piste first, then in the order given. */
    private fun order(sites: List<Site>, only: IntArray?): IntArray {
        val hash = only?.contentHashCode() ?: 0
        cached?.let { c -> if (c.sites === sites && c.size == sites.size && c.only === only && c.onlyHash == hash) return c.order }
        val idx = only ?: IntArray(sites.size) { it }
        val order = idx.indices.sortedWith(compareByDescending<Int> { sites[idx[it]].km }.thenBy { idx[it] }).map { idx[it] }.toIntArray()
        cached = Order(sites, sites.size, only, hash, order)
        return order
    }

    private fun key(gx: Int, gy: Int): Long = (gx.toLong() shl 32) or (gy.toLong() and 0xffffffffL)

    /** Sites this near the rim are left out: a mark squeezed against the edge of the ball cannot be read. */
    private const val RIM = 0.05

    /** The grid never gets cells smaller than this, pixels (a radius of 0 would make a cell of every pixel). */
    private const val MIN_CELL_PX = 1f

    private class IntList {
        private var a = IntArray(4)
        var size = 0
            private set

        operator fun get(i: Int): Int = a[i]

        fun add(v: Int) {
            if (size == a.size) a = a.copyOf(size * 2)
            a[size++] = v
        }

        fun toArray(): IntArray = a.copyOf(size)
    }

    private class FloatList {
        private var a = FloatArray(64)
        private var size = 0

        operator fun get(i: Int): Float = a[i]

        fun add(v: Float) {
            if (size == a.size) a = a.copyOf(size * 2)
            a[size++] = v
        }
    }
}
