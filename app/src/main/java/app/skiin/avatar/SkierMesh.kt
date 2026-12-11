package app.skiin.avatar

import android.opengl.Matrix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Procedural geometry of the chunky, toy-like skier / snowboarder. No model files: everything is built
 * from rounded boxes and ellipsoids.
 *
 * Model space: x = character's right, y = travel direction (forward), z = up. Feet / snow level at z = 0,
 * top of the helmet at z = 1 (so the renderer's scale is the character height in metres).
 *
 * Vertex layout (interleaved floats, [STRIDE_FLOATS] per vertex): position xyz, normal xyz, part id.
 * The part id indexes a small colour palette uniform, so recolouring never rebuilds geometry.
 * Indices are unsigned 16 bit triangles.
 *
 * Pure CPU data, built once per process and shared by every [SkierRenderer].
 */
internal class SkierMesh private constructor(
    val vertices: FloatArray,
    val indices: ShortArray,
) {
    val vertexCount: Int get() = vertices.size / STRIDE_FLOATS
    val indexCount: Int get() = indices.size

    companion object {
        const val STRIDE_FLOATS = 7

        // Palette slots (part ids). 0..5 come straight from AvatarConfig, the rest are derived / fixed.
        const val P_JACKET = 0
        const val P_PANTS = 1
        const val P_HELMET = 2
        const val P_GOGGLES = 3
        const val P_GEAR = 4
        const val P_BOOTS = 5
        const val P_SKIN = 6
        const val P_STRAP = 7
        const val P_DARK = 8
        const val P_METAL = 9
        const val P_MITTEN = 10
        const val P_GEAR2 = 11
        const val P_SNOW = 12
        const val P_BLUSH = 13
        const val PART_COUNT = 14

        val ski: SkierMesh by lazy { buildSkier() }
        val board: SkierMesh by lazy { buildSnowboarder() }

        /** Snow mound the editor preview stands on: radius 1, top at z = 0. */
        val pedestal: SkierMesh by lazy { buildPedestal() }

        // ------------------------------------------------------------------ characters

        private fun buildSkier(): SkierMesh {
            val b = Builder()
            for (side in intArrayOf(-1, 1)) {
                val s = side.toFloat()
                val x = s * 0.125f
                // Ski: pill-shaped plank, upturned tip, binding plate.
                b.box(P_GEAR, b.place(x, 0.04f, 0.016f), 0.05f, 0.46f, 0.014f, 0.05f)
                b.box(P_GEAR, b.place(x, 0.535f, 0.037f, rx = 28f), 0.05f, 0.07f, 0.012f, 0.05f)
                b.box(P_GEAR2, b.place(x, -0.005f, 0.04f), 0.04f, 0.13f, 0.014f, 0.012f)
                // Boot + cuff.
                b.box(P_BOOTS, b.place(x, 0.01f, 0.095f), 0.062f, 0.09f, 0.06f, 0.035f)
                b.box(P_BOOTS, b.place(x, -0.015f, 0.16f, rx = -12f), 0.055f, 0.06f, 0.05f, 0.03f)
                // Legs in a crouch: ankle -> knee (forward) -> hip (back).
                b.limb(P_PANTS, x, -0.015f, 0.17f, s * 0.135f, 0.085f, 0.285f, 0.068f, 0.06f)
                b.limb(P_PANTS, s * 0.135f, 0.085f, 0.285f, s * 0.10f, -0.045f, 0.385f, 0.075f, 0.065f)
                // Arms: shoulder -> elbow -> hand, hands forward holding the poles.
                b.limb(P_JACKET, s * 0.205f, 0.02f, 0.60f, s * 0.275f, 0.11f, 0.475f, 0.06f, 0.055f)
                b.limb(P_JACKET, s * 0.275f, 0.11f, 0.475f, s * 0.255f, 0.255f, 0.45f, 0.055f, 0.05f)
                mitten(b, s * 0.255f, 0.275f, 0.45f, -s)
                // Pole: grip above the hand, tip behind and outside; basket near the tip.
                val tx = s * 0.26f; val ty = 0.29f; val tz = 0.52f
                val px = s * 0.33f; val py = -0.30f; val pz = 0.035f
                b.limb(P_METAL, tx, ty, tz, px, py, pz, 0.011f, 0.011f, k = 1)
                b.limb(
                    P_DARK, tx, ty, tz,
                    tx + (px - tx) * 0.2f, ty + (py - ty) * 0.2f, tz + (pz - tz) * 0.2f,
                    0.021f, 0.019f,
                )
                b.ball(
                    P_GEAR, b.place(tx + (px - tx) * 0.88f, ty + (py - ty) * 0.88f, tz + (pz - tz) * 0.88f),
                    0.045f, 0.045f, 0.012f, 12, 6,
                )
            }
            b.box(P_PANTS, b.place(0f, -0.045f, 0.39f), 0.175f, 0.12f, 0.075f, 0.07f)
            b.box(P_JACKET, b.place(0f, -0.005f, 0.515f, rx = -14f), 0.195f, 0.135f, 0.135f, 0.10f, k = 3)
            head(b, 0f, 0.045f, 0.795f)
            return b.build()
        }

        private fun buildSnowboarder(): SkierMesh {
            val b = Builder()
            // Board along the travel direction, nose and tail kicked up, stripe + two bindings.
            b.box(P_GEAR, b.place(0f, 0f, 0.018f), 0.135f, 0.40f, 0.014f, 0.135f, k = 3)
            b.box(P_GEAR, b.place(0f, 0.37f, 0.045f, rx = 18f), 0.135f, 0.135f, 0.013f, 0.135f, k = 3)
            b.box(P_GEAR, b.place(0f, -0.37f, 0.045f, rx = -18f), 0.135f, 0.135f, 0.013f, 0.135f, k = 3)
            b.box(P_GEAR2, b.place(0f, 0f, 0.031f), 0.137f, 0.035f, 0.004f, 0.004f, k = 1)
            b.box(P_GEAR2, b.place(0f, 0.19f, 0.045f), 0.10f, 0.055f, 0.014f, 0.012f)
            b.box(P_GEAR2, b.place(0f, -0.19f, 0.045f), 0.10f, 0.055f, 0.014f, 0.012f)

            // Sideways stance: the body is modelled facing +y and then turned to face +x, which puts
            // its left foot in front (regular stance).
            val stance = FloatArray(16)
            Matrix.setIdentityM(stance, 0)
            Matrix.rotateM(stance, 0, -90f, 0f, 0f, 1f)
            b.setParent(stance)

            for (side in intArrayOf(-1, 1)) {
                val s = side.toFloat()
                val x = s * 0.19f
                b.box(P_BOOTS, b.place(x, 0.0f, 0.10f), 0.064f, 0.092f, 0.06f, 0.035f)
                b.box(P_BOOTS, b.place(x, -0.02f, 0.165f, rx = -10f), 0.057f, 0.062f, 0.05f, 0.03f)
                b.limb(P_PANTS, x, -0.02f, 0.17f, s * 0.21f, 0.07f, 0.285f, 0.068f, 0.06f)
                b.limb(P_PANTS, s * 0.21f, 0.07f, 0.285f, s * 0.10f, -0.03f, 0.385f, 0.075f, 0.065f)
            }
            // Front (left) arm reaches towards the nose, rear arm trails for balance.
            b.limb(P_JACKET, -0.205f, 0.02f, 0.60f, -0.33f, 0.05f, 0.535f, 0.06f, 0.055f)
            b.limb(P_JACKET, -0.33f, 0.05f, 0.535f, -0.44f, 0.10f, 0.505f, 0.055f, 0.05f)
            mitten(b, -0.46f, 0.105f, 0.50f, 0f)
            b.limb(P_JACKET, 0.205f, 0.02f, 0.60f, 0.32f, 0.03f, 0.52f, 0.06f, 0.055f)
            b.limb(P_JACKET, 0.32f, 0.03f, 0.52f, 0.41f, 0.09f, 0.47f, 0.055f, 0.05f)
            mitten(b, 0.43f, 0.10f, 0.465f, 0f)

            b.box(P_PANTS, b.place(0f, -0.03f, 0.39f), 0.175f, 0.12f, 0.075f, 0.07f)
            b.box(P_JACKET, b.place(0f, 0.0f, 0.515f, rx = -10f), 0.195f, 0.135f, 0.135f, 0.10f, k = 3)

            // Head turned ~60 degrees towards the travel direction.
            val cx = 0f; val cy = 0.035f; val cz = 0.795f
            val headParent = stance.copyOf()
            Matrix.translateM(headParent, 0, cx, cy, cz)
            Matrix.rotateM(headParent, 0, 60f, 0f, 0f, 1f)
            Matrix.translateM(headParent, 0, -cx, -cy, -cz)
            b.setParent(headParent)
            head(b, cx, cy, cz)
            b.setParent(null)
            return b.build()
        }

        private fun buildPedestal(): SkierMesh {
            val b = Builder()
            b.ball(P_SNOW, b.place(0f, 0f, -0.06f), 1f, 1f, 0.06f, 40, 8)
            return b.build()
        }

        /** Big helmet, face peeking out below, goggles (frame + lens), strap band, smile and cheeks. */
        private fun head(b: Builder, cx: Float, cy: Float, cz: Float) {
            b.ball(P_HELMET, b.place(cx, cy, cz), 0.20f, 0.21f, 0.20f, 40, 22)
            b.ball(P_SKIN, b.place(cx, cy + 0.055f, cz - 0.03f), 0.165f, 0.165f, 0.15f, 32, 18)
            b.ball(P_STRAP, b.place(cx, cy, cz + 0.015f), 0.21f, 0.22f, 0.075f, 40, 10)
            b.box(P_STRAP, b.place(cx, cy + 0.17f, cz + 0.015f), 0.15f, 0.06f, 0.068f, 0.045f)
            b.box(P_GOGGLES, b.place(cx, cy + 0.183f, cz + 0.015f), 0.128f, 0.055f, 0.05f, 0.04f, k = 3)
            b.box(P_DARK, b.place(cx, cy + 0.193f, cz - 0.103f), 0.035f, 0.012f, 0.007f, 0.007f, k = 1)
            b.ball(P_BLUSH, b.place(cx - 0.085f, cy + 0.17f, cz - 0.095f), 0.03f, 0.016f, 0.022f, 10, 6)
            b.ball(P_BLUSH, b.place(cx + 0.085f, cy + 0.17f, cz - 0.095f), 0.03f, 0.016f, 0.022f, 10, 6)
        }

        /** Round mitten with a thumb; [thumbSide] = -1 / +1 puts the thumb towards -x / +x, 0 = on top. */
        private fun mitten(b: Builder, x: Float, y: Float, z: Float, thumbSide: Float) {
            b.ball(P_MITTEN, b.place(x, y, z), 0.068f, 0.075f, 0.068f, 24, 14)
            if (thumbSide == 0f) {
                b.ball(P_MITTEN, b.place(x, y + 0.02f, z + 0.055f), 0.03f, 0.03f, 0.03f, 8, 6)
            } else {
                b.ball(P_MITTEN, b.place(x + thumbSide * 0.045f, y + 0.01f, z + 0.03f), 0.03f, 0.03f, 0.03f, 8, 6)
            }
        }
    }

    // ---------------------------------------------------------------------- builder

    private class Builder {
        private var verts = FloatArray(STRIDE_FLOATS * 8192)
        private var vCount = 0
        private var idx = ShortArray(3 * 16384)
        private var iCount = 0
        private var parent: FloatArray? = null

        fun setParent(m: FloatArray?) {
            parent = m?.copyOf()
        }

        fun build(): SkierMesh =
            SkierMesh(verts.copyOf(vCount * STRIDE_FLOATS), idx.copyOf(iCount))

        /** Transform of a part: translate to (cx,cy,cz), then rotate (degrees) about z, y, x. Includes the parent. */
        fun place(cx: Float, cy: Float, cz: Float, rx: Float = 0f, ry: Float = 0f, rz: Float = 0f): FloatArray {
            val m = FloatArray(16)
            Matrix.setIdentityM(m, 0)
            Matrix.translateM(m, 0, cx, cy, cz)
            if (rz != 0f) Matrix.rotateM(m, 0, rz, 0f, 0f, 1f)
            if (ry != 0f) Matrix.rotateM(m, 0, ry, 0f, 1f, 0f)
            if (rx != 0f) Matrix.rotateM(m, 0, rx, 1f, 0f, 0f)
            return withParent(m)
        }

        private fun withParent(m: FloatArray): FloatArray {
            val p = parent ?: return m
            val out = FloatArray(16)
            Matrix.multiplyMM(out, 0, p, 0, m, 0)
            return out
        }

        /** Fully rounded bar from a to b with square cross-section half-width [hw] and corner radius [r]. */
        fun limb(
            part: Int,
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            hw: Float, r: Float, k: Int = 2,
        ) {
            var zx = bx - ax; var zy = by - ay; var zz = bz - az
            val len = sqrt(zx * zx + zy * zy + zz * zz)
            if (len < 1e-5f) return
            zx /= len; zy /= len; zz /= len
            // Any vector not parallel to the axis gives a stable frame.
            var hx = 1f; var hy = 0f; val hz = 0f
            if (kotlin.math.abs(zx) > 0.9f) { hx = 0f; hy = 1f }
            val d = hx * zx + hy * zy + hz * zz
            var xx = hx - d * zx; var xy = hy - d * zy; var xz = hz - d * zz
            val xl = sqrt(xx * xx + xy * xy + xz * xz)
            xx /= xl; xy /= xl; xz /= xl
            val yx = zy * xz - zz * xy
            val yy = zz * xx - zx * xz
            val yz = zx * xy - zy * xx
            val m = FloatArray(16)
            m[0] = xx; m[1] = xy; m[2] = xz
            m[4] = yx; m[5] = yy; m[6] = yz
            m[8] = zx; m[9] = zy; m[10] = zz
            m[12] = (ax + bx) * 0.5f; m[13] = (ay + by) * 0.5f; m[14] = (az + bz) * 0.5f
            m[15] = 1f
            // Extend a little past both ends so consecutive segments overlap into a round joint.
            box(part, withParent(m), hw, hw, len * 0.5f + r * 0.6f, r, k)
        }

        /**
         * Rounded box centred on [m]'s origin with half extents (hx,hy,hz) and corner radius [r].
         * Where a half extent is smaller than r the box is built with that extent = r and squashed,
         * which yields pill-shaped planks (skis, board) with soft edges.
         * [k] = arc subdivisions per corner (1..3).
         */
        fun box(part: Int, m: FloatArray, hx: Float, hy: Float, hz: Float, r: Float, k: Int = 2) {
            val rr = max(r, 1e-4f)
            val b = floatArrayOf(max(hx, rr), max(hy, rr), max(hz, rr))
            val m2 = m.copyOf()
            Matrix.scaleM(m2, 0, hx / b[0], hy / b[1], hz / b[2])
            val inv = FloatArray(16)
            if (!Matrix.invertM(inv, 0, m2, 0)) return

            val n = 2 * k + 2
            val samples = Array(3) { a ->
                val inner = b[a] - rr
                FloatArray(n).also { s ->
                    for (i in 0..k) {
                        val v = inner + rr * tan((PI / 4.0) * i / k).toFloat()
                        s[k + 1 + i] = v
                        s[k - i] = -v
                    }
                }
            }
            val p = FloatArray(3)
            val q = FloatArray(3)
            for (w in 0..2) {
                val u = (w + 1) % 3
                val v = (w + 2) % 3
                for (sign in intArrayOf(-1, 1)) {
                    val base = vCount
                    for (iv in 0 until n) {
                        for (iu in 0 until n) {
                            p[w] = sign * b[w]
                            p[u] = samples[u][iu]
                            p[v] = samples[v][iv]
                            var l2 = 0f
                            for (a in 0..2) {
                                val lim = b[a] - rr
                                val inner = p[a].coerceIn(-lim, lim)
                                q[a] = p[a] - inner
                                p[a] = inner
                                l2 += q[a] * q[a]
                            }
                            val l = sqrt(l2).coerceAtLeast(1e-9f)
                            val nx = q[0] / l; val ny = q[1] / l; val nz = q[2] / l
                            vertex(
                                m2, inv,
                                p[0] + nx * rr, p[1] + ny * rr, p[2] + nz * rr,
                                nx, ny, nz, part,
                            )
                        }
                    }
                    grid(base, n, n)
                }
            }
        }

        /** Ellipsoid with radii (rx,ry,rz) centred on [m]'s origin. */
        fun ball(part: Int, m: FloatArray, rx: Float, ry: Float, rz: Float, segs: Int = 16, rings: Int = 10) {
            val m2 = m.copyOf()
            Matrix.scaleM(m2, 0, rx, ry, rz)
            val inv = FloatArray(16)
            if (!Matrix.invertM(inv, 0, m2, 0)) return
            val base = vCount
            for (j in 0..rings) {
                val phi = PI * j / rings - PI / 2.0
                val z = sin(phi).toFloat()
                val c = cos(phi).toFloat()
                for (i in 0..segs) {
                    val th = 2.0 * PI * i / segs
                    val x = c * cos(th).toFloat()
                    val y = c * sin(th).toFloat()
                    vertex(m2, inv, x, y, z, x, y, z, part)
                }
            }
            grid(base, segs + 1, rings + 1)
        }

        /** Two triangles per cell of a [cols] x [rows] vertex grid starting at vertex [base]. */
        private fun grid(base: Int, cols: Int, rows: Int) {
            val need = (cols - 1) * (rows - 1) * 6
            if (iCount + need > idx.size) idx = idx.copyOf(max(idx.size * 2, iCount + need))
            for (r in 0 until rows - 1) {
                for (c in 0 until cols - 1) {
                    val i0 = base + r * cols + c
                    val i1 = i0 + 1
                    val i2 = i0 + cols
                    val i3 = i2 + 1
                    idx[iCount++] = i0.toShort(); idx[iCount++] = i1.toShort(); idx[iCount++] = i3.toShort()
                    idx[iCount++] = i0.toShort(); idx[iCount++] = i3.toShort(); idx[iCount++] = i2.toShort()
                }
            }
        }

        /** Appends one vertex: position through [m], normal through the inverse transpose ([inv] = m^-1). */
        private fun vertex(
            m: FloatArray, inv: FloatArray,
            x: Float, y: Float, z: Float,
            nx: Float, ny: Float, nz: Float,
            part: Int,
        ) {
            check(vCount < 65535) { "avatar mesh exceeds 16 bit indices" }
            val o = vCount * STRIDE_FLOATS
            if (o + STRIDE_FLOATS > verts.size) verts = verts.copyOf(verts.size * 2)
            verts[o] = m[0] * x + m[4] * y + m[8] * z + m[12]
            verts[o + 1] = m[1] * x + m[5] * y + m[9] * z + m[13]
            verts[o + 2] = m[2] * x + m[6] * y + m[10] * z + m[14]
            var tx = inv[0] * nx + inv[1] * ny + inv[2] * nz
            var ty = inv[4] * nx + inv[5] * ny + inv[6] * nz
            var tz = inv[8] * nx + inv[9] * ny + inv[10] * nz
            val l = sqrt(tx * tx + ty * ty + tz * tz)
            if (l > 1e-12f) { tx /= l; ty /= l; tz /= l } else { tx = 0f; ty = 0f; tz = 1f }
            verts[o + 3] = tx
            verts[o + 4] = ty
            verts[o + 5] = tz
            verts[o + 6] = part.toFloat()
            vCount++
        }
    }
}
