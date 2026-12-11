package app.skiin.viewer

import android.opengl.GLSurfaceView
import android.util.Log
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * Picks an RGBA8888 surface with 4x multisampling (smooth edges of the characters, the lifts and
 * the silhouette of the mountain) and a 24-bit depth buffer. Falls back step by step - 16-bit depth,
 * then no multisampling - so a device without MSAA simply gets the plain surface it had before.
 */
class MsaaConfigChooser : GLSurfaceView.EGLConfigChooser {

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for (samples in intArrayOf(4, 0)) {
            for (depth in intArrayOf(24, 16)) {
                val c = find(egl, display, samples, depth)
                if (c != null) {
                    Log.i(TAG, "EGL config: samples=$samples depth>=$depth")
                    return c
                }
            }
        }
        throw IllegalArgumentException("no usable EGL config")
    }

    private fun find(egl: EGL10, display: EGLDisplay, samples: Int, depth: Int): EGLConfig? {
        val spec = intArrayOf(
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_DEPTH_SIZE, depth,
            EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0,
            EGL10.EGL_SAMPLES, samples,
            EGL10.EGL_NONE,
        )
        val count = IntArray(1)
        if (!egl.eglChooseConfig(display, spec, null, 0, count) || count[0] <= 0) return null
        val configs = arrayOfNulls<EGLConfig>(count[0])
        if (!egl.eglChooseConfig(display, spec, configs, configs.size, count)) return null
        val v = IntArray(1)
        // eglChooseConfig sorts "at least" matches; take the first that has exactly what was asked for
        for (i in 0 until count[0]) {
            val c = configs[i] ?: continue
            val r = if (egl.eglGetConfigAttrib(display, c, EGL10.EGL_RED_SIZE, v)) v[0] else 0
            val s = if (egl.eglGetConfigAttrib(display, c, EGL10.EGL_SAMPLES, v)) v[0] else 0
            if (r == 8 && s == samples) return c
        }
        return if (samples == 0) configs[0] else null
    }

    private companion object {
        const val TAG = "SkiInViewer"
        const val EGL_OPENGL_ES2_BIT = 4
    }
}
