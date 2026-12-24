package app.skiin.planet

import android.content.res.AssetManager
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A ski site on the planet. Vectors are unit directions from the centre of the planet. */
internal class PlanetSite(
    val id: String,
    /** The OpenSkiMap area the 3D map of the mountain opens with. */
    val area: String,
    val name: String,
    val nameHe: String,
    val km: Float,
    val lifts: Int,
    /** Height of the highest point above the base sphere, km. */
    val topKm: Float,
    val top: FloatArray,
    val centre: FloatArray,
    val radiusKm: Float,
    val dest: String,
    val destName: String,
    val destNameHe: String,
    val line0: Int,
    val lineCount: Int,
    /** What is known of the real place (empty for most sites): its lifts and runs by name, its places. */
    val liftNames: List<PlanetLineName> = emptyList(),
    val runNames: List<PlanetLineName> = emptyList(),
    val places: List<PlanetPlace> = emptyList(),
    /** Where the site is on the real earth: latitude and longitude of the middle of its map (null: an older bake). */
    val real: DoubleArray? = null,
    /** Which way the real east is at [centre], along the ground. */
    val east: FloatArray = FloatArray(3),
    val crowds: List<PlanetCrowd> = emptyList(),
    /** Everything of this site is in its real size (cabins, people, streets), not in the size of a toy. */
    val trueScale: Boolean = false,
    /** Where its real forest stands. */
    val wood: PlanetWood? = null,
    /** Its own streets: the first road of the planet that is one of them, and how many. */
    val road0: Int = 0,
    val roadN: Int = 0,
    /** The ski areas a big site is made of (the Dolomites: Cortina, Val Gardena...), the biggest first. */
    val parts: List<PlanetPart> = emptyList(),
    /** Where most of its skiing is, and how far round it: where the camera goes. (The centre may be a field between two mountains.) */
    val heart: FloatArray = centre,
    val heartKm: Float = radiusKm,
) {
    /** Which way the real north is at [centre]. */
    val north: FloatArray = floatArrayOf(centre[1] * east[2] - centre[2] * east[1], centre[2] * east[0] - centre[0] * east[2], centre[0] * east[1] - centre[1] * east[0])
    val title: String get() = nameHe.ifEmpty { name }
    val destTitle: String get() = destNameHe.ifEmpty { destName }
}

/** The name of a lift ("A1", "Silvrettabahn") or the number of a run, by the index of its line inside the site. */
internal class PlanetLineName(val line: Int, val name: String, val ref: String, val nameHe: String)

/** A ski area inside a big site, to look for and to fly to: at [p], seen whole in a view [wideKm] wide. */
internal class PlanetPart(val name: String, val nameHe: String, val p: FloatArray, val hKm: Float, val wideKm: Float, val also: List<String>) {
    val title: String get() = nameHe.ifEmpty { name }
}

/** A named place of a site: [kind] 0 peak, 1 hut or restaurant, 2 village, 3 landmark. */
internal class PlanetPlace(val name: String, val nameHe: String, val kind: Int, val p: FloatArray, val hKm: Float)

/**
 * People standing together at [p] (unit vector), all looking along [face]: an ellipse of half width
 * [wKm] across the look and [dKm] along it. A [party] fills up and dances in the afternoon.
 */
internal class PlanetCrowd(val p: FloatArray, val face: FloatArray, val wKm: Float, val dKm: Float, val n: Int, val party: Boolean)

/**
 * The houses of the real places (tools/town_mesh.py), ready for the GPU: 24 bytes a corner (position
 * float x 3, normal int8 x 3 + style, colour uint8 x 3 + a number of its own, metres along and up the
 * wall int16 x 2 in 1/20 m). [parts]: x, y, z, radius of every quarter of a village, its first index and how many.
 */
internal class PlanetTown(val verts: ByteBuffer, val index: ByteBuffer, val parts: FloatArray, val first: IntArray, val count: IntArray)

internal class PlanetVehicle(val road: Int, val kind: String, val u: Float, val speed: Float, val dir: Int, val tint: Int)

internal class PlanetLandmark(val kind: String, val p: FloatArray, val hKm: Float, val heading: Float, val scaleKm: Float)

/**
 * One baked planet (tools/build_planet.py, packed by tools/pack_planet.py): the whole of it is in
 * memory from the moment the screen opens. Nothing is loaded when a site is chosen.
 *
 * The ground is 10 rhombi of (n+1) x (n+1) vertices in row order; [verts] is the vertex buffer as
 * the GPU takes it (20 bytes: position float x 3 in km, normal int8 x 3 + pad, colour uint8 x 4).
 */
internal class Planet(
    val name: String,
    val title: String,
    val radiusKm: Float,
    val n: Int,
    val verts: ByteBuffer,
    private val hgrid: ShortArray,
    corners: FloatArray,
    val sites: List<PlanetSite>,
    val linePts: FloatArray,
    val lineCnt: IntArray,
    val lineCls: ByteArray,
    /** Per line, for lifts: the kind of lift (PlanetRenderer.LIFT_*), its seats, the colour of its cabins (0 = not known). */
    val lineKind: ByteArray,
    val lineSeats: ByteArray,
    val lineTint: IntArray,
    val roadPts: FloatArray,
    val roadCnt: IntArray,
    val instances: Map<String, FloatArray>,
    /** Per kind that has them: the paint of every instance (0 = the model's own). */
    val instanceTints: Map<String, IntArray>,
    val vehicles: List<PlanetVehicle>,
    val landmarks: List<PlanetLandmark>,
    val highestKm: Float,
    /** Per point of the roads: how wide, as a share of a planet road (255 = all of it). Empty in an older bake. */
    val roadWide: ByteArray = ByteArray(0),
    /** How much snow lies on it, a byte for every point of [roadPts] (empty: every road is cleared). */
    val roadSnow: ByteArray = ByteArray(0),
    val town: PlanetTown? = null,
    /** Where the bare rock is dolomite: up to 6 circles, direction and cosine of the radius (0, 0, 0, 1 = none). */
    val pale: FloatArray = FloatArray(24) { if (it % 4 == 3) 1f else 0f },
    val houses: PlanetHouseData? = null,
) {
    val side = n + 1
    val perRhombus = side * side

    // 20 triangles (2 per rhombus), each as the inverse of the matrix of its corners
    private val inv = FloatArray(20 * 9)

    init {
        for (r in 0 until 10) {
            val o = r * 12
            // corners A B C D; triangles (A, B, C) and (D, C, B)
            invert(corners, o, o + 3, o + 6, inv, r * 18)
            invert(corners, o + 9, o + 6, o + 3, inv, r * 18 + 9)
        }
    }

    private fun invert(c: FloatArray, a: Int, b: Int, d: Int, out: FloatArray, o: Int) {
        val m00 = c[a]; val m10 = c[a + 1]; val m20 = c[a + 2]
        val m01 = c[b]; val m11 = c[b + 1]; val m21 = c[b + 2]
        val m02 = c[d]; val m12 = c[d + 1]; val m22 = c[d + 2]
        val det = m00 * (m11 * m22 - m12 * m21) - m01 * (m10 * m22 - m12 * m20) + m02 * (m10 * m21 - m11 * m20)
        val k = 1f / det
        out[o] = (m11 * m22 - m12 * m21) * k; out[o + 1] = (m02 * m21 - m01 * m22) * k; out[o + 2] = (m01 * m12 - m02 * m11) * k
        out[o + 3] = (m12 * m20 - m10 * m22) * k; out[o + 4] = (m00 * m22 - m02 * m20) * k; out[o + 5] = (m02 * m10 - m00 * m12) * k
        out[o + 6] = (m10 * m21 - m11 * m20) * k; out[o + 7] = (m01 * m20 - m00 * m21) * k; out[o + 8] = (m00 * m11 - m01 * m10) * k
    }

    /** A novice run: the green of a French map (a run is stored with class blue and the kind says it is the easiest). */
    fun greenRun(l: Int): Boolean = lineCls[l].toInt() == 0 && lineKind[l].toInt() == 1

    /**
     * Where a direction falls on the grid: returns the rhombus, and the column and row in
     * [out] (both 0..n, fractional).
     */
    fun locate(x: Float, y: Float, z: Float, out: FloatArray): Int {
        var best = 0
        var bestMin = -1e9f
        var w0 = 0f; var w1 = 0f; var w2 = 0f
        for (t in 0 until 20) {
            val o = t * 9
            val a = inv[o] * x + inv[o + 1] * y + inv[o + 2] * z
            val b = inv[o + 3] * x + inv[o + 4] * y + inv[o + 5] * z
            val c = inv[o + 6] * x + inv[o + 7] * y + inv[o + 8] * z
            val s = a + b + c
            if (s <= 0f) continue
            val m = min(a, min(b, c)) / s
            if (m > bestMin) {
                bestMin = m; best = t; w0 = a / s; w1 = b / s; w2 = c / s
                if (m >= 0f) break
            }
        }
        w0 = max(0f, w0); w1 = max(0f, w1); w2 = max(0f, w2)
        val s = w0 + w1 + w2
        w1 /= s; w2 /= s
        if (best and 1 == 0) {
            out[0] = w1 * n; out[1] = w2 * n            // (A, B, C): column by B, row by C
        } else {
            out[0] = (1f - w1) * n; out[1] = (1f - w2) * n   // (D, C, B): weights of C and B
        }
        return best shr 1
    }

    private val tmp = ThreadLocal.withInitial { FloatArray(2) }

    /** Height of the ground above the base sphere in this direction, km. */
    fun heightKm(x: Float, y: Float, z: Float): Float {
        val ij = tmp.get()!!
        val r = locate(x, y, z, ij)
        val i0 = min(n - 1, floor(ij[0]).toInt()); val j0 = min(n - 1, floor(ij[1]).toInt())
        val fx = ij[0] - i0; val fy = ij[1] - j0
        val b = r * perRhombus + j0 * side + i0
        val h00 = hgrid[b].toInt() and 0xffff; val h10 = hgrid[b + 1].toInt() and 0xffff
        val h01 = hgrid[b + side].toInt() and 0xffff; val h11 = hgrid[b + side + 1].toInt() and 0xffff
        val h = if (fx + fy <= 1f) h00 + fx * (h10 - h00) + fy * (h01 - h00)
        else h11 + (1f - fx) * (h01 - h11) + (1f - fy) * (h10 - h11)
        return h / 1000f
    }

    /** Index of the grid vertex nearest to a direction (into [verts], 20 bytes each). */
    fun nearestVertex(x: Float, y: Float, z: Float): Int {
        val ij = tmp.get()!!
        val r = locate(x, y, z, ij)
        val i = min(n, (ij[0] + 0.5f).toInt()); val j = min(n, (ij[1] + 0.5f).toInt())
        return r * perRhombus + j * side + i
    }

    /** Which patch (see PlanetRenderer) a direction belongs to, for [patchSide] vertices a side. */
    fun patchOf(x: Float, y: Float, z: Float, patchSide: Int): Int {
        val ij = tmp.get()!!
        val r = locate(x, y, z, ij)
        val per = n / patchSide
        val pi = min(per - 1, (ij[0] / patchSide).toInt()); val pj = min(per - 1, (ij[1] / patchSide).toInt())
        return (r * per + pj) * per + pi
    }

    /** First point of every line in [linePts]. */
    private val lineAt: IntArray by lazy {
        val out = IntArray(lineCnt.size + 1)
        for (l in lineCnt.indices) out[l + 1] = out[l] + lineCnt[l]
        out
    }

    /**
     * A position of the real earth on this planet. Every site lies here true to scale, only its
     * place and its turn are imaginary - so a position inside a site has an exact place, and one
     * between the sites has none (the gaps are not the real ones). Null: no site within [withinKm].
     */
    fun place(lat: Double, lon: Double, withinKm: Double): MeSpot? {
        var best: PlanetSite? = null
        var bestDir: FloatArray? = null
        var bestLine = Float.MAX_VALUE
        var near: PlanetSite? = null
        var nearKm = withinKm
        for (s in sites) {
            val o = s.real ?: continue
            val x = (lon - o[1]) * 111.32 * kotlin.math.cos(Math.toRadians(o[0])); val y = (lat - o[0]) * 111.2
            val d = kotlin.math.hypot(x, y)
            val out = max(0.0, d - s.radiusKm)
            if (out < nearKm) {
                nearKm = out; near = s
            }
            if (out > EDGE_KM) continue
            // the same as exp_map of tools/build_planet.py
            val a = d / radiusKm
            val k = if (d > 1e-9) kotlin.math.sin(a) / d else 1.0 / radiusKm
            val c = s.centre; val e = s.east
            val n = floatArrayOf(c[1] * e[2] - c[2] * e[1], c[2] * e[0] - c[0] * e[2], c[0] * e[1] - c[1] * e[0])
            val u = FloatArray(3) { i -> (c[i] * kotlin.math.cos(a) + (e[i] * x + n[i] * y) * k).toFloat() }
            norm3(u)
            // where the circles of two sites overlap: the one whose lifts and pistes are nearer
            var line = Float.MAX_VALUE
            val l1 = min(lineCnt.size, s.line0 + s.lineCount)
            if (s.line0 < l1) for (q in lineAt[s.line0] until lineAt[l1]) {
                val px = linePts[q * 3]; val py = linePts[q * 3 + 1]; val pz = linePts[q * 3 + 2]
                val r = sqrt(px * px + py * py + pz * pz)
                val dx = px / r - u[0]; val dy = py / r - u[1]; val dz = pz / r - u[2]
                val dd = dx * dx + dy * dy + dz * dz
                if (dd < line) line = dd
            }
            if (line < bestLine) {
                bestLine = line; best = s; bestDir = u
            }
        }
        if (best != null) return MeSpot(bestDir, best, 0f)
        return near?.let { MeSpot(null, it, nearKm.toFloat()) }
    }

    companion object {
        /** This far outside the circle of a site a position still counts as in it. */
        private const val EDGE_KM = 1.0
        const val DIR = "planets"
        const val EXT = ".planet"
        const val VERT_BYTES = 20

        fun list(assets: AssetManager): List<String> =
            (assets.list(DIR) ?: emptyArray()).filter { it.endsWith(EXT) }.map { it.removeSuffix(EXT) }.sorted()

        /** The geographic group a planet was made of, without reading the rest of it. */
        fun groupOf(assets: AssetManager, name: String): String? = try {
            assets.open("$DIR/$name$EXT").use { s ->
                val head = ByteArray(8)
                readFully(s, head)
                val len = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val js = ByteArray(min(len, 400))
                readFully(s, js)
                Regex("\"group\":\\s*\"([^\"]*)\"").find(String(js, Charsets.UTF_8))?.groupValues?.get(1)
            }
        } catch (_: Throwable) {
            null
        }

        /** Title of a planet without reading the rest of it. */
        fun titleOf(assets: AssetManager, name: String): String = try {
            assets.open("$DIR/$name$EXT").use { s ->
                val head = ByteArray(8)
                readFully(s, head)
                val len = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val js = ByteArray(min(len, 400))
                readFully(s, js)
                Regex("\"he\":\"([^\"]*)\"").find(String(js, Charsets.UTF_8))?.groupValues?.get(1) ?: name
            }
        } catch (_: Throwable) {
            name
        }

        private fun readFully(s: java.io.InputStream, b: ByteArray) {
            var at = 0
            while (at < b.size) {
                val k = s.read(b, at, b.size - at)
                if (k < 0) throw java.io.EOFException()
                at += k
            }
        }

        fun load(assets: AssetManager, name: String): Planet = parse(name, assets.open("$DIR/$name$EXT").use { s ->
            // (its length is known: one array of that size, not one that grows and is copied ten times)
            val all = ByteArray(s.available())
            readFully(s, all); all
        })

        fun parse(name: String, bytes: ByteArray): Planet {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes[0] == 'S'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 'P'.code.toByte() && bytes[3] == 'L'.code.toByte())
            val jsLen = bb.getInt(4)
            val meta = JSONObject(String(bytes, 8, jsLen, Charsets.UTF_8))
            val base = 8 + jsLen
            val bin = meta.getJSONObject("bin")

            fun floats(key: String): FloatArray {
                val e = bin.optJSONObject(key) ?: return FloatArray(0)
                val out = FloatArray(e.getInt("n"))
                bb.position(base + e.getInt("off"))
                bb.asFloatBuffer().get(out)
                return out
            }

            fun ints(key: String): IntArray {
                val e = bin.optJSONObject(key) ?: return IntArray(0)
                val out = IntArray(e.getInt("n"))
                bb.position(base + e.getInt("off"))
                bb.asIntBuffer().get(out)
                return out
            }

            val n = meta.getInt("n")
            val ev = bin.getJSONObject("verts")
            val verts = ByteBuffer.allocateDirect(ev.getInt("n") * VERT_BYTES).order(ByteOrder.nativeOrder())
            verts.put(bytes, base + ev.getInt("off"), ev.getInt("n") * VERT_BYTES)
            verts.position(0)
            val eh = bin.getJSONObject("hgrid")
            val hgrid = ShortArray(eh.getInt("n"))
            bb.position(base + eh.getInt("off"))
            bb.asShortBuffer().get(hgrid)
            fun bytesOf(key: String, n: Int): ByteArray {
                val out = ByteArray(n)
                val e = bin.optJSONObject(key) ?: return out
                System.arraycopy(bytes, base + e.getInt("off"), out, 0, min(n, e.getInt("n")))
                return out
            }
            val cls = bytesOf("line_cls", bin.getJSONObject("line_cls").getInt("n"))
            val kind = bytesOf("line_kind", cls.size)
            val seats = bytesOf("line_seats", cls.size)
            val tint = ints("line_tint").let { if (it.size == cls.size) it else IntArray(cls.size) }

            val corners = FloatArray(120)
            val rh = meta.getJSONArray("rhombi")
            for (r in 0 until 10) for (c in 0 until 4) for (a in 0 until 3) {
                corners[r * 12 + c * 3 + a] = rh.getJSONArray(r).getJSONArray(c).getDouble(a).toFloat()
            }

            fun vec(o: JSONObject, key: String): FloatArray {
                val a = o.getJSONArray(key)
                return floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat())
            }

            fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key)

            fun lineNames(a: org.json.JSONArray?, lift: Boolean): List<PlanetLineName> {
                if (a == null) return emptyList()
                return List(a.length()) { k ->
                    val e = a.getJSONArray(k)
                    if (lift) PlanetLineName(e.getInt(0), e.optString(1), e.optString(2), e.optString(3))
                    else PlanetLineName(e.getInt(0), "", e.optString(1), "")
                }
            }

            fun places(a: org.json.JSONArray?): List<PlanetPlace> {
                if (a == null) return emptyList()
                return List(a.length()) { k ->
                    val e = a.getJSONArray(k)
                    PlanetPlace(e.optString(0), e.optString(1), e.optInt(2),
                        floatArrayOf(e.getDouble(3).toFloat(), e.getDouble(4).toFloat(), e.getDouble(5).toFloat()), e.getDouble(6).toFloat())
                }
            }

            fun parts(a: org.json.JSONArray?): List<PlanetPart> {
                if (a == null) return emptyList()
                return List(a.length()) { k ->
                    val e = a.getJSONArray(k)
                    fun f(i: Int) = e.getDouble(i).toFloat()
                    val also = e.optJSONArray(7)
                    PlanetPart(e.optString(0), e.optString(1), floatArrayOf(f(2), f(3), f(4)), f(5), f(6), List(also?.length() ?: 0) { also!!.optString(it) })
                }
            }

            fun crowds(a: org.json.JSONArray?): List<PlanetCrowd> {
                if (a == null) return emptyList()
                return List(a.length()) { k ->
                    val e = a.getJSONArray(k)
                    fun f(i: Int) = e.getDouble(i).toFloat()
                    PlanetCrowd(floatArrayOf(f(0), f(1), f(2)), floatArrayOf(f(3), f(4), f(5)), f(6), f(7), e.getInt(8), e.optInt(9) == 1)
                }
            }

            fun raw(key: String): ByteBuffer {
                val e = bin.getJSONObject(key)
                val b = ByteBuffer.allocateDirect(e.getInt("n") * 4).order(ByteOrder.nativeOrder())
                b.put(bytes, base + e.getInt("off"), e.getInt("n") * 4).position(0)
                return b
            }

            fun town(): PlanetTown? {
                val a = meta.optJSONArray("town") ?: return null
                if (!bin.has("town_v")) return null
                val parts = FloatArray(a.length() * 4); val first = IntArray(a.length()); val count = IntArray(a.length())
                for (k in 0 until a.length()) {
                    val e = a.getJSONArray(k)
                    for (i in 0..3) parts[k * 4 + i] = e.getDouble(i).toFloat()
                    first[k] = e.getInt(4); count[k] = e.getInt(5)
                }
                return PlanetTown(raw("town_v"), raw("town_i"), parts, first, count)
            }

            fun houses(): PlanetHouseData? {
                val a = meta.optJSONArray("quarters") ?: return null
                if (!bin.has("house")) return null
                val k = a.length() / 6
                val parts = FloatArray(k * 4); val first = IntArray(k); val count = IntArray(k)
                for (i in 0 until k) {
                    for (c in 0..3) parts[i * 4 + c] = a.getDouble(i * 6 + c).toFloat()
                    first[i] = a.getInt(i * 6 + 4); count[i] = a.getInt(i * 6 + 5)
                }
                return PlanetHouseData(raw("house"), parts, first, count)
            }

            val woods = bin.optJSONObject("wood")?.let { bytesOf("wood", it.getInt("n")) }
            fun wood(a: org.json.JSONArray?): PlanetWood? {
                if (a == null || woods == null) return null
                fun f(i: Int) = a.getDouble(i).toFloat()
                return PlanetWood(f(0), f(1), f(2), a.getInt(3), a.getInt(4), woods, a.getInt(5))
            }

            val sites = ArrayList<PlanetSite>()
            val sa = meta.getJSONArray("sites")
            for (i in 0 until sa.length()) {
                val o = sa.getJSONObject(i)
                sites.add(
                    PlanetSite(
                        str(o, "id"), str(o, "area"), str(o, "t"), str(o, "h"), o.optDouble("km", 0.0).toFloat(), o.optInt("lifts"),
                        o.optDouble("top", 0.0).toFloat() / 1000f, vec(o, "p"), vec(o, "c"), o.optDouble("r", 1.0).toFloat(),
                        str(o, "dest"), str(o, "dt"), str(o, "dh"), o.optInt("l0"), o.optInt("ln"),
                        lineNames(o.optJSONArray("liftn"), true), lineNames(o.optJSONArray("runn"), false), places(o.optJSONArray("places")),
                        real = o.optJSONArray("ll")?.let { doubleArrayOf(it.getDouble(0), it.getDouble(1)) },
                        east = if (o.has("e")) vec(o, "e") else FloatArray(3),
                        crowds = crowds(o.optJSONArray("crowds")),
                        trueScale = o.optInt("ts") == 1,
                        wood = wood(o.optJSONArray("wood")), road0 = o.optInt("r0"), roadN = o.optInt("rn"),
                        parts = parts(o.optJSONArray("parts")),
                        heart = if (o.has("v")) vec(o, "v") else vec(o, "c"), heartKm = o.optDouble("vr", o.optDouble("r", 1.0)).toFloat(),
                    ),
                )
            }
            val vehicles = ArrayList<PlanetVehicle>()
            val ta = meta.optJSONArray("traffic")
            if (ta != null) for (i in 0 until ta.length()) {
                val o = ta.getJSONObject(i)
                vehicles.add(PlanetVehicle(o.getInt("r"), o.getString("k"), o.getDouble("u").toFloat(), o.getDouble("v").toFloat(), o.getInt("d"), o.optInt("tint")))
            }
            val marks = ArrayList<PlanetLandmark>()
            val la = meta.optJSONArray("landmarks")
            if (la != null) for (i in 0 until la.length()) {
                val o = la.getJSONObject(i)
                marks.add(PlanetLandmark(o.getString("k"), vec(o, "p"), o.getDouble("h").toFloat(), o.getDouble("hd").toFloat(), o.getDouble("s").toFloat()))
            }
            val inst = HashMap<String, FloatArray>()
            val instTint = HashMap<String, IntArray>()
            val keys = bin.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.startsWith("inst_")) inst[k.substring(5)] = floats(k)
                if (k.startsWith("tint_")) instTint[k.substring(5)] = ints(k)
            }
            return Planet(
                name, meta.optString("he", name), meta.getDouble("R").toFloat(), n, verts, hgrid, corners, sites,
                floats("line_pts"), ints("line_cnt"), cls, kind, seats, tint, floats("road_pts"), ints("road_cnt"), inst, instTint, vehicles, marks,
                meta.optDouble("highest", 3000.0).toFloat() / 1000f,
                roadWide = bin.optJSONObject("road_w")?.let { bytesOf("road_w", it.getInt("n")) } ?: ByteArray(0),
                roadSnow = bin.optJSONObject("road_snow")?.let { bytesOf("road_snow", it.getInt("n")) } ?: ByteArray(0),
                town = town(),
                pale = FloatArray(24) { if (it % 4 == 3) 1f else 0f }.also { out ->
                    val a = meta.optJSONArray("pale")
                    for (k in 0 until min(6, a?.length() ?: 0)) for (i in 0..3) out[k * 4 + i] = a!!.getJSONArray(k).getDouble(i).toFloat()
                },
                houses = houses(),
            )
        }
    }
}

/**
 * The slopes of the real mountains that are finer than the mesh (tools/relief.py): ten squares of [side] x [side],
 * two bytes each, one square for every rhombus of the ground.
 */
internal class PlanetRelief(val side: Int, val slopes: ByteBuffer) {
    companion object {
        fun load(assets: AssetManager, name: String): PlanetRelief? = try {
            assets.open("${Planet.DIR}/$name.relief").use { s ->
                val head = ByteArray(8)
                var at = 0
                while (at < 8) at += s.read(head, at, 8 - at).also { if (it < 0) throw java.io.EOFException() }
                val side = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val out = ByteBuffer.allocateDirect(side * side * 20)
                // (in pieces: it never stands twice in the memory of the phone)
                val b = ByteArray(1 shl 16)
                while (out.hasRemaining()) {
                    val k = s.read(b, 0, min(b.size, out.remaining()))
                    if (k < 0) throw java.io.EOFException()
                    out.put(b, 0, k)
                }
                PlanetRelief(side, out)
            }
        } catch (_: java.io.IOException) {
            null
        }
    }
}

/** The models of everything that stands or drives on a planet (tools/pack_models.py). */
internal class PlanetModels(
    val verts: ByteBuffer,
    val first: Map<String, Int>,
    val count: Map<String, Int>,
    /** Where a part that turns by itself (a rotor) sits on its model: "helicopter" and "helicopter/2". */
    val hubs: Map<String, FloatArray>,
) {
    companion object {
        fun load(assets: AssetManager): PlanetModels? = try {
            val bytes = assets.open("${Planet.DIR}/models.bin").use { it.readBytes() }
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val jsLen = bb.getInt(4)
            val meta = JSONObject(String(bytes, 8, jsLen, Charsets.UTF_8))
            val first = HashMap<String, Int>(); val count = HashMap<String, Int>(); val hubs = HashMap<String, FloatArray>()
            val keys = meta.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = meta.getJSONObject(k)
                first[k] = o.getInt("off"); count[k] = o.getInt("n")
                for ((key, name) in listOf("hub" to k, "hub2" to "$k/2")) {
                    val h = o.optJSONArray(key) ?: continue
                    hubs[name] = floatArrayOf(h.getDouble(0).toFloat(), h.getDouble(1).toFloat(), h.getDouble(2).toFloat())
                }
            }
            val size = bytes.size - 8 - jsLen
            val v = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
            v.put(bytes, 8 + jsLen, size); v.position(0)
            PlanetModels(v, first, count, hubs)
        } catch (_: Throwable) {
            null
        }
    }
}

internal fun norm3(v: FloatArray, o: Int = 0) {
    val l = sqrt(v[o] * v[o] + v[o + 1] * v[o + 1] + v[o + 2] * v[o + 2])
    if (l > 0f) {
        v[o] /= l; v[o + 1] /= l; v[o + 2] /= l
    }
}
