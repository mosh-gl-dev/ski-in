package app.skiin.map3d

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * For looking at the map from a script (adb on a development build): a camera asked for from outside the
 * gestures, and a frame-rate line over the picture. Nothing here is set in a release build.
 */
object Map3dDebug {
    /** A view of the map: the ground point looked at in site metres, from how far, how tilted and which way. */
    class Look(val e: Double, val n: Double, val distanceM: Double, val tiltDeg: Double, val headingDeg: Double)

    /** The view every open map takes when this changes; null leaves the camera alone. */
    var look by mutableStateOf<Look?>(null)

    /** True draws every frame without waiting for a change and shows frames per second on the picture. */
    var fps by mutableStateOf(false)

    /**
     * Layers left out of the picture, to see what each costs: 1 sky, 2 terrain, 4 runs, 8 stations and cables,
     * 16 riders, 32 names. 64 adds a wait for the GPU to every frame, so that the measured frame time holds the
     * GPU's share; the wait itself costs frames, so the frame rate is only true without it.
     */
    @Volatile var off = 0
}
