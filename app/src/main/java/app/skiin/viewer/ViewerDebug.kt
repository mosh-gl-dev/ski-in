package app.skiin.viewer

import android.view.View

/**
 * Hook for the gesture test harness. Filled by [Viewer3DActivity] in debuggable builds only and read
 * by the debug-only provider in app/src/debug (GestureProbeProvider); release builds never touch it.
 *
 * Also the two switches of the frame-budget probe of the universe ([UniverseProbeGl]); both stay off
 * unless a debuggable build is told otherwise over adb.
 */
internal object ViewerDebug {

    class Access(
        val camera: ViewerCamera,
        val height: HeightField,
        val view: View,
        val z0: () -> Float,
        val exaggeration: () -> Float,
        val frames: () -> Long,
        val touchMode: () -> Int,
        /** Gesture point and first-down point as the touch handler saw them: x, y, downX, downY. */
        val touchSeen: () -> FloatArray,
        val ready: () -> Boolean,
        val editMode: () -> Boolean,
        val editCount: () -> Int,
        /** See EditController.debugInfo. */
        val editInfo: () -> String = { "" },
        /** Hides the first-run coach of the editor for good (scripted taps must not land on it). */
        val editCoachOff: () -> Unit = {},
        /**
         * Harness mode of the editor (see EditController.harness): true = no camera flight after a
         * placement, no guide, a long press on the normal map does nothing.
         */
        val editHarness: (Boolean) -> Unit = {},
        /** Lift lines detected in the GPS data: x, y, z triples per line. */
        val liftTraces: () -> List<FloatArray> = { emptyList() },
        val avatars: () -> List<AvatarInst>,
        /**
         * The crowd of ambient skiers: "freeze" stops it (and its continuous rendering, so that the
         * gesture harness measures frames that only the fingers caused), "run" starts it again;
         * anything else just reports. Returns a line of numbers.
         */
        val ambient: (String) -> String = { "" },
    )

    @Volatile
    var current: Access? = null
        set(value) {
            field = value
            // (only debuggable builds ever set this: the adb switch of the probe below exists only there)
            if (value != null) UniverseProbeGl.attach(value.view.context)
        }

    /**
     * Universe, stage 0: how many dummy "base" tiles the renderer draws after the opaque snow
     * (see [UniverseProbeGl]). 0 = off, and then the renderer does nothing for it but read this field.
     */
    @Volatile
    var probeTiles = 0

    /** A frame-time measurement of [UniverseProbeGl] is running (the renderer reports every frame to it). */
    @Volatile
    var probeBench = false
}
