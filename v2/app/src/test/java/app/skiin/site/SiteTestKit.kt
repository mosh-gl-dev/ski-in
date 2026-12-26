package app.skiin.site

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocParser
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The map of Ischgl the app ships, and made-up positions on it. No real recording is used: every position here is
 * drawn from the lines of the map (the repo is public).
 */
object Ischgl {
    private val maps = File("src/main/assets/maps")
    val docText: String = File(maps, "3e67d6a45d39.doc.json").readText()
    val doc: SiteDoc = SiteDocParser.parse(docText)
    val heights: Heights = Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText())
    const val NOW = 1_766_052_000_000L // 18.12.2026 10:00 UTC

    fun asset(path: String): String? = File("src/main/assets", path).takeIf { it.isFile }?.readText()

    /** A position at site metres (e, n). */
    fun pos(t: Long, e: Double, n: Double, alt: Double? = null): Pos {
        val lat = doc.originLat + n / 111_200.0
        val lon = doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat)))
        return Pos(t, lat, lon, alt)
    }

    /** Positions every [stepM] metres along [xy] (e, n pairs), one every [dtMs], the last at [endT]. */
    fun along(xy: DoubleArray, endT: Long, stepM: Double = 15.0, dtMs: Long = 3_000L, offsetE: Double = 0.0, climb: Double = 0.0): List<Pos> {
        val pts = ArrayList<DoubleArray>()
        for (i in 0 until xy.size / 2 - 1) {
            val ax = xy[i * 2]; val ay = xy[i * 2 + 1]; val bx = xy[i * 2 + 2]; val by = xy[i * 2 + 3]
            val len = hypot(bx - ax, by - ay)
            val k = maxOf(1, (len / stepM).toInt())
            for (j in 0 until k) pts.add(doubleArrayOf(ax + (bx - ax) * j / k, ay + (by - ay) * j / k))
        }
        pts.add(doubleArrayOf(xy[xy.size - 2], xy[xy.size - 1]))
        val t0 = endT - (pts.size - 1) * dtMs
        return pts.mapIndexed { i, p -> pos(t0 + i * dtMs, p[0] + offsetE, p[1], 2000.0 + climb * i) }
    }

    /** All the lines of a run or lift joined, in site metres. */
    fun chain(lines: List<app.skiin.core.sitedoc.Line>): DoubleArray {
        val out = ArrayList<Double>()
        for (l in lines) for (v in l.xy) out.add(v.toDouble())
        return out.toDoubleArray()
    }

    /** Standing still at (e, n) for [seconds], one position every 5 s, ending at [endT]. */
    fun stand(e: Double, n: Double, endT: Long, seconds: Int): List<Pos> =
        (0..seconds / 5).map { pos(endT - (seconds / 5 - it) * 5_000L, e + (it % 3) * 2.0, n + (it % 2) * 2.0, 2000.0) }
}
