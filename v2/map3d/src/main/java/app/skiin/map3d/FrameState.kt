package app.skiin.map3d

/**
 * What the renderer needs to draw one frame, copied out of [MapCamera] on the touch thread and handed over
 * whole, so a frame never sees half of a camera move.
 */
class FrameState(
    /** Projection * view, column-major. */
    val vp: FloatArray,
    val eye: FloatArray,
    /** Compass heading of the view, radians. */
    val yaw: Float,
    /** Distance from the eye to the ground point it looks at, metres. */
    val distance: Float,
    val width: Int,
    val height: Int,
    /** Metres per pixel at one metre of depth: multiply by a clip-space w. */
    val metresPerPixelAtOne: Float,
    /** Tilt in use, radians from straight down. */
    val tilt: Float = 0f,
    /** The camera's axes in the world: to the right of the screen, up the screen, into the screen. */
    val right: FloatArray = floatArrayOf(1f, 0f, 0f),
    val up: FloatArray = floatArrayOf(0f, 1f, 0f),
    val forward: FloatArray = floatArrayOf(0f, 0f, -1f),
    /** Tangent of half the field of view, across and up. */
    val tanX: Float = 0.3f,
    val tanY: Float = 0.3f,
) {
    /** Metres of ground per pixel where the camera looks. */
    val metresPerPixel: Float get() = distance * metresPerPixelAtOne
}
