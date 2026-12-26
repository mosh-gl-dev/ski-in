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
        val noise = Noise()
        sb.append("noise: {side: ${noise.side}, rgba: \"${Base64.getEncoder().encodeToString(noise.rgba)}\"},\n")
        sb.append("ribbons: {v: \"${b64(lines.ribbons.vertices)}\", floats: ${Ribbons.FLOATS}, idx: [${lines.ribbons.indices.joinToString(",") { "\"${b64(it)}\"" }}]},\n")
        sb.append("offset: [${Map3dRules.RIBBON_OFFSET_FACTOR}, ${Map3dRules.RIBBON_OFFSET_UNITS}],\n")
        sb.append("cables: {v: \"${b64(lines.lifts.cables)}\", floats: ${Lifts.CABLE_FLOATS}, idx: \"${b64(lines.lifts.cableIndices)}\"},\n")
        sb.append("stations: {v: \"${b64(lines.lifts.stations)}\", floats: ${Lifts.STATION_FLOATS}},\n")
        val rides = lines.rides
        sb.append("rides: {v: \"${b64(rides.modelVertices)}\", floats: ${RideModels.FLOATS}, instanceFloats: ${Rides.INSTANCE_FLOATS}, ")
        sb.append("modelFirst: ${rides.modelFirst.toList()}, modelCount: ${rides.modelCount.toList()}},\n")
        sb.append("density: $density, stationGrow: ${Uniforms.STATION_GROW},\n")
        sb.append("clear: ${arr(MapColors.HAZE_LOW)},\nviews: [\n")

        // name, look at e, n, distance (0 = whole site), tilt from straight down (NaN: by the zoom), compass heading
        val nan = Double.NaN
        val views = if (real != null) listOf(
            arrayOf("1-whole-site", 0.0, 0.0, 0.0, nan, 0.0),
            arrayOf("2-mid", -1500.0, 1200.0, 7000.0, nan, 0.0),
            arrayOf("3-idalp-close", -1900.0, 1600.0, 1500.0, 66.0, 200.0),
            arrayOf("4-along-a-lift", -1250.0, 1450.0, 600.0, 72.0, 95.0),
            arrayOf("5-low-by-a-ridge", -700.0, 300.0, 2200.0, 75.0, 300.0),
            arrayOf("6-samnaun-side", 2300.0, -200.0, 3600.0, 62.0, 150.0),
        ) else listOf(arrayOf("1-whole-site", 0.0, 0.0, 0.0, nan, 0.0), arrayOf("2-close", -550.0, -300.0, 900.0, 60.0, 40.0))
        val layout = LabelLayout()
        for (view in views) {
            cam.fit()
            if ((view[3] as Double) > 0) cam.look(view[1] as Double, view[2] as Double, view[3] as Double, view[4] as Double, view[5] as Double)
            val f = cam.frame()
            lod.select(f)
            sb.append("{name: ${js(view[0] as String)}, vp: ${arr(f.vp)}, eye: ${arr(f.eye)}, width: ${f.width}, height: ${f.height}, ")
            sb.append("right: ${arr(f.right)}, up: ${arr(f.up)}, forward: ${arr(f.forward)}, tan: [${f.tanX}, ${f.tanY}], ")
            Uniforms.sun(f.yaw, v4); sb.append("sun: ${arr(v4.copyOf(3))}, ")
            Uniforms.fog(f, v4); sb.append("fog: ${arr(v4)}, ")
            Uniforms.detail(f, v4); sb.append("detail: ${arr(v4)}, ")
            Uniforms.view(density, f, 0f, v4); sb.append("view: ${arr(v4)}, lighten: ${Uniforms.lighten(f)}, ")
            sb.append("ribbonLevel: ${lines.ribbons.levelFor(f.metresPerPixel)}, triangles: ${lod.triangles}, ")
            sb.append("tilt: ${Math.toDegrees(cam.tilt)}, distance: ${cam.distance}, ")
            val riders = rides.place(f, 20f)
            sb.append("riders: \"${b64(rides.instances.copyOf(riders * Rides.INSTANCE_FLOATS))}\", rideFirst: ${rides.first.toList()}, rideCount: ${rides.count.toList()}, ")
            sb.append("draws: [")
            for (k in 0 until lod.count) {
                val c = lod.chunk[k]
                sb.append("[$c,${lod.level[k]},${mesh.chunkX0(c)},${mesh.chunkY0(c)},${lod.skirtDepth(c, lod.level[k])}],")
            }
            sb.append("], labels: [")
            // the label layer as Map3D.kt lays it out, with the text width guessed (no Android Paint on the PC)
            val widths = FloatArray(lines.labels.size) { lines.labels[it].text.length * 0.6f * LabelLayout.textSp(lines.labels[it].kind) * density }
            val shown = layout.lay(cam, lines.labels, widths, density)
            for (i in 0 until shown) {
                val l = lines.labels[layout.shown[i]]
                sb.append("{t: ${js(l.text)}, k: ${js(l.kind.name)}, x: ${layout.at[i * 2]}, y: ${layout.at[i * 2 + 1]}, c: ${js("#%06X".format(l.colour and 0xFFFFFF))}},")
            }
            sb.append("]},\n")
            Fixtures.report("webgl view ${view[0]}: %d terrain triangles in %d chunks, %d riders, %d names, tilt %.0f, %.2f m per pixel".format(lod.triangles, lod.count, riders, shown, Math.toDegrees(cam.tilt), cam.metresPerPixel()))
        }
        sb.append("]};\n")
        File(dir).mkdirs()
        File(dir, "scene.js").writeText(sb.toString())
        Fixtures.report("webgl export: ${views.size} views of ${doc.key} written to $dir")
    }
}
