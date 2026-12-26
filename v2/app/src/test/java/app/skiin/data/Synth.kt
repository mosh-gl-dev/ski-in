package app.skiin.data

import app.skiin.core.rec.Fix
import app.skiin.core.rec.RecFormat
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.trips.DayBuilder
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

/**
 * A made-up recording of three ski days, for the tests of the pipeline and for the pictures of the screens.
 * The mountain is the one of the day reader's own tests: a plane that rises 25 m for every 100 m north, a chair
 * lift 2 km straight up it (500 m) and one blue run back down. No real place is behind these numbers.
 */
object Synth {
    val zone: ZoneId = ZoneId.of("Europe/Vienna")
    val doc = SiteDocParser.parse(
        """{"doc":"sitedoc/1","site":"t","key":"t","frame":{"origin_ll":[46.9,10.3],"r_km":5},"objects":{""" +
            """"lift:l1":{"kind":"lift","name":"Testbahn","ref":"A1","props":{"lift_kind":"chair"},"sections":[{"id":"lift:l1/sec.1","line":[[0,0],[0,2000]]}]},""" +
            """"run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"id":"run:1/s01","line":[[0,2000],[300,1800],[300,200],[0,0]]}]}}}""",
    )
    val heights: Heights = Heights.of(100, -3000, -3000, 61, 61) { _, n -> 500.0 + 0.25 * n }
    val site = SiteMap(SiteRef("t", "הר הבדיקה", "Test Mountain", "אוסטריה", doc.originLat, doc.originLon, zone.id, doc.radiusKm), doc, heights)

    /** One day of the plan: [laps] times up the lift and down the run at [speed] m/s, from [hour]:[minute]. */
    class Day(val date: LocalDate, val laps: Int, val speed: Double, val hour: Int = 9, val minute: Int = 0, val lunchAfterLap: Int = 0, val blindLap: Int = 0)

    val first: LocalDate = LocalDate.of(2027, 1, 12)

    /** Three days: 3, 2 and 4 descents. The third has a long stop at the top around noon and one descent with no positions in its middle. */
    val plan = listOf(Day(first, 3, 10.0), Day(first.plusDays(1), 2, 12.0), Day(first.plusDays(2), 4, 9.0, hour = 11, minute = 5, lunchAfterLap = 3, blindLap = 2))

    /** The lines of one day, a line a second, the way the recording service writes them. */
    fun lines(d: Day): List<String> {
        val lines = ArrayList<String>()
        // the phone's own clock runs on from day to day, as it does on a phone that was not restarted
        val base = first.atStartOfDay(zone).toInstant().toEpochMilli()
        var t = d.date.atStartOfDay(zone).toInstant().toEpochMilli() + d.hour * 3_600_000L + d.minute * 60_000L
        var e = 0.0
        var n = 0.0
        var seed = 12345L + d.date.dayOfMonth
        fun noise(): Double {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33) % 2001 - 1000) / 1000.0
        }
        fun hpa() = (1013.25 * (1.0 - (1500.0 + 500.0 + 0.25 * n) / 44330.77).pow(1.0 / 0.190263)).toFloat()
        fun fix(pe: Double, pn: Double, v: Float) {
            val lat = doc.originLat + pn / 111_200.0
            val lon = doc.originLon + pe / (111_320.0 * cos(Math.toRadians(doc.originLat)))
            lines.add(RecFormat.point("dev", Fix(t, (t - base) * 1_000_000, lat, lon, 2000.0, 5f, 3f, v, null, null, "fused", hpa(), 80, false)))
        }
        fun stand(seconds: Int) = repeat(seconds) {
            fix(e + noise() * 3, n + noise() * 3, abs(noise()).toFloat())
            t += 1000
        }
        fun go(toE: Double, toN: Double, v: Double, seen: Boolean = true) {
            val steps = maxOf(1, (hypot(toE - e, toN - n) / v).toInt())
            val fromE = e
            val fromN = n
            for (i in 1..steps) {
                e = fromE + (toE - fromE) * i / steps
                n = fromN + (toN - fromN) * i / steps
                t += 1000
                if (seen) fix(e, n, v.toFloat()) else if (i % 5 == 0) lines.add(RecFormat.baro("dev", t, (t - base) * 1_000_000, hpa()))
            }
        }
        lines.add(RecFormat.header("dev", t, "test"))
        for (lap in 1..d.laps) {
            e = 0.0; n = 0.0
            stand(30)
            go(0.0, 2000.0, 5.0)
            if (lap == d.lunchAfterLap) stand(45 * 60)
            go(300.0, 1800.0, d.speed)
            if (lap == d.blindLap) {
                go(300.0, 1400.0, d.speed)
                go(300.0, 600.0, d.speed, seen = false)
            }
            go(300.0, 200.0, d.speed)
            go(0.0, 0.0, d.speed)
            stand(40)
        }
        return lines
    }

    fun text(d: Day): String = lines(d).joinToString("\n", postfix = "\n")

    fun tempDir(): File = Files.createTempDirectory("skiin-pipe").toFile()

    /** The three days as the app would hold them after reading the files: written to a temporary folder and built from it. */
    fun days(): List<SkiDay> {
        val dir = tempDir()
        try {
            for (d in plan) File(dir, "${d.date}.csv").writeText(text(d))
            val files = RecFiles(dir)
            val builder = DayBuilder({ listOf(site) }, zone, files::lines)
            val stored = files.dates().map { Rows.of(builder.build(it), files.stamp(it), 0L) }
            return Rows.days(stored.map { it.day }, stored.flatMap { it.legs }, stored.flatMap { it.pauses })
        } finally {
            dir.deleteRecursively()
        }
    }
}
