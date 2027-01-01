package app.skiin.map3d.avatar

import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.AvatarRules
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The colours of one [Avatar] on the figure: one per [Slot], and the parts painted on the head (helmet, face,
 * cheeks, smile, goggle frame and lens). The GL program and the flat drawing read the same numbers, and the places
 * of the face and the goggles on the head are the [Patch]es below, which the shader is written from.
 */
class SkierPaint(val avatar: Avatar) {
    /** RGB 0..1 per slot, 3 floats each, for a `uniform vec3[]`. The head and shadow slots hold the helmet and black. */
    val slots = FloatArray(Slot.COUNT * 3)
    val skin = rgb(avatar.skin.argb)
    val lens = rgb(avatar.lensSeen())
    val frame = rgb(avatar.frame())
    val mouth = rgb(avatar.mouth())
    val cheek = rgb(AvatarRules.CHEEK)
    val helmet = rgb(avatar.helmet.argb)

    init {
        fun at(slot: Int, argb: Int) = rgb(argb).copyInto(slots, slot * 3)
        at(Slot.JACKET, avatar.jacket.argb)
        at(Slot.PANTS, avatar.pants.argb)
        at(Slot.GLOVES, avatar.gloves.argb)
        at(Slot.SKIS, avatar.skis.argb)
        at(Slot.BOOT, AvatarRules.BOOT)
        at(Slot.DARK, AvatarRules.DARK_GEAR)
        at(Slot.POLE, AvatarRules.POLE)
        at(Slot.HAIR, AvatarRules.HAIR)
        at(Slot.HEAD, avatar.helmet.argb)
        at(Slot.SHADOW, 0xFF000000.toInt())
    }

    /**
     * The colour of the head at the unit direction (x, y, z) from its centre (y ahead, z up): the same choice as the
     * fragment shader makes, without its soft edges. For the flat drawing.
     */
    fun head(x: Float, y: Float, z: Float): FloatArray {
        val f = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        val t = z
        return when {
            LENS.inside(f, t) -> lens
            FRAME.inside(f, t) -> frame
            t > STRAP_T0 && t < STRAP_T1 -> frame
            FACE.inside(f, t) -> if (CHEEK_L.inside(f, t) || CHEEK_R.inside(f, t)) mix(skin, cheek, AvatarRules.CHEEK_ALPHA) else skin
            else -> helmet
        }
    }

    /**
     * A rounded rectangle on the head: from angle [f0] to [f1] degrees round it (0 = straight ahead), from height
     * [t0] to [t1] (-1 bottom, 1 top), corners of radius [rho] in height units (design canvas, `patch`).
     */
    class Patch(val f0: Float, val f1: Float, val t0: Float, val t1: Float, val rho: Float) {
        /** Signed distance in height units, negative inside: the rounded-box distance the shader uses too. */
        fun distance(f: Float, t: Float): Float {
            val qx = abs(f / DEG_PER_UNIT - (f0 + f1) / 2 / DEG_PER_UNIT) - (f1 - f0) / 2 / DEG_PER_UNIT + rho
            val qy = abs(t - (t0 + t1) / 2) - (t1 - t0) / 2 + rho
            val ox = max(qx, 0f)
            val oy = max(qy, 0f)
            return sqrt(ox * ox + oy * oy) + min(max(qx, qy), 0f) - rho
        }

        fun inside(f: Float, t: Float) = distance(f, t) < 0f

        /** The same as a GLSL call of `patchD(q, centre, half, rho)`. */
        fun glsl(): String = "patchD(q, vec2(${g((f0 + f1) / 2 / DEG_PER_UNIT)}, ${g((t0 + t1) / 2)}), " +
            "vec2(${g((f1 - f0) / 2 / DEG_PER_UNIT)}, ${g((t1 - t0) / 2)}), ${g(rho)})"
    }

    companion object {
        /** Degrees round the head that count as one unit of height, for round corners (design canvas: 62). */
        const val DEG_PER_UNIT = 62f
        val FACE = Patch(-54f, 54f, -0.86f, -0.15f, 0.22f)
        val CHEEK_L = Patch(-46f, -28f, -0.64f, -0.5f, 0.07f)
        val CHEEK_R = Patch(28f, 46f, -0.64f, -0.5f, 0.07f)
        val FRAME = Patch(-60f, 60f, -0.27f, 0.47f, 0.3f)
        val LENS = Patch(-53f, 53f, -0.18f, 0.38f, 0.25f)
        val SHINE = Patch(-30f, -4f, 0.2f, 0.29f, 0.045f)
        /** The strap round the helmet, between these heights. */
        const val STRAP_T0 = -0.08f
        const val STRAP_T1 = 0.28f
        /** The lower part of the lens is a little darker below this height. */
        const val LENS_LOW_T = 0.04f
        /** The smile: from -[SMILE_HALF_DEG] to [SMILE_HALF_DEG] degrees, its middle at height [SMILE_T], [SMILE_W] thick. */
        const val SMILE_HALF_DEG = 10f
        const val SMILE_T = -0.645f
        const val SMILE_DIP = 0.045f
        const val SMILE_W = 0.018f

        fun rgb(argb: Int) = floatArrayOf(((argb ushr 16) and 255) / 255f, ((argb ushr 8) and 255) / 255f, (argb and 255) / 255f)

        fun mix(a: FloatArray, b: FloatArray, s: Float) = FloatArray(3) { a[it] * (1 - s) + b[it] * s }

        private fun g(x: Float): String = String.format(java.util.Locale.ROOT, "%.4f", x)
    }
}
