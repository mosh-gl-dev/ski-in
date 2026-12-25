package app.skiin.map3d

import kotlin.math.sqrt

/** 4x4 column-major matrices and 3-vectors in plain arrays: `android.opengl.Matrix` does not exist in PC tests. */
internal object Mat {
    /** out = a * b (column-major, like OpenGL). [out] must not be [a] or [b]. */
    fun mul(out: DoubleArray, a: DoubleArray, b: DoubleArray) {
        for (c in 0..3) for (r in 0..3) {
            var s = 0.0
            for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
    }

    fun perspective(out: DoubleArray, tanHalfFov: Double, aspect: Double, near: Double, far: Double) {
        out.fill(0.0)
        out[0] = 1.0 / (tanHalfFov * aspect)
        out[5] = 1.0 / tanHalfFov
        out[10] = -(far + near) / (far - near)
        out[11] = -1.0
        out[14] = -2.0 * far * near / (far - near)
    }

    /** A view matrix from an eye and an orthonormal right / up / forward. */
    fun view(out: DoubleArray, eye: DoubleArray, right: DoubleArray, up: DoubleArray, fwd: DoubleArray) {
        out[0] = right[0]; out[4] = right[1]; out[8] = right[2]; out[12] = -dot(right, eye)
        out[1] = up[0]; out[5] = up[1]; out[9] = up[2]; out[13] = -dot(up, eye)
        out[2] = -fwd[0]; out[6] = -fwd[1]; out[10] = -fwd[2]; out[14] = dot(fwd, eye)
        out[3] = 0.0; out[7] = 0.0; out[11] = 0.0; out[15] = 1.0
    }

    fun dot(a: DoubleArray, b: DoubleArray): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    fun normalize(v: DoubleArray) {
        val l = sqrt(dot(v, v))
        if (l > 0.0) { v[0] /= l; v[1] /= l; v[2] /= l }
    }
}
