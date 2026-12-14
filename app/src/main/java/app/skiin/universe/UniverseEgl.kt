package app.skiin.universe

import android.opengl.GLSurfaceView
import android.util.Log
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * The surface of the globe: the same choices as the 3D map (viewer.MsaaConfigChooser) - RGBA8888,
 * 4x multisampling for the rim of the disc, 24-bit depth, falling back to 16-bit depth and then to no
 * multisampling - but asked for as an OpenGL ES 3 surface, because the globe is drawn with ES 3.
 */
internal class UniverseConfigChooser : GLSurfaceView.EGLConfigChooser {

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for (samples in intArrayOf(4, 0)) {
            for (depth in intArrayOf(24, 16)) {
                val c = find(egl, display, samples, depth)
                if (c != null) {
                    Log.i(GlobeRenderer.TAG, "EGL config: samples=$samples depth>=$depth")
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
            EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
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
        const val EGL_OPENGL_ES3_BIT = 0x40
    }
}
