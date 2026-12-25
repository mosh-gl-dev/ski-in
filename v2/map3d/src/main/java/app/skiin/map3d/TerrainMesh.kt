package app.skiin.map3d

import kotlin.math.abs
import kotlin.math.max

/**
 * The ground of [ground] as buffers ready for OpenGL, cut into square chunks that are each drawn at one of
 * several levels of detail.
 *
 * Every chunk has the same layout, so one small buffer ([gridAttr]: where a vertex sits in its chunk) and one
 * index buffer ([indices]: every level one after the other) serve them all; a chunk owns only its heights ([z]).
 * Each chunk also carries a skirt, a copy of its border that the shader lowers, which closes the cracks between
 * neighbours drawn at different levels.
 *
 * Light does not come from the triangles: [texture] holds the slope of the smooth surface per fine node, read
 * per pixel, so the picture stays smooth and does not change when a chunk changes level.
 */
class TerrainMesh(val ground: Ground) {
    val quads = Map3dRules.CHUNK_QUADS
    private val side = quads + 1
    /** Grid vertices, then four skirt rows: south, north, west, east. */
    val vertsPerChunk = side * side + 4 * side
    val chunksX = ground.cols / quads
    val chunksY = ground.rows / quads
    val chunkCount = chunksX * chunksY

    /** Level l draws quads of [strideOf] (l) fine quads: 1, 2, 4 ... [quads]. */
    val levels = Integer.numberOfTrailingZeros(quads) + 1

    /** Per vertex of a chunk: i, j (fine quads from the chunk's south-west corner), 1 for a skirt vertex, 0. */
    val gridAttr = ByteArray(vertsPerChunk * 4)
    /** Heights: [vertsPerChunk] per chunk, chunk after chunk. */
    val z = FloatArray(chunkCount * vertsPerChunk)
    val indices: ShortArray
    val levelOffset = IntArray(levels)
    val levelCount = IntArray(levels)
    /** chunk * levels + level: the largest height difference between that level and the finest, metres. */
    val error = FloatArray(chunkCount * levels)
    /** Per chunk: the largest of its [error]s over all levels. */
    val worstError = FloatArray(chunkCount)
    val chunkMinZ = FloatArray(chunkCount)
    val chunkMaxZ = FloatArray(chunkCount)

    /** One texel per fine node: dz/dx, dz/dy, rock noise 0..1, hollow -1..1 (positive in a hollow). */
    val texW = ground.cols + 1
    val texH = ground.rows + 1
    val texture = FloatArray(texW * texH * 4)

    init {
        require(quads in 2..255 && Integer.bitCount(quads) == 1) { "CHUNK_QUADS must be a power of two from 2 to 128" }
        require(chunksX > 0 && chunksY > 0 && chunksX * quads == ground.cols && chunksY * quads == ground.rows)
        fillGridAttr()
        indices = buildIndices()
        fillHeights()
        fillErrors()
        fillTexture()
    }

    fun strideOf(level: Int): Int = 1 shl level
    fun chunkX0(chunk: Int): Int = ground.x0 + (chunk % chunksX) * quads * ground.step
    fun chunkY0(chunk: Int): Int = ground.y0 + (chunk / chunksX) * quads * ground.step
    /** Triangles of one chunk at [level], skirt included. */
    fun trianglesAt(level: Int): Int = levelCount[level] / 3

    private fun v(i: Int, j: Int) = j * side + i
    private fun skirt(edge: Int, k: Int) = side * side + edge * side + k

    private fun fillGridAttr() {
        fun put(index: Int, i: Int, j: Int, s: Int) {
            gridAttr[index * 4] = i.toByte(); gridAttr[index * 4 + 1] = j.toByte(); gridAttr[index * 4 + 2] = s.toByte()
        }
        for (j in 0..quads) for (i in 0..quads) put(v(i, j), i, j, 0)
        for (k in 0..quads) {
            put(skirt(0, k), k, 0, 1); put(skirt(1, k), k, quads, 1)
            put(skirt(2, k), 0, k, 1); put(skirt(3, k), quads, k, 1)
        }
    }

    private fun buildIndices(): ShortArray {
        val out = ArrayList<Short>()
        fun tri(a: Int, b: Int, c: Int) { out.add(a.toShort()); out.add(b.toShort()); out.add(c.toShort()) }
        for (l in 0 until levels) {
            val s = strideOf(l)
            levelOffset[l] = out.size
            var j = 0
            while (j < quads) {
                var i = 0
                while (i < quads) {
                    // the same diagonal as Ground.heightAt: from the east corner to the north corner
                    tri(v(i, j), v(i + s, j), v(i, j + s))
                    tri(v(i + s, j), v(i + s, j + s), v(i, j + s))
                    i += s
                }
                j += s
            }
            var k = 0
            while (k < quads) {
                tri(v(k, 0), skirt(0, k), v(k + s, 0)); tri(v(k + s, 0), skirt(0, k), skirt(0, k + s))
                tri(v(k, quads), v(k + s, quads), skirt(1, k)); tri(v(k + s, quads), skirt(1, k + s), skirt(1, k))
                tri(v(0, k), v(0, k + s), skirt(2, k)); tri(v(0, k + s), skirt(2, k + s), skirt(2, k))
                tri(v(quads, k), skirt(3, k), v(quads, k + s)); tri(v(quads, k + s), skirt(3, k), skirt(3, k + s))
                k += s
            }
            levelCount[l] = out.size - levelOffset[l]
        }
        return out.toShortArray()
    }

    private fun fillHeights() {
        for (c in 0 until chunkCount) {
            val ci = (c % chunksX) * quads
            val cj = (c / chunksX) * quads
            val base = c * vertsPerChunk
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (j in 0..quads) for (i in 0..quads) {
                val h = ground.node(ci + i, cj + j)
                z[base + v(i, j)] = h
                if (h < lo) lo = h
                if (h > hi) hi = h
            }
            for (k in 0..quads) {
                z[base + skirt(0, k)] = z[base + v(k, 0)]; z[base + skirt(1, k)] = z[base + v(k, quads)]
                z[base + skirt(2, k)] = z[base + v(0, k)]; z[base + skirt(3, k)] = z[base + v(quads, k)]
            }
            chunkMinZ[c] = lo; chunkMaxZ[c] = hi
        }
    }

    private fun fillErrors() {
        for (c in 0 until chunkCount) {
            val base = c * vertsPerChunk
            for (l in 1 until levels) {
                val s = strideOf(l)
                var worst = 0f
                for (j in 0..quads) for (i in 0..quads) {
                    val qi = (i / s * s).coerceAtMost(quads - s)
                    val qj = (j / s * s).coerceAtMost(quads - s)
                    val fx = (i - qi).toFloat() / s
                    val fy = (j - qj).toFloat() / s
                    val z00 = z[base + v(qi, qj)]; val z10 = z[base + v(qi + s, qj)]
                    val z01 = z[base + v(qi, qj + s)]; val z11 = z[base + v(qi + s, qj + s)]
                    val coarse = if (fx + fy <= 1f) z00 + fx * (z10 - z00) + fy * (z01 - z00)
                    else z11 + (1f - fx) * (z01 - z11) + (1f - fy) * (z10 - z11)
                    worst = max(worst, abs(coarse - z[base + v(i, j)]))
                }
                error[c * levels + l] = worst
                worstError[c] = max(worstError[c], worst)
            }
        }
    }

    private fun fillTexture() {
        val g = ground
        // offsets of two rings of eight nodes: 100 m and 300 m away at the 25 m step
        val ring = intArrayOf(1, 0, 1, 1, 0, 1, -1, 1, -1, 0, -1, -1, 0, -1, 1, -1)
        for (j in 0 until texH) for (i in 0 until texW) {
            val o = (j * texW + i) * 4
            val h = g.node(i, j)
            // central difference; one-sided on the border, where there is no neighbour beyond
            val wx = (minOf(i + 1, g.cols) - maxOf(i - 1, 0)) * g.step
            val wy = (minOf(j + 1, g.rows) - maxOf(j - 1, 0)) * g.step
            texture[o] = (g.node(i + 1, j) - g.node(i - 1, j)) / wx
            texture[o + 1] = (g.node(i, j + 1) - g.node(i, j - 1)) / wy
            val x = (g.x0 + i * g.step).toFloat()
            val y = (g.y0 + j * g.step).toFloat()
            texture[o + 2] = 0.6f * valueNoise(x / 170f, y / 170f) + 0.4f * valueNoise(x / 55f + 31f, y / 55f - 17f)
            var near = 0f
            var far = 0f
            for (k in 0 until 8) {
                near += g.node(i + ring[k * 2] * 4, j + ring[k * 2 + 1] * 4)
                far += g.node(i + ring[k * 2] * 12, j + ring[k * 2 + 1] * 12)
            }
            texture[o + 3] = (0.5f * (near / 8f - h) / 14f + 0.5f * (far / 8f - h) / 55f).coerceIn(-1f, 1f)
        }
    }

    private fun hash(i: Int, j: Int): Float {
        var n = i * 374761393 + j * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        return ((n xor (n ushr 16)) and 0xFFFF) / 65535f
    }

    private fun valueNoise(x: Float, y: Float): Float {
        val i = kotlin.math.floor(x).toInt()
        val j = kotlin.math.floor(y).toInt()
        var fx = x - i
        var fy = y - j
        fx = fx * fx * (3f - 2f * fx)
        fy = fy * fy * (3f - 2f * fy)
        val a = hash(i, j) + (hash(i + 1, j) - hash(i, j)) * fx
        val b = hash(i, j + 1) + (hash(i + 1, j + 1) - hash(i, j + 1)) * fx
        return a + (b - a) * fy
    }
}
