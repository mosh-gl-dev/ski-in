package app.skiin.map3d

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer

/** Small OpenGL ES helpers: compiling a program and wrapping arrays for upload. */
internal object GlUtil {
    const val TAG = "Map3D"

    /** Compiles and links; 0 when it fails (the reason goes to the log, the map then draws without that layer). */
    fun program(name: String, vs: String, fs: String): Int {
        val v = shader(name, GLES30.GL_VERTEX_SHADER, vs)
        val f = shader(name, GLES30.GL_FRAGMENT_SHADER, fs)
        if (v == 0 || f == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "link $name: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun shader(name: String, type: Int, source: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, source)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "compile $name: " + GLES30.glGetShaderInfoLog(s))
            GLES30.glDeleteShader(s)
            return 0
        }
        return s
    }

    fun floats(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    fun ints(a: IntArray): IntBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(a); position(0) }

    fun shorts(a: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(a.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(a); position(0) }

    fun bytes(a: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(a.size).apply { put(a); position(0) }

    fun newBuffer(): Int {
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        return id[0]
    }

    fun newVertexArray(): Int {
        val id = IntArray(1)
        GLES30.glGenVertexArrays(1, id, 0)
        return id[0]
    }
}
