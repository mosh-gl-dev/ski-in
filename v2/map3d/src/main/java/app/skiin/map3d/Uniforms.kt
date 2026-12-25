package app.skiin.map3d

import kotlin.math.cos
import kotlin.math.sin

/**
 * The values the shaders are given each frame, worked out in one plain place: the renderer on the phone and the
 * WebGL check on the PC both take them from here, so the PC picture is drawn with the phone's numbers.
 * Every function fills [out] and allocates nothing.
 */
object Uniforms {
    /** uSun: light from the upper left of the screen, whichever way the map is turned; relief reads best that way. */
    fun sun(yaw: Float, out: FloatArray) {
        val az = yaw - Math.toRadians(Map3dRules.SUN_LEFT_DEG).toFloat()
        val high = Math.toRadians(Map3dRules.SUN_UP_DEG).toFloat()
        out[0] = sin(az) * cos(high); out[1] = cos(az) * cos(high); out[2] = sin(high)
    }

    /** uRegion: world x, y to the ground texture, whose texel centres sit on the fine nodes. */
    fun region(m: TerrainMesh, out: FloatArray) {
        val step = m.ground.step.toFloat()
        out[0] = m.ground.x0 - 0.5f * step; out[1] = m.ground.y0 - 0.5f * step
        out[2] = 1f / (m.texW * step); out[3] = 1f / (m.texH * step)
    }

    /** uEdge: centre and half size of the ground that is shown. */
    fun edge(g: Ground, out: FloatArray) {
        val s = g.shown
        out[0] = (s[0] + s[2]) / 2f; out[1] = (s[1] + s[3]) / 2f; out[2] = (s[2] - s[0]) / 2f; out[3] = (s[3] - s[1]) / 2f
    }

    /** uFade: edge fade, where the haze starts (a little behind what the camera looks at), its range, viewport height. */
    fun fade(f: FrameState, out: FloatArray) {
        out[0] = Map3dRules.EDGE_FADE_M; out[1] = f.distance * Map3dRules.HAZE_START_SHARE; out[2] = Map3dRules.HAZE_RANGE_M; out[3] = f.height.toFloat()
    }

    /** uHeights: lowest ground and 1 / (highest - lowest). */
    fun heights(g: Ground, out: FloatArray) {
        out[0] = g.minZ; out[1] = 1f / (g.maxZ - g.minZ).coerceAtLeast(1f)
    }

    /** uView of the line programs: pixels per dp, metres per pixel at depth 1, depth bias, and one free value. */
    fun view(density: Float, f: FrameState, last: Float, out: FloatArray) {
        out[0] = density; out[1] = f.metresPerPixelAtOne; out[2] = Map3dRules.LINE_DEPTH_BIAS; out[3] = last
    }

    /** The free value of uView for the stations: smallest size on screen in dp per metre of station. */
    const val STATION_GROW = Map3dRules.STATION_MIN_DP / Map3dRules.STATION_LENGTH_M
}
