package app.skiin.resorts

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** OpenSkiMap difficulty codes as stored in the pack (0 = not tagged). */
object Difficulty {
    const val NONE = 0
    const val NOVICE = 1
    const val EASY = 2
    const val INTERMEDIATE = 3
    const val ADVANCED = 4
    const val EXPERT = 5
    const val FREERIDE = 6
    const val EXTREME = 7
    const val OTHER = 8
}

/**
 * The colour class of a run by the European convention: novice and easy are blue, intermediate is
 * red, advanced / expert / extreme are black, freeride is an unprepared route (drawn dashed).
 */
enum class Grade { EASY, INTERMEDIATE, ADVANCED, FREERIDE, OTHER;

    companion object {
        fun of(difficulty: Int): Grade = when (difficulty) {
            Difficulty.NOVICE, Difficulty.EASY -> EASY
            Difficulty.INTERMEDIATE -> INTERMEDIATE
            Difficulty.ADVANCED, Difficulty.EXPERT, Difficulty.EXTREME -> ADVANCED
            Difficulty.FREERIDE -> FREERIDE
            else -> OTHER
        }
    }
}

/** A 3D polyline (or the outline of a piste area when [closed]). Elevation NaN = unknown. */
class ResortLine(val lon: DoubleArray, val lat: DoubleArray, val ele: FloatArray, val closed: Boolean) {
    val size: Int get() = lon.size

    fun lengthM(): Double {
        var sum = 0.0
        for (i in 1 until size) sum += dist(lat[i - 1], lon[i - 1], lat[i], lon[i])
        return sum
    }

    companion object {
        fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dx = (lon2 - lon1) * Resort.M_PER_DEG * cos(Math.toRadians((lat1 + lat2) / 2.0))
            val dy = (lat2 - lat1) * Resort.M_PER_DEG
            return sqrt(dx * dx + dy * dy)
        }
    }
}

class ResortRun(
    val difficulty: Int,
    val uses: Int,
    val flags: Int,
    val name: String,
    val ref: String,
    val lines: List<ResortLine>,
) {
    val grade: Grade get() = Grade.of(difficulty)
    val isDownhill: Boolean get() = uses and USE_DOWNHILL != 0 || uses == 0

    /** Short label for the map and the statistics: the number when there is one, else the name. */
    val label: String
        get() = when {
            ref.isNotEmpty() && name.isNotEmpty() && name != ref && name.length <= 18 -> "$ref $name"
            ref.isNotEmpty() -> ref
            else -> name
        }

    companion object {
        const val USE_DOWNHILL = 1
        const val USE_SNOW_PARK = 2
        const val USE_SLED = 4
        const val USE_CONNECTION = 8
        const val USE_SKITOUR = 16
    }
}

class ResortLift(
    val type: Int,
    val status: Int,
    val occupancy: Int,
    val durationS: Int,
    val name: String,
    val ref: String,
    val lines: List<ResortLine>,
) {
    val isOperating: Boolean get() = status == Resort.STATUS_OPERATING || status == Resort.STATUS_UNKNOWN

    /** Cabins (gondola, cable car, funicular) rather than chairs or drags. */
    val isCabin: Boolean get() = type == TYPE_GONDOLA || type == TYPE_CABLE_CAR || type == TYPE_FUNICULAR || type == TYPE_MIXED

    /** A surface lift: the rider stays on the snow. */
    val isSurface: Boolean
        get() = type == TYPE_TBAR || type == TYPE_PLATTER || type == TYPE_DRAG || type == TYPE_CARPET || type == TYPE_ROPE || type == TYPE_JBAR

    companion object {
        const val TYPE_CHAIR = 1
        const val TYPE_GONDOLA = 2
        const val TYPE_CABLE_CAR = 3
        const val TYPE_TBAR = 4
        const val TYPE_PLATTER = 5
        const val TYPE_DRAG = 6
        const val TYPE_CARPET = 7
        const val TYPE_ROPE = 8
        const val TYPE_FUNICULAR = 9
        const val TYPE_JBAR = 10
        const val TYPE_MIXED = 11
    }
}

/** The official runs and lifts of one ski area. Immutable. */
class ResortDetail(val id: String, val runs: List<ResortRun>, val lifts: List<ResortLift>) {

    /** Kilometres of downhill run centre lines per [Grade] (indexed by ordinal). Areas are not counted. */
    val kmByGrade: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val km = FloatArray(Grade.values().size)
        for (r in runs) {
            if (!r.isDownhill) continue
            for (l in r.lines) if (!l.closed) km[r.grade.ordinal] += (l.lengthM() / 1000.0).toFloat()
        }
        km
    }

    val operatingLifts: Int get() = lifts.count { it.isOperating }

    /** Lowest and highest elevation of any run or lift vertex, NaN when nothing carries one. */
    val eleRange: FloatArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        fun scan(l: ResortLine) {
            for (e in l.ele) if (!e.isNaN()) { if (e < lo) lo = e; if (e > hi) hi = e }
        }
        for (r in runs) for (l in r.lines) scan(l)
        for (f in lifts) for (l in f.lines) scan(l)
        if (lo > hi) floatArrayOf(Float.NaN, Float.NaN) else floatArrayOf(lo, hi)
    }

    companion object {
        /** Decodes one inflated blob of the pack (tools/pack_resorts.py). */
        fun parse(id: String, raw: ByteArray): ResortDetail {
            val d = DataInputStream(ByteArrayInputStream(raw))
            val runs = ArrayList<ResortRun>()
            repeat(d.readUnsignedShort()) {
                val diff = d.readUnsignedByte()
                val uses = d.readUnsignedByte()
                val flags = d.readUnsignedByte()
                val name = ResortIndex.str(d)
                val ref = ResortIndex.str(d)
                runs.add(ResortRun(diff, uses, flags, name, ref, lines(d)))
            }
            val lifts = ArrayList<ResortLift>()
            repeat(d.readUnsignedShort()) {
                val type = d.readUnsignedByte()
                val status = d.readUnsignedByte()
                val occ = d.readUnsignedByte()
                val dur = d.readUnsignedShort()
                val name = ResortIndex.str(d)
                val ref = ResortIndex.str(d)
                lifts.add(ResortLift(type, status, occ, dur, name, ref, lines(d)))
            }
            return ResortDetail(id, runs, lifts)
        }

        private fun lines(d: DataInputStream): List<ResortLine> {
            val n = d.readUnsignedByte()
            val out = ArrayList<ResortLine>(n)
            repeat(n) {
                val closed = d.readUnsignedByte() != 0
                val pn = d.readUnsignedShort()
                val lon = DoubleArray(pn)
                val lat = DoubleArray(pn)
                val ele = FloatArray(pn)
                for (i in 0 until pn) {
                    lon[i] = d.readInt() / 1e5
                    lat[i] = d.readInt() / 1e5
                    val e = d.readShort().toInt()
                    ele[i] = if (e == Resort.NO_ELE) Float.NaN else e.toFloat()
                }
                if (pn >= 2) out.add(ResortLine(lon, lat, ele, closed))
            }
            return out
        }
    }
}

/**
 * The Europe pack: a table of (area id, offset, length) followed by one deflated blob per area.
 * Only the table is kept in memory (about 200 KB); a resort is inflated when somebody asks for it.
 */
class ResortPack(private val source: Source) {

    /** Random access to the pack file. [read] may be called from any thread, one call at a time. */
    fun interface Source {
        fun read(offset: Long, length: Int): ByteArray
    }

    private val offsets = HashMap<String, LongArray>()

    init {
        val head = source.read(0, 9)
        require(String(head, 0, 4, Charsets.US_ASCII) == "SKIP") { "not a resort pack" }
        require(head[4].toInt() == 1) { "unknown pack version" }
        val n = DataInputStream(ByteArrayInputStream(head, 5, 4)).readInt()
        require(n in 0..100_000) { "bad count" }
        // the table: ids are short strings (at most 40 characters), so n * 64 bytes always covers it;
        // a source may return fewer bytes at the end of the file
        val bb = java.nio.ByteBuffer.wrap(source.read(9L, n * 64))
        val tmp = ArrayList<Triple<String, Int, Int>>(n)
        for (i in 0 until n) {
            val len = bb.short.toInt() and 0xFFFF
            val idBytes = ByteArray(len)
            bb.get(idBytes)
            tmp.add(Triple(String(idBytes, Charsets.UTF_8), bb.int, bb.int))
        }
        val dataStart = 9L + bb.position()
        for (t in tmp) offsets[t.first] = longArrayOf(dataStart + t.second, t.third.toLong())
    }

    val size: Int get() = offsets.size

    fun has(id: String): Boolean = offsets.containsKey(id)

    /** The runs and lifts of [id], or null when the pack does not cover that area. */
    @Synchronized
    fun load(id: String): ResortDetail? {
        val o = offsets[id] ?: return null
        val comp = source.read(o[0], o[1].toInt())
        val raw = InflaterInputStream(ByteArrayInputStream(comp)).use { it.readBytes() }
        return ResortDetail.parse(id, raw)
    }
}

/**
 * Nearest-line lookup over the official runs and lifts of one resort, in a flat local frame
 * (metres east / north of the first vertex). Used to name what a recorded run or lift ride
 * followed, to read the official elevation under a fix and to snap lift rides.
 */
class ResortMatcher(val detail: ResortDetail) {

    private val lat0: Double
    private val lon0: Double
    private val kx: Double

    // one entry per segment
    private var ax = FloatArray(0); private var ay = FloatArray(0); private var az = FloatArray(0)
    private var bx = FloatArray(0); private var by = FloatArray(0); private var bz = FloatArray(0)
    /** Owner: run index, or -1 - lift index. */
    private var owner = IntArray(0)
    private var count = 0
    private val cells = HashMap<Long, IntArray>()

    init {
        var la = Double.NaN
        var lo = Double.NaN
        for (r in detail.runs) if (la.isNaN() && r.lines.isNotEmpty()) { la = r.lines[0].lat[0]; lo = r.lines[0].lon[0] }
        for (f in detail.lifts) if (la.isNaN() && f.lines.isNotEmpty()) { la = f.lines[0].lat[0]; lo = f.lines[0].lon[0] }
        lat0 = if (la.isNaN()) 0.0 else la
        lon0 = if (lo.isNaN()) 0.0 else lo
        kx = Resort.M_PER_DEG * cos(Math.toRadians(lat0))
        var total = 0
        for (r in detail.runs) for (l in r.lines) total += l.size
        for (f in detail.lifts) for (l in f.lines) total += l.size
        ax = FloatArray(total); ay = FloatArray(total); az = FloatArray(total)
        bx = FloatArray(total); by = FloatArray(total); bz = FloatArray(total)
        owner = IntArray(total)
        val tmp = HashMap<Long, ArrayList<Int>>()
        fun add(l: ResortLine, who: Int) {
            val n = l.size
            val last = if (l.closed) n else n - 1
            for (i in 0 until last) {
                val j = (i + 1) % n
                val s = count++
                ax[s] = x(l.lon[i]); ay[s] = y(l.lat[i]); az[s] = l.ele[i]
                bx[s] = x(l.lon[j]); by[s] = y(l.lat[j]); bz[s] = l.ele[j]
                owner[s] = who
                val x0 = floor(min(ax[s], bx[s]) / CELL).toInt(); val x1 = floor(max(ax[s], bx[s]) / CELL).toInt()
                val y0 = floor(min(ay[s], by[s]) / CELL).toInt(); val y1 = floor(max(ay[s], by[s]) / CELL).toInt()
                if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) > 4000) continue
                for (cy in y0..y1) for (cx in x0..x1) tmp.getOrPut(key(cx, cy)) { ArrayList(4) }.add(s)
            }
        }
        for ((i, r) in detail.runs.withIndex()) for (l in r.lines) add(l, i)
        for ((i, f) in detail.lifts.withIndex()) for (l in f.lines) add(l, -1 - i)
        for ((k, v) in tmp) cells[k] = v.toIntArray()
    }

    private fun x(lon: Double): Float = ((lon - lon0) * kx).toFloat()
    private fun y(lat: Double): Float = ((lat - lat0) * Resort.M_PER_DEG).toFloat()
    private fun key(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)

    /** Result of [nearest]: segment owner (run index, or -1 - lift index), distance, foot point, elevation, direction. */
    class Near {
        var owner = 0
        var distM = Float.MAX_VALUE
        var lat = 0.0
        var lon = 0.0
        /** Official elevation at the foot point, NaN when the line has none. */
        var ele = Float.NaN
        /** Unit direction of the segment (east, north), from its first to its second vertex. */
        var dirX = 0f
        var dirY = 0f
        /** Official elevation gain from the first to the second vertex of the segment (0 = unknown). */
        var rise = 0f
        val isLift: Boolean get() = owner < 0
    }

    /**
     * The nearest run (or lift when [lifts]) segment within [maxM] metres of the point. Outlines of
     * piste areas count for runs too. @return false when nothing is that close.
     */
    fun nearest(lat: Double, lon: Double, maxM: Float, lifts: Boolean, out: Near): Boolean {
        val px = x(lon)
        val py = y(lat)
        val r = (maxM / CELL).toInt() + 1
        val cx = floor(px / CELL).toInt()
        val cy = floor(py / CELL).toInt()
        var best = maxM * maxM
        var found = -1
        var bt = 0f
        for (yy in cy - r..cy + r) for (xx in cx - r..cx + r) {
            val list = cells[key(xx, yy)] ?: continue
            for (s in list) {
                if ((owner[s] < 0) != lifts) continue
                val dx = bx[s] - ax[s]
                val dy = by[s] - ay[s]
                val l2 = dx * dx + dy * dy
                val t = if (l2 > 1e-6f) (((px - ax[s]) * dx + (py - ay[s]) * dy) / l2).coerceIn(0f, 1f) else 0f
                val ex = ax[s] + dx * t - px
                val ey = ay[s] + dy * t - py
                val d = ex * ex + ey * ey
                if (d < best) { best = d; found = s; bt = t }
            }
        }
        if (found < 0) return false
        val s = found
        val dx = bx[s] - ax[s]
        val dy = by[s] - ay[s]
        val len = sqrt(dx * dx + dy * dy)
        out.owner = owner[s]
        out.distM = sqrt(best)
        out.lon = lon0 + (ax[s] + dx * bt) / kx
        out.lat = lat0 + (ay[s] + dy * bt) / Resort.M_PER_DEG
        out.ele = when {
            az[s].isNaN() -> bz[s]
            bz[s].isNaN() -> az[s]
            else -> az[s] + (bz[s] - az[s]) * bt
        }
        out.rise = if (az[s].isNaN() || bz[s].isNaN()) 0f else bz[s] - az[s]
        out.dirX = if (len > 1e-3f) dx / len else 0f
        out.dirY = if (len > 1e-3f) dy / len else 0f
        return true
    }

    /**
     * Names what a recorded stretch followed. [lat] / [lon] are the fixes in time order, [from] /
     * [to] the index range (inclusive / exclusive); [lift] = it was a ride up, else a descent.
     * A fix votes for the nearest official line within reach when the track runs along it (a run
     * that merely crosses another one does not count). @return the labels in the order they were
     * followed (at most three), empty when the stretch does not match the official data.
     */
    fun name(lat: DoubleArray, lon: DoubleArray, from: Int, to: Int, lift: Boolean): List<String> {
        val n = to - from
        if (n < 3) return emptyList()
        val step = max(1, n / MAX_SAMPLES)
        val reach = if (lift) LIFT_REACH_M else RUN_REACH_M
        val cosMax = if (lift) LIFT_COS else RUN_COS
        val near = Near()
        val votes = LinkedHashMap<String, Int>()
        var samples = 0
        var i = from + step
        while (i < to) {
            val j = i - step
            samples++
            if (nearest(lat[i], lon[i], reach, lift, near)) {
                // direction of travel around this fix
                val tx = ((lon[i] - lon[j]) * kx).toFloat()
                val ty = ((lat[i] - lat[j]) * Resort.M_PER_DEG).toFloat()
                val tl = sqrt(tx * tx + ty * ty)
                val along = if (tl > 3f) abs(tx * near.dirX + ty * near.dirY) / tl else 1f
                val o = near.owner
                val closedArea = !lift && near.dirX == 0f && near.dirY == 0f
                if (along >= cosMax || closedArea) {
                    val label = if (o < 0) detail.lifts[-1 - o].let { it.name.ifEmpty { it.ref } } else detail.runs[o].label
                    if (label.isNotEmpty()) votes[label] = (votes[label] ?: 0) + 1
                }
            }
            i += step
        }
        if (samples == 0 || votes.isEmpty()) return emptyList()
        val need = max(2, (samples * (if (lift) 0.45f else 0.12f)).toInt())
        val out = ArrayList<String>(3)
        if (lift) {
            // a ride follows one lift: the winner, if it clearly is one
            val best = votes.maxByOrNull { it.value } ?: return emptyList()
            if (best.value >= need) out.add(best.key)
        } else {
            for ((k, v) in votes) if (v >= need && out.size < 3) out.add(k)
        }
        return out
    }

    companion object {
        private const val CELL = 60f
        private const val MAX_SAMPLES = 60
        const val RUN_REACH_M = 45f
        const val LIFT_REACH_M = 40f
        /** cos 70 degrees: a skier carving across the fall line still "follows" the run. */
        private const val RUN_COS = 0.34f
        /** cos 25 degrees: a lift is a straight line and the ride follows it. */
        private const val LIFT_COS = 0.90f
    }
}
