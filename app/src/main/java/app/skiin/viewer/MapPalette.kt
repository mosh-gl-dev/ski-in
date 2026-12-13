package app.skiin.viewer

import java.util.Locale

/**
 * The colours of the map, in one place: the terrain shader, the lifts, the hand-drawn pistes and the
 * colour key of the screen all read them from here, so the legend can never disagree with the mountain.
 *
 * The piste colours are the classic difficulty colours toned for a white ground (a printed piste map,
 * not a traffic light): a calm alpine blue, a warm signal red that does not vibrate on snow, and a soft
 * blue-black instead of pure black. They are used at full strength only for fine LINES and for the
 * colour key; the surface of a run is a pale wash of them (see the constants below).
 */
internal object MapPalette {
    val GREEN = floatArrayOf(0.180f, 0.640f, 0.404f)
    val BLUE = floatArrayOf(0.133f, 0.431f, 0.859f)
    val RED = floatArrayOf(0.863f, 0.184f, 0.220f)
    val BLACK = floatArrayOf(0.110f, 0.125f, 0.165f)
    /** Lift cables: warm amber. */
    val LIFT = floatArrayOf(0.980f, 0.690f, 0.180f)
    /** Slow / standing areas: a cool neutral that stays in the background. */
    val SLOW = floatArrayOf(0.585f, 0.625f, 0.700f)

    // ---- how the pistes sit on the snow (terrain shader, hand-drawn pistes, official layer): the
    // mountain is a WHITE relief first. A run is a very pale wash of its colour; what tells the
    // difficulty is a fine line in the full colour - along both edges up close, down the middle from afar.

    /** Share of the difficulty colour in the snow of a run (0.10 .. 0.20 reads as "almost white"). */
    const val PISTE_WASH = 0.075f
    /** The same for the grey slow / standing areas. */
    const val SLOW_WASH = 0.10f
    /** Strength of the fine line along the edges of a run in a close-up ... */
    const val EDGE_INK = 0.78f
    /** ... which starts to fade at this many metres of ground per pixel and is gone one metre per pixel later. */
    const val EDGE_FADE_FROM = 1.2f
    /** Strength and half width (dp) of the hairline down the middle of a run ... */
    const val LINE_INK = 0.80f
    const val LINE_HALF_DP = 0.75f
    /** ... which starts to show at this many metres per pixel and is full 0.8 metres per pixel later. */
    const val LINE_FADE_FROM = 1.5f
    const val LINE_FADE_RATE = 1.25f

    /**
     * Light of the snow: what a slope turned away from the sun still gets (sky light: bright and blue,
     * never grey) and what the sun adds on a slope that faces it.
     */
    val SNOW_SHADE = floatArrayOf(0.860f, 0.890f, 0.980f)
    val SNOW_SUN = floatArrayOf(0.190f, 0.150f, 0.040f)

    /** Backdrop of the 3D scene, top / middle (also the haze the far terrain dissolves into) / bottom. */
    val SKY_TOP = floatArrayOf(0.020f, 0.039f, 0.094f)
    val SKY_MID = floatArrayOf(0.063f, 0.114f, 0.220f)
    val SKY_BOTTOM = floatArrayOf(0.027f, 0.051f, 0.118f)
    /** Soft light behind the mountain. */
    val SKY_GLOW = floatArrayOf(0.130f, 0.235f, 0.420f)

    fun argb(c: FloatArray): Int =
        (0xFF shl 24) or ((c[0] * 255f + 0.5f).toInt() shl 16) or ((c[1] * 255f + 0.5f).toInt() shl 8) or (c[2] * 255f + 0.5f).toInt()

    /** "r, g, b" for a shader source. */
    fun glslRaw(c: FloatArray): String = String.format(Locale.US, "%.3f, %.3f, %.3f", c[0], c[1], c[2])

    /** "vec3(r, g, b)" for a shader source. */
    fun glsl(c: FloatArray): String = String.format(Locale.US, "vec3(%.3f, %.3f, %.3f)", c[0], c[1], c[2])
}
