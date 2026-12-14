package app.skiin.universe

import kotlin.math.sqrt

/**
 * The sphere of the globe: an icosahedron whose faces are cut into n x n triangles and pushed out
 * onto the unit sphere (pure math, no Android). All triangles are about the same size, there are no
 * slivers at the poles, and a vertex on an edge of the icosahedron is shared by the faces that meet
 * there, so the mesh is closed.
 *
 * 20 n^2 triangles, 10 n^2 + 2 vertices: n = 30 gives 18,000 triangles of about 2 degrees of arc.
 */
internal object GlobeMesh {

    class Mesh(val positions: FloatArray, val indices: ShortArray) {
        val vertexCount: Int get() = positions.size / 3
        val triangleCount: Int get() = indices.size / 3
    }

    fun geodesic(n: Int): Mesh {
        require(n in 1..63) { "n must be 1..63" }
        val t = (1.0 + sqrt(5.0)) / 2.0
        val base = arrayOf(
            doubleArrayOf(-1.0, t, 0.0), doubleArrayOf(1.0, t, 0.0), doubleArrayOf(-1.0, -t, 0.0), doubleArrayOf(1.0, -t, 0.0),
            doubleArrayOf(0.0, -1.0, t), doubleArrayOf(0.0, 1.0, t), doubleArrayOf(0.0, -1.0, -t), doubleArrayOf(0.0, 1.0, -t),
            doubleArrayOf(t, 0.0, -1.0), doubleArrayOf(t, 0.0, 1.0), doubleArrayOf(-t, 0.0, -1.0), doubleArrayOf(-t, 0.0, 1.0),
        )
        val faces = intArrayOf(
            0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11,
            1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
            3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9,
            4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1,
        )
        val ids = HashMap<Long, Int>(10 * n * n + 2)
        val pos = ArrayList<Float>(3 * (10 * n * n + 2))
        val idx = ShortArray(20 * n * n * 3)
        var o = 0
        val corner = IntArray(3)
        val weight = IntArray(3)

        // A vertex is named by the corners of the icosahedron it is mixed from, in ascending order, so
        // the two faces that share an edge ask for the very same vertex (same key, same arithmetic).
        fun vertex(f: Int, i: Int, j: Int): Int {
            corner[0] = faces[f * 3]; weight[0] = n - i - j
            corner[1] = faces[f * 3 + 1]; weight[1] = i
            corner[2] = faces[f * 3 + 2]; weight[2] = j
            for (a in 0 until 2) for (b in 0 until 2 - a) {
                if (corner[b] > corner[b + 1]) {
                    val c = corner[b]; corner[b] = corner[b + 1]; corner[b + 1] = c
                    val wgt = weight[b]; weight[b] = weight[b + 1]; weight[b + 1] = wgt
                }
            }
            var key = 0L
            var x = 0.0
            var y = 0.0
            var z = 0.0
            for (a in 0 until 3) {
                if (weight[a] == 0) continue
                key = key * 1024L + (corner[a] * 64L + weight[a])
                val p = base[corner[a]]
                x += p[0] * weight[a]
                y += p[1] * weight[a]
                z += p[2] * weight[a]
            }
            ids[key]?.let { return it }
            val l = sqrt(x * x + y * y + z * z)
            val id = pos.size / 3
            pos.add((x / l).toFloat()); pos.add((y / l).toFloat()); pos.add((z / l).toFloat())
            ids[key] = id
            return id
        }

        for (f in 0 until 20) {
            for (j in 0 until n) {
                for (i in 0 until n - j) {
                    val a = vertex(f, i, j)
                    val b = vertex(f, i + 1, j)
                    val c = vertex(f, i, j + 1)
                    idx[o++] = a.toShort(); idx[o++] = b.toShort(); idx[o++] = c.toShort()
                    if (i + j < n - 1) {
                        val d = vertex(f, i + 1, j + 1)
                        idx[o++] = b.toShort(); idx[o++] = d.toShort(); idx[o++] = c.toShort()
                    }
                }
            }
        }
        val positions = FloatArray(pos.size) { pos[it] }
        // counter-clockwise seen from outside
        var k = 0
        while (k < idx.size) {
            val a = (idx[k].toInt() and 0xFFFF) * 3
            val b = (idx[k + 1].toInt() and 0xFFFF) * 3
            val c = (idx[k + 2].toInt() and 0xFFFF) * 3
            val ux = positions[b] - positions[a]; val uy = positions[b + 1] - positions[a + 1]; val uz = positions[b + 2] - positions[a + 2]
            val vx = positions[c] - positions[a]; val vy = positions[c + 1] - positions[a + 1]; val vz = positions[c + 2] - positions[a + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            if (nx * positions[a] + ny * positions[a + 1] + nz * positions[a + 2] < 0f) {
                val s = idx[k + 1]; idx[k + 1] = idx[k + 2]; idx[k + 2] = s
            }
            k += 3
        }
        return Mesh(positions, idx)
    }
}
