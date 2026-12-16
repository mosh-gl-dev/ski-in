package app.skiin.planet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * "This phone is in that cabin" on the shipped planet: from fixes of the real earth to the lift of the
 * planet, and to the one cabin the renderer paints. (The renderer runs here without a screen: only what
 * it writes for the GPU is looked at.)
 */
class PlanetRideTest {

    private fun asset(name: String): File? = listOf(File("src/main/assets/planets/$name"), File("app/src/main/assets/planets/$name")).firstOrNull { it.isFile }

    private val planet: Planet? by lazy { asset("at_20k.planet")?.let { Planet.parse("at_20k", it.readBytes()) } }

    private val models: PlanetModels? by lazy {
        asset("models.bin")?.readBytes()?.let { bytes ->
            val n = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
            val meta = JSONObject(String(bytes, 8, n, Charsets.UTF_8))
            val first = HashMap<String, Int>(); val count = HashMap<String, Int>()
            for (k in meta.keys()) {
                first[k] = meta.getJSONObject(k).getInt("off"); count[k] = meta.getJSONObject(k).getInt("n")
            }
            PlanetModels(ByteBuffer.wrap(bytes, 8 + n, bytes.size - 8 - n).slice().order(ByteOrder.LITTLE_ENDIAN), first, count, emptyMap())
        }
    }

    private val host = object : PlanetRenderer.Host {
        override fun requestRender() {}
        override fun requestRenderSoon() {}
        override fun requestRenderLater() {}
        override fun onFrame(view: PlanetView) {}
        override fun onFailed() {}
    }

    private fun ischgl(p: Planet) = p.sites.first { it.id == "3e67d6a45d39" }

    private fun ride(p: Planet, what: String, seconds: Int = 0): MeRide? {
        val r = PlanetRide(p, "3e67d6a45d39/$what") { emptyList() }
        var t = System.currentTimeMillis() - seconds * 1000L
        var out = r.update(r.fakeFix(t)!!, t)
        while (t < System.currentTimeMillis() - 1000L) {
            t += 1000L
            out = r.update(r.fakeFix(t)!!, t)
        }
        return out
    }

    @Test
    fun theLiftsOfThePlanetAreWhereTheyAreOnEarth() {
        assumeTrue(planet != null)
        val p = planet!!
        val s = ischgl(p)
        var tried = 0
        val wrong = ArrayList<String>()
        for (n in s.liftNames) {
            val l = s.line0 + n.line
            val kind = p.lineKind[l].toInt()
            if (p.lineCls[l].toInt() != PlanetRenderer.CLS_LIFT || n.ref.isEmpty() || kind == PlanetRenderer.LIFT_CLOSED || kind == PlanetRenderer.LIFT_ZIP) continue
            if (s.liftNames.first { it.ref == n.ref } !== n) continue
            var len = 0.0
            var at = 0
            for (k in 0 until l) at += p.lineCnt[k]
            for (k in 1 until p.lineCnt[l]) len += (0..2).sumOf { (p.linePts[(at + k) * 3 + it] - p.linePts[(at + k - 1) * 3 + it]).toDouble().let { d -> d * d } }.let { sqrt(it) }
            if (len < 0.7) continue
            tried++
            val r = ride(p, "${n.ref},0.7")
            if (r == null) wrong.add("${n.ref} ${n.name}: not recognised") else if (r.line != l) wrong.add("${n.ref}: taken for ${r.name}") else if (abs(r.speedKmS - 0.005f) > 0.0012f) wrong.add("${n.ref}: ${r.speedKmS}")
        }
        println("$tried lifts of the planet ridden")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty() && tried > 20)
    }

    @Test
    fun whoeverStandsOnTheSnowIsNotInACabin() {
        assumeTrue(planet != null)
        val r = PlanetRide(planet!!) { emptyList() }
        assertNull(r.update(MeFix(46.9807, 10.3165, System.currentTimeMillis())))
        assertNull(r.update(MeFix(32.08, 34.88, System.currentTimeMillis())))
    }

    @Test
    fun exactlyOneCabinIsPaintedAndTheMarkerIsOnIt() {
        assumeTrue(planet != null && models != null)
        val p = planet!!
        val cam = PlanetCamera(p)
        cam.setViewport(1080, 2340)
        val gl = PlanetRenderer(p, models!!, cam, host)
        val c = PlanetRenderer::class.java
        fun field(n: String) = c.getDeclaredField(n).apply { isAccessible = true }
        val buf = field("skierBuf").get(gl) as ByteBuffer
        val moveMe = c.getDeclaredMethod("moveMe", Float::class.java, PlanetView::class.java, Float::class.java, Float::class.java).apply { isAccessible = true }
        val moveRides = c.getDeclaredMethod("moveRides", Float::class.java, Float::class.java, Boolean::class.java).apply { isAccessible = true }
        val frustum = c.getDeclaredMethod("frustum", FloatArray::class.java).apply { isAccessible = true }
        val findLive = c.getDeclaredMethod("findLive", PlanetView::class.java).apply { isAccessible = true }
        val v = PlanetView()
        // a gondola, a tramway, a chair with a bubble - up, and the gondola down
        for (what in listOf("A1,0.5", "A2,0.5", "A2,0.5,down", "E5,0.5", "L1,0.5,down", "B3,0.5")) {
            val r = ride(p, what)
            assertNotNull(what, r)
            cam.flyTo(r!!.dir[0], r.dir[1], r.dir[2], 1.3, 0.01)
            repeat(40) { cam.frame(0.05f, v) }
            gl.ride = r
            (field("seenSites").get(gl) as IntArray)[0] = p.sites.indexOf(r.site)
            field("seenCount").setInt(gl, 1)
            field("kmPxNow").setFloat(gl, v.kmPerPx)
            frustum.invoke(gl, v.mvp)
            findLive.invoke(gl, v)
            var before: FloatArray? = null
            for (frame in 0 until 30) {
                moveMe.invoke(gl, 0.02f, v, 0.0028f * 0.3f, 0.0036f)
                buf.position(0)
                val n = moveRides.invoke(gl, 0.0028f * 0.3f, 0.0036f, true) as Int
                assertTrue(v.riding)
                var mine = 0
                for (i in 0 until n) {
                    val o = i * 28
                    if (buf.getInt(o + 24) != 0xFF_FF_88_1E.toInt()) continue
                    mine++
                    val size = buf.getFloat(o + 12)
                    val x = buf.getFloat(o); val y = buf.getFloat(o + 4); val z = buf.getFloat(o + 8)
                    val rad = sqrt(x * x + y * y + z * z)
                    // the marker is in the middle of the cabin, the cabin above the ground
                    val k = 1 + size * 0.5f / rad
                    val off = sqrt((x * k - v.cabin[0]).let { it * it } + (y * k - v.cabin[1]).let { it * it } + (z * k - v.cabin[2]).let { it * it })
                    assertTrue("$what: marker $off km off", off < 0.0005f)
                    val air = rad - p.radiusKm - p.heightKm(x / rad, y / rad, z / rad)
                    assertTrue("$what: the cabin is in the snow ($air)", air > 0f)
                }
                assertEquals("$what: cabins painted", 1, mine)
                // it glides: no jump from frame to frame
                before?.let { b -> assertTrue("$what jumped", (0..2).sumOf { abs(b[it] - v.cabin[it]).toDouble() } < 0.003) }
                before = v.cabin.clone()
            }
            val px = FloatArray(2)
            assertTrue(v.project(v.cabin[0], v.cabin[1], v.cabin[2], px))
            println("$what -> ${r.name} share ${r.share} way ${r.way} at ${px[0].toInt()}, ${px[1].toInt()}, cabin ${v.cabinPx.toInt()} px, d ${v.dist}")
            assertTrue("$what on the screen", px[0] in 200f..880f && px[1] in 500f..1800f)
        }
        gl.ride = null
        moveMe.invoke(gl, 0.02f, v, 0.001f, 0.003f)
        assertTrue(!v.riding)
    }
}
