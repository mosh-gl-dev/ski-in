package app.skiin.map3d.globe

import kotlin.math.abs
import kotlin.math.floor

/**
 * The made-up relief of the globe's close look: value noise of a few octaves in a small cube that repeats every way
 * without a seam, made at start instead of shipped as a picture. Read in 3D at the point of the ball, it has no
 * stretch and no seam anywhere on the Earth. One byte a texel, the mean at 128, x fastest, then y, then z.
 * Plain maths: no Android, so a test and the WebGL check can make the same bytes.
 */
internal object GlobeNoise {
    /** Texels along each side (256 KB in all). Every octave's period divides it, so the cube repeats. */
    const val SIZE = 64

    /** The octaves' periods in texels, coarse to fine, and how much each finer one weighs against the one before. */
    private val PERIODS = intArrayOf(16, 8, 4)
    private const val GAIN = 0.5f

    /**
     * The cube, made once per process (a quarter of a million texels, three octaves: too slow to redo on every opening
     * of the globe). Read only: the same array is handed out every time.
     */
    fun bytes(): ByteArray = made

    private val made: ByteArray by lazy { make() }

    /** A new cube; [bytes] keeps one. */
    internal fun make(): ByteArray {
        val n = SIZE
        val acc = FloatArray(n * n * n)
        var amp = 1f
        for (period in PERIODS) {
            val cells = n / period
            val lattice = FloatArray(cells * cells * cells) { hash(it, period) }
            fun at(x: Int, y: Int, z: Int) = lattice[(z % cells * cells + y % cells) * cells + x % cells]
            for (z in 0 until n) {
                val fz = z.toFloat() / period
                val iz = floor(fz).toInt()
                val tz = smooth(fz - iz)
                for (y in 0 until n) {
                    val fy = y.toFloat() / period
                    val iy = floor(fy).toInt()
                    val ty = smooth(fy - iy)
                    for (x in 0 until n) {
                        val fx = x.toFloat() / period
                        val ix = floor(fx).toInt()
                        val tx = smooth(fx - ix)
                        val c00 = lerp(at(ix, iy, iz), at(ix + 1, iy, iz), tx)
                        val c10 = lerp(at(ix, iy + 1, iz), at(ix + 1, iy + 1, iz), tx)
                        val c01 = lerp(at(ix, iy, iz + 1), at(ix + 1, iy, iz + 1), tx)
                        val c11 = lerp(at(ix, iy + 1, iz + 1), at(ix + 1, iy + 1, iz + 1), tx)
                        acc[(z * n + y) * n + x] += amp * lerp(lerp(c00, c10, ty), lerp(c01, c11, ty), tz)
                    }
                }
            }
            amp *= GAIN
        }
        // centred on 128 and stretched so the farthest texel just fits: the shader takes 0.5 as "no relief"
        val mean = acc.average().toFloat()
        val reach = acc.maxOf { abs(it - mean) }.coerceAtLeast(1e-6f)
        return ByteArray(acc.size) { i -> (128f + 127f * (acc[i] - mean) / reach).toInt().coerceIn(0, 255).toByte() }
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** A fixed pseudo-random value in 0..1 for lattice point [i] of the octave of [period]: the same bytes every run. */
    private fun hash(i: Int, period: Int): Float {
        var h = i * 0x27d4eb2d + period * 0x165667b1
        h = (h xor (h ushr 15)) * 0x2c1b3c6d
        h = (h xor (h ushr 12)) * 0x297a2d39
        h = h xor (h ushr 15)
        return (h ushr 8) / 16777216f
    }
}
