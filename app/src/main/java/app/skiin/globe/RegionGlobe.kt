package app.skiin.globe

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.AttributeSet
import android.util.Log
import android.view.View
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** One of our geographic groups as the globe shows it. */
internal class GlobeRegion(
    val k: Int, val id: String, val he: String, val en: String,
    val lat: Double, val lon: Double, val sites: Int, val km: Int, val texels: Int,
) {
    val title: String get() = if (he.isNotEmpty()) he else en
}

/** What the bake made: the picture, the map of the groups (kept in memory for taps), the groups. */
internal class GlobeData(val picture: Bitmap, val ids: Bitmap, val idBytes: ByteArray, val w: Int, val h: Int, val regions: List<GlobeRegion>) {

    fun region(k: Int): GlobeRegion? = regions.firstOrNull { it.k == k }

    fun regionOf(id: String): GlobeRegion? = regions.firstOrNull { it.id == id }

    /** The group at a place, 0 = none. A tap just off a coast or beside a small country still counts. */
    fun at(latDeg: Double, lonDeg: Double, reachTexels: Int = 5): Int {
        val x = (((lonDeg + 180.0) / 360.0 * w).toInt() % w + w) % w
        val y = ((90.0 - latDeg) / 180.0 * h).toInt().coerceIn(0, h - 1)
        val direct = idBytes[y * w + x].toInt() and 0xff
        if (direct != 0 || reachTexels <= 0) return direct
        var best = 0; var bestD = Int.MAX_VALUE
        for (dy in -reachTexels..reachTexels) {
            val yy = y + dy
            if (yy < 0 || yy >= h) continue
            for (dx in -reachTexels..reachTexels) {
                val v = idBytes[yy * w + ((x + dx) % w + w) % w].toInt() and 0xff
                val d = dx * dx + dy * dy
                if (v != 0 && d < bestD) {
                    bestD = d; best = v
                }
            }
        }
        return best
    }

    companion object {
        fun load(assets: AssetManager): GlobeData {
            val o = BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val pic = assets.open("globe/globe.webp").use { BitmapFactory.decodeStream(it, null, o) } ?: error("no globe picture")
            val ids = assets.open("globe/globe_id.png").use { BitmapFactory.decodeStream(it, null, o) } ?: error("no globe map")
            val px = IntArray(ids.width * ids.height)
            ids.getPixels(px, 0, ids.width, 0, 0, ids.width, ids.height)
            val bytes = ByteArray(px.size) { (px[it] and 0xff).toByte() }
            val root = JSONObject(assets.open("globe/globe.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
            val ga = root.getJSONArray("groups")
            val regions = ArrayList<GlobeRegion>()
            for (i in 0 until ga.length()) {
                val g = ga.getJSONObject(i)
                regions.add(GlobeRegion(g.getInt("k"), g.getString("id"), g.optString("he"), g.optString("en"),
                    g.getDouble("lat"), g.getDouble("lon"), g.optInt("sites"), g.optInt("km"), g.optInt("texels")))
            }
            return GlobeData(pic, ids, bytes, ids.width, ids.height, regions)
        }
    }
}

/**
 * Where the globe is turned to and how close it is looked at. No twist: the place in the middle of
 * the screen moves east-west and north-south, north stays up. [zoom] narrows the lens (1 = the whole
 * globe fits the width), the eye stays where it is. Written on the UI thread, read on both.
 */
internal class GlobeView {
    @Volatile var lat = 46.0
    @Volatile var lon = 10.0
    @Volatile var selected = 0
    /** 1 = the whole globe, [MAX_ZOOM] = a small country fills a good part of the screen. */
    @Volatile var zoom = 1.0
    @Volatile var w = 1
    @Volatile var h = 1

    val tanX: Double get() = TAN_HALF / zoom
    val tanY: Double get() = tanX * h / max(1, w)
    /** The radius of the globe on the screen, pixels. */
    val radiusPx: Double get() = w / 2.0 * (1.0 / sqrt(DIST * DIST - 1.0)) / tanX

    /** East, north and outward at the middle of the screen. */
    fun frame(e: DoubleArray, n: DoubleArray, c: DoubleArray) {
        val la = Math.toRadians(lat); val lo = Math.toRadians(lon)
        e[0] = -sin(lo); e[1] = cos(lo); e[2] = 0.0
        n[0] = -sin(la) * cos(lo); n[1] = -sin(la) * sin(lo); n[2] = cos(la)
        c[0] = cos(la) * cos(lo); c[1] = cos(la) * sin(lo); c[2] = sin(la)
    }

    /** Where a place is on the screen; false when it is on the far side (or too near the rim). */
    fun project(latDeg: Double, lonDeg: Double, out: FloatArray, rim: Double = 0.18): Boolean {
        val e = DoubleArray(3); val n = DoubleArray(3); val c = DoubleArray(3)
        frame(e, n, c)
        val la = Math.toRadians(latDeg); val lo = Math.toRadians(lonDeg)
        val px = cos(la) * cos(lo); val py = cos(la) * sin(lo); val pz = sin(la)
        val z = px * c[0] + py * c[1] + pz * c[2]
        if (z < rim) return false
        val x = px * e[0] + py * e[1] + pz * e[2]
        val y = px * n[0] + py * n[1] + pz * n[2]
        val d = DIST - z
        out[0] = (w / 2.0 + x / d / tanX * w / 2.0).toFloat()
        out[1] = (h / 2.0 - y / d / tanY * h / 2.0).toFloat()
        return true
    }

    /** The place under a pixel (degrees), or false in the sky. */
    fun pick(px: Float, py: Float, out: DoubleArray): Boolean {
        val dx = (px / w * 2.0 - 1.0) * tanX; val dy = (1.0 - py / h * 2.0) * tanY; val dz = -1.0
        val l = sqrt(dx * dx + dy * dy + dz * dz)
        val ux = dx / l; val uy = dy / l; val uz = dz / l
        val b = DIST * uz
        val disc = b * b - (DIST * DIST - 1.0)
        if (disc < 0.0) return false
        val t = -b - sqrt(disc)
        val x = ux * t; val y = uy * t; val z = DIST + uz * t
        val e = DoubleArray(3); val n = DoubleArray(3); val c = DoubleArray(3)
        frame(e, n, c)
        val wx = e[0] * x + n[0] * y + c[0] * z; val wy = e[1] * x + n[1] * y + c[1] * z; val wz = e[2] * x + n[2] * y + c[2] * z
        out[0] = Math.toDegrees(asin(wz.coerceIn(-1.0, 1.0)))
        out[1] = Math.toDegrees(atan2(wy, wx))
        return true
    }

    companion object {
        val TAN_HALF = tan(Math.toRadians(12.0))
        /** The globe is this wide on the screen (share of the width). */
        const val FIT = 0.9
        /** The eye stands this many radii from the middle of the globe. */
        val DIST = sqrt(1.0 + 1.0 / (FIT * TAN_HALF) / (FIT * TAN_HALF))
        const val MAX_LAT = 72.0
        const val MAX_ZOOM = 8.0
    }
}

/** Draws the globe: space with a halo, the painted ball, the chosen group glowing. */
internal class GlobeRenderer(private val data: GlobeData, private val view: GlobeView) : GLSurfaceView.Renderer {

    private var prog = 0
    private var progSky = 0
    private var vao = 0
    private var vaoSky = 0
    private var indexCount = 0
    private var texPic = 0
    private var texId = 0
    private val mvp = FloatArray(16)
    private val t0 = System.nanoTime()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        prog = program(VS, FS)
        progSky = program(SKY_VS, SKY_FS)
        // a ball of latitudes and longitudes; the seam has its own column of vertices
        val cols = 128; val rows = 64
        val vb = ByteBuffer.allocateDirect((cols + 1) * (rows + 1) * 20).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (j in 0..rows) for (i in 0..cols) {
            val u = i / cols.toFloat(); val v = j / rows.toFloat()
            val lo = (u * 2f - 1f) * Math.PI; val la = (0.5 - v) * Math.PI
            vb.put((cos(la) * cos(lo)).toFloat()).put((cos(la) * sin(lo)).toFloat()).put(sin(la).toFloat()).put(u).put(v)
        }
        vb.position(0)
        val ib = ByteBuffer.allocateDirect(cols * rows * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (j in 0 until rows) for (i in 0 until cols) {
            val a = j * (cols + 1) + i; val b = a + 1; val c = a + cols + 1; val d = c + 1
            ib.put(a.toShort()).put(c.toShort()).put(b.toShort()).put(b.toShort()).put(c.toShort()).put(d.toShort())
        }
        ib.position(0)
        indexCount = cols * rows * 6
        val ids = IntArray(2)
        GLES30.glGenVertexArrays(2, ids, 0)
        vao = ids[0]; vaoSky = ids[1]
        val bufs = IntArray(2)
        GLES30.glGenBuffers(2, bufs, 0)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vb.capacity() * 4, vb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexCount * 2, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        val tex = IntArray(2)
        GLES30.glGenTextures(2, tex, 0)
        texPic = tex[0]; texId = tex[1]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texPic)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, data.picture, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, data.ids, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        view.w = width; view.h = height
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClearColor(0.03f, 0.055f, 0.135f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val e = DoubleArray(3); val n = DoubleArray(3); val c = DoubleArray(3)
        view.frame(e, n, c)
        val tx = view.tanX.toFloat(); val ty = view.tanY.toFloat()
        val d = GlobeView.DIST
        val near = (d - 1.3).toFloat(); val far = (d + 1.3).toFloat()
        val a = -(far + near) / (far - near); val b = -2f * far * near / (far - near)
        for (i in 0..2) {
            mvp[i * 4] = (e[i] / tx).toFloat()
            mvp[i * 4 + 1] = (n[i] / ty).toFloat()
            mvp[i * 4 + 2] = (a * c[i]).toFloat()
            mvp[i * 4 + 3] = (-c[i]).toFloat()
        }
        mvp[12] = 0f; mvp[13] = 0f; mvp[14] = (-a * d + b).toFloat(); mvp[15] = d.toFloat()
        val time = ((System.nanoTime() - t0) / 1e9).toFloat()

        GLES30.glDisable(GLES30.GL_DEPTH_TEST); GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUseProgram(progSky)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progSky, "uTan"), tx, ty, (1.0 / sqrt(d * d - 1.0)).toFloat())
        GLES30.glBindVertexArray(vaoSky)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK); GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        // the sun over the left shoulder of whoever looks at the globe
        val lx = c[0] * 0.72 - e[0] * 0.5 + n[0] * 0.48; val ly = c[1] * 0.72 - e[1] * 0.5 + n[1] * 0.48; val lz = c[2] * 0.72 - e[2] * 0.5 + n[2] * 0.48
        val ll = sqrt(lx * lx + ly * ly + lz * lz)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog, "uLight"), (lx / ll).toFloat(), (ly / ll).toFloat(), (lz / ll).toFloat())
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog, "uOut"), c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uSel"), view.selected.toFloat())
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uTime"), time % 1000f)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "uTexel"), 1f / data.w, 1f / data.h)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texPic)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uPic"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uId"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Log.e(TAG, "program: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    companion object {
        const val TAG = "SkiInGlobe"

        private const val VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
out vec3 vN;
void main() {
  vUv = aUv;
  vN = aPos;
  gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        // The chosen group glows and breathes, the rest of the world steps back a little.
        private const val FS = """#version 300 es
precision highp float;
in vec2 vUv;
in vec3 vN;
uniform sampler2D uPic;
uniform sampler2D uId;
uniform vec3 uLight;
uniform vec3 uOut;
uniform vec2 uTexel;
uniform float uSel;
uniform float uTime;
out vec4 o;
float isSel(vec2 uv) {
  return 1.0 - step(0.5, abs(texture(uId, uv).r * 255.0 - uSel));
}
// the map of the groups is read texel by texel; blending the four around the pixel by hand and
// sharpening the result gives a smooth, rounded border at any zoom
float selAt(vec2 uv) {
  vec2 t = uv / uTexel - 0.5;
  vec2 f = fract(t);
  vec2 b = (floor(t) + 0.5) * uTexel;
  float s = mix(mix(isSel(b), isSel(b + vec2(uTexel.x, 0.0)), f.x),
                mix(isSel(b + vec2(0.0, uTexel.y)), isSel(b + uTexel), f.x), f.y);
  return smoothstep(0.38, 0.62, s);
}
void main() {
  vec3 n = normalize(vN);
  vec3 col = texture(uPic, vUv).rgb;
  float dif = max(dot(n, uLight), 0.0);
  float face = max(dot(n, uOut), 0.0);
  col *= 0.50 + 0.62 * dif;
  if (uSel > 0.5) {
    float s = selAt(vUv);
    float breath = 0.5 + 0.5 * sin(uTime * 3.2);
    col = mix(col * 0.52, col * 1.18 + vec3(0.16 + 0.12 * breath), s);
  }
  // the air at the rim
  col = mix(col, vec3(0.45, 0.70, 1.0), 0.55 * pow(1.0 - face, 3.0));
  o = vec4(col, 1.0);
}"""

        private const val SKY_VS = """#version 300 es
out vec2 vNdc;
void main() {
  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
  vNdc = p;
  gl_Position = vec4(p, 0.0, 1.0);
}"""

        private const val SKY_FS = """#version 300 es
precision highp float;
in vec2 vNdc;
uniform vec3 uTan;
out vec4 o;
void main() {
  vec2 p = vNdc * uTan.xy;
  float r = length(p) / uTan.z;
  float halo = exp(-max(r - 1.0, 0.0) * 9.0);
  vec3 space = mix(vec3(0.025, 0.045, 0.115), vec3(0.05, 0.09, 0.22), vNdc.y * 0.5 + 0.5);
  vec3 c = mix(space, vec3(0.32, 0.60, 1.0), halo * 0.85);
  vec2 g = floor(vNdc * vec2(260.0, 520.0));
  float h = fract(sin(dot(g, vec2(12.9898, 78.233))) * 43758.5453);
  c += vec3(step(0.9982, h) * (0.3 + 0.7 * fract(h * 917.0)) * (1.0 - halo));
  o = vec4(c, 1.0);
}"""
    }
}

/** The names of the groups over the globe, and the pin of the site that was searched for. */
internal class GlobeLabels @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var data: GlobeData? = null
    var globe: GlobeView? = null
    /** The place of the pin (degrees), NaN = none. */
    var pinLat = Double.NaN
    var pinLon = Double.NaN

    private val dp = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 13.5f * dp; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val edge = Paint(text).apply { style = Paint.Style.STROKE; strokeWidth = 3.2f * dp; color = 0xE60B1428.toInt(); strokeJoin = Paint.Join.ROUND }
    private val pin = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p = FloatArray(2)
    private val taken = ArrayList<RectF>()
    private val hits = ArrayList<Pair<RectF, Int>>()

    /** The group whose name is under this pixel, 0 = none. */
    fun hit(x: Float, y: Float): Int = hits.firstOrNull { it.first.contains(x, y) }?.second ?: 0

    override fun onDraw(canvas: Canvas) {
        val d = data ?: return
        val g = globe ?: return
        // (the same size as the GL surface under it, known here a little earlier)
        if (width > 0 && height > 0) {
            g.w = width; g.h = height
        }
        taken.clear(); hits.clear()
        // the chosen one first, then the ones with the most to ski: a name that does not fit waits
        val order = d.regions.sortedWith(compareByDescending<GlobeRegion> { it.k == g.selected }.thenByDescending { it.km })
        for (r in order) {
            if (!g.project(r.lat, r.lon, p, 0.3)) continue
            val chosen = r.k == g.selected
            val name = r.title
            text.textSize = (if (chosen) 16f else 13.5f) * dp
            edge.textSize = text.textSize
            val w = text.measureText(name)
            val box = RectF(p[0] - w / 2 - 4 * dp, p[1] - text.textSize, p[0] + w / 2 + 4 * dp, p[1] + 6 * dp)
            if (!chosen && (box.left < 0 || box.right > width || taken.any { RectF.intersects(it, box) })) continue
            taken.add(box); hits.add(box to r.k)
            text.alpha = if (g.selected != 0 && !chosen) 150 else 255
            canvas.drawText(name, p[0], p[1], edge)
            canvas.drawText(name, p[0], p[1], text)
        }
        if (!pinLat.isNaN() && g.project(pinLat, pinLon, p, 0.05)) {
            pin.style = Paint.Style.FILL; pin.color = 0xFF0B1428.toInt()
            canvas.drawCircle(p[0], p[1], 9f * dp, pin)
            pin.color = 0xFFFFD54A.toInt()
            canvas.drawCircle(p[0], p[1], 6.5f * dp, pin)
            pin.style = Paint.Style.STROKE; pin.strokeWidth = 2f * dp; pin.color = 0xCCFFFFFF.toInt()
            canvas.drawCircle(p[0], p[1], 15f * dp, pin)
        }
    }
}
