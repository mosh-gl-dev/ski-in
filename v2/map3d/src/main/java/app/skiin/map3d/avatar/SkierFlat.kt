package app.skiin.map3d.avatar

import app.skiin.core.avatar.Avatar
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The same figure drawn without OpenGL, for a phone that cannot run the 3D view (spec 05: "מוצגת במקומה דמות
 * דו-ממדית"): every triangle projected by the same camera, painted flat with the same light, and sorted far to near.
 * The result goes to `Canvas.drawVertices` as it is: [xy] in pixels of a [width] x [height] view, [colours] ARGB,
 * three vertices per triangle. Plain Kotlin, so it is tested on the PC.
 */
class SkierFlat(avatar: Avatar, yawDeg: Float, width: Int, height: Int) {
    val xy: FloatArray
    val colours: IntArray

    init {
        val mesh = SkierMesh(avatar.who, avatar.age)
        val paint = SkierPaint(avatar)
        val cam = SkierCamera().apply { set(yawDeg, width.toDouble() / height.coerceAtLeast(1)) }
        val n = mesh.vertices.size / SkierMesh.STRIDE
        val sx = FloatArray(n)
        val sy = FloatArray(n)
        val sz = FloatArray(n)
        val p = FloatArray(3)
        val vs = mesh.vertices
        for (i in 0 until n) {
            cam.project(vs[i * 7], vs[i * 7 + 1], vs[i * 7 + 2], p)
            sx[i] = (p[0] + 1f) / 2f * width
            sy[i] = (1f - p[1]) / 2f * height
            sz[i] = p[2]
        }
        val ix = mesh.indices
        val tris = ix.size / 3
        val shadowTris = mesh.shadowCount / 3
        // the shadow first, then the figure from far to near
        val order = (shadowTris until tris).sortedByDescending { t -> sz[ix[t * 3].toInt()] + sz[ix[t * 3 + 1].toInt()] + sz[ix[t * 3 + 2].toInt()] }
        val all = (0 until shadowTris) + order
        xy = FloatArray(all.size * 6)
        colours = IntArray(all.size * 3)
        val yaw = Math.toRadians(yawDeg.toDouble())
        val ca = cos(yaw).toFloat()
        val sa = sin(yaw).toFloat()
        val light = AvatarViewRules.LIGHT.let { l -> val len = sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2]); FloatArray(3) { l[it] / len } }
        val shadow = ((AvatarViewRules.SHADOW_ALPHA * 0.6f * 255).toInt() shl 24)
        for ((k, t) in all.withIndex()) {
            val a = ix[t * 3].toInt()
            val b = ix[t * 3 + 1].toInt()
            val c = ix[t * 3 + 2].toInt()
            for ((j, v) in intArrayOf(a, b, c).withIndex()) {
                xy[k * 6 + j * 2] = sx[v]
                xy[k * 6 + j * 2 + 1] = sy[v]
            }
            val slot = vs[a * 7 + 6].toInt()
            val argb = if (slot == Slot.SHADOW) shadow else {
                // the triangle's normal, turned with the figure, and its colour
                var nx = 0f; var ny = 0f; var nz = 0f
                var cx = 0f; var cy = 0f; var cz = 0f
                for (v in intArrayOf(a, b, c)) {
                    nx += vs[v * 7 + 3]; ny += vs[v * 7 + 4]; nz += vs[v * 7 + 5]
                    cx += vs[v * 7]; cy += vs[v * 7 + 1]; cz += vs[v * 7 + 2]
                }
                val rx = nx * ca - ny * sa
                val ry = nx * sa + ny * ca
                val len = sqrt(rx * rx + ry * ry + nz * nz).coerceAtLeast(1e-6f)
                val diff = max(0f, (rx * light[0] + ry * light[1] + nz * light[2]) / len)
                val amb = AvatarViewRules.AMBIENT * (0.85f + 0.15f * nz / len)
                val base = if (slot == Slot.HEAD) {
                    val hc = mesh.headCentre
                    val hr = mesh.headRadii
                    val dx = (cx / 3 - hc[0]) / hr[0]
                    val dy = (cy / 3 - hc[1]) / hr[1]
                    val dz = (cz / 3 - hc[2]) / hr[2]
                    val dl = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-6f)
                    paint.head(dx / dl, dy / dl, dz / dl)
                } else paint.slots.copyOfRange(slot * 3, slot * 3 + 3)
                argb(base, amb + AvatarViewRules.DIFFUSE * diff)
            }
            colours[k * 3] = argb; colours[k * 3 + 1] = argb; colours[k * 3 + 2] = argb
        }
    }

    private fun argb(rgb: FloatArray, light: Float): Int {
        fun ch(v: Float) = (v * light * 255).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(rgb[0]) shl 16) or (ch(rgb[1]) shl 8) or ch(rgb[2])
    }
}
