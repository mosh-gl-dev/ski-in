package app.skiin.map3d

/**
 * The colours of the 3D map. The line colours repeat the design canvas (`Ink` in the app's Theme.kt, which this
 * library cannot see); the app's PaletteTest fails when one of them differs from `Ink`. The ground colours exist
 * only here.
 */
object MapColors {
    const val PISTE_BLUE = 0xFF226EDB.toInt()
    const val PISTE_RED = 0xFFDC2F38.toInt()
    /** A black run: a dark core inside a near-white outline, so it reads on snow and on rock. */
    const val PISTE_BLACK_CORE = 0xFF10141E.toInt()
    const val PISTE_BLACK_EDGE = 0xFFE6EAF2.toInt()
    const val LINK = 0xFF93A3BF.toInt()
    const val LIFT = 0xFFFAB02E.toInt()
    const val BG = 0xFF0A1120.toInt()
    const val SURFACE = 0xFF121B2E.toInt()
    const val TEXT = 0xFFEAF0FA.toInt()
    const val DIM = 0xFF93A3BF.toInt()
    const val PRIMARY = 0xFF5CC6FA.toInt()
    const val AMBER = 0xFFFFB84D.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val STATION_WALL = 0xFFDCE2EE.toInt()

    /** Sky behind the mountain: top of the screen, bottom of the screen (also the haze far ground dissolves into). */
    val SKY_TOP = floatArrayOf(0.039f, 0.067f, 0.125f)
    val SKY_LOW = floatArrayOf(0.105f, 0.170f, 0.330f)

    /** Snow turned away from the sun (sky light: blue, never grey) and what the sun adds on a slope that faces it. */
    val SNOW_SHADE = floatArrayOf(0.66f, 0.73f, 0.93f)
    val SNOW_SUN = floatArrayOf(0.40f, 0.33f, 0.14f)
    /** Rock of the steep ground, in the same cold light. */
    val ROCK = floatArrayOf(0.36f, 0.37f, 0.44f)
    /** Tint of the lowest ground against the highest, so that valleys read as deep. */
    val VALLEY_TINT = floatArrayOf(0.84f, 0.88f, 0.98f)

    fun r(c: Int): Float = ((c shr 16) and 255) / 255f
    fun g(c: Int): Float = ((c shr 8) and 255) / 255f
    fun b(c: Int): Float = (c and 255) / 255f

    /** "r, g, b" for a shader source. */
    fun glsl(c: FloatArray): String = "${c[0]}, ${c[1]}, ${c[2]}"
    fun glsl(c: Int): String = "${r(c)}, ${g(c)}, ${b(c)}"
}
