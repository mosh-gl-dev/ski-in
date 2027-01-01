package app.skiin.map3d.avatar

import app.skiin.core.avatar.Age
import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.Lens
import app.skiin.core.avatar.Skin
import app.skiin.core.avatar.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class SkierMeshTest {
    private fun slots(m: SkierMesh) = (0 until m.vertices.size / SkierMesh.STRIDE).map { m.vertices[it * 7 + 6].toInt() }.toSet()

    @Test fun everyFigureIsAWholeSmallMesh() {
        for (who in Who.entries) for (age in Age.entries) {
            val m = SkierMesh(who, age)
            val n = m.vertices.size / SkierMesh.STRIDE
            assertTrue("$who $age: $n vertices", n in 1000..20_000)
            assertEquals(0, m.indices.size % 3)
            assertTrue(m.indices.all { it.toInt() and 0xffff < n })
            for (i in 0 until n) {
                val nx = m.vertices[i * 7 + 3]; val ny = m.vertices[i * 7 + 4]; val nz = m.vertices[i * 7 + 5]
                assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-3f)
            }
            // cheap: a few thousand triangles
            assertTrue(m.indices.size / 3 < 12_000)
        }
    }

    @Test fun itStandsOnTheSnowAndIsOneAdultTall() {
        val m = SkierMesh(Who.Man, Age.Adult)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in 0 until m.vertices.size / 7) {
            lo = minOf(lo, m.vertices[i * 7 + 2]); hi = maxOf(hi, m.vertices[i * 7 + 2])
        }
        assertTrue("lowest $lo", lo >= -1e-4f && lo < 0.01f)
        assertEquals(1f, hi, 0.03f)
        assertEquals(hi, m.top, 1e-4f)
    }

    @Test fun aChildIsSeventyPercentAndItsHeadOneHundredTwenty() {
        val adult = SkierMesh(Who.Man, Age.Adult)
        val child = SkierMesh(Who.Man, Age.Child)
        assertEquals(0.70f, child.neckZ / adult.neckZ, 1e-4f)
        assertEquals(1.20f, child.headRadii[0] / adult.headRadii[0], 1e-4f)
        val teen = SkierMesh(Who.Man, Age.Teen)
        assertEquals(0.86f, teen.neckZ / adult.neckZ, 1e-4f)
        assertEquals(1.08f, teen.headRadii[2] / adult.headRadii[2], 1e-4f)
    }

    @Test fun onTheScreenTooAsTheSpecMeasuresIt() {
        // spec 05: body 68-72 % of the adult's, head 118-122 %, measured on screenshots; the camera is the same
        val cam = SkierCamera().apply { set(0f, 1.1) }
        val p = FloatArray(3)
        fun screenY(x: Float, y: Float, z: Float): Float { cam.project(x, y, z, p); return p[1] }
        fun bodyH(m: SkierMesh) = screenY(0f, 0f, m.neckZ) - screenY(0f, 0f, 0f)
        fun headH(m: SkierMesh) = screenY(0f, m.headCentre[1], m.top) - screenY(0f, m.headCentre[1], m.headCentre[2] - m.headRadii[2])
        val adult = SkierMesh(Who.Woman, Age.Adult)
        val child = SkierMesh(Who.Woman, Age.Child)
        val body = bodyH(child) / bodyH(adult)
        val head = headH(child) / headH(adult)
        assertTrue("body $body", body in 0.68f..0.72f)
        assertTrue("head $head", head in 1.18f..1.22f)
    }

    @Test fun onlyAWomanHasHair() {
        assertTrue(Slot.HAIR in slots(SkierMesh(Who.Woman, Age.Adult)))
        assertFalse(Slot.HAIR in slots(SkierMesh(Who.Man, Age.Adult)))
        assertTrue(slots(SkierMesh(Who.Man, Age.Adult)).containsAll(listOf(Slot.JACKET, Slot.PANTS, Slot.GLOVES, Slot.SKIS, Slot.HEAD, Slot.SHADOW)))
    }

    @Test fun theShadowComesFirst() {
        val m = SkierMesh(Who.Man, Age.Adult)
        for (k in 0 until m.shadowCount) assertEquals(Slot.SHADOW, m.vertices[m.indices[k] * 7 + 6].toInt())
        assertTrue(m.vertices[m.indices[m.shadowCount] * 7 + 6].toInt() != Slot.SHADOW)
    }

    @Test fun theHeadIsHelmetFaceAndGoggles() {
        val a = Avatar(lens = Lens.Silver, skin = Skin.Tan)
        val p = SkierPaint(a)
        fun dir(fDeg: Double, t: Float): FloatArray {
            val q = sqrt(1 - t * t)
            return floatArrayOf((q * kotlin.math.sin(Math.toRadians(fDeg))).toFloat(), (q * kotlin.math.cos(Math.toRadians(fDeg))).toFloat(), t)
        }
        fun at(f: Double, t: Float) = dir(f, t).let { p.head(it[0], it[1], it[2]) }
        assertTrue(at(0.0, 0.1f).contentEquals(p.lens))           // straight ahead at the eyes
        assertTrue(at(0.0, -0.4f).contentEquals(p.skin))          // the nose and chin
        assertTrue(at(180.0, 0.6f).contentEquals(p.helmet))       // the back of the head
        assertTrue(at(180.0, 0.1f).contentEquals(p.frame))        // the strap round the back
    }

    @Test fun theFlatFigureHasEveryTriangle() {
        val a = Avatar()
        val flat = SkierFlat(a, 35f, 360, 320)
        val m = SkierMesh(a.who, a.age)
        assertEquals(m.indices.size * 2, flat.xy.size)
        assertEquals(m.indices.size, flat.colours.size)
        // the figure lies inside the view
        val xs = flat.xy.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = flat.xy.filterIndexed { i, _ -> i % 2 == 1 }
        assertTrue("x ${xs.min()}..${xs.max()}", xs.min() > 0f && xs.max() < 360f)
        assertTrue("y ${ys.min()}..${ys.max()}", ys.min() > 0f && ys.max() < 320f)
        // the jacket is seen in its colour, lit or shaded
        assertTrue(flat.colours.any { abs(((it ushr 16) and 255) - 0x22) < 20 && abs((it and 255) - 0xDB) < 60 })
    }

    @Test fun theShadersHaveNoHoles() {
        for ((_, vs, fs) in AvatarShaders.ALL) {
            assertTrue(vs.startsWith("#version 300 es"))
            assertTrue(fs.startsWith("#version 300 es"))
            assertFalse(fs.contains("NaN") || fs.contains("Infinity") || fs.contains("$"))
        }
    }

    /**
     * Not a test of behaviour: writes the shaders for the headless browser check (GLSL ES 3.00 in WebGL2), when
     * `-Pmap3dExport=<folder>` is given.
     */
    @Test fun exportShaders() {
        val dir = System.getProperty("map3d.export").orEmpty()
        assumeTrue("no -Pmap3dExport folder given", dir.isNotEmpty())
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        val body = AvatarShaders.ALL.joinToString(",\n") { (n, v, f) -> "$n: [${js(v)}, ${js(f)}]" }
        File(dir).mkdirs()
        File(dir, "avatar_shaders.js").writeText("window.AVATAR_SHADERS = {\n$body\n};\n")
    }
}
