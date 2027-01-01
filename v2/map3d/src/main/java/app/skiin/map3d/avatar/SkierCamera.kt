package app.skiin.map3d.avatar

import app.skiin.map3d.Mat
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Where the figure is seen from: a fixed camera a little above, in front of the skis, and the figure turned [yawDeg]
 * about its own upright axis. The camera does not move with the age, so a child is smaller on the screen than an
 * adult by exactly what spec 05 asks (the acceptance check measures screenshots). Plain Kotlin, tested on the PC.
 */
class SkierCamera {
    /** Model (the turn) and model-view-projection, column-major, for GL. */
    val model = FloatArray(16)
    val mvp = FloatArray(16)
    private val m = DoubleArray(16)
    private val vp = DoubleArray(16)
    private val all = DoubleArray(16)
    private val p = DoubleArray(16)
    private val view = DoubleArray(16)

    fun set(yawDeg: Float, aspect: Double) {
        val tanHalf = tan(Math.toRadians(AvatarViewRules.FOV_DEG / 2))
        var dist = (AvatarViewRules.VIEW_HEIGHT / 2) / tanHalf
        val want = AvatarViewRules.VIEW_WIDTH / AvatarViewRules.VIEW_HEIGHT
        if (aspect < want) dist *= want / aspect
        Mat.perspective(p, tanHalf, aspect, dist * 0.3, dist * 3)

        val el = Math.toRadians(AvatarViewRules.ELEVATION_DEG)
        val target = doubleArrayOf(0.0, 0.0, AvatarViewRules.VIEW_CENTRE_Z)
        val eye = doubleArrayOf(0.0, dist * cos(el), target[2] + dist * sin(el))
        val fwd = doubleArrayOf(target[0] - eye[0], target[1] - eye[1], target[2] - eye[2]).also { Mat.normalize(it) }
        val right = cross(fwd, doubleArrayOf(0.0, 0.0, 1.0)).also { Mat.normalize(it) }
        val up = cross(right, fwd)
        Mat.view(view, eye, right, up, fwd)
        Mat.mul(vp, p, view)

        val a = Math.toRadians(yawDeg.toDouble())
        m.fill(0.0)
        m[0] = cos(a); m[1] = sin(a); m[4] = -sin(a); m[5] = cos(a); m[10] = 1.0; m[15] = 1.0
        Mat.mul(all, vp, m)
        for (i in 0..15) {
            mvp[i] = all[i].toFloat()
            model[i] = m[i].toFloat()
        }
    }

    /** The point (x, y, z) of the figure on the screen, -1..1 both ways (y up); false behind the camera. */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        val cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]
        val cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]
        val cz = mvp[2] * x + mvp[6] * y + mvp[10] * z + mvp[14]
        val cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        if (cw <= 0f) return false
        out[0] = cx / cw; out[1] = cy / cw; out[2] = cz / cw
        return true
    }

    private fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
}
