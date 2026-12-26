package app.skiin.data

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.trips.DayBuilder
import app.skiin.core.trips.LegType
import app.skiin.core.trips.Records
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Stats
import app.skiin.core.trips.StatsRange
import app.skiin.core.trips.Trips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.GZIPOutputStream

/**
 * The whole way of "הגלישות שלי" without a phone: recording files -> the day builder (the day reader inside) ->
 * the rows of the database -> days again -> holidays and totals. The database itself is Android's and is not
 * opened here: the rows go through memory the way they would go through the tables.
 *
 * The made-up mountain is the one of the reader's own tests: a plane that rises 25 m for every 100 m north,
 * a chair lift 2 km straight up it (500 m) and one blue run back down.
 */
class PipelineTest {
    private val zone = Synth.zone
    private val doc = Synth.doc
    private val heights = Synth.heights
    private val site = Synth.site
    private val d1 = Synth.first
    private val plan = Synth.plan

    /** Files -> days -> rows -> days: what the worker does, with memory in the place of the tables. */
    private fun through(dir: File, sites: List<SiteMap>, fileZone: ZoneId): List<SkiDay> {
        val files = RecFiles(dir)
        val builder = DayBuilder({ sites }, fileZone, files::lines)
        val stored = files.dates().map { Rows.of(builder.build(it), files.stamp(it), 0L) }
        val back = Rows.days(stored.map { it.day }, stored.flatMap { it.legs }, stored.flatMap { it.pauses })
        // nothing is lost on the way through the rows
        for ((a, b) in files.dates().map(builder::build).zip(back)) {
            assertEquals(a.sum, b.sum)
            assertEquals(a.legs, b.legs)
            assertEquals(a.site.key, b.site.key)
        }
        return back
    }

    private fun tempDir(): File = Synth.tempDir()

    @Test
    fun threeSyntheticDaysBecomeOneHolidayWithTheRightTotals() {
        val dir = tempDir()
        try {
            for (d in plan) File(dir, "${d.date}.csv").writeText(Synth.text(d))
            val before = dir.listFiles()!!.associate { it.name to (it.length() to it.lastModified()) }
            val days = through(dir, listOf(site), zone)
            assertEquals(3, days.size)
            assertEquals(listOf(3, 2, 4), days.map { it.sum.runs })
            assertEquals(listOf(3, 2, 4), days.map { it.sum.lifts })
            assertTrue(days.all { it.skiDay && it.site.key == "t" })
            // legs and totals tell the same story
            for (d in days) {
                assertEquals(d.sum.runs, d.legs.count { it.type == LegType.DESCENT })
                assertEquals(d.sum.lifts, d.legs.count { it.type == LegType.LIFT })
                assertEquals(d.sum.skiM, d.descents.sumOf { it.lengthM }, 1.0)
            }
            val trips = Trips.group(days)
            assertEquals(1, trips.size)
            val t = trips[0]
            assertEquals(d1.toString(), t.id)
            assertEquals(9, t.sum.runs)
            assertEquals(9, t.sum.lifts)
            assertEquals(3, t.sum.days)
            // the run is 2,321 m long and 500 m high, the lift 2,000 m
            assertEquals(9 * 2321.0, t.sum.skiM, 9 * 120.0)
            assertEquals(9 * 500.0, t.sum.descentM, 9 * 40.0)
            assertEquals(9 * 2000.0, t.sum.liftM, 9 * 100.0)
            // every known metre was on the one blue run; the metres completed where there were no positions have no colour
            assertEquals(0.0, t.sum.redM + t.sum.blackM, 0.0)
            assertEquals(t.sum.skiM, t.sum.blueM, 1100.0)
            assertTrue(t.sum.blueM <= t.sum.skiM + 1.0)
            // the records: the fastest descent is one of the second day (12 m/s = 43 km/h, an average, never a top speed)
            val fastest = Records.fastest(t.days)!!
            assertEquals(d1.plusDays(1), fastest.day.date)
            assertEquals(43.2, fastest.leg.avgKmh!!.toDouble(), 3.0)
            assertEquals(d1.plusDays(2), t.records.bigDay!!.date)
            val stats = Stats.of(days, StatsRange.ALL, d1.plusDays(30))
            assertEquals(t.sum, stats.sum)
            assertEquals(1, stats.trips)
            val row = Rows.holiday(t)
            assertEquals(9, row.runs)
            // the raw files are only read
            assertEquals(before, dir.listFiles()!!.associate { it.name to (it.length() to it.lastModified()) })
            report("synthetic", days)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anImportedFileGivesTheSameDaysPlainOrGzipAndNeverOverwrites() {
        val whole = plan.joinToString("") { Synth.text(it) }.toByteArray()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(whole) } }.toByteArray()
        val direct = tempDir()
        val plain = tempDir()
        val zipped = tempDir()
        try {
            for (d in plan) File(direct, "${d.date}.csv").writeText(Synth.text(d))
            val want = through(direct, listOf(site), zone).map { it.sum }
            val r1 = RecImporter(plain, zone).import(whole.inputStream())
            assertEquals(3, r1.daysAdded)
            assertEquals(0, r1.daysKept)
            assertEquals(want, through(plain, listOf(site), zone).map { it.sum })
            val r2 = RecImporter(zipped, zone).import(gz.inputStream())
            assertEquals(3, r2.daysAdded)
            assertEquals(want, through(zipped, listOf(site), zone).map { it.sum })
            // a second import adds nothing and changes no file
            val before = plain.listFiles()!!.associate { it.name to (it.length() to it.lastModified()) }
            val again = RecImporter(plain, zone).import(whole.inputStream())
            assertEquals(0, again.daysAdded)
            assertEquals(3, again.daysKept)
            assertEquals(before, plain.listFiles()!!.associate { it.name to (it.length() to it.lastModified()) })
            // a phone whose clock is far from the site's still gets the site's days: the files are cut elsewhere
            val far = tempDir()
            try {
                RecImporter(far, ZoneId.of("Asia/Tokyo")).import(whole.inputStream())
                val days = through(far, listOf(site), ZoneId.of("Asia/Tokyo")).filter { it.skiDay }
                assertEquals(want.map { it.runs }, days.map { it.sum.runs })
            } finally {
                far.deleteRecursively()
            }
        } finally {
            direct.deleteRecursively(); plain.deleteRecursively(); zipped.deleteRecursively()
        }
    }

    @Test
    fun aDayAwayFromEverySiteIsStoredAsNoSkiDay() {
        val dir = tempDir()
        try {
            File(dir, "$d1.csv").writeText(Synth.text(plan[0]))
            val elsewhere = SiteMap(SiteRef("x", "רחוק", "Far", "", 45.0, 6.5, zone.id, 5.0), doc, heights)
            val days = through(dir, listOf(elsewhere), zone)
            assertEquals(1, days.size)
            assertFalse(days[0].skiDay)
            assertTrue(Trips.group(days).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * The same on the real Ischgl recording. The file is not in the repository: its path comes from SKIIN_REAL_CSV
     * and the test is skipped without it. It is cut into day files in a temporary folder outside the repository,
     * which is deleted at the end; the report holds counts and totals only (no times of day, no coordinates).
     */
    @Test
    fun theRealIschglHoliday() {
        val path = System.getenv("SKIIN_REAL_CSV")
        assumeTrue("SKIIN_REAL_CSV is not set", !path.isNullOrBlank())
        val f = File(path!!)
        assumeTrue("no file at SKIIN_REAL_CSV", f.isFile)
        val maps = File("src/main/assets/maps")
        val real = SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText())
        val ischgl = SiteMap(
            SiteRef("3e67d6a45d39", real.titleHe, real.titleEn, "אוסטריה", real.originLat, real.originLon, zone.id, real.radiusKm),
            real, Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText()),
        )
        val dir = tempDir()
        try {
            val r = f.inputStream().use { RecImporter(dir, zone).import(it) }
            assertTrue(r.daysAdded >= 3)
            val days = through(dir, listOf(ischgl), zone)
            val trips = Trips.group(days)
            report("real: ${r.daysAdded} day files", days)
            val t = trips.first { it.first == LocalDate.of(2026, 12, 15) }
            assertEquals(LocalDate.of(2026, 12, 17), t.days[2].date)
            // the day reader's own numbers of these three days: 44 descents and 42 lift rides
            val three = t.days.take(3)
            assertEquals(44, three.sumOf { it.sum.runs })
            assertEquals(42, three.sumOf { it.sum.lifts })
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Counts and totals for whoever reads the result: build/history-pipeline-report.txt. */
    private fun report(title: String, days: List<SkiDay>) {
        val sb = StringBuilder("---- $title\n")
        for (d in days) {
            sb.append("${d.date} ${if (d.skiDay) "ski day" else "no ski day"} site '${d.site.key}': ${d.sum.runs} descents, ${d.sum.lifts} lifts, ")
            sb.append("${"%.1f".format(d.sum.skiM / 1000)} km (${"%.1f".format(d.sum.estimatedM / 1000)} estimated), ${d.sum.descentM.toInt()} m down, ")
            sb.append("${"%.1f".format(d.sum.netSkiMs / 3_600_000.0)} h net, ${d.legs.count { it.routeUnknown }} way unknown, ${d.legs.count { it.type == LegType.REST }} rests, ${d.legs.count { it.type == LegType.NO_POSITION }} gaps\n")
        }
        for (t in Trips.group(days)) {
            val s = t.sum
            sb.append("holiday ${t.first}..${t.last} at '${t.site.key}': ${s.days} ski days, ${s.runs} descents, ${s.lifts} lifts, ${"%.1f".format(s.skiM / 1000)} km, ")
            sb.append("${s.descentM.toInt()} m down, ${"%.1f".format(s.liftM / 1000)} km of lifts, fastest descent ${t.records.fastest?.leg?.avgKmh?: "-"} km/h average, ")
            sb.append("longest ${t.records.longest?.leg?.lengthM?.toInt() ?: "-"} m, biggest day ${t.records.bigDay?.date ?: "-"}\n")
        }
        File("build").mkdirs()
        File("build/history-pipeline-report.txt").appendText(sb.toString())
    }
}
