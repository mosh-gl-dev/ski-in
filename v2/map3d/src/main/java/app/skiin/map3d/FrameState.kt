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
)
