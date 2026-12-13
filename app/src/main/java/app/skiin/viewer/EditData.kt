package app.skiin.viewer

import app.skiin.data.MapEditEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Everything about map suggestions that needs neither Android nor GL: the kinds and how they are
 * stored inside the existing map_edits columns, the geometry helpers and the consensus merge of all
 * authors ([EditConsensus]). Covered by JVM unit tests (app/src/test).
 *
 * Storage (no schema change, old records stay readable, old app versions ignore the new kinds):
 *
 *  kind      geometry                    radiusM            heightDeltaM       note (see [EditMeta])
 *  TREE/ROCK -                           null = usual size, -                  text
 *                                        else its size, m
 *  HILL/VALLEY/HEIGHT -                  radius of the bump +- metres          text
 *  AREA      outline or brush centreline null = polygon,    optional, metres   t = what is there
 *                                        else brush radius  (valley: negative)
 *  LIFT      base .. pylons .. top       -                  -                  t = lift type, n = name
 *  STATION   -                           -                  -                  t = bottom / mid / top
 *  PYLON     -                           -                  -                  -
 *  POI       -                           -                  -                  t = what, n = name
 *  PISTE     centreline                  half width         -                  t = difficulty, n = name
 *  VOTE      -                           -                  +1 agree, -1 not   r = editId it is about
 *  BUILDING  the JSON of [BuildingSpec]   -                  -                  t = building type, n = name
 *
 * lat / lon is always a representative point (the object, the centre of the shape, the lift base).
 */
internal object EditKind {
    const val TREE = "TREE"
    const val ROCK = "ROCK"
    const val HILL = "HILL"
    const val VALLEY = "VALLEY"
    const val HEIGHT = "HEIGHT"
    const val NOTE = "NOTE"
    const val AREA = "AREA"
    const val LIFT = "LIFT"
    const val STATION = "STATION"
    const val PYLON = "PYLON"
    const val POI = "POI"
    const val PISTE = "PISTE"
    const val VOTE = "VOTE"

    /** A house, a hut, a hotel, a lift station building, a shed: see [BuildingSpec]. */
    const val BUILDING = "BUILDING"

    fun isBump(kind: String): Boolean = kind == HILL || kind == VALLEY || kind == HEIGHT

    fun isPoint(kind: String): Boolean =
        kind == TREE || kind == ROCK || kind == STATION || kind == PYLON || kind == POI || kind == NOTE || kind == BUILDING

    fun isLine(kind: String): Boolean = kind == LIFT || kind == PISTE

    fun isKnown(kind: String): Boolean = isBump(kind) || isPoint(kind) || isLine(kind) || kind == AREA || kind == VOTE
}

/** What an AREA says is there (meta t). */
internal object AreaSub {
    const val FOREST = "forest"
    const val STREAM = "stream"
    const val CLIFF = "cliff"
    const val VALLEY = "valley"
    const val ROCK = "rock"
    const val SNOW = "snow"
    const val ICE = "ice"
    const val MOGULS = "moguls"
    const val POWDER = "powder"
    const val CLOSED = "closed"
    const val SLOW = "slow"

    /**
     * Areas of one group exclude each other on the same spot (the majority wins there); areas of
     * different groups simply overlap. 0 = what covers the ground, 1 = state of the snow, 2 = access,
     * 3 = shape of the ground (never contested: heights are averaged instead).
     */
    fun group(sub: String): Int = when (sub) {
        FOREST, ROCK, CLIFF, STREAM -> 0
        SNOW, ICE, MOGULS, POWDER -> 1
        CLOSED, SLOW -> 2
        else -> 3
    }
}

/**
 * The structured part of the note column: `~t=chair~n=Blue Express~x=free text~r=target-id`.
 * A note that does not start with '~' is plain text (old records). Keys with empty values are left
 * out; '~', '%', '=', ',', '"' and line breaks inside values are written as %XX, so the field never
 * needs CSV quoting tricks.
 */
internal data class EditMeta(
    /** Sub type (what kind of area / lift / place / station / difficulty). */
    val sub: String = "",
    val name: String = "",
    /** Free text note of the author. */
    val text: String = "",
    /** For a vote: the editId it confirms or disputes. */
    val target: String = "",
) {
    fun encode(): String {
        if (sub.isEmpty() && name.isEmpty() && target.isEmpty()) {
            // plain text stays plain (and readable by old versions) unless it would look like meta
            if (text.isEmpty()) return ""
            if (!text.startsWith("~")) return text
        }
        val sb = StringBuilder()
        put(sb, 't', sub)
        put(sb, 'n', name)
        put(sb, 'x', text)
        put(sb, 'r', target)
        return sb.toString()
    }

    private fun put(sb: StringBuilder, key: Char, value: String) {
        if (value.isEmpty()) return
        sb.append('~').append(key).append('=')
        for (c in value) {
            when (c) {
                '~', '%', '=', ',', '"', '\n', '\r' -> {
                    sb.append('%')
                    sb.append(HEX[(c.code shr 4) and 0xF]).append(HEX[c.code and 0xF])
                }
                else -> sb.append(c)
            }
        }
    }

    companion object {
        private const val HEX = "0123456789ABCDEF"
        val EMPTY = EditMeta()

        fun parse(note: String?): EditMeta {
            if (note.isNullOrEmpty()) return EMPTY
            if (!note.startsWith("~")) return EditMeta(text = note)
            var sub = ""
            var name = ""
            var text = ""
            var target = ""
            for (part in note.split('~')) {
                if (part.length < 2 || part[1] != '=') continue
                val v = unescape(part.substring(2))
                when (part[0]) {
                    't' -> sub = v
                    'n' -> name = v
                    'x' -> text = v
                    'r' -> target = v
                }
            }
            return EditMeta(sub, name, text, target)
        }

        private fun unescape(s: String): String {
            if (s.indexOf('%') < 0) return s
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length) {
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        sb.append(((hi shl 4) or lo).toChar())
                        i += 3
                        continue
                    }
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }
    }
}

/** The geometry column: "lat,lon;lat,lon;..." (6 decimals, about 0.1 m). */
internal object GeoCodec {

    /** [latLon] = lat0, lon0, lat1, lon1, ... */
    fun encode(latLon: DoubleArray): String {
        val sb = StringBuilder(latLon.size * 11)
        var i = 0
        while (i + 1 < latLon.size) {
            if (i > 0) sb.append(';')
            sb.append(String.format(Locale.US, "%.6f", latLon[i])).append(',')
            sb.append(String.format(Locale.US, "%.6f", latLon[i + 1]))
            i += 2
        }
        return sb.toString()
    }

    /** Never throws; broken pairs are skipped. */
    fun decode(s: String?): DoubleArray {
        if (s.isNullOrEmpty()) return DoubleArray(0)
        val parts = s.split(';')
        val out = DoubleArray(parts.size * 2)
        var n = 0
        for (p in parts) {
            val c = p.indexOf(',')
            if (c <= 0) continue
            val lat = p.substring(0, c).trim().toDoubleOrNull() ?: continue
            val lon = p.substring(c + 1).trim().toDoubleOrNull() ?: continue
            if (lat.isNaN() || lon.isNaN() || abs(lat) > 90.0 || abs(lon) > 180.0) continue
            out[n++] = lat
            out[n++] = lon
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    /** Local metres (x east, y north pairs) -> geometry string. */
    fun fromLocal(enu: Enu, xy: FloatArray, n: Int = xy.size / 2): String {
        val ll = DoubleArray(n * 2)
        for (i in 0 until n) {
            ll[i * 2] = enu.lat(xy[i * 2 + 1].toDouble())
            ll[i * 2 + 1] = enu.lon(xy[i * 2].toDouble())
        }
        return encode(ll)
    }

    /** Geometry string -> local metres (x east, y north pairs). */
    fun toLocal(enu: Enu, s: String?): FloatArray {
        val ll = decode(s)
        val out = FloatArray(ll.size)
        var i = 0
        while (i + 1 < ll.size) {
            out[i] = enu.east(ll[i + 1]).toFloat()
            out[i + 1] = enu.north(ll[i]).toFloat()
            i += 2
        }
        return out
    }
}

/**
 * A drawn shape in local metres: a polygon ([radius] = 0, at least 3 corners) or a brush stroke
 * (a polyline thickened by [radius]; a single point is a disc).
 */
internal class Shape(val pts: FloatArray, val radius: Float) {
    val n = pts.size / 2
    val isPolygon = radius <= 0f
    val minX: Float
    val maxX: Float
    val minY: Float
    val maxY: Float

    init {
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE
        var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = pts[i * 2]; val y = pts[i * 2 + 1]
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        if (n == 0) {
            x0 = 0f; x1 = 0f; y0 = 0f; y1 = 0f
        }
        minX = x0 - radius; maxX = x1 + radius
        minY = y0 - radius; maxY = y1 + radius
    }

    val valid: Boolean get() = if (isPolygon) n >= 3 else n >= 1

    /** Distance to the outline (polygon) or to the centreline (stroke), metres. */
    fun lineDist(x: Float, y: Float): Float {
        if (n == 0) return Float.MAX_VALUE
        if (n == 1) return sqrt((x - pts[0]) * (x - pts[0]) + (y - pts[1]) * (y - pts[1]))
        var best = Float.MAX_VALUE
        val last = if (isPolygon) n else n - 1
        for (i in 0 until last) {
            val j = (i + 1) % n
            val d = segDist2(x, y, pts[i * 2], pts[i * 2 + 1], pts[j * 2], pts[j * 2 + 1])
            if (d < best) best = d
        }
        return sqrt(best)
    }

    /** Signed distance to the edge of the shape: negative inside, positive outside. */
    fun dist(x: Float, y: Float): Float {
        if (!isPolygon) return lineDist(x, y) - radius
        val d = lineDist(x, y)
        return if (insidePolygon(x, y)) -d else d
    }

    fun contains(x: Float, y: Float): Boolean {
        if (x < minX || x > maxX || y < minY || y > maxY) return false
        return dist(x, y) <= 0f
    }

    /** 0 outside .. 1 well inside, rising smoothly over [feather] metres from the edge. */
    fun mask(x: Float, y: Float, feather: Float): Float {
        if (x < minX || x > maxX || y < minY || y > maxY) return 0f
        val d = -dist(x, y)
        if (d <= 0f) return 0f
        if (d >= feather) return 1f
        val t = d / feather
        return t * t * (3f - 2f * t)
    }

    private fun insidePolygon(x: Float, y: Float): Boolean {
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = pts[i * 2]; val yi = pts[i * 2 + 1]
            val xj = pts[j * 2]; val yj = pts[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Middle of the bounding box of the points. */
    fun centreX(): Float = (minX + maxX) / 2f

    fun centreY(): Float = (minY + maxY) / 2f

    /** A soft-edge width that suits the size of the shape. */
    fun feather(): Float =
        if (isPolygon) (min(maxX - minX, maxY - minY) * 0.18f).coerceIn(3f, 14f) else (radius * 0.45f).coerceIn(1.5f, 12f)

    companion object {
        fun segDist2(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 1e-9f) (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
            val ex = ax + dx * t - x
            val ey = ay + dy * t - y
            return ex * ex + ey * ey
        }

        /** Distance from (x, y) to an open polyline of [n] points. */
        fun polylineDist(pts: FloatArray, n: Int, x: Float, y: Float): Float {
            if (n == 0) return Float.MAX_VALUE
            if (n == 1) return sqrt((x - pts[0]) * (x - pts[0]) + (y - pts[1]) * (y - pts[1]))
            var best = Float.MAX_VALUE
            for (i in 0 until n - 1) {
                val d = segDist2(x, y, pts[i * 2], pts[i * 2 + 1], pts[i * 2 + 2], pts[i * 2 + 3])
                if (d < best) best = d
            }
            return sqrt(best)
        }

        /** Douglas-Peucker: drops points closer than [tol] metres to the simplified line. */
        fun simplify(pts: FloatArray, n: Int, tol: Float): FloatArray {
            if (n <= 2) return pts.copyOf(n * 2)
            val keep = BooleanArray(n)
            keep[0] = true
            keep[n - 1] = true
            val stack = IntArray(2 * n + 2)
            var sp = 0
            stack[sp++] = 0
            stack[sp++] = n - 1
            while (sp > 0) {
                val hi = stack[--sp]
                val lo = stack[--sp]
                if (hi - lo < 2) continue
                var worst = -1f
                var at = -1
                for (i in lo + 1 until hi) {
                    val d = segDist2(pts[i * 2], pts[i * 2 + 1], pts[lo * 2], pts[lo * 2 + 1], pts[hi * 2], pts[hi * 2 + 1])
                    if (d > worst) {
                        worst = d
                        at = i
                    }
                }
                if (at >= 0 && worst > tol * tol) {
                    keep[at] = true
                    stack[sp++] = lo; stack[sp++] = at
                    stack[sp++] = at; stack[sp++] = hi
                }
            }
            var m = 0
            for (k in keep) if (k) m++
            val out = FloatArray(m * 2)
            var j = 0
            for (i in 0 until n) {
                if (!keep[i]) continue
                out[j++] = pts[i * 2]
                out[j++] = pts[i * 2 + 1]
            }
            return out
        }
    }
}

// ---------------------------------------------------------------------------------------------- merged model

/** Agreement of the other users with one suggestion. */
internal class Tally(val up: Int, val down: Int, /** this device's own vote: +1, -1 or 0 */ val mine: Int) {
    /** The author is one voice for. More voices against than for = rejected (a tie keeps it). */
    val rejected: Boolean get() = down > 1 + up

    /** Weight of the suggestion among other authors' suggestions for the same thing: at least 1. */
    val score: Int get() = max(1, 1 + up - down)
}

/** One object on the map after merging everybody's suggestions for it. */
internal class MPoint(
    val kind: String,
    val sub: String,
    val x: Float,
    val y: Float,
    val name: String,
    /** Total weight of the authors behind it (1 = a single, unconfirmed suggestion). */
    val support: Int,
    /** Distinct authors. */
    val authors: Int,
    /** The records merged into it. */
    val ids: List<String>,
    /** A building: the JSON of its [BuildingSpec] (of the suggestion with the most voices, the newest on a tie). */
    val spec: String = "",
    /** A tree / a rock: its size in metres as its author set it (0 = the usual size). */
    val sizeM: Float = 0f,
)

/** Something that changes the height of the ground: a round bump or an area with a depth. */
internal class HeightSource(
    val id: String,
    val author: Int,
    val weight: Float,
    val h: Float,
    val x: Float,
    val y: Float,
    val r: Float,
    /** Null = round bump at (x, y) with radius r. */
    val shape: Shape?,
) {
    /** 0..1: how strongly this source covers (px, py). */
    fun cover(px: Float, py: Float): Float {
        val s = shape
        if (s != null) {
            if (s.isPolygon) return s.mask(px, py, slopeWidth)
            // a brush stroke: full depth on its centreline, sloping out to its (effective) edge
            if (px < s.minX - grow || px > s.maxX + grow || py < s.minY - grow || py > s.maxY + grow) return 0f
            val t = 1f - s.lineDist(px, py) / slopeWidth
            if (t <= 0f) return 0f
            return t * t * (3f - 2f * t)
        }
        val dx = px - x
        val dy = py - y
        val u2 = (dx * dx + dy * dy) / (r * r)
        if (u2 > REACH2) return 0f
        return exp(-2.5f * u2)
    }

    /**
     * How far from the edge of an area the full depth is reached: a gentle flank, never a step the 10 m
     * mesh could not show. A polygon reaches its depth well before its middle; a brush stroke slopes
     * all the way to its centreline and is never narrower than [MIN_STROKE_HALF_M] to each side (the
     * mesh could not show a narrower trench at all).
     */
    private val slopeWidth: Float =
        if (shape == null) 0f
        else if (shape.isPolygon) {
            val small = kotlin.math.min(shape.maxX - shape.minX, shape.maxY - shape.minY)
            kotlin.math.min((small * 0.35f).coerceIn(15f, 60f), max(4f, small * 0.42f))
        } else max(MIN_STROKE_HALF_M, shape.radius)

    /** How far the effect of a stroke reaches beyond the box of the shape as drawn. */
    private val grow: Float = if (shape != null && !shape.isPolygon) max(0f, slopeWidth - shape.radius) else 0f

    /**
     * A trench narrower than about three mesh cells loses depth when the surface is smoothed: it is
     * cut that much deeper, so that what is drawn has (about) the depth the author asked for.
     */
    val gain: Float =
        if (shape != null && !shape.isPolygon && slopeWidth < 60f) 1f + Math.pow((15f / slopeWidth).toDouble(), 1.6).toFloat() else 1f

    /** The box (x0, x1, y0, y1) outside of which this source changes nothing. */
    fun bounds(out: FloatArray) {
        val s = shape
        if (s != null) {
            out[0] = s.minX - grow; out[1] = s.maxX + grow; out[2] = s.minY - grow; out[3] = s.maxY + grow
        } else {
            out[0] = x - reach; out[1] = x + reach; out[2] = y - reach; out[3] = y + reach
        }
    }

    /** Beyond this many radii a bump has no effect. */
    val reach: Float get() = if (shape != null) 0f else r * REACH

    companion object {
        const val REACH2 = 1.7f
        val REACH = sqrt(REACH2)
        const val MIN_STROKE_HALF_M = 15f
    }
}

internal class MArea(
    val id: String,
    val sub: String,
    val shape: Shape,
    val author: Int,
    val weight: Int,
    val timeMs: Long,
    val name: String,
)

internal class MLine(
    val kind: String,
    val sub: String,
    val name: String,
    /** x, y pairs: lift base .. top, or the centreline of a piste. */
    val pts: FloatArray,
    val halfWidth: Float,
    val support: Int,
    val ids: List<String>,
)

/**
 * The combined change of the ground height of all authors. At any spot each author's own sources
 * are summed, then the AUTHORS are averaged, weighted by how strongly each of them covers that spot
 * (and by the votes their suggestion got). One author = exactly as drawn; several on the same spot =
 * their mean; an author who said nothing about a spot does not dilute it.
 */
internal class HeightOverlay(val sources: List<HeightSource>, val authorCount: Int, val seeds: FloatArray, val signature: Long) {

    val isEmpty: Boolean get() = sources.isEmpty() && seeds.isEmpty()

    /** [sum] and [wt] are scratch arrays of at least [authorCount] floats. */
    fun delta(x: Float, y: Float, sum: FloatArray, wt: FloatArray): Float {
        if (sources.isEmpty()) return 0f
        for (a in 0 until authorCount) {
            sum[a] = 0f
            wt[a] = 0f
        }
        for (s in sources) {
            val g = s.cover(x, y)
            if (g <= 0f) continue
            sum[s.author] += s.h * s.gain * g
            val w = g * s.weight
            if (w > wt[s.author]) wt[s.author] = w
        }
        var acc = 0f
        var ws = 0f
        for (a in 0 until authorCount) {
            if (wt[a] > 0f) {
                acc += wt[a] * sum[a]
                ws += wt[a]
            }
        }
        return if (ws > 0f) acc / ws else 0f
    }

    fun delta(x: Float, y: Float): Float = delta(x, y, FloatArray(max(1, authorCount)), FloatArray(max(1, authorCount)))

    fun source(id: String?): HeightSource? = if (id == null) null else sources.firstOrNull { it.id == id }

    companion object {
        val EMPTY = HeightOverlay(emptyList(), 0, FloatArray(0), 0L)
    }
}

/** Decides, where areas of one group overlap, whose description of the spot holds (the majority). */
internal class AreaField(val areas: List<MArea>) {
    private val contested = BooleanArray(areas.size)

    /**
     * For every contested area: the other areas of its group whose bounding box meets its own (rivals
     * and allies alike). Only those can have a say about a point inside it, so [wins] never looks at
     * the whole list - with thousands of areas that is the difference between milliseconds and seconds.
     */
    private val near = arrayOfNulls<IntArray>(areas.size)

    init {
        val tmp = IntArray(areas.size)
        for (i in areas.indices) {
            val a = areas[i]
            val g = AreaSub.group(a.sub)
            if (g == 3) continue
            var n = 0
            var rival = false
            for (j in areas.indices) {
                val b = areas[j]
                if (j == i || AreaSub.group(b.sub) != g) continue
                if (b.shape.maxX < a.shape.minX || b.shape.minX > a.shape.maxX) continue
                if (b.shape.maxY < a.shape.minY || b.shape.minY > a.shape.maxY) continue
                tmp[n++] = j
                if (b.sub != a.sub) rival = true
            }
            if (rival) {
                contested[i] = true
                near[i] = tmp.copyOf(n)
            }
        }
    }

    /** True when at (x, y) the description of area [index] has at least as much weight as any rival one. */
    fun wins(index: Int, x: Float, y: Float): Boolean {
        if (!contested[index]) return true
        val a = areas[index]
        val g = AreaSub.group(a.sub)
        // weight per sub: every author counts once per sub (with the best weight of his areas there)
        val subs = ArrayList<String>(4)
        val totals = ArrayList<FloatArray>(4) // [weight, newest time as float]
        val seen = ArrayList<Long>(8) // (sub index, author) -> weight
        val seenW = ArrayList<Float>(8)
        val newest = ArrayList<Long>(4)
        val others = near[index] ?: return true
        for (k in -1 until others.size) {
            val b = if (k < 0) a else areas[others[k]]
            if (b !== a) {
                val s = b.shape
                if (x < s.minX - s.radius || x > s.maxX + s.radius || y < s.minY - s.radius || y > s.maxY + s.radius) continue
                if (!s.contains(x, y)) continue
            }
            var si = subs.indexOf(b.sub)
            if (si < 0) {
                si = subs.size
                subs.add(b.sub)
                totals.add(FloatArray(1))
                newest.add(0L)
            }
            if (b.timeMs > newest[si]) newest[si] = b.timeMs
            val key = si.toLong() * 100_000L + b.author
            val k = seen.indexOf(key)
            if (k < 0) {
                seen.add(key)
                seenW.add(b.weight.toFloat())
                totals[si][0] += b.weight.toFloat()
            } else if (b.weight > seenW[k]) {
                totals[si][0] += b.weight - seenW[k]
                seenW[k] = b.weight.toFloat()
            }
        }
        val mine = subs.indexOf(a.sub)
        val w = totals[mine][0]
        for (i in subs.indices) {
            if (i == mine) continue
            val o = totals[i][0]
            if (o > w) return false
            if (o == w && newest[i] > newest[mine]) return false
        }
        return true
    }

    /** The winning sub of [group] at (x, y), or null when no area of that group covers the spot. */
    fun subAt(group: Int, x: Float, y: Float): String? {
        for (i in areas.indices) {
            val a = areas[i]
            if (AreaSub.group(a.sub) != group || !a.shape.contains(x, y)) continue
            if (wins(i, x, y)) return a.sub
        }
        return null
    }
}

/** Everything that is drawn, after the merge. */
internal class Merged(
    val points: List<MPoint>,
    val areas: List<MArea>,
    val lifts: List<MLine>,
    val pistes: List<MLine>,
    val heights: HeightOverlay,
    val tally: Map<String, Tally>,
    /** Suggestions that more users disputed than supported: kept in the list, not drawn. */
    val rejected: Set<String>,
) {
    val areaField = AreaField(areas)

    fun tallyOf(editId: String): Tally = tally[editId] ?: NO_VOTES

    companion object {
        val NO_VOTES = Tally(0, 0, 0)
        val EMPTY = Merged(emptyList(), emptyList(), emptyList(), emptyList(), HeightOverlay.EMPTY, emptyMap(), emptySet())
    }
}

/**
 * The consensus of all authors: a pure function from the active records to what the map shows.
 *
 *  - A VOTE record adds (+1) or removes (-1) one voice for the suggestion it names; the author is
 *    one voice for. A suggestion with more voices against than for is rejected (not drawn).
 *  - Objects of the same kind close to each other are ONE object: its position is the average of the
 *    authors (each author once, weighted by his voices), its type (station role, name) the majority,
 *    the newest suggestion breaking a tie.
 *  - Buildings of different authors that stand within [CLUSTER_BUILDING_M] of each other are ONE
 *    building at the average position; its shape (size, floors, roof, colours, rotation) is taken whole
 *    from the suggestion with the most voices (the newest on a tie) - averaging two different houses
 *    would give a house nobody drew. Its name is the majority name.
 *  - Lifts whose two ends agree are one lift: averaged ends, majority type and name.
 *  - Pistes with the same name share the majority difficulty.
 *  - Heights are averaged per spot ([HeightOverlay]); overlapping areas that contradict each other are
 *    settled per spot by the majority ([AreaField]).
 */
internal object EditConsensus {

    const val CLUSTER_OBJECT_M = 12f
    const val CLUSTER_PLACE_M = 30f
    const val CLUSTER_STATION_M = 40f
    const val CLUSTER_BUILDING_M = 25f
    const val CLUSTER_LIFT_M = 60f

    /**
     * Two records of the SAME author only count as one object when they are this close (an accidental
     * double tap). Further apart he meant two things: four trees in a row stay four trees.
     */
    const val SAME_AUTHOR_M = 3f
    const val DEFAULT_RADIUS_M = 60f
    const val DEFAULT_HEIGHT_M = 20f
    const val DEFAULT_PISTE_HALF_M = 12f
    private const val MAX_RANGE_M = 150_000f
    private const val MAX_SOURCES = 600
    private const val MAX_SEEDS = 6000
    const val SEED_CELL_M = 40f

    fun voteId(deviceId: String, targetId: String): String = "v:" + deviceId.take(12) + ":" + targetId

    /** The size (metres) the author gave a single tree or rock; 0 = he left it at the usual size. */
    fun propSizeOf(e: MapEditEntity): Float {
        val r = e.radiusM
        return if (r != null && r >= 0.5 && r <= 80.0) r.toFloat() else 0f
    }

    /** How far from its reference point the body of a single object reaches on the ground, metres (0 = a marker). */
    fun bodyRadius(e: MapEditEntity): Float = when (e.kind) {
        EditKind.TREE -> propSizeOf(e).let { if (it > 0f) it else 12f } * 0.3f
        EditKind.ROCK -> propSizeOf(e).let { if (it > 0f) it else 3.5f } * 0.7f
        EditKind.PYLON -> 1.5f
        EditKind.STATION -> 6f
        else -> 0f
    }

    fun radiusOf(e: MapEditEntity): Float {
        val r = e.radiusM
        return if (r != null && r > 1.0 && r < 20_000.0) r.toFloat() else DEFAULT_RADIUS_M
    }

    /** Signed height change in metres: + up, - down. 0 = none. */
    fun signedHeightOf(e: MapEditEntity): Float {
        val raw = e.heightDeltaM
        val h = if (raw != null && !raw.isNaN() && abs(raw) < 5000.0) raw.toFloat() else Float.NaN
        return when (e.kind) {
            EditKind.HILL -> if (h.isNaN()) DEFAULT_HEIGHT_M else abs(h)
            EditKind.VALLEY -> if (h.isNaN()) -DEFAULT_HEIGHT_M else -abs(h)
            else -> if (h.isNaN()) 0f else h
        }
    }

    /** The shape of an AREA / PISTE / LIFT record in the frame [enu], or null when it has none. */
    fun shapeOf(e: MapEditEntity, enu: Enu): Shape? {
        var pts = GeoCodec.toLocal(enu, e.geometry)
        if (pts.isEmpty()) pts = floatArrayOf(enu.east(e.lon).toFloat(), enu.north(e.lat).toFloat())
        val r = e.radiusM
        return when (e.kind) {
            EditKind.AREA -> {
                val radius = if (r != null && r > 0.0 && r < 5000.0) r.toFloat() else 0f
                val s = if (radius <= 0f && pts.size < 6) Shape(pts, 15f) else Shape(pts, radius)
                if (s.valid) s else null
            }
            EditKind.PISTE -> Shape(pts, if (r != null && r > 0.5 && r < 500.0) r.toFloat() else DEFAULT_PISTE_HALF_M)
            EditKind.LIFT -> Shape(pts, 6f)
            else -> null
        }
    }

    fun merge(rows: List<MapEditEntity>, enu: Enu, ownId: String): Merged {
        if (rows.isEmpty()) return Merged.EMPTY
        // ---- votes: one per (voter, target), the newest; an author cannot vote on his own suggestion
        val authorOf = HashMap<String, String>(rows.size * 2)
        for (e in rows) if (!e.deleted && e.kind != EditKind.VOTE) authorOf[e.editId] = e.deviceId
        val votes = HashMap<String, MapEditEntity>()
        for (e in rows) {
            if (e.deleted || e.kind != EditKind.VOTE) continue
            val target = EditMeta.parse(e.note).target
            val author = authorOf[target] ?: continue
            if (author == e.deviceId) continue
            val key = e.deviceId + "\u0000" + target
            val old = votes[key]
            if (old == null || e.timeMs > old.timeMs) votes[key] = e
        }
        val up = HashMap<String, Int>()
        val down = HashMap<String, Int>()
        val mine = HashMap<String, Int>()
        for (v in votes.values) {
            val target = EditMeta.parse(v.note).target
            val sign = if ((v.heightDeltaM ?: 1.0) < 0.0) -1 else 1
            if (sign > 0) up[target] = (up[target] ?: 0) + 1 else down[target] = (down[target] ?: 0) + 1
            if (v.deviceId == ownId) mine[target] = sign
        }
        val tally = HashMap<String, Tally>()
        val rejected = HashSet<String>()
        for (id in authorOf.keys) {
            val u = up[id] ?: 0
            val d = down[id] ?: 0
            val m = mine[id] ?: 0
            if (u == 0 && d == 0 && m == 0) continue
            val t = Tally(u, d, m)
            tally[id] = t
            if (t.rejected) rejected.add(id)
        }

        val authors = HashMap<String, Int>()
        fun authorIndex(deviceId: String): Int = authors.getOrPut(deviceId) { authors.size }
        fun weightOf(id: String): Int = tally[id]?.score ?: 1

        val pointAccs = ArrayList<PointAcc>()
        val pointGrid = PointGrid()
        val sources = ArrayList<HeightSource>()
        val areas = ArrayList<MArea>()
        val liftAccs = ArrayList<LiftAcc>()
        val pisteRows = ArrayList<PisteRow>()
        val seeds = SeedSet()

        val sorted = rows.sortedBy { it.timeMs }
        for (e in sorted) try {
            if (e.deleted || e.kind == EditKind.VOTE || e.editId in rejected) continue
            val x = enu.east(e.lon).toFloat()
            val y = enu.north(e.lat).toFloat()
            if (x.isNaN() || y.isNaN() || abs(x) > MAX_RANGE_M || abs(y) > MAX_RANGE_M) continue
            val w = weightOf(e.editId)
            val a = authorIndex(e.deviceId)
            val kind = e.kind
            if (EditKind.isBump(kind)) {
                val h = signedHeightOf(e)
                val r = radiusOf(e)
                if (h != 0f && sources.size < MAX_SOURCES) sources.add(HeightSource(e.editId, a, w.toFloat(), h, x, y, r, null))
                seeds.add(x, y)
                seeds.ring(x, y, r)
            } else if (EditKind.isPoint(kind)) {
                val meta = EditMeta.parse(e.note)
                // places only merge with the same kind of place; a station merges with any station
                val key = if (kind == EditKind.POI) kind + "/" + meta.sub else kind
                val reach = when (kind) {
                    EditKind.TREE, EditKind.ROCK, EditKind.PYLON -> CLUSTER_OBJECT_M
                    EditKind.STATION -> CLUSTER_STATION_M
                    EditKind.BUILDING -> CLUSTER_BUILDING_M
                    else -> CLUSTER_PLACE_M
                }
                // a note is free text: two notes are never "the same note"
                var acc: PointAcc? = if (kind == EditKind.NOTE) null else pointGrid.find(key, reach, a, x, y)
                if (acc == null) {
                    acc = PointAcc(key, kind, reach)
                    pointAccs.add(acc)
                } else {
                    pointGrid.remove(acc)
                }
                acc.add(e, meta, a, w, x, y)
                if (kind != EditKind.NOTE) pointGrid.put(acc)
                seeds.add(x, y)
                // (the snow must exist under the whole footprint, also where nobody skied)
                if (kind == EditKind.BUILDING) seeds.ring(x, y, BuildingSpec.of(e.geometry, meta).reachM)
            } else if (kind == EditKind.AREA) {
                val shape = shapeOf(e, enu) ?: continue
                val meta = EditMeta.parse(e.note)
                val sub = meta.sub.ifEmpty { AreaSub.FOREST }
                areas.add(MArea(e.editId, sub, shape, a, w, e.timeMs, meta.name))
                val h = e.heightDeltaM
                if (h != null && !h.isNaN() && h != 0.0 && abs(h) < 5000.0 && sources.size < MAX_SOURCES) {
                    sources.add(HeightSource(e.editId, a, w.toFloat(), h.toFloat(), shape.centreX(), shape.centreY(), 0f, shape))
                }
                seeds.shape(shape)
            } else if (kind == EditKind.LIFT) {
                val pts = GeoCodec.toLocal(enu, e.geometry)
                if (pts.size < 4) continue
                val meta = EditMeta.parse(e.note)
                val n = pts.size / 2
                var acc: LiftAcc? = null
                for (c in liftAccs) {
                    if (c.near(pts[0], pts[1], pts[n * 2 - 2], pts[n * 2 - 1])) {
                        acc = c
                        break
                    }
                }
                if (acc == null) {
                    acc = LiftAcc()
                    liftAccs.add(acc)
                }
                acc.add(e, meta, a, w, pts)
                seeds.line(pts, n)
            } else if (kind == EditKind.PISTE) {
                val pts = GeoCodec.toLocal(enu, e.geometry)
                if (pts.size < 4) continue
                val meta = EditMeta.parse(e.note)
                val r = e.radiusM
                val half = if (r != null && r > 0.5 && r < 500.0) r.toFloat() else DEFAULT_PISTE_HALF_M
                pisteRows.add(PisteRow(e, meta, a, w, pts, half))
                seeds.line(pts, pts.size / 2)
            }
        } catch (t: Throwable) {
            // one broken record must never take the rest of the map with it
            badRecord(e.editId, t)
        }

        val points = ArrayList<MPoint>(pointAccs.size)
        for (c in pointAccs) points.add(c.finish())
        val lifts = ArrayList<MLine>(liftAccs.size)
        for (c in liftAccs) lifts.add(c.finish())

        // pistes: the same name = the same piste, so its difficulty is the majority one
        val pistes = ArrayList<MLine>(pisteRows.size)
        val byName = HashMap<String, Vote>()
        for (p in pisteRows) {
            val k = p.meta.name.trim().lowercase(Locale.ROOT)
            if (k.isEmpty()) continue
            byName.getOrPut(k) { Vote() }.add(p.meta.sub.ifEmpty { "blue" }, p.author, p.weight, p.row.timeMs)
        }
        for (p in pisteRows) {
            val k = p.meta.name.trim().lowercase(Locale.ROOT)
            val sub = if (k.isEmpty()) p.meta.sub.ifEmpty { "blue" } else byName[k]!!.winner()
            pistes.add(MLine(EditKind.PISTE, sub, p.meta.name, p.pts, p.half, p.weight, listOf(p.row.editId)))
        }

        var sig = seeds.signature()
        for (s in sources) {
            var h = s.id.hashCode().toLong()
            h = h * 31 + (s.x * 4f).toInt()
            h = h * 31 + (s.y * 4f).toInt()
            h = h * 31 + (s.r * 4f).toInt()
            h = h * 31 + (s.h * 8f).toInt()
            h = h * 31 + (s.weight * 2f).toInt()
            h = h * 31 + s.author
            val sh = s.shape
            if (sh != null) h = h * 31 + sh.pts.contentHashCode() + (sh.radius * 4f).toInt()
            sig += h * -0x61c8864680b583ebL
        }
        val overlay = HeightOverlay(sources, authors.size, seeds.toArray(), sig)
        return Merged(points, areas, lifts, pistes, overlay, tally, rejected)
    }

    /** Called for a record that could not be merged or drawn (set by the app to log it; tests leave it). */
    @Volatile
    var onBadRecord: ((String, Throwable) -> Unit)? = null

    fun badRecord(id: String, t: Throwable) {
        try {
            onBadRecord?.invoke(id, t)
        } catch (_: Throwable) {
        }
    }

    /**
     * The record closest to (x, y) for selecting it: objects and lines within [tol] metres, areas and
     * bumps when the point is inside them. Null when nothing is near. Votes are never returned.
     * [shapes] (optional) supplies the decoded shape of a record, so a caller can cache them instead of
     * having every geometry string parsed on every tap.
     */
    fun findNear(
        rows: List<MapEditEntity>, enu: Enu, x: Float, y: Float, tol: Float,
        shapes: ((MapEditEntity) -> Shape?)? = null, filter: ((MapEditEntity) -> Boolean)? = null,
    ): MapEditEntity? {
        var best: MapEditEntity? = null
        var bestScore = Float.MAX_VALUE
        for (e in rows) try {
            if (e.deleted || e.kind == EditKind.VOTE) continue
            if (filter != null && !filter(e)) continue
            val score: Float
            if (EditKind.isBump(e.kind)) {
                val dx = enu.east(e.lon).toFloat() - x
                val dy = enu.north(e.lat).toFloat() - y
                val reach = max(tol, radiusOf(e) * 0.45f)
                val d = sqrt(dx * dx + dy * dy)
                if (d > reach) continue
                score = 1.5f + d / reach
            } else if (e.kind == EditKind.AREA) {
                val s = (if (shapes != null) shapes(e) else shapeOf(e, enu)) ?: continue
                if (x < s.minX - tol || x > s.maxX + tol || y < s.minY - tol || y > s.maxY + tol) continue
                val d = s.dist(x, y)
                if (d > tol * 0.5f) continue
                score = 1.2f + (if (d > 0f) 0.2f else 0f)
            } else if (EditKind.isLine(e.kind)) {
                val s = (if (shapes != null) shapes(e) else shapeOf(e, enu)) ?: continue
                if (x < s.minX - tol || x > s.maxX + tol || y < s.minY - tol || y > s.maxY + tol) continue
                val d = s.lineDist(x, y)
                val reach = tol + (if (e.kind == EditKind.PISTE) s.radius else 0f)
                if (d > reach) continue
                score = 1f + d / reach * 0.1f
            } else if (e.kind == EditKind.BUILDING) {
                // anywhere on the footprint (a fingertip around it counts too)
                val bx = enu.east(e.lon).toFloat()
                val by = enu.north(e.lat).toFloat()
                val dx = bx - x
                val dy = by - y
                val d = sqrt(dx * dx + dy * dy)
                if (d > tol + 60f) continue
                val spec = BuildingSpec.fromRow(e)
                if (d > tol && !spec.covers(bx, by, x, y, tol * 0.5f)) continue
                score = 0.5f * d / (tol + spec.reachM)
            } else if (EditKind.isPoint(e.kind)) {
                val dx = enu.east(e.lon).toFloat() - x
                val dy = enu.north(e.lat).toFloat() - y
                val d = sqrt(dx * dx + dy * dy)
                // (up close a fingertip is smaller than the thing itself: a touch anywhere on its body counts)
                val reach = max(tol, bodyRadius(e))
                if (d > reach) continue
                score = d / reach
            } else {
                continue
            }
            if (score < bestScore) {
                bestScore = score
                best = e
            }
        } catch (t: Throwable) {
            badRecord(e.editId, t)
        }
        return best
    }

    // ------------------------------------------------------------------ helpers

    /** Weighted majority of a categorical value; every author counts once per value; newest wins a tie. */
    internal class Vote {
        private val values = ArrayList<String>(3)
        private val weight = ArrayList<Int>(3)
        private val newest = ArrayList<Long>(3)
        private val seen = HashMap<String, Int>()

        fun add(value: String, author: Int, w: Int, timeMs: Long) {
            var i = values.indexOf(value)
            if (i < 0) {
                i = values.size
                values.add(value); weight.add(0); newest.add(0L)
            }
            if (timeMs > newest[i]) newest[i] = timeMs
            val key = "$i/$author"
            val old = seen[key]
            if (old == null) {
                seen[key] = w
                weight[i] += w
            } else if (w > old) {
                seen[key] = w
                weight[i] += w - old
            }
        }

        fun winner(): String {
            var best = -1
            for (i in values.indices) {
                if (best < 0 || weight[i] > weight[best] || (weight[i] == weight[best] && newest[i] > newest[best])) best = i
            }
            return if (best < 0) "" else values[best]
        }
    }

    /** Positions of one author inside a cluster (he counts once, at the mean of what he placed). */
    private class AuthorPos {
        var sx = 0f
        var sy = 0f
        var n = 0
        var w = 1
    }

    /**
     * One object in the making. Every author in it counts once, at the mean of his own (double-tapped)
     * records; the weighted sums are kept up to date, so the position costs nothing to read.
     */
    private class PointAcc(val key: String, val kind: String, val reach: Float) {
        private var authors = IntArray(2)
        private var ax = DoubleArray(2)
        private var ay = DoubleArray(2)
        private var an = IntArray(2)
        private var aw = IntArray(2)
        var authorCount = 0
            private set
        private var totX = 0.0
        private var totY = 0.0
        private var totW = 0.0
        var cellKey = 0L
        val sub = Vote()
        val name = Vote()
        val ids = ArrayList<String>(2)
        var hasName = false
        private var spec = ""
        private var specW = -1
        private var specTime = Long.MIN_VALUE
        private var sizeM = 0f

        fun x(): Float = (totX / totW).toFloat()

        fun y(): Float = (totY / totW).toFloat()

        private fun indexOf(author: Int): Int {
            for (i in 0 until authorCount) if (authors[i] == author) return i
            return -1
        }

        /** Squared distance from (x, y) to where [author] himself put this object; -1 when he did not. */
        fun ownDist2(author: Int, x: Float, y: Float): Float {
            val i = indexOf(author)
            if (i < 0) return -1f
            val dx = (ax[i] / an[i]).toFloat() - x
            val dy = (ay[i] / an[i]).toFloat() - y
            return dx * dx + dy * dy
        }

        fun add(e: MapEditEntity, meta: EditMeta, author: Int, w: Int, x: Float, y: Float) {
            var i = indexOf(author)
            if (i < 0) {
                if (authorCount == authors.size) {
                    val n = authorCount * 2
                    authors = authors.copyOf(n); ax = ax.copyOf(n); ay = ay.copyOf(n); an = an.copyOf(n); aw = aw.copyOf(n)
                }
                i = authorCount++
                authors[i] = author
                ax[i] = 0.0; ay[i] = 0.0; an[i] = 0; aw[i] = w
            } else {
                totX -= aw[i] * ax[i] / an[i]
                totY -= aw[i] * ay[i] / an[i]
                totW -= aw[i]
                if (w > aw[i]) aw[i] = w
            }
            ax[i] += x; ay[i] += y; an[i]++
            totX += aw[i] * ax[i] / an[i]
            totY += aw[i] * ay[i] / an[i]
            totW += aw[i]
            sub.add(meta.sub, author, w, e.timeMs)
            if (meta.name.isNotBlank()) {
                name.add(meta.name.trim(), author, w, e.timeMs)
                hasName = true
            }
            ids.add(e.editId)
            if (kind == EditKind.BUILDING && (w > specW || (w == specW && e.timeMs >= specTime))) {
                spec = e.geometry
                specW = w
                specTime = e.timeMs
            }
            // (the size of a tree / rock: of the suggestion with the most voices, the newest on a tie)
            if ((kind == EditKind.TREE || kind == EditKind.ROCK) && (w > specW || (w == specW && e.timeMs >= specTime))) {
                sizeM = propSizeOf(e)
                specW = w
                specTime = e.timeMs
            }
        }

        fun finish(): MPoint {
            var support = 0
            for (i in 0 until authorCount) support += aw[i]
            return MPoint(kind, sub.winner(), x(), y(), if (hasName) name.winner() else "", support, authorCount, ids, spec, sizeM)
        }
    }

    /**
     * Spatial hash of the objects in the making: finding the cluster a new record belongs to looks at
     * the nine cells around it instead of at every object on the map (thousands of records stay cheap).
     */
    private class PointGrid {
        private val cells = HashMap<Long, ArrayList<PointAcc>>()
        private val keyIds = HashMap<String, Int>()

        private fun cell(key: String, reach: Float, x: Float, y: Float, dx: Int, dy: Int): Long {
            val id = keyIds.getOrPut(key) { keyIds.size }
            val ix = Math.floor((x / reach).toDouble()).toLong() + dx
            val iy = Math.floor((y / reach).toDouble()).toLong() + dy
            return (id.toLong() shl 48) xor ((ix and 0xFFFFFFL) shl 24) xor (iy and 0xFFFFFFL)
        }

        /**
         * The closest object of this [key] within [reach] of (x, y) that the record may join: one of
         * other authors, or one where [author] himself already tapped within [SAME_AUTHOR_M].
         */
        fun find(key: String, reach: Float, author: Int, x: Float, y: Float): PointAcc? {
            var best: PointAcc? = null
            var bestD = reach * reach
            for (dy in -1..1) {
                for (dx in -1..1) {
                    val list = cells[cell(key, reach, x, y, dx, dy)] ?: continue
                    for (c in list) {
                        if (c.key != key) continue
                        val ex = c.x() - x
                        val ey = c.y() - y
                        val d = ex * ex + ey * ey
                        if (d > bestD) continue
                        val own = c.ownDist2(author, x, y)
                        if (own >= 0f && own > SAME_AUTHOR_M * SAME_AUTHOR_M) continue
                        bestD = d
                        best = c
                    }
                }
            }
            return best
        }

        fun put(c: PointAcc) {
            c.cellKey = cell(c.key, c.reach, c.x(), c.y(), 0, 0)
            cells.getOrPut(c.cellKey) { ArrayList(2) }.add(c)
        }

        fun remove(c: PointAcc) {
            cells[c.cellKey]?.remove(c)
        }
    }

    private class LiftAcc {
        val base = HashMap<Int, AuthorPos>()
        val top = HashMap<Int, AuthorPos>()
        val sub = Vote()
        val name = Vote()
        val ids = ArrayList<String>(2)
        var hasName = false
        var newestMs = Long.MIN_VALUE
        var newestPts = FloatArray(0)

        private fun mean(m: HashMap<Int, AuthorPos>, wantX: Boolean): Float {
            var s = 0f; var ws = 0f
            for (p in m.values) {
                s += p.w * (if (wantX) p.sx else p.sy) / p.n; ws += p.w
            }
            return s / ws
        }

        fun near(bx: Float, by: Float, tx: Float, ty: Float): Boolean {
            val dbx = mean(base, true) - bx; val dby = mean(base, false) - by
            val dtx = mean(top, true) - tx; val dty = mean(top, false) - ty
            val lim = CLUSTER_LIFT_M * CLUSTER_LIFT_M
            return dbx * dbx + dby * dby <= lim && dtx * dtx + dty * dty <= lim
        }

        fun add(e: MapEditEntity, meta: EditMeta, author: Int, w: Int, pts: FloatArray) {
            val n = pts.size / 2
            val b = base.getOrPut(author) { AuthorPos() }
            b.sx += pts[0]; b.sy += pts[1]; b.n++
            if (w > b.w || b.n == 1) b.w = w
            val t = top.getOrPut(author) { AuthorPos() }
            t.sx += pts[n * 2 - 2]; t.sy += pts[n * 2 - 1]; t.n++
            if (w > t.w || t.n == 1) t.w = w
            sub.add(meta.sub.ifEmpty { "chair" }, author, w, e.timeMs)
            if (meta.name.isNotBlank()) {
                name.add(meta.name.trim(), author, w, e.timeMs)
                hasName = true
            }
            ids.add(e.editId)
            if (e.timeMs >= newestMs) {
                newestMs = e.timeMs
                newestPts = pts
            }
        }

        fun finish(): MLine {
            // ends = the average of the authors; the pylons in between come from the newest drawing,
            // moved along with its ends
            val p = newestPts.copyOf()
            val n = p.size / 2
            val bx = mean(base, true); val by = mean(base, false)
            val tx = mean(top, true); val ty = mean(top, false)
            val dbx = bx - p[0]; val dby = by - p[1]
            val dtx = tx - p[n * 2 - 2]; val dty = ty - p[n * 2 - 1]
            for (i in 0 until n) {
                val t = if (n > 1) i.toFloat() / (n - 1) else 0f
                p[i * 2] += dbx + (dtx - dbx) * t
                p[i * 2 + 1] += dby + (dty - dby) * t
            }
            var support = 0
            for (a in base.values) support += a.w
            return MLine(EditKind.LIFT, sub.winner(), if (hasName) name.winner() else "", p, 0f, support, ids)
        }
    }

    private class PisteRow(val row: MapEditEntity, val meta: EditMeta, val author: Int, val weight: Int, val pts: FloatArray, val half: Float)

    /**
     * Where the ground must exist for the suggestions to sit on: the surface is extended to these
     * spots, also where nobody has ever skied. Quantised to [SEED_CELL_M] cells.
     */
    private class SeedSet {
        private val cells = HashSet<Long>()

        fun add(x: Float, y: Float) {
            if (cells.size >= MAX_SEEDS) return
            val ix = Math.floor((x / SEED_CELL_M).toDouble()).toLong()
            val iy = Math.floor((y / SEED_CELL_M).toDouble()).toLong()
            cells.add((ix shl 32) or (iy and 0xFFFFFFFFL))
        }

        fun ring(x: Float, y: Float, r: Float) {
            for (k in 0 until 8) {
                val a = k * Math.PI / 4.0
                add(x + (Math.cos(a) * r).toFloat(), y + (Math.sin(a) * r).toFloat())
            }
        }

        fun line(pts: FloatArray, n: Int) {
            for (i in 0 until n) {
                val x = pts[i * 2]; val y = pts[i * 2 + 1]
                add(x, y)
                if (i + 1 < n) {
                    val dx = pts[i * 2 + 2] - x
                    val dy = pts[i * 2 + 3] - y
                    val steps = min(400, (sqrt(dx * dx + dy * dy) / SEED_CELL_M).toInt())
                    for (s in 1..steps) add(x + dx * s / (steps + 1), y + dy * s / (steps + 1))
                }
            }
        }

        fun shape(s: Shape) {
            line(s.pts, s.n)
            // the inside of the shape
            val step = max(SEED_CELL_M, max(s.maxX - s.minX, s.maxY - s.minY) / 40f)
            var y = s.minY
            while (y <= s.maxY) {
                var x = s.minX
                while (x <= s.maxX) {
                    if (s.contains(x, y)) add(x, y)
                    x += step
                }
                y += step
            }
        }

        fun signature(): Long {
            var h = 0L
            for (c in cells) h += (c * -0x61c8864680b583ebL) xor (c ushr 29)
            return h * 31 + cells.size
        }

        fun toArray(): FloatArray {
            val out = FloatArray(cells.size * 2)
            var i = 0
            for (c in cells) {
                out[i++] = ((c shr 32).toInt() + 0.5f) * SEED_CELL_M
                out[i++] = (c.toInt() + 0.5f) * SEED_CELL_M
            }
            return out
        }
    }
}
