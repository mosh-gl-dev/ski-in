package app.skiin.map3d

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Not a test of behaviour: writes the real shaders, buffers, matrices and draw lists of a few views to a
 * JavaScript file, for the WebGL2 page in `map3d/webgl` that compiles the shaders and draws the frames in a
 * browser on the PC. Runs only when asked: `gradlew :map3d:testDebugUnitTest -Pmap3dExport=<folder>`.
 * The file holds the site's map, never a recording.
 */
class WebGlExport {
    private fun b64(a: FloatArray): String {
        val b = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.asFloatBuffer().put(a)
        return Base64.getEncoder().encodeToString(b.array())
    }

    private fun b64(a: IntArray): String {
        val b = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.asIntBuffer().put(a)
        return Base64.getEncoder().encodeToString(b.array())
    }

    private fun b64(a: ShortArray): String {
        val b = ByteBuffer.allocate(a.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.asShortBuffer().put(a)
        return Base64.getEncoder().encodeToString(b.array())
    }

    private fun js(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    private fun arr(a: FloatArray): String = a.joinToString(",", "[", "]")

    @Test fun export() {
        val dir = System.getProperty("map3d.export").orEmpty()
        assumeTrue("no -Pmap3dExport folder given", dir.isNotEmpty()) // counted as skipped, not as passed
        val real = Fixtures.ischgl
        val doc = real?.first ?: Fixtures.toyDoc
        val grid = real?.second ?: Fixtures.hills
        val ground = Ground.around(grid, doc.bounds)
        val mesh = TerrainMesh(ground)
        val lines = SceneLines(doc, ground)
        val lod = TerrainLod(mesh)
        val density = 2.625f
        val cam = MapCamera()
        cam.setViewport(1080, 2340)
        cam.setGround(ground, doc.bounds)
        val v4 = FloatArray(4)
        val sb = StringBuilder("window.MAP3D = {\n")
        sb.append("shaders: {").append(Shaders.ALL.joinToString(",") { "${it.first}: [${js(it.second)}, ${js(it.third)}]" }).append("},\n")
        sb.append("terrain: {grid: \"${Base64.getEncoder().encodeToString(mesh.gridAttr)}\", z: \"${b64(mesh.z)}\", idx: \"${b64(mesh.indices)}\", ")
        sb.append("tex: \"${b64(mesh.texture)}\", texW: ${mesh.texW}, texH: ${mesh.texH}, vertsPerChunk: ${mesh.vertsPerChunk}, step: ${ground.step}, ")
        sb.append("levelOffset: ${mesh.levelOffset.toList()}, levelCount: ${mesh.levelCount.toList()}, ")
        Uniforms.region(mesh, v4); sb.append("region: ${arr(v4)}, ")
        Uniforms.edge(ground, v4); sb.append("edge: ${arr(v4)}, ")
        Uniforms.heights(ground, v4); sb.append("heights: ${arr(v4.copyOf(2))}},\n")
        sb.append("ribbons: {v: \"${b64(lines.ribbons.vertices)}\", floats: ${Ribbons.FLOATS}, idx: [${lines.ribbons.indices.joinToString(",") { "\"${b64(it)}\"" }}]},\n")
        sb.append("cables: {v: \"${b64(lines.lifts.cables)}\", floats: ${Lifts.CABLE_FLOATS}, idx: \"${b64(lines.lifts.cableIndices)}\"},\n")
        sb.append("stations: {v: \"${b64(lines.lifts.stations)}\", floats: ${Lifts.STATION_FLOATS}},\n")
        sb.append("density: $density, stationGrow: ${Uniforms.STATION_GROW},\n")
        sb.append("clear: ${arr(MapColors.SKY_TOP)},\nviews: [\n")

        val b = doc.bounds
        val cx = (b[0] + b[2]) / 2.0
        val cy = (b[1] + b[3]) / 2.0
        // name, look at e, n, distance (0 = whole site), turn in radians
        val views = if (real != null) listOf(
            arrayOf("1-whole-site", cx, cy, 0.0, 0.0),
            arrayOf("2-idalp-mid", -1900.0, 1600.0, 5200.0, 0.0),
            arrayOf("3-idalp-close-south", -1900.0, 1600.0, 1500.0, 3.3),
            arrayOf("4-closest", -2071.0, 1593.0, 250.0, 2.2),
            arrayOf("5-samnaun-side", 2500.0, -2500.0, 3000.0, -1.2),
            arrayOf("6-village-up", -600.0, 4300.0, 2200.0, 2.9),
        ) else listOf(arrayOf("1-whole-site", cx, cy, 0.0, 0.0), arrayOf("2-close", 600.0, -100.0, 900.0, 1.0))
        val p = DoubleArray(3)
        val layout = LabelLayout()
        for (view in views) {
            cam.fit()
            val dist = view[3] as Double
            if (dist > 0) cam.lookAt(view[1] as Double, view[2] as Double, dist)
            cam.beginGesture(540f, 1170f)
            cam.gesture(540f, 1170f, 1f, (view[4] as Double).toFloat())
            cam.endGesture()
            val f = cam.frame()
            lod.select(f)
            sb.append("{name: ${js(view[0] as String)}, vp: ${arr(f.vp)}, eye: ${arr(f.eye)}, width: ${f.width}, height: ${f.height}, ")
            Uniforms.sun(f.yaw, v4); sb.append("sun: ${arr(v4.copyOf(3))}, ")
            Uniforms.fade(f, v4); sb.append("fade: ${arr(v4)}, ")
            Uniforms.view(density, f, 0f, v4); sb.append("view: ${arr(v4)}, ")
            sb.append("ribbonLevel: ${lines.ribbons.levelFor(f.distance * f.metresPerPixelAtOne)}, triangles: ${lod.triangles}, ")
            sb.append("tilt: ${Math.toDegrees(cam.tilt)}, distance: ${cam.distance}, ")
            sb.append("draws: [")
            for (k in 0 until lod.count) {
                val c = lod.chunk[k]
                sb.append("[$c,${lod.level[k]},${mesh.chunkX0(c)},${mesh.chunkY0(c)},${lod.skirtDepth(c, lod.level[k])}],")
            }
            sb.append("], labels: [")
            // the label layer as Map3D.kt lays it out, with the text width guessed (no Android Paint on the PC)
            layout.reset()
            for (l in lines.labels) {
                if (!cam.project(l.x, l.y, l.z, p) || cam.metresPerPixel(p[2]) > l.maxMetresPerPixel) continue
                val x = p[0].toFloat(); val y = p[1].toFloat()
                if (x < 0 || y < 0 || x > 1080 || y > 2340 || !cam.sees(l.x, l.y, l.z)) continue
                val w = l.text.length * 7.2f * density
                val ok = if (l.kind == LabelKind.RUN) layout.take(x - 12 * density, y - 12 * density, x + 12 * density, y + 12 * density, 6 * density)
                else layout.take(x - w / 2, y - 22 * density, x + w / 2, y + 3 * density, 6 * density)
                if (ok) sb.append("{t: ${js(l.text)}, k: ${js(l.kind.name)}, x: $x, y: $y, c: ${js("#%06X".format(l.colour and 0xFFFFFF))}},")
            }
            sb.append("]},\n")
        }
        sb.append("]};\n")
        File(dir).mkdirs()
        File(dir, "scene.js").writeText(sb.toString())
        Fixtures.report("webgl export: ${views.size} views of ${doc.key} written to $dir")
    }
}
