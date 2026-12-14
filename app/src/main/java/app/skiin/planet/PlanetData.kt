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
) {
    val title: String get() = nameHe.ifEmpty { name }
    val destTitle: String get() = destNameHe.ifEmpty { destName }
}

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
    val roadPts: FloatArray,
    val roadCnt: IntArray,
    val instances: Map<String, FloatArray>,
    val vehicles: List<PlanetVehicle>,
    val landmarks: List<PlanetLandmark>,
    val highestKm: Float,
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

    companion object {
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

        fun load(assets: AssetManager, name: String): Planet {
            val bytes = assets.open("$DIR/$name$EXT").use { it.readBytes() }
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
            val ec = bin.getJSONObject("line_cls")
            val cls = ByteArray(ec.getInt("n"))
            System.arraycopy(bytes, base + ec.getInt("off"), cls, 0, cls.size)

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

            val sites = ArrayList<PlanetSite>()
            val sa = meta.getJSONArray("sites")
            for (i in 0 until sa.length()) {
                val o = sa.getJSONObject(i)
                sites.add(
                    PlanetSite(
                        str(o, "id"), str(o, "area"), str(o, "t"), str(o, "h"), o.optDouble("km", 0.0).toFloat(), o.optInt("lifts"),
                        o.optDouble("top", 0.0).toFloat() / 1000f, vec(o, "p"), vec(o, "c"), o.optDouble("r", 1.0).toFloat(),
                        str(o, "dest"), str(o, "dt"), str(o, "dh"), o.optInt("l0"), o.optInt("ln"),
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
            val keys = bin.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.startsWith("inst_")) inst[k.substring(5)] = floats(k)
            }
            return Planet(
                name, meta.optString("he", name), meta.getDouble("R").toFloat(), n, verts, hgrid, corners, sites,
                floats("line_pts"), ints("line_cnt"), cls, floats("road_pts"), ints("road_cnt"), inst, vehicles, marks,
                meta.optDouble("highest", 3000.0).toFloat() / 1000f,
            )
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
