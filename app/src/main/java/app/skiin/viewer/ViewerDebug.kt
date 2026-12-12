package app.skiin.viewer

import android.view.View

/**
 * Hook for the gesture test harness. Filled by [Viewer3DActivity] in debuggable builds only and read
 * by the debug-only provider in app/src/debug (GestureProbeProvider); release builds never touch it.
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
}
