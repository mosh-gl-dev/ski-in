package app.skiin.core.globe

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * What still moves "הגלובוס" after the finger left: a flight to a place, or a throw that slows down.
 * Ported from the first app's RegionGlobeActivity. The clock is passed in (nanoseconds, as
 * System.nanoTime and Choreographer give it), so the motion is the same on the phone and in a test.
 * Used from the UI thread only; it writes the camera, which the GL thread reads.
 */
class GlobeMotion(private val cam: GlobeCamera) {
    private var flying = false
    private var fly0 = 0L
    private var lat0 = 0.0
    private var lon0 = 0.0
    private var zoom0 = 1.0
    private var lat1 = 0.0
    /** The target longitude unwrapped next to [lon0], so that the flight goes the short way round. */
    private var lon1 = 0.0
    private var zoom1 = 1.0

    /** The throw, degrees a second. */
    private var vLat = 0.0
    private var vLon = 0.0
    private var last = 0L

    val moving: Boolean get() = flying || vLat != 0.0 || vLon != 0.0

    /** Flies from where the camera is now to a place, in [GlobeRules.FLY_S]; a throw stops. */
    fun flyTo(lat: Double, lon: Double, zoom: Double, nowNs: Long) {
        vLat = 0.0; vLon = 0.0
        lat0 = cam.lat; lon0 = cam.lon; zoom0 = cam.zoom
        lat1 = lat.coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT)
        lon1 = lon0 + GlobeCamera.wrap(lon - lon0)
        zoom1 = zoom.coerceIn(1.0, GlobeRules.MAX_ZOOM)
        fly0 = nowNs
        last = nowNs
        flying = true
    }

    /**
     * The finger left at this speed, pixels a second: the globe goes on turning the way the finger went
     * (as [GlobeCamera.turn] would have turned it), unless the throw is slower than [GlobeRules.FLING_MIN_PX_S].
     */
    fun fling(vxPxS: Float, vyPxS: Float, nowNs: Long) {
        flying = false
        if (hypot(vxPxS, vyPxS) < GlobeRules.FLING_MIN_PX_S) {
            vLat = 0.0; vLon = 0.0
            return
        }
        val k = cam.degPerPx()
        val c = cos(Math.toRadians(cam.lat)).coerceAtLeast(MIN_COS)
        vLon = -vxPxS * k / c
        vLat = vyPxS * k
        last = nowNs
    }

    /** Any touch stops the globe where it is. */
    fun stop() {
        flying = false
        vLat = 0.0; vLon = 0.0
    }

    /** Moves the camera to where it is at [nowNs]; true while there is more to move (ask for another frame). */
    fun step(nowNs: Long): Boolean {
        // (a frame late after a pause must not jump the globe across the world)
        val dt = min(MAX_DT_S, (nowNs - last).coerceAtLeast(0L) / 1e9)
        last = nowNs
        if (flying) {
            val t = min(1.0, (nowNs - fly0).coerceAtLeast(0L) / 1e9 / GlobeRules.FLY_S)
            if (t >= 1.0) {
                // the last frame lands exactly on the place asked for
                cam.lat = lat1; cam.lon = GlobeCamera.wrap(lon1); cam.zoom = zoom1
                flying = false
                return false
            }
            val s = t * t * (3 - 2 * t)
            cam.lat = lat0 + (lat1 - lat0) * s
            cam.lon = GlobeCamera.wrap(lon0 + (lon1 - lon0) * s)
            cam.zoom = zoom0 + (zoom1 - zoom0) * s
            return true
        }
        if (vLat == 0.0 && vLon == 0.0) return false
        cam.lon = GlobeCamera.wrap(cam.lon + vLon * dt)
        cam.lat = (cam.lat + vLat * dt).coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT)
        val k = exp(-dt * GlobeRules.FLING_DECAY)
        vLon *= k; vLat *= k
        if (abs(vLon) + abs(vLat) < GlobeRules.FLING_STOP_DEG_S / cam.zoom) {
            vLon = 0.0; vLat = 0.0
            return false
        }
        return true
    }

    private companion object {
        /** The longest step one frame may take, seconds. */
        const val MAX_DT_S = 0.05

        /** As in [GlobeCamera.turn]. */
        const val MIN_COS = 0.05
    }
}
