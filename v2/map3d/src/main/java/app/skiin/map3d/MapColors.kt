package app.skiin.map3d

/**
 * The colours of the 3D map. The line colours repeat the design canvas (`Ink` in the app's Theme.kt, which this
 * library cannot see); the app's PaletteTest fails when one of them differs from `Ink`. The ground colours exist
 * only here.
 */
object MapColors {
    /** A green run on snow: darker than the green of the theme, which is made for the dark screens. */
    const val PISTE_GREEN = 0xFF1FA35C.toInt()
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

    /** Steel of the pylons and of the hangers, the dark belt of a carpet. */
    const val PYLON = 0xFF46506A.toInt()
    const val BELT = 0xFF2B303C.toInt()

    /**
     * The sky by height over the horizon: the dark blue of the design high up ([SKY_TOP]), a band of blue under
     * it ([SKY_BLUE]) and the bright haze on the horizon itself ([HAZE]). Under the horizon, where the map ends,
     * the haze deepens to [HAZE_LOW]: the ground far away and the edge of the map dissolve into these.
     */
    val SKY_TOP = floatArrayOf(0.039f, 0.067f, 0.125f)
    val SKY_BLUE = floatArrayOf(0.26f, 0.47f, 0.88f)
    val HAZE = floatArrayOf(0.80f, 0.88f, 0.99f)
    val HAZE_LOW = floatArrayOf(0.55f, 0.64f, 0.86f)

    /** Snow turned away from the sun (sky light: blue, never grey) and what the sun adds on a slope that faces it. */
    val SNOW_SHADE = floatArrayOf(0.66f, 0.73f, 0.93f)
    val SNOW_SUN = floatArrayOf(0.40f, 0.33f, 0.14f)
    /** Rock of the steep ground, in the same cold light. */
    val ROCK = floatArrayOf(0.43f, 0.42f, 0.46f)
    /** Tint of the lowest ground against the highest, so that valleys read as deep. */
    val VALLEY_TINT = floatArrayOf(0.84f, 0.88f, 0.98f)

    // ---- what rides the lifts
    val RIDE_STEEL = floatArrayOf(0.20f, 0.22f, 0.27f)
    val RIDE_SEAT = floatArrayOf(0.13f, 0.15f, 0.20f)
    val RIDE_BUBBLE = floatArrayOf(0.25f, 0.50f, 0.86f)
    val RIDE_CABIN = floatArrayOf(0.93f, 0.94f, 0.96f)
    val RIDE_GLASS = floatArrayOf(0.13f, 0.20f, 0.33f)
    val RIDE_TRAM = floatArrayOf(0.86f, 0.20f, 0.22f)
    val RIDE_LEGS = floatArrayOf(0.12f, 0.13f, 0.17f)
    val RIDE_SKIN = floatArrayOf(0.93f, 0.76f, 0.62f)
    /** Jackets of the people on the lifts, taken in turn. */
    val RIDE_JACKETS = arrayOf(
        floatArrayOf(0.90f, 0.22f, 0.24f), floatArrayOf(0.98f, 0.78f, 0.16f), floatArrayOf(0.16f, 0.62f, 0.90f),
        floatArrayOf(0.96f, 0.48f, 0.12f), floatArrayOf(0.56f, 0.30f, 0.80f), floatArrayOf(0.20f, 0.70f, 0.42f),
    )

    fun r(c: Int): Float = ((c shr 16) and 255) / 255f
    fun g(c: Int): Float = ((c shr 8) and 255) / 255f
    fun b(c: Int): Float = (c and 255) / 255f

    /** "r, g, b" for a shader source. */
    fun glsl(c: FloatArray): String = "${c[0]}, ${c[1]}, ${c[2]}"
    fun glsl(c: Int): String = "${r(c)}, ${g(c)}, ${b(c)}"
}
