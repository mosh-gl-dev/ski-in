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
        val avatars: () -> List<AvatarInst>,
    )

    @Volatile
    var current: Access? = null
}
