package app.skiin.map3d

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Chooses, for one frame, which terrain chunks are in view and how fine each is drawn: the coarsest level whose
 * height error stays under [Map3dRules.LOD_ERROR_PX], and never triangles smaller than
 * [Map3dRules.LOD_MIN_TRIANGLE_PX] (those are what a phone GPU pays for under MSAA).
 * One instance per renderer; [select] allocates nothing.
 */
class TerrainLod(private val mesh: TerrainMesh) {
    /** After [select]: chunk index and level of the first [count] entries. */
    val chunk = IntArray(mesh.chunkCount)
    val level = IntArray(mesh.chunkCount)
    var count = 0; private set
    var triangles = 0; private set
    private val planes = FloatArray(24)
    private val near = FloatArray(mesh.chunkCount)

    fun select(f: FrameState) {
        extractPlanes(f.vp)
        val size = mesh.quads * mesh.ground.step
        val pxPerMetreAtOne = 1f / f.metresPerPixelAtOne
        count = 0
        triangles = 0
        for (c in 0 until mesh.chunkCount) {
            val x0 = mesh.chunkX0(c).toFloat()
            val y0 = mesh.chunkY0(c).toFloat()
            val z0 = mesh.chunkMinZ[c]
            val z1 = mesh.chunkMaxZ[c]
            if (!visible(x0, y0, z0, x0 + size, y0 + size, z1)) continue
            val dx = max(max(x0 - f.eye[0], f.eye[0] - (x0 + size)), 0f)
            val dy = max(max(y0 - f.eye[1], f.eye[1] - (y0 + size)), 0f)
            val dz = max(max(z0 - f.eye[2], f.eye[2] - z1), 0f)
            val dist = max(sqrt(dx * dx + dy * dy + dz * dz), 1f)
            val pxPerMetre = pxPerMetreAtOne / dist
            var l = mesh.levels - 1
            while (l > 0 && mesh.error[c * mesh.levels + l] * pxPerMetre > Map3dRules.LOD_ERROR_PX) l--
            // ground seen at a flat angle is squeezed on screen: its triangles are as much smaller
            val above = max(f.eye[2] - (z0 + z1) / 2f, 0f)
            val squeeze = sqrt(max(above / dist, Map3dRules.LOD_SQUEEZE_MIN))
            while (l < mesh.levels - 1 && mesh.strideOf(l) * mesh.ground.step * pxPerMetre * squeeze < Map3dRules.LOD_MIN_TRIANGLE_PX) l++
            // kept in order, nearest first: what is drawn first hides what is behind it, and the GPU skips the
            // pixels of the hidden ground (and of the deep skirts) before it has to colour them
            var at = count
            while (at > 0 && near[at - 1] > dist) {
                near[at] = near[at - 1]; chunk[at] = chunk[at - 1]; level[at] = level[at - 1]
                at--
            }
            near[at] = dist
            chunk[at] = c
            level[at] = l
            count++
            triangles += mesh.trianglesAt(l)
        }
    }

    /**
     * How far the skirt of a chunk drawn at [lvl] hangs down: enough to cover the crack to a neighbour drawn at
     * any level. Along the shared border both chunks have the same fine heights, so this chunk's border is at most
     * its own error at [lvl] away from them and the neighbour's at most this chunk's worst error.
     */
    fun skirtDepth(c: Int, lvl: Int): Float =
        Map3dRules.SKIRT_SPARE_M + mesh.error[c * mesh.levels + lvl] + mesh.worstError[c]

    private fun extractPlanes(m: FloatArray) {
        // rows of the matrix: clip.x = r0 . p, ...; a point is inside when -w <= x, y, z <= w
        for (k in 0 until 6) {
            val row = k / 2
            val sign = if (k % 2 == 0) 1f else -1f
            for (c in 0..3) planes[k * 4 + c] = m[c * 4 + 3] + sign * m[c * 4 + row]
        }
    }

    private fun visible(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): Boolean {
        for (k in 0 until 6) {
            val a = planes[k * 4]; val b = planes[k * 4 + 1]; val c = planes[k * 4 + 2]; val d = planes[k * 4 + 3]
            // the corner of the box farthest along the plane normal
            val v = a * (if (a > 0) x1 else x0) + b * (if (b > 0) y1 else y0) + c * (if (c > 0) z1 else z0) + d
            if (v < 0f) return false
        }
        return true
    }
}
