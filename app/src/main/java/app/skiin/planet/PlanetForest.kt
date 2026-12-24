package app.skiin.planet

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The real forests of the sites. The bake holds only how wooded every 50 m of a site is (measured from a
 * satellite); the trees are planted here, in squares of 800 m, when the camera comes near them, always the
 * same ones in the same places. Deep in a wood they stand in clumps of five, at its edges one by one. A
 * square far from the eye shows half of its clumps, or a quarter, that much bigger.
 */
internal class PlanetForest(private val planet: Planet, private val models: PlanetModels) {
    private class Square(val site: Int, val ci: Int, val cj: Int, val x: Float, val y: Float, val z: Float) {
        val far = sqrt(x * x + y * y + z * z)
        /** Its place in the buffer, -1 while it is not planted. */
        var slot = -1
    }

    private val squares: Array<List<Square>>
    private val clump = models.first["treeClump"] ?: -1
    private val clumpN = models.count["treeClump"] ?: 0
    private val tree = models.first["conifer"] ?: -1
    private val treeN = models.count["conifer"] ?: 0

    // squares that are planted, by slot of the buffer; the one not seen for the longest gives its place up
    private val owner = arrayOfNulls<Square>(SLOTS)
    private val seenAt = IntArray(SLOTS) { -1 }
    private val bornAt = FloatArray(SLOTS)
    private var oldest = 0
    private val clumps = IntArray(SLOTS); private val half = IntArray(SLOTS); private val coarse = IntArray(SLOTS); private val singles = IntArray(SLOTS)
    private var frame = 0
    private var vbo = 0
    private val buf = ByteBuffer.allocateDirect(MAX * BYTES).order(ByteOrder.nativeOrder())
    private val u = FloatArray(3)
    /** Squares in sight that are still bare: the screen has to be drawn again soon. */
    var waiting = false
        private set

    init {
        squares = Array(planet.sites.size) { s ->
            val w = planet.sites[s].wood
            if (w == null) emptyList() else {
                val out = ArrayList<Square>()
                val site = planet.sites[s]
                for (cj in 0 until (w.ny + SIDE - 1) / SIDE) for (ci in 0 until (w.nx + SIDE - 1) / SIDE) {
                    var any = 0
                    for (j in cj * SIDE until min(w.ny, (cj + 1) * SIDE)) for (i in ci * SIDE until min(w.nx, (ci + 1) * SIDE)) if (w.at(i, j) > 40) any++
                    if (any < 3) continue
                    at(site, w.x0 + (ci + 0.5f) * SIDE * w.cell, w.y0 + (cj + 0.5f) * SIDE * w.cell)
                    val r = planet.radiusKm + planet.heightKm(u[0], u[1], u[2])
                    out.add(Square(s, ci, cj, u[0] * r, u[1] * r, u[2] * r))
                }
                out
            }
        }
    }

    /** A place of a site's own plane (km east, km north) as a direction from the middle of the planet. */
    private fun at(site: PlanetSite, x: Float, y: Float) {
        val d = sqrt(x * x + y * y)
        val a = d / planet.radiusKm
        val k = if (d > 1e-6f) sin(a) / d else 1f / planet.radiusKm
        val c = site.centre; val e = site.east; val n = site.north
        val ca = cos(a)
        for (i in 0..2) u[i] = c[i] * ca + (e[i] * x + n[i] * y) * k
        norm3(u)
    }

    fun onSurfaceCreated() {
        val b = IntArray(1); GLES30.glGenBuffers(1, b, 0); vbo = b[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, SLOTS * MAX * BYTES, null, GLES30.GL_DYNAMIC_DRAW)
        for (q in owner) q?.slot = -1
        owner.fill(null); seenAt.fill(-1)
    }

    private fun hash(a: Int, b: Int, c: Int): Int {
        var h = a * 374761393 + b * 668265263 + c * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    private fun plant(x: Float, y: Float, site: PlanetSite, size: Float, h: Int) {
        at(site, x, y)
        val r = planet.radiusKm + planet.heightKm(u[0], u[1], u[2]) - 0.0006f
        val turn = (h ushr 8 and 255) / 255f * 6.283f
        buf.putFloat(u[0] * r).putFloat(u[1] * r).putFloat(u[2] * r).putFloat(size * (0.78f + 0.46f * (h ushr 16 and 255) / 255f))
        buf.putFloat(cos(turn)).putFloat(sin(turn)).putInt(0)
    }

    private fun grow(q: Square, slot: Int, time: Float) {
        val site = planet.sites[q.site]; val w = site.wood!!
        buf.clear()
        var n = 0
        // one clump of every four (which one is left to chance, or the far woods would stand in rows) comes
        // first, then the one across from it, then the rest
        for (pass in 0..2) {
            for (j in q.cj * SIDE until min(w.ny, (q.cj + 1) * SIDE)) for (i in q.ci * SIDE until min(w.nx, (q.ci + 1) * SIDE)) {
                val turn = ((i and 1) or (j and 1 shl 1)) xor (hash(i shr 1, j shr 1, q.site + 3) and 3)
                if ((if (turn == 0) 0 else if (turn == 3) 1 else 2) != pass || w.at(i, j) < DEEP || n >= MAX) continue
                val h = hash(i, j, q.site)
                plant(w.x0 + (i + 0.5f + ((h and 15) - 7.5f) * 0.046f) * w.cell, w.y0 + (j + 0.5f + ((h ushr 4 and 15) - 7.5f) * 0.046f) * w.cell, site, 0.047f, h)
                n++
            }
            if (pass == 0) coarse[slot] = n else if (pass == 1) half[slot] = n
        }
        clumps[slot] = n
        for (j in q.cj * SIDE until min(w.ny, (q.cj + 1) * SIDE)) for (i in q.ci * SIDE until min(w.nx, (q.ci + 1) * SIDE)) {
            val t = w.at(i, j)
            if (t >= DEEP || t < 40) continue
            for (k in 0 until 4) {
                val h = hash(i * 4 + k, j, q.site + 7)
                if ((h and 255) > t || n >= MAX) continue
                plant(w.x0 + (i + (h ushr 4 and 63) / 64f) * w.cell, w.y0 + (j + (h ushr 10 and 63) / 64f) * w.cell, site, 0.027f, h * 31)
                n++
            }
        }
        singles[slot] = n - clumps[slot]
        bornAt[slot] = time
        buf.flip()
        if (n > 0) GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, slot * MAX * BYTES, n * BYTES, buf)
    }

    /**
     * Draws the trees of the sites in view with the program of the things (already in use, with its vertex
     * array bound). Returns how many. [setGrow] sets the size of what is drawn next; [kmPxAtOne] is how
     * many km a pixel is one km from the [eye].
     */
    fun draw(seen: IntArray, seenN: Int, eyeDir: FloatArray, eye: FloatArray, kmPxAtOne: Float, limb: Float, kmPx: Float, time: Float, setGrow: (Float) -> Unit, inFrustum: (Float, Float, Float, Float) -> Boolean): Int {
        waiting = false
        if (clump < 0 || tree < 0 || kmPx > KM_PX) return 0
        frame++
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val fade = 1f - smooth(KM_PX * 0.8f, KM_PX, kmPx)
        val until = System.nanoTime() + BUDGET_NS
        val over = cos(min(PI.toFloat(), limb + 0.9f / planet.radiusKm))
        var drawn = 0; var full = false
        for (s in 0 until seenN) for (q in squares[seen[s]]) {
            if (!inFrustum(q.x, q.y, q.z, 0.75f) || q.x * eyeDir[0] + q.y * eyeDir[1] + q.z * eyeDir[2] < over * q.far) continue
            // (how big a pixel is where this square stands, not where the camera looks)
            val there = max(0.05f, dist3(q, eye) - 0.5f) * kmPxAtOne
            if (there > KM_PX) continue
            var slot = q.slot
            if (slot < 0) {
                if (full) continue
                if (System.nanoTime() > until) {
                    waiting = true; continue
                }
                // the next place in the round whose wood is out of sight
                var old = Int.MAX_VALUE
                for (k in 0 until SLOTS) {
                    oldest = (oldest + 1) % SLOTS
                    if (seenAt[oldest] < frame - 1) {
                        old = seenAt[oldest]; slot = oldest; break
                    }
                }
                // (more woods in sight than places for them: what was drawn a moment ago stays)
                if (old >= frame - 1) {
                    full = true; continue
                }
                owner[slot]?.slot = -1
                owner[slot] = q; q.slot = slot
                grow(q, slot, time)
            }
            seenAt[slot] = frame
            val g = smooth(0f, 0.5f, max(0f, time - bornAt[slot])) * fade
            if (g < 1f && fade >= 1f) waiting = true
            val n = if (there > QUARTER_KM_PX) coarse[slot] else if (there > HALF_KM_PX) half[slot] else clumps[slot]
            setGrow(if (there > QUARTER_KM_PX) g * 1.75f else if (there > HALF_KM_PX) g * 1.3f else g)
            run(clump, clumpN, slot * MAX, n)
            drawn += n
            if (there < QUARTER_KM_PX && singles[slot] > 0) {
                setGrow(g)
                run(tree, treeN, slot * MAX + clumps[slot], singles[slot]); drawn += singles[slot]
            }
        }
        return drawn
    }

    private fun dist3(q: Square, eye: FloatArray): Float {
        val x = q.x - eye[0]; val y = q.y - eye[1]; val z = q.z - eye[2]
        return sqrt(x * x + y * y + z * z)
    }

    private fun run(first: Int, count: Int, from: Int, n: Int) {
        if (n <= 0) return
        val o = from * BYTES
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, BYTES, o)
        GLES30.glVertexAttribPointer(4, 2, GLES30.GL_FLOAT, false, BYTES, o + 16)
        GLES30.glVertexAttribPointer(5, 4, GLES30.GL_UNSIGNED_BYTE, true, BYTES, o + 24)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, first, count, n)
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private companion object {
        /** Cells of a square, a side. */
        const val SIDE = 16
        const val SLOTS = 560
        const val MAX = 420
        const val BYTES = 28
        const val DEEP = 190
        const val BUDGET_NS = 4_000_000L
        /** Farther than this the forest is the dark colour of the ground alone. */
        const val KM_PX = 0.0075f
        const val HALF_KM_PX = 0.0008f
        const val QUARTER_KM_PX = 0.0015f
    }
}

/** How wooded a site is: [nx] x [ny] cells of [cell] km from ([x0], [y0]) of its plane, 0..255 each. */
internal class PlanetWood(val x0: Float, val y0: Float, val cell: Float, val nx: Int, val ny: Int, private val bytes: ByteArray, private val off: Int) {
    fun at(i: Int, j: Int): Int = bytes[off + j * nx + i].toInt() and 0xff
}
