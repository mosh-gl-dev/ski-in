package app.skiin.viewer

import app.skiin.data.MapEditEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What a building is (stored as text; an unknown value reads as a house). */
internal object BuildingType {
    const val HOUSE = "house"
    const val HUT = "hut"
    const val HOTEL = "hotel"
    const val STATION = "station"
    const val SHED = "shed"
    val ALL = listOf(HOUSE, HUT, HOTEL, STATION, SHED)
}

/** Shape of the roof (stored as text; an unknown value reads as the preset of the type). */
internal object RoofType {
    /** Two slopes that meet in a ridge; the end walls run up into the roof. */
    const val GABLE = "gable"
    /** Four slopes. */
    const val HIP = "hip"
    const val FLAT = "flat"
    /** One slope, high at the front. */
    const val SHED = "shed"
    val ALL = listOf(GABLE, HIP, FLAT, SHED)
}

/**
 * EVERYTHING that describes one building on the map: nine plain values, nothing else. The 3D model is
 * a pure function of them ([BuildingMesh]), so whoever can fill this class can put a building on the
 * mountain - the editor does it from taps and handles, and a later feature may do it from a photo of
 * the real building (an AI proposes the values; [fromJson] accepts its answer and [sanitized] makes any
 * answer safe to draw).
 *
 * JSON (one flat object, every key optional, unknown keys ignored):
 *
 *     {"v":1,"type":"house","width":10,"length":8,"floors":2,"roof":"gable",
 *      "wallColor":"#8A5A3C","roofColor":"#4E3B30","rotation":135,"name":"Chalet Anna"}
 *
 *  - type      house | hut | hotel | station | shed          (default house)
 *  - width     metres along the front, [MIN_SIDE_M] .. [MAX_SIDE_M]
 *  - length    metres front to back, same limits
 *  - floors    [MIN_FLOORS] .. [MAX_FLOORS] (a floor is about 3 m; a lift station hall 5.5 m)
 *  - roof      gable | hip | flat | shed
 *  - wallColor "#RRGGBB" of the walls (of the upper floors where the type has a stone ground floor)
 *  - roofColor "#RRGGBB" of the roof where the snow does not cover it
 *  - rotation  compass bearing the FRONT (the door) faces, degrees clockwise from north, 0 .. 360
 *  - name      optional, at most [MAX_NAME] characters
 *
 * Storage in map_edits (no schema change): kind = BUILDING, lat / lon = the middle of the footprint,
 * geometry = this JSON, note = the usual meta text with t = type and n = name (so the list, the name
 * dialog and the majority vote on names work like for every other object). App versions that do not
 * know the kind ignore the record.
 */
internal data class BuildingSpec(
    val type: String = BuildingType.HOUSE,
    val widthM: Float = 10f,
    val lengthM: Float = 8f,
    val floors: Int = 2,
    val roof: String = RoofType.GABLE,
    /** 0xRRGGBB */
    val wallColor: Int = 0x8A5A3C,
    /** 0xRRGGBB */
    val roofColor: Int = 0x4E3B30,
    val rotationDeg: Float = 180f,
    val name: String = "",
) {

    /** The same building with every value forced into its legal range (never throws, never NaN). */
    fun sanitized(): BuildingSpec {
        val t = if (type in BuildingType.ALL) type else BuildingType.HOUSE
        val p = if (t == type) null else preset(t)
        fun side(v: Float, d: Float): Float = if (v.isNaN() || v.isInfinite()) d else v.coerceIn(MIN_SIDE_M, MAX_SIDE_M)
        var rot = if (rotationDeg.isNaN() || rotationDeg.isInfinite()) 0f else rotationDeg % 360f
        if (rot < 0f) rot += 360f
        return BuildingSpec(
            type = t,
            widthM = side(widthM, (p ?: this).widthM.let { if (it.isNaN()) 10f else it }),
            lengthM = side(lengthM, (p ?: this).lengthM.let { if (it.isNaN()) 8f else it }),
            floors = floors.coerceIn(MIN_FLOORS, MAX_FLOORS),
            roof = if (roof in RoofType.ALL) roof else preset(t).roof,
            wallColor = wallColor and 0xFFFFFF,
            roofColor = roofColor and 0xFFFFFF,
            rotationDeg = rot,
            name = name.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_NAME),
        )
    }

    /** Height of one floor, metres. */
    val floorM: Float
        get() = when (type) {
            BuildingType.STATION -> 5.5f
            BuildingType.HUT -> 3.1f
            BuildingType.SHED -> 2.8f
            else -> 2.9f
        }

    /** Height of the walls. */
    val wallM: Float get() = floors * floorM

    /** Roughly the highest point above the floor (for framing the building on screen). */
    val heightM: Float get() = wallM + min(widthM, lengthM) * 0.3f

    /** Half of the diagonal of the footprint. */
    val reachM: Float get() = sqrt(widthM * widthM + lengthM * lengthM) / 2f

    /** Unit vector of the front (x east, y north). */
    fun frontX(): Float = sin(Math.toRadians(rotationDeg.toDouble())).toFloat()

    fun frontY(): Float = cos(Math.toRadians(rotationDeg.toDouble())).toFloat()

    /** Unit vector to the right of somebody who stands inside and looks out of the front door ... seen from above: front turned clockwise. */
    fun rightX(): Float = frontY()

    fun rightY(): Float = -frontX()

    /** The four corners of the footprint around ([x], [y]): x, y pairs, front-right first, going round. */
    fun footprint(x: Float, y: Float, grow: Float = 0f): FloatArray {
        val hw = widthM / 2f + grow
        val hl = lengthM / 2f + grow
        val rx = rightX(); val ry = rightY(); val fx = frontX(); val fy = frontY()
        return floatArrayOf(
            x + rx * hw + fx * hl, y + ry * hw + fy * hl,
            x - rx * hw + fx * hl, y - ry * hw + fy * hl,
            x - rx * hw - fx * hl, y - ry * hw - fy * hl,
            x + rx * hw - fx * hl, y + ry * hw - fy * hl,
        )
    }

    /** True when ([px], [py]) is on the footprint of this building standing at ([x], [y]), with [margin] metres to spare. */
    fun covers(x: Float, y: Float, px: Float, py: Float, margin: Float): Boolean {
        val dx = px - x
        val dy = py - y
        val a = dx * rightX() + dy * rightY()
        val b = dx * frontX() + dy * frontY()
        return abs(a) <= widthM / 2f + margin && abs(b) <= lengthM / 2f + margin
    }

    fun toJson(): String {
        val s = sanitized()
        val sb = StringBuilder(160)
        sb.append("{\"v\":").append(VERSION)
        sb.append(",\"type\":\"").append(s.type).append('"')
        sb.append(",\"width\":").append(num(s.widthM))
        sb.append(",\"length\":").append(num(s.lengthM))
        sb.append(",\"floors\":").append(s.floors)
        sb.append(",\"roof\":\"").append(s.roof).append('"')
        sb.append(",\"wallColor\":\"").append(hex(s.wallColor)).append('"')
        sb.append(",\"roofColor\":\"").append(hex(s.roofColor)).append('"')
        sb.append(",\"rotation\":").append(num(s.rotationDeg))
        if (s.name.isNotEmpty()) {
            sb.append(",\"name\":\"")
            for (c in s.name) {
                when {
                    c == '"' -> sb.append("\\\"")
                    c == '\\' -> sb.append("\\\\")
                    c.code < 0x20 -> sb.append(String.format(Locale.US, "\\u%04x", c.code))
                    else -> sb.append(c)
                }
            }
            sb.append('"')
        }
        sb.append('}')
        return sb.toString()
    }

    /** This building written into a map_edits row (position and everything else of the row stay). */
    fun applyTo(e: MapEditEntity): MapEditEntity {
        val s = sanitized()
        val meta = EditMeta.parse(e.note)
        return e.copy(kind = EditKind.BUILDING, geometry = s.toJson(), note = meta.copy(sub = s.type, name = s.name).encode())
    }

    companion object {
        const val VERSION = 1
        const val MIN_SIDE_M = 3f
        const val MAX_SIDE_M = 80f
        const val MIN_FLOORS = 1
        const val MAX_FLOORS = 8
        const val MAX_NAME = 60

        /** Wall colours offered by the editor (any "#RRGGBB" is accepted in the data). */
        val WALL_COLORS = intArrayOf(0x8A5A3C, 0x5E4030, 0xEFE6D2, 0xF4F4F0, 0x9A958C, 0xD9B45A, 0xA9473B, 0x7E94A8)

        /** Roof colours offered by the editor. */
        val ROOF_COLORS = intArrayOf(0x4E3B30, 0x3A4250, 0x8E3B2E, 0x4F7A66, 0x6C6F75, 0x7A5A40)

        /** A good-looking building of each type, facing south: what a tap with the tool makes. */
        fun preset(type: String): BuildingSpec = when (type) {
            // an alpine chalet: wood over a stone ground floor, the gable to the valley
            BuildingType.HUT -> BuildingSpec(BuildingType.HUT, 14f, 10f, 1, RoofType.GABLE, 0x6F4A32, 0x4E3B30, 180f)
            BuildingType.HOTEL -> BuildingSpec(BuildingType.HOTEL, 34f, 15f, 4, RoofType.HIP, 0xEFE6D2, 0x6A3B2E, 180f)
            BuildingType.STATION -> BuildingSpec(BuildingType.STATION, 14f, 20f, 1, RoofType.SHED, 0xC9CED6, 0x3A4250, 180f)
            BuildingType.SHED -> BuildingSpec(BuildingType.SHED, 7f, 5f, 1, RoofType.SHED, 0x7C6A58, 0x4A4A4E, 180f)
            else -> BuildingSpec(BuildingType.HOUSE, 10f, 9f, 2, RoofType.GABLE, 0x8A5A3C, 0x4E3B30, 180f)
        }

        /** The station building that stands for an old STATION record or the end of a drawn lift. */
        fun liftStation(role: String, rotationDeg: Float): BuildingSpec = BuildingSpec(
            BuildingType.STATION, 9f, 12f, 1, RoofType.SHED, 0xC9CED6,
            when (role) {
                "top" -> 0xB8402E
                "mid" -> 0xD9822B
                else -> 0x2E8F5A
            },
            rotationDeg,
        )

        /** The building of a row: its JSON, with the type and name of the meta text when the JSON has none. Never throws. */
        fun fromRow(e: MapEditEntity): BuildingSpec = of(e.geometry, EditMeta.parse(e.note))

        fun of(json: String?, meta: EditMeta): BuildingSpec {
            val base = fromJson(json) ?: preset(if (meta.sub in BuildingType.ALL) meta.sub else BuildingType.HOUSE)
            return (if (meta.name.isNotBlank()) base.copy(name = meta.name.trim()) else base).sanitized()
        }

        /**
         * Reads the JSON described at the top of this class. Lenient on purpose: missing keys take the
         * preset of the type, numbers may be quoted, colours may lack the '#', nested values are
         * skipped. Null only when the text is not a JSON object at all. The result is [sanitized].
         */
        fun fromJson(json: String?): BuildingSpec? {
            val map = FlatJson.parse(json) ?: return null
            val type = (map["type"] ?: "").lowercase(Locale.ROOT).let { if (it in BuildingType.ALL) it else BuildingType.HOUSE }
            val p = preset(type)
            fun f(key: String, d: Float): Float = map[key]?.trim()?.toFloatOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() } ?: d
            fun colour(key: String, d: Int): Int {
                val s = (map[key] ?: return d).trim().removePrefix("#")
                if (s.length != 6) return d
                return s.toIntOrNull(16) ?: d
            }
            return BuildingSpec(
                type = type,
                widthM = f("width", p.widthM),
                lengthM = f("length", p.lengthM),
                floors = f("floors", p.floors.toFloat()).let { Math.round(it) },
                roof = (map["roof"] ?: p.roof).lowercase(Locale.ROOT),
                wallColor = colour("wallColor", p.wallColor),
                roofColor = colour("roofColor", p.roofColor),
                rotationDeg = f("rotation", p.rotationDeg),
                name = map["name"] ?: "",
            ).sanitized()
        }

        private fun num(v: Float): String {
            val r = Math.round(v * 10f) / 10f
            return if (r == floor(r)) r.toInt().toString() else String.format(Locale.US, "%.1f", r)
        }

        fun hex(c: Int): String = String.format(Locale.US, "#%06X", c and 0xFFFFFF)
    }
}

/** A minimal reader of ONE flat JSON object: keys -> values as text. Nested arrays / objects are skipped. */
internal object FlatJson {

    fun parse(text: String?): Map<String, String>? {
        if (text == null) return null
        val s = text.trim()
        if (s.length < 2 || s[0] != '{') return null
        val out = HashMap<String, String>()
        var i = 1
        try {
            while (i < s.length) {
                i = skipWs(s, i)
                if (i >= s.length) return null
                if (s[i] == '}') return out
                if (s[i] == ',') {
                    i++
                    continue
                }
                if (s[i] != '"') return null
                val key = StringBuilder()
                i = readString(s, i, key)
                i = skipWs(s, i)
                if (i >= s.length || s[i] != ':') return null
                i = skipWs(s, i + 1)
                if (i >= s.length) return null
                val c = s[i]
                if (c == '"') {
                    val v = StringBuilder()
                    i = readString(s, i, v)
                    out[key.toString()] = v.toString()
                } else if (c == '{' || c == '[') {
                    i = skipNested(s, i)
                } else {
                    val from = i
                    while (i < s.length && s[i] != ',' && s[i] != '}') i++
                    val v = s.substring(from, i).trim()
                    if (v != "null") out[key.toString()] = v
                }
            }
        } catch (_: Throwable) {
            return null
        }
        // (no closing brace: a cut-off text is not an object)
        return null
    }

    private fun skipWs(s: String, from: Int): Int {
        var i = from
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    /** [from] is on the opening quote; returns the index after the closing one. */
    private fun readString(s: String, from: Int, out: StringBuilder): Int {
        var i = from + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '"') return i + 1
            if (c == '\\' && i + 1 < s.length) {
                val n = s[i + 1]
                when (n) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'b', 'f' -> out.append(' ')
                    'u' -> {
                        if (i + 5 < s.length) {
                            out.append(s.substring(i + 2, i + 6).toInt(16).toChar())
                            i += 4
                        }
                    }
                    else -> out.append(n)
                }
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        throw IllegalArgumentException("open string")
    }

    private fun skipNested(s: String, from: Int): Int {
        var depth = 0
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (c == '"') {
                i = readString(s, i, StringBuilder())
                continue
            }
            if (c == '{' || c == '[') depth++
            if (c == '}' || c == ']') {
                depth--
                if (depth == 0) return i + 1
            }
            i++
        }
        throw IllegalArgumentException("open nesting")
    }
}

/**
 * The 3D model of a [BuildingSpec] in the low-poly style of the map: walls with windows (some of them
 * lit), a door, the roof of the chosen kind with snow lying on it, and what makes each type itself -
 * a chalet stands on a stone ground floor with a wooden balcony and a chimney, a hut has a terrace, a
 * hotel rows of balconies, a lift station a tall open hall with a coloured band, a shed a big door.
 *
 * Baked into world coordinates (7 floats per vertex: x, y, true z, r, g, b, a), flat-shaded with the
 * sun of the terrain. On a slope the building is dug in like a real one: the floor lies [SEAT] of the
 * way from the lowest corner up to the highest, the snow covers the foot of the uphill wall and a short
 * stone foundation reaches down to the lowest corner. Pure maths: no Android, no GL.
 */
internal object BuildingMesh {

    // the sun of the terrain (see ViewerRenderer.terrainLight)
    private const val LX = -0.551f
    private const val LY = -0.401f
    private const val LZ = 0.732f

    private val SNOW = floatArrayOf(0.97f, 0.98f, 1.00f)
    private val SNOW_EDGE = floatArrayOf(0.84f, 0.89f, 0.97f)
    private val STONE = floatArrayOf(0.62f, 0.60f, 0.57f)
    private val STONE_DARK = floatArrayOf(0.53f, 0.51f, 0.48f)
    private val PLASTER = floatArrayOf(0.93f, 0.90f, 0.83f)

    /** Where the floor lies between the lowest (0) and the highest (1) corner of the footprint. */
    const val SEAT = 0.42f

    /** The floor is never more than this far (metres) under the snow at the highest corner: one floor. */
    const val MAX_DIG_M = 2.9f
    private val DARK_WOOD = floatArrayOf(0.34f, 0.23f, 0.16f)
    private val DECK = floatArrayOf(0.56f, 0.42f, 0.30f)
    private val GLASS = floatArrayOf(0.27f, 0.38f, 0.52f)
    private val LIT = floatArrayOf(1.00f, 0.84f, 0.50f)
    private val HALL = floatArrayOf(0.13f, 0.15f, 0.20f)
    private val BAND = floatArrayOf(1.00f, 0.74f, 0.10f)

    private fun rgb(c: Int): FloatArray = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    private fun hash(i: Int, j: Int, salt: Int): Float {
        var h = i * 374761393 + j * 668265263 + salt * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65536f
    }

    /** Local metres (a = to the right, b = to the front, h = up from the floor) -> baked world vertices. */
    private class Pen(
        val out: MeshBuilder, val cx: Float, val cy: Float,
        val rx: Float, val ry: Float, val fx: Float, val fy: Float,
        val z0: Float, val exag: Float,
    ) {
        /** Roof frame: true = the ridge runs front to back. */
        var swap = false
        // what "outside" is measured from
        var refA = 0f
        var refB = 0f
        var refH = 1f

        fun tri(
            a0: Float, b0: Float, h0: Float, a1: Float, b1: Float, h1: Float, a2: Float, b2: Float, h2: Float,
            c: FloatArray, glow: Boolean = false,
        ) {
            var na = (b1 - b0) * (h2 - h0) - (h1 - h0) * (b2 - b0)
            var nb = (h1 - h0) * (a2 - a0) - (a1 - a0) * (h2 - h0)
            var nh = (a1 - a0) * (b2 - b0) - (b1 - b0) * (a2 - a0)
            val len = sqrt(na * na + nb * nb + nh * nh)
            if (len < 1e-9f) return
            na /= len; nb /= len; nh /= len
            val ma = (a0 + a1 + a2) / 3f - refA
            val mb = (b0 + b1 + b2) / 3f - refB
            val mh = (h0 + h1 + h2) / 3f - refH
            if (na * ma + nb * mb + nh * mh < 0f) {
                na = -na; nb = -nb; nh = -nh
            }
            val nx = na * rx + nb * fx
            val ny = na * ry + nb * fy
            val lit = max(0f, nx * LX + ny * LY + nh * LZ)
            // snow in the shade stays snow: bright and a little blue, never grey
            val snow = c === SNOW || c === SNOW_EDGE
            val s = if (glow) 1f else if (snow) 0.80f + 0.22f * lit else 0.54f + 0.52f * lit
            val r = min(1f, c[0] * s * (if (snow) 0.93f + 0.07f * lit else 1f))
            val g = min(1f, c[1] * s * (if (snow) 0.97f + 0.03f * lit else 1f))
            val bl = min(1f, c[2] * (if (snow) s + 0.05f else s))
            out.v(cx + a0 * rx + b0 * fx, cy + a0 * ry + b0 * fy, z0 + h0 / exag, r, g, bl, 1f)
            out.v(cx + a1 * rx + b1 * fx, cy + a1 * ry + b1 * fy, z0 + h1 / exag, r, g, bl, 1f)
            out.v(cx + a2 * rx + b2 * fx, cy + a2 * ry + b2 * fy, z0 + h2 / exag, r, g, bl, 1f)
        }

        fun quad(
            a0: Float, b0: Float, h0: Float, a1: Float, b1: Float, h1: Float,
            a2: Float, b2: Float, h2: Float, a3: Float, b3: Float, h3: Float, c: FloatArray, glow: Boolean = false,
        ) {
            tri(a0, b0, h0, a1, b1, h1, a2, b2, h2, c, glow)
            tri(a0, b0, h0, a2, b2, h2, a3, b3, h3, c, glow)
        }

        /** The same in the roof frame: x along the ridge, y across it. */
        fun rtri(x0: Float, y0: Float, h0: Float, x1: Float, y1: Float, h1: Float, x2: Float, y2: Float, h2: Float, c: FloatArray) {
            if (swap) tri(y0, x0, h0, y1, x1, h1, y2, x2, h2, c) else tri(x0, y0, h0, x1, y1, h1, x2, y2, h2, c)
        }

        fun rquad(
            x0: Float, y0: Float, h0: Float, x1: Float, y1: Float, h1: Float,
            x2: Float, y2: Float, h2: Float, x3: Float, y3: Float, h3: Float, c: FloatArray,
        ) {
            rtri(x0, y0, h0, x1, y1, h1, x2, y2, h2, c)
            rtri(x0, y0, h0, x2, y2, h2, x3, y3, h3, c)
        }

        /** A box; the reference point is its own middle while it is drawn. */
        fun box(a0: Float, a1: Float, b0: Float, b1: Float, h0: Float, h1: Float, side: FloatArray, top: FloatArray) {
            val sa = refA; val sb = refB; val sh = refH
            refA = (a0 + a1) / 2f; refB = (b0 + b1) / 2f; refH = (h0 + h1) / 2f
            quad(a0, b0, h0, a1, b0, h0, a1, b0, h1, a0, b0, h1, side)
            quad(a0, b1, h0, a1, b1, h0, a1, b1, h1, a0, b1, h1, side)
            quad(a0, b0, h0, a0, b1, h0, a0, b1, h1, a0, b0, h1, side)
            quad(a1, b0, h0, a1, b1, h0, a1, b1, h1, a1, b0, h1, side)
            quad(a0, b0, h1, a1, b0, h1, a1, b1, h1, a0, b1, h1, top)
            refA = sa; refB = sb; refH = sh
        }
    }

    /**
     * @param ground true altitude of the terrain at a frame position (never NaN)
     * @param exag vertical exaggeration of the view: heights are baked so that the building keeps its proportions
     */
    fun bake(out: MeshBuilder, spec: BuildingSpec, x: Float, y: Float, ground: (Float, Float) -> Float, exag: Float) {
        val s = spec.sanitized()
        val w = s.widthM
        val l = s.lengthM
        val hw = w / 2f
        val hl = l / 2f
        val type = s.type
        // the floor lies between the lowest and the highest corner; a foundation reaches down to the lowest
        val corners = s.footprint(x, y, 0.3f)
        var zHi = ground(x, y)
        var zLo = zHi
        for (k in 0 until 4) {
            val g = ground(corners[k * 2], corners[k * 2 + 1])
            if (g > zHi) zHi = g
            if (g < zLo) zLo = g
        }
        val ex = max(1f, exag)
        // (never more than one floor under the snow on the uphill side)
        zHi = max(zLo + (zHi - zLo) * SEAT, zHi - MAX_DIG_M)
        val p = Pen(out, x, y, s.rightX(), s.rightY(), s.frontX(), s.frontY(), zHi + 0.1f, ex)
        val wall = rgb(s.wallColor)
        val roofC = rgb(s.roofColor)
        val fh = s.floorM
        val wallH = s.wallM
        p.refH = wallH / 2f
        // (heights below the floor are true metres of the terrain, not model metres)
        val foot = -(zHi - zLo + 0.6f) * ex

        // ---- foundation and walls
        val stoneBase = type == BuildingType.HOUSE || type == BuildingType.HUT
        // (a chalet of two floors and more: wood over a plastered ground floor)
        val baseC = when {
            type == BuildingType.HOUSE && s.floors >= 2 -> PLASTER
            stoneBase -> STONE
            else -> floatArrayOf(wall[0] * 0.78f, wall[1] * 0.78f, wall[2] * 0.80f)
        }
        val baseH = when {
            type == BuildingType.HOUSE && s.floors >= 2 -> fh
            stoneBase -> 0.9f
            type == BuildingType.HOTEL -> fh
            else -> 0.35f
        }
        // the foundation down to the lowest corner: courses of stone, not a slab of concrete
        val depth = -foot
        val courses = kotlin.math.ceil(depth / ex / 0.7f).toInt().coerceIn(1, 8)
        for (k in 0 until courses) {
            val c = if (!stoneBase) baseC else if (k % 2 == 0) STONE_DARK else STONE
            ring(p, hw, hl, foot + depth * k / courses, foot + depth * (k + 1) / courses, c)
        }
        ring(p, hw, hl, 0f, baseH, baseC)
        ring(p, hw, hl, baseH, wallH, wall)

        // ---- what stands in front: door, hall, terrace, balconies
        val f = hl + 0.08f
        when (type) {
            BuildingType.STATION -> {
                // the open hall the cabins leave through, and the band in the colour of the lift
                val oh = min(wallH - 0.9f, 4.4f)
                p.quad(-hw * 0.72f, f, 0f, hw * 0.72f, f, 0f, hw * 0.72f, f, oh, -hw * 0.72f, f, oh, HALL)
                ring(p, hw + 0.06f, hl + 0.06f, wallH - 0.75f, wallH - 0.2f, BAND)
                // one long window along each side
                for (side in -1..1 step 2) {
                    val a = side * (hw + 0.08f)
                    p.quad(a, -hl * 0.7f, wallH * 0.38f, a, hl * 0.7f, wallH * 0.38f, a, hl * 0.7f, wallH * 0.62f, a, -hl * 0.7f, wallH * 0.62f, GLASS)
                }
            }
            BuildingType.SHED -> {
                val dw = min(hw * 0.7f, 1.3f)
                p.quad(-dw, f, 0f, dw, f, 0f, dw, f, 2.2f, -dw, f, 2.2f, DARK_WOOD)
            }
            else -> {
                val dw = if (type == BuildingType.HOTEL) min(hw * 0.5f, 1.8f) else 0.6f
                val dh = if (type == BuildingType.HOTEL) 2.4f else 2.05f
                p.quad(-dw, f, 0f, dw, f, 0f, dw, f, dh, -dw, f, dh, if (type == BuildingType.HOTEL) GLASS else DARK_WOOD)
                if (type == BuildingType.HOTEL) p.box(-dw - 0.5f, dw + 0.5f, hl, hl + 1.6f, dh + 0.15f, dh + 0.4f, DARK_WOOD, SNOW)
                windows(p, s, hw, hl, baseH)
            }
        }
        if (type == BuildingType.HUT) {
            // the terrace: a wooden deck in front, on a stone wall where the slope falls away
            var dLo = zHi
            for (k in -1..1 step 2) {
                val g = ground(x + p.rx * hw * k + p.fx * (hl + 4f), y + p.ry * hw * k + p.fy * (hl + 4f))
                if (g < dLo) dLo = g
            }
            p.box(-hw, hw, hl, hl + 4f, -(zHi - dLo + 0.5f) * ex, 0.12f, STONE, DECK)
            // a low rail around it
            p.box(-hw, -hw + 0.12f, hl, hl + 4f, 0.12f, 1.0f, DARK_WOOD, DARK_WOOD)
            p.box(hw - 0.12f, hw, hl, hl + 4f, 0.12f, 1.0f, DARK_WOOD, DARK_WOOD)
        }
        if (type == BuildingType.HOTEL || (type == BuildingType.HOUSE && s.floors >= 2)) {
            // wooden balconies along the front of every upper floor
            val first = 1
            for (fl in first until s.floors) {
                val zb = fl * fh
                p.box(-hw + 0.5f, hw - 0.5f, hl, hl + 1.0f, zb - 0.12f, zb + 0.95f, DARK_WOOD, DECK)
            }
        }

        // ---- roof
        val roof = s.roof
        val pitch = when (type) {
            BuildingType.HUT -> 0.44f
            BuildingType.HOUSE -> 0.60f
            BuildingType.STATION -> 0.30f
            BuildingType.SHED -> 0.36f
            else -> 0.50f
        }
        when (roof) {
            RoofType.FLAT -> {
                p.box(-hw - 0.3f, hw + 0.3f, -hl - 0.3f, hl + 0.3f, wallH, wallH + 0.35f, roofC, roofC)
                p.box(-hw + 0.05f, hw - 0.05f, -hl + 0.05f, hl - 0.05f, wallH + 0.35f, wallH + 0.62f, SNOW_EDGE, SNOW)
            }
            RoofType.SHED -> shedRoof(p, hw, hl, wallH, wall, roofC, pitch)
            RoofType.HIP -> {
                p.swap = l > w
                val hx = max(hw, hl)
                val hy = min(hw, hl)
                hipRoof(p, hx, hy, wallH, roofC, pitch)
            }
            else -> {
                // a chalet and a hut show their gable to the valley; everything else has the ridge along its longer side
                p.swap = if (type == BuildingType.HOUSE || type == BuildingType.HUT) true else l > w
                val hx = if (p.swap) hl else hw
                val hy = if (p.swap) hw else hl
                gableRoof(p, hx, hy, wallH, wall, roofC, pitch)
            }
        }
        p.swap = false

        // ---- chimney
        if (type == BuildingType.HOUSE || type == BuildingType.HUT) {
            val top = wallH + min(hw, hl) * pitch + 0.9f
            val a = hw * 0.45f
            val b = -hl * 0.35f
            p.box(a - 0.38f, a + 0.38f, b - 0.38f, b + 0.38f, wallH - 0.2f, top, STONE, SNOW)
        }
    }

    /** Four walls between two heights. */
    private fun ring(p: Pen, hw: Float, hl: Float, h0: Float, h1: Float, c: FloatArray) {
        if (h1 - h0 < 0.01f) return
        p.quad(-hw, hl, h0, hw, hl, h0, hw, hl, h1, -hw, hl, h1, c)
        p.quad(-hw, -hl, h0, hw, -hl, h0, hw, -hl, h1, -hw, -hl, h1, c)
        p.quad(hw, -hl, h0, hw, hl, h0, hw, hl, h1, hw, -hl, h1, c)
        p.quad(-hw, -hl, h0, -hw, hl, h0, -hw, hl, h1, -hw, -hl, h1, c)
    }

    /** Rows of windows on all four sides; about one in three has the light on. */
    private fun windows(p: Pen, s: BuildingSpec, hw: Float, hl: Float, baseH: Float) {
        val fh = s.floorM
        val ww = 1.1f
        val wh = 1.25f
        for (fl in 0 until s.floors) {
            val z = fl * fh + 1.0f
            for (side in 0 until 4) {
                val along = if (side < 2) hw * 2f else hl * 2f
                val n = max(1, floor((along - 1.0f) / 2.5f).toInt())
                if (along < 2.2f) continue
                val step = along / n
                for (i in 0 until n) {
                    val u = -along / 2f + step * (i + 0.5f)
                    // (the door is in the middle of the front on the ground floor)
                    if (fl == 0 && side == 0 && abs(u) < (if (s.type == BuildingType.HOTEL) 2.6f else 1.3f)) continue
                    val c = if (hash(i + side * 31, fl, (hw * 7f).toInt()) < 0.32f) LIT else GLASS
                    val glow = c === LIT
                    when (side) {
                        0 -> p.quad(u - ww / 2, hl + 0.08f, z, u + ww / 2, hl + 0.08f, z, u + ww / 2, hl + 0.08f, z + wh, u - ww / 2, hl + 0.08f, z + wh, c, glow)
                        1 -> p.quad(u - ww / 2, -hl - 0.08f, z, u + ww / 2, -hl - 0.08f, z, u + ww / 2, -hl - 0.08f, z + wh, u - ww / 2, -hl - 0.08f, z + wh, c, glow)
                        2 -> p.quad(hw + 0.08f, u - ww / 2, z, hw + 0.08f, u + ww / 2, z, hw + 0.08f, u + ww / 2, z + wh, hw + 0.08f, u - ww / 2, z + wh, c, glow)
                        else -> p.quad(-hw - 0.08f, u - ww / 2, z, -hw - 0.08f, u + ww / 2, z, -hw - 0.08f, u + ww / 2, z + wh, -hw - 0.08f, u - ww / 2, z + wh, c, glow)
                    }
                }
            }
        }
    }

    private const val EAVE = 0.6f
    private const val SNOW_UP = 0.24f

    /** Two slopes; [hx] = half the length of the ridge, [hy] = half the span. */
    private fun gableRoof(p: Pen, hx: Float, hy: Float, wallH: Float, wall: FloatArray, roofC: FloatArray, k: Float) {
        val og = 0.45f
        val ridge = wallH + hy * k
        val eave = wallH - EAVE * k
        // the end walls run up into the roof
        p.rtri(-hx, -hy, wallH, -hx, hy, wallH, -hx, 0f, ridge, wall)
        p.rtri(hx, -hy, wallH, hx, hy, wallH, hx, 0f, ridge, wall)
        val ye = (hy + EAVE) * 0.84f
        val he = ridge - ye * k
        val xs = hx + og - 0.12f
        for (side in -1..1 step 2) {
            val y = side * (hy + EAVE)
            p.rquad(-hx - og, y, eave, hx + og, y, eave, hx + og, 0f, ridge + 0.02f, -hx - og, 0f, ridge + 0.02f, roofC)
            // the snow lying on it, with its edge
            val ys = side * ye
            p.rquad(-xs, ys, he + SNOW_UP, xs, ys, he + SNOW_UP, xs, 0f, ridge + SNOW_UP, -xs, 0f, ridge + SNOW_UP, SNOW)
            p.rquad(-xs, ys, he, xs, ys, he, xs, ys, he + SNOW_UP, -xs, ys, he + SNOW_UP, SNOW_EDGE)
            for (end in -1..1 step 2) {
                val xe = end * xs
                p.rquad(xe, ys, he, xe, 0f, ridge, xe, 0f, ridge + SNOW_UP, xe, ys, he + SNOW_UP, SNOW_EDGE)
            }
        }
    }

    /** Four slopes of the same pitch. */
    private fun hipRoof(p: Pen, hx: Float, hy: Float, wallH: Float, roofC: FloatArray, k: Float) {
        val r = max(0f, hx - hy)
        val ridge = wallH + hy * k
        val eave = wallH - EAVE * k
        val ex = hx + EAVE
        val ey = hy + EAVE
        val ye = ey * 0.84f
        val he = ridge - ye * k
        for (side in -1..1 step 2) {
            p.rquad(-ex, side * ey, eave, ex, side * ey, eave, r, 0f, ridge + 0.02f, -r, 0f, ridge + 0.02f, roofC)
            p.rtri(side * ex, -ey, eave, side * ex, ey, eave, side * r, 0f, ridge + 0.02f, roofC)
            p.rquad(-(r + ye), side * ye, he + SNOW_UP, r + ye, side * ye, he + SNOW_UP, r, 0f, ridge + SNOW_UP, -r, 0f, ridge + SNOW_UP, SNOW)
            p.rtri(side * (r + ye), -ye, he + SNOW_UP, side * (r + ye), ye, he + SNOW_UP, side * r, 0f, ridge + SNOW_UP, SNOW)
            p.rquad(-(r + ye), side * ye, he, r + ye, side * ye, he, r + ye, side * ye, he + SNOW_UP, -(r + ye), side * ye, he + SNOW_UP, SNOW_EDGE)
            p.rquad(side * (r + ye), -ye, he, side * (r + ye), ye, he, side * (r + ye), ye, he + SNOW_UP, side * (r + ye), -ye, he + SNOW_UP, SNOW_EDGE)
        }
    }

    /** One slope, high at the front. */
    private fun shedRoof(p: Pen, hw: Float, hl: Float, wallH: Float, wall: FloatArray, roofC: FloatArray, k: Float) {
        val rise = max(0.9f, 2f * hl * k * 0.5f)
        val slope = rise / (2f * hl)
        // the walls under the slope
        p.quad(-hw, hl, wallH, hw, hl, wallH, hw, hl, wallH + rise, -hw, hl, wallH + rise, wall)
        p.tri(hw, -hl, wallH, hw, hl, wallH, hw, hl, wallH + rise, wall)
        p.tri(-hw, -hl, wallH, -hw, hl, wallH, -hw, hl, wallH + rise, wall)
        val o = EAVE
        val lo = wallH - o * slope
        val hi = wallH + rise + o * slope
        p.quad(-hw - o, -hl - o, lo, hw + o, -hl - o, lo, hw + o, hl + o, hi + 0.02f, -hw - o, hl + o, hi + 0.02f, roofC)
        val b0 = -(hl + o) * 0.84f
        val b1 = (hl + o) * 0.94f
        val h0 = wallH + (b0 + hl) * slope
        val h1 = wallH + (b1 + hl) * slope
        val a = hw + o - 0.15f
        p.quad(-a, b0, h0 + SNOW_UP, a, b0, h0 + SNOW_UP, a, b1, h1 + SNOW_UP, -a, b1, h1 + SNOW_UP, SNOW)
        p.quad(-a, b0, h0, a, b0, h0, a, b0, h0 + SNOW_UP, -a, b0, h0 + SNOW_UP, SNOW_EDGE)
        p.quad(-a, b1, h1, a, b1, h1, a, b1, h1 + SNOW_UP, -a, b1, h1 + SNOW_UP, SNOW_EDGE)
        for (side in -1..1 step 2) {
            p.quad(side * a, b0, h0, side * a, b1, h1, side * a, b1, h1 + SNOW_UP, side * a, b0, h0 + SNOW_UP, SNOW_EDGE)
        }
    }
}
