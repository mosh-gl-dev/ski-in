package app.skiin.map3d

import kotlin.math.cos
import kotlin.math.sin

/**
 * The values the shaders are given each frame, worked out in one plain place: the renderer on the phone and the
 * WebGL check on the PC both take them from here, so the PC picture is drawn with the phone's numbers.
 * Every function fills [out] and allocates nothing.
 */
object Uniforms {
    /**
     * uSun: the light comes from the left of the screen and from a little beyond what the camera looks at,
     * whichever way the map is turned. So it is always day, and every ridge has a lit side and a shaded side.
     */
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

    /**
     * uFog: where the ground fog starts (metres from the eye), one over the metres it builds up in, and how much
     * of the colour of the sky the farthest ground takes. The fog grows with the tilt: looking down there is
     * little air in the way, looking along the slopes there is a lot.
     */
    fun fog(f: FrameState, out: FloatArray) {
        out[0] = f.distance * Map3dRules.FOG_START_SHARE
        out[1] = 1f / (Map3dRules.FOG_RANGE_M + f.distance * Map3dRules.FOG_RANGE_SHARE)
        out[2] = Map3dRules.FOG_FLAT + Map3dRules.FOG_TILT * (f.tilt / TILT_MAX).coerceIn(0f, 1f)
        out[3] = 0f
    }

    /**
     * uDetail: how much of the mid and of the fine ground detail is drawn (1 near, 0 far), by the metres per
     * pixel where the camera looks; the metres of the edge fade; how ragged the edge is, in metres.
     */
    fun detail(f: FrameState, out: FloatArray) {
        val mpp = f.metresPerPixel
        out[0] = 1f - smooth(Map3dRules.DETAIL_MID_NEAR_MPP, Map3dRules.DETAIL_MID_FAR_MPP, mpp)
        out[1] = 1f - smooth(Map3dRules.DETAIL_FINE_NEAR_MPP, Map3dRules.DETAIL_FINE_FAR_MPP, mpp)
        out[2] = Map3dRules.EDGE_FADE_M
        out[3] = Map3dRules.EDGE_FADE_M * Map3dRules.EDGE_RAGGED_SHARE
    }

    /** uHeights: lowest ground and 1 / (highest - lowest). */
    fun heights(g: Ground, out: FloatArray) {
        out[0] = g.minZ; out[1] = 1f / (g.maxZ - g.minZ).coerceAtLeast(1f)
    }

    /** uView of the line programs: pixels per dp, metres per pixel at depth 1, depth bias, and one free value. */
    fun view(density: Float, f: FrameState, last: Float, out: FloatArray) {
        out[0] = density; out[1] = f.metresPerPixelAtOne; out[2] = Map3dRules.LINE_DEPTH_BIAS; out[3] = last
    }

    /** The free value of uView for the ribbons: how far their colour goes towards white at this zoom. */
    fun lighten(f: FrameState): Float =
        Map3dRules.PISTE_LIGHTEN * (1f - smooth(Map3dRules.PISTE_LIGHTEN_NEAR_MPP, Map3dRules.PISTE_LIGHTEN_FAR_MPP, f.metresPerPixel))

    /** 0 at or under [a], 1 at or over [b], smooth in between. */
    fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** The free value of uView for the stations: smallest size on screen in dp per metre of station. */
    const val STATION_GROW = Map3dRules.STATION_MIN_DP / Map3dRules.STATION_LENGTH_M
    private val TILT_MAX = Math.toRadians(Map3dRules.TILT_MAX_DEG).toFloat()
}
