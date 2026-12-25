package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.HeightsError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class GroundTest {
    private val grid = Fixtures.hills
    private val ground = Ground.around(grid, Fixtures.toyDoc.bounds)
    private val mesh = TerrainMesh(ground)

    @Test fun heightFileIsReadAndRefused() {
        assertEquals(121, grid.nx)
        // the smooth surface passes through every node of the file
        for (j in 0 until grid.ny step 7) for (i in 0 until grid.nx step 5) {
            assertEquals(grid.node(i, j), grid.smooth(grid.e0 + i * 100.0, grid.n0 + j * 100.0), 1e-3f)
        }
        assertThrows(HeightsError::class.java) { Heights.parse("{") }
        assertThrows(HeightsError::class.java) { Heights.parse("""{"heights":"other/2"}""") }
        assertThrows(HeightsError::class.java) {
            Heights.parse("""{"heights":"sitedoc-heights/1","step_m":100,"e0":0,"n0":0,"nx":3,"ny":3,"i16le_b64":"AAAA"}""")
        }
    }

    @Test fun groundCoversTheSiteInWholeChunks() {
        val b = Fixtures.toyDoc.bounds
        val chunk = Map3dRules.CHUNK_QUADS * Map3dRules.FINE_STEP_M
        assertTrue(ground.x0 <= b[0] - Map3dRules.GROUND_MARGIN_M && ground.x1 >= b[2] + Map3dRules.GROUND_MARGIN_M)
        assertTrue(ground.y0 <= b[1] - Map3dRules.GROUND_MARGIN_M && ground.y1 >= b[3] + Map3dRules.GROUND_MARGIN_M)
        assertEquals(b[0] - Map3dRules.GROUND_MARGIN_M, ground.shown[0]); assertEquals(b[3] + Map3dRules.GROUND_MARGIN_M, ground.shown[3])
        // beyond what is shown the heights repeat the edge
        assertEquals(ground.heightAt(ground.shown[0].toDouble(), 0.0), ground.heightAt(ground.x0.toDouble(), 0.0), 0f)
        assertEquals(0, Math.floorMod(ground.x0, chunk)); assertEquals(0, (ground.x1 - ground.x0) % chunk)
        assertEquals(0, Math.floorMod(ground.y0, chunk)); assertEquals(0, (ground.y1 - ground.y0) % chunk)
        assertTrue(ground.z.all { it.isFinite() })
    }

    @Test fun heightAtIsTheDrawnTriangles() {
        val s = ground.step
        for (j in 3 until ground.rows step 11) for (i in 2 until ground.cols step 13) {
            val x = (ground.x0 + i * s).toDouble()
            val y = (ground.y0 + j * s).toDouble()
            assertEquals(ground.node(i, j), ground.heightAt(x, y), 1e-3f)
            // the middle of a quad lies on its diagonal: half way between the east and the north corner
            assertEquals((ground.node(i + 1, j) + ground.node(i, j + 1)) / 2f, ground.heightAt(x + s / 2.0, y + s / 2.0), 1e-3f)
            // and a point in the south-west triangle is flat between its three corners
            val z = ground.node(i, j) + 0.25f * (ground.node(i + 1, j) - ground.node(i, j)) + 0.5f * (ground.node(i, j + 1) - ground.node(i, j))
            assertEquals(z, ground.heightAt(x + s * 0.25, y + s * 0.5), 1e-3f)
        }
        // outside the rectangle the edge repeats, nothing blows up
        assertTrue(ground.heightAt(1e7, -1e7).isFinite())
    }

    @Test fun meshCounts() {
        val q = Map3dRules.CHUNK_QUADS
        assertEquals((q + 1) * (q + 1) + 4 * (q + 1), mesh.vertsPerChunk)
        assertEquals(ground.cols / q * (ground.rows / q), mesh.chunkCount)
        assertEquals(mesh.chunkCount * mesh.vertsPerChunk, mesh.z.size)
        assertEquals(mesh.vertsPerChunk * 4, mesh.gridAttr.size)
        assertEquals(7, mesh.levels)
        var total = 0
        for (l in 0 until mesh.levels) {
            val n = q / mesh.strideOf(l)
            // two triangles per quad, and two per border quad of the skirt on each of the four sides
            assertEquals("level $l", (n * n * 2 + 4 * n * 2) * 3, mesh.levelCount[l])
            assertEquals(total, mesh.levelOffset[l])
            total += mesh.levelCount[l]
        }
        assertEquals(total, mesh.indices.size)
        assertTrue(mesh.indices.all { it >= 0 && it < mesh.vertsPerChunk })
        assertTrue(mesh.z.all { it.isFinite() })
        assertTrue(mesh.texture.all { it.isFinite() })
        assertEquals((ground.cols + 1) * (ground.rows + 1) * 4, mesh.texture.size)
    }

    @Test fun everyLevelUsesTheSameSurfaceAndTheSameDiagonal() {
        val q = Map3dRules.CHUNK_QUADS
        val side = q + 1
        for (l in 0 until mesh.levels) {
            val s = mesh.strideOf(l)
            var k = mesh.levelOffset[l]
            // the first two triangles of a level are its south-west quad
            val t = IntArray(6) { mesh.indices[k++].toInt() }
            assertEquals(listOf(0, s, s * side, s, s * side + s, s * side), t.toList())
        }
        // grid attribute: i, j and the skirt flag
        assertEquals(5, mesh.gridAttr[(2 * side + 5) * 4].toInt())
        assertEquals(2, mesh.gridAttr[(2 * side + 5) * 4 + 1].toInt())
        assertEquals(0, mesh.gridAttr[(2 * side + 5) * 4 + 2].toInt())
        assertEquals(1, mesh.gridAttr[(side * side + 3) * 4 + 2].toInt())
    }

    @Test fun chunksMeetWithoutASeam() {
        val q = Map3dRules.CHUNK_QUADS
        val side = q + 1
        for (c in 0 until mesh.chunkCount) {
            if (c % mesh.chunksX == mesh.chunksX - 1) continue
            for (j in 0..q) {
                assertEquals(mesh.z[c * mesh.vertsPerChunk + j * side + q], mesh.z[(c + 1) * mesh.vertsPerChunk + j * side], 0f)
            }
        }
        // a skirt vertex starts at the height of the border vertex it copies
        assertEquals(mesh.z[7], mesh.z[side * side + 7], 0f)
    }

    /**
     * Two neighbours drawn at different levels leave a crack along their border; the skirt of the higher one must
     * reach down past it. Checked for every pair of neighbours and every pair of levels.
     */
    private fun skirts(m: TerrainMesh, name: String) {
        val q = m.quads
        val side = q + 1
        val lod = TerrainLod(m)
        // the border polyline of a chunk drawn at level l, at every fine node of the border
        fun border(z: FloatArray, l: Int): FloatArray {
            val s = m.strideOf(l)
            return FloatArray(side) { k ->
                val a = (k / s * s).coerceAtMost(q - s)
                z[a] + (z[a + s] - z[a]) * (k - a) / s
            }
        }
        var pairs = 0; var widest = 0f; var oldOpen = 0; var oldWorst = 0f
        fun check(a: Int, b: Int, fine: FloatArray) {
            for (la in 0 until m.levels) for (lb in 0 until m.levels) {
                val za = border(fine, la); val zb = border(fine, lb)
                var gap = 0f
                for (k in 0..q) gap = maxOf(gap, za[k] - zb[k]) // where a is the higher one, a's skirt must cover
                pairs++
                widest = maxOf(widest, gap)
                assertTrue("$name chunk $a at $la beside $b at $lb: crack $gap m, skirt ${lod.skirtDepth(a, la)} m", lod.skirtDepth(a, la) >= gap)
                // what the skirt was before the review: 4 m and the coarsest error, a quarter of it at the finest level
                val coarsest = m.error[a * m.levels + m.levels - 1]
                val old = 4f + if (la == 0) 0.25f * coarsest else coarsest
                if (old < gap) { oldOpen++; oldWorst = maxOf(oldWorst, gap - old) }
            }
        }
        for (c in 0 until m.chunkCount) {
            val base = c * m.vertsPerChunk
            if (c % m.chunksX != m.chunksX - 1) {
                val east = FloatArray(side) { m.z[base + it * side + q] }
                check(c, c + 1, east); check(c + 1, c, east)
            }
            if (c / m.chunksX != m.chunksY - 1) {
                val north = FloatArray(side) { m.z[base + q * side + it] }
                check(c, c + m.chunksX, north); check(c + m.chunksX, c, north)
            }
        }
        Fixtures.report("$name skirts: %d neighbour and level pairs, widest crack %.1f m, all covered; the skirt before the review left %d of them open, by up to %.1f m".format(pairs, widest, oldOpen, oldWorst))
        assertTrue(pairs > 0)
    }

    @Test fun skirtsCoverEveryCrackOnTheToyHills() = skirts(mesh, "toy")

    @Test fun skirtsCoverEveryCrackOnIschgl() {
        val (doc, heights) = Fixtures.ischgl ?: return
        skirts(TerrainMesh(Ground.around(heights, doc.bounds)), "ischgl")
    }

    @Test fun aSiteTooWideForTheTextureGetsACoarserGrid() {
        // 60 km of lines: 2,400 fine quads of 25 m would need a texture wider than OpenGL ES 3.0 promises
        val g = Ground.around(grid, intArrayOf(-30_000, -2_000, 30_000, 2_000))
        assertEquals(2 * Map3dRules.FINE_STEP_M, g.step)
        assertTrue(g.cols <= Map3dRules.MAX_GROUND_QUADS && g.rows <= Map3dRules.MAX_GROUND_QUADS)
        assertEquals(0, g.cols % Map3dRules.CHUNK_QUADS); assertEquals(0, g.rows % Map3dRules.CHUNK_QUADS)
        assertTrue(g.x0 <= -30_000 - Map3dRules.GROUND_MARGIN_M && g.x1 >= 30_000 + Map3dRules.GROUND_MARGIN_M)
        assertTrue(g.z.all { it.isFinite() })
        // the usual site keeps the usual step
        assertEquals(Map3dRules.FINE_STEP_M, ground.step)
    }

    @Test fun errorsOfTheLevels() {
        for (c in 0 until mesh.chunkCount) {
            assertEquals(0f, mesh.error[c * mesh.levels], 0f)
            for (l in 1 until mesh.levels) assertTrue(mesh.error[c * mesh.levels + l] <= mesh.worstError[c])
            // the hills are not flat anywhere: one triangle pair per 1,600 m chunk is metres off
            assertTrue(mesh.error[c * mesh.levels + mesh.levels - 1] > 1f)
        }
        // a tilted plane has no error at any level
        val flat = Heights("", 100, -6000, -6000, 121, 121, ShortArray(121 * 121) { (it % 121 * 3 + it / 121 * 2).toShort() })
        val m = TerrainMesh(Ground(flat, -3200, -3200, 256, 256, 25))
        assertTrue(m.error.all { it < 0.01f })
    }

    @Test fun normalsAreExactOnAPlaneAndSmoothOnHills() {
        // z = 0.03 x + 0.02 y: the slope texture must say exactly that away from the border
        val flat = Heights("", 100, -6000, -6000, 121, 121, ShortArray(121 * 121) { (it % 121 * 3 + it / 121 * 2).toShort() })
        val g = Ground(flat, -3200, -3200, 256, 256, 25)
        val m = TerrainMesh(g)
        val o = ((m.texH / 2) * m.texW + m.texW / 2) * 4
        assertEquals(0.03f, m.texture[o], 1e-4f)
        assertEquals(0.02f, m.texture[o + 1], 1e-4f)
        assertEquals(0f, m.texture[o + 3], 1e-3f) // no hollow on a plane

        // on the hills: unit normals that turn only a little from one texel to the next (no facets of 100 m cells)
        var worst = 0.0
        var worstAcrossCell = 0.0
        fun normal(i: Int, j: Int): DoubleArray {
            val k = (j * mesh.texW + i) * 4
            val nx = -mesh.texture[k].toDouble(); val ny = -mesh.texture[k + 1].toDouble()
            val l = sqrt(nx * nx + ny * ny + 1.0)
            return doubleArrayOf(nx / l, ny / l, 1.0 / l)
        }
        for (j in 0 until mesh.texH) for (i in 0 until mesh.texW - 1) {
            if (!shown(ground, i, j)) continue
            val a = normal(i, j); val b = normal(i + 1, j)
            assertEquals(1.0, a[0] * a[0] + a[1] * a[1] + a[2] * a[2], 1e-9)
            assertTrue(a[2] > 0.0)
            val turn = Math.toDegrees(Math.acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1.0, 1.0)))
            worst = maxOf(worst, turn)
            // texel pairs that straddle a node line of the 100 m grid: a faceted surface would jump exactly there
            if (Math.floorMod(ground.x0 + (i + 1) * ground.step, 100) == 0 || Math.floorMod(ground.x0 + i * ground.step, 100) == 0) {
                worstAcrossCell = maxOf(worstAcrossCell, turn)
            }
        }
        Fixtures.report("hills: largest turn of the normal between neighbouring texels %.2f deg (across 100 m cell lines %.2f)".format(worst, worstAcrossCell))
        assertTrue("normal turns $worst deg", worst < 6.0)
    }

    /** Texel (i, j) and its east neighbour both lie well inside the part of the ground that is shown. */
    private fun shown(g: Ground, i: Int, j: Int): Boolean {
        val x = g.x0 + i * g.step
        val y = g.y0 + j * g.step
        return x - 50 > g.shown[0] && x + 75 < g.shown[2] && y - 50 > g.shown[1] && y + 50 < g.shown[3]
    }

    @Test fun realIschglGround() {
        val (doc, heights) = Fixtures.ischgl ?: return
        val g = Ground.around(heights, doc.bounds)
        val m = TerrainMesh(g)
        assertTrue(m.z.all { it.isFinite() } && m.texture.all { it.isFinite() })
        var worst = 0.0
        for (j in 0 until m.texH) for (i in 0 until m.texW - 1) {
            if (!shown(g, i, j)) continue
            val k = (j * m.texW + i) * 4
            val ax = -m.texture[k].toDouble(); val ay = -m.texture[k + 1].toDouble()
            val bx = -m.texture[k + 4].toDouble(); val by = -m.texture[k + 5].toDouble()
            val la = sqrt(ax * ax + ay * ay + 1); val lb = sqrt(bx * bx + by * by + 1)
            worst = maxOf(worst, Math.toDegrees(Math.acos(((ax * bx + ay * by + 1) / (la * lb)).coerceIn(-1.0, 1.0))))
        }
        var maxErr = 0f
        for (c in 0 until m.chunkCount) maxErr = maxOf(maxErr, abs(m.error[c * m.levels + m.levels - 1]))
        Fixtures.report(
            "ischgl ground: %d x %d fine quads from (%d, %d), heights %.0f..%.0f m, %d chunks, %d vertices, texture %d x %d".format(
                g.cols, g.rows, g.x0, g.y0, g.minZ, g.maxZ, m.chunkCount, m.z.size, m.texW, m.texH,
            ),
        )
        Fixtures.report("ischgl ground: largest turn of the normal between neighbouring 25 m texels %.2f deg; coarsest level error up to %.0f m".format(worst, maxErr))
        assertTrue("normal turns $worst deg", worst < 25.0)
    }
}
