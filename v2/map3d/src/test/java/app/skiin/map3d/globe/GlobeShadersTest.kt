package app.skiin.map3d.globe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import kotlin.math.abs

/**
 * The globe's close-up detail: the noise cube repeats without a seam, the detail fades in with the zoom, and
 * the shader text is whole. With `-Pmap3dExport=<folder>` it also writes the globe's shaders and noise to
 * `globe_shaders.js` there, for compiling and drawing them in a WebGL2 browser on the PC.
 */
class GlobeShadersTest {
    private val n = GlobeNoise.SIZE
    private fun at(b: ByteArray, x: Int, y: Int, z: Int) = b[(z * n + y) * n + x].toInt() and 0xff

    @Test
    fun theNoiseRepeatsWithoutASeam() {
        val b = GlobeNoise.bytes()
        assertEquals(n * n * n, b.size)
        // across the wrap (last to first along each axis) no step bigger than inside the cube
        var inside = 0
        var wrap = 0
        for (k in 0 until n) for (j in 0 until n) {
            for (i in 0 until n - 1) inside = maxOf(inside, abs(at(b, i, j, k) - at(b, i + 1, j, k)))
            wrap = maxOf(wrap, abs(at(b, n - 1, j, k) - at(b, 0, j, k)), abs(at(b, j, n - 1, k) - at(b, j, 0, k)), abs(at(b, j, k, n - 1) - at(b, j, k, 0)))
        }
        assertTrue("wrap step $wrap, inside $inside", wrap <= inside)
        // the shader takes the middle as "no relief"
        val mean = b.sumOf { it.toInt() and 0xff } / b.size.toDouble()
        assertEquals(128.0, mean, 3.0)
        // the same bytes every run
        assertArrayEquals(b, GlobeNoise.make())
    }

    @Test
    fun theDetailFadesInWithTheZoom() {
        assertEquals(0f, GlobeLook.detail(1.0))
        assertEquals(0f, GlobeLook.detail(GlobeLook.DETAIL_FROM_ZOOM))
        assertEquals(1f, GlobeLook.detail(GlobeLook.DETAIL_FULL_ZOOM))
        assertEquals(1f, GlobeLook.detail(64.0))
        var last = -1f
        for (z in 1..64) {
            val d = GlobeLook.detail(z.toDouble())
            assertTrue(d >= last)
            last = d
        }
    }

    @Test
    fun theShadersAreWhole() {
        for (src in listOf(GlobeShaders.BALL_VS, GlobeShaders.BALL_FS, GlobeShaders.SKY_VS, GlobeShaders.SKY_FS)) {
            assertTrue(src.startsWith("#version 300 es"))
            assertFalse("an unfilled number", src.contains("\${"))
            assertFalse("a number written with a comma", Regex("\\d,\\d{4}").containsMatchIn(src))
        }
        for (u in listOf("uNoise", "uDetail", "uPicSize", "uPic", "uLight", "uOut", "uMvp")) {
            assertTrue(u, (GlobeShaders.BALL_VS + GlobeShaders.BALL_FS).contains(u))
        }
    }

    @Test
    fun export() {
        val dir = System.getProperty("map3d.export").orEmpty()
        if (dir.isEmpty()) return
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        val text = "window.GLOBE = {\n" +
            "ballVs: ${js(GlobeShaders.BALL_VS)},\nballFs: ${js(GlobeShaders.BALL_FS)},\n" +
            "skyVs: ${js(GlobeShaders.SKY_VS)},\nskyFs: ${js(GlobeShaders.SKY_FS)},\n" +
            "noiseSize: ${GlobeNoise.SIZE},\nnoise: \"${Base64.getEncoder().encodeToString(GlobeNoise.bytes())}\",\n" +
            "detailFrom: ${GlobeLook.DETAIL_FROM_ZOOM}, detailFull: ${GlobeLook.DETAIL_FULL_ZOOM}\n};\n"
        File(dir).mkdirs()
        File(dir, "globe_shaders.js").writeText(text)
    }
}
