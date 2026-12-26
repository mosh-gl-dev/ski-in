package app.skiin.map3d

import kotlin.math.floor

/**
 * The repeating noise the ground shader details the mountain with: four independent fields (one per colour
 * channel) of smooth noise in three octaves, [side] x [side] texels, RGBA bytes. It repeats without a seam, so
 * the shader can lay it over the ground at any size.
 */
class Noise(val side: Int = Map3dRules.NOISE_SIDE) {
    val rgba = ByteArray(side * side * 4)

    init {
        require(side >= 16 && Integer.bitCount(side) == 1) { "the noise side must be a power of two" }
        for (ch in 0 until 4) {
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            val v = FloatArray(side * side)
            for (y in 0 until side) for (x in 0 until side) {
                var s = 0f
                var weight = 1f
                var cells = FIRST_CELLS
                for (o in 0 until OCTAVES) {
                    s += weight * value(x.toFloat() * cells / side, y.toFloat() * cells / side, cells, ch * 31 + o * 7)
                    weight *= 0.5f
                    cells *= 2
                }
                v[y * side + x] = s
                if (s < lo) lo = s
                if (s > hi) hi = s
            }
            // stretched to the whole range of a byte, so the middle is 0.5 and the shader gets all the contrast
            for (k in v.indices) rgba[k * 4 + ch] = ((v[k] - lo) / (hi - lo) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }

    /** Smooth noise on a lattice of [cells] x [cells] that wraps round. */
    private fun value(x: Float, y: Float, cells: Int, seed: Int): Float {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        var fx = x - x0
        var fy = y - y0
        fx = fx * fx * (3f - 2f * fx)
        fy = fy * fy * (3f - 2f * fy)
        val a = hash(x0 % cells, y0 % cells, seed)
        val b = hash((x0 + 1) % cells, y0 % cells, seed)
        val c = hash(x0 % cells, (y0 + 1) % cells, seed)
        val d = hash((x0 + 1) % cells, (y0 + 1) % cells, seed)
        return a + (b - a) * fx + (c - a + (a - b + d - c) * fx) * fy
    }

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 362437
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    private companion object {
        const val FIRST_CELLS = 8
        const val OCTAVES = 3
    }
}
