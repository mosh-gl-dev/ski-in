package app.skiin.dev

import app.skiin.core.day.DayReader
import app.skiin.core.day.RecReader
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

/**
 * The lines of the day screen on the real Ischgl recording (15 to 17 December 2026). The file is not in the
 * repository: its path comes from the environment variable SKIIN_REAL_CSV and the test is skipped without it.
 * It writes counts only (no times, no coordinates) to build/day-rows-report.txt.
 */
class RealDayRowsTest {
    @Test
    fun everyLiftAndEveryCountedDescentOfIschglIsALine() {
        val path = System.getenv("SKIIN_REAL_CSV")
        assumeTrue("SKIIN_REAL_CSV is not set", !path.isNullOrBlank())
        val f = File(path!!)
        assumeTrue("no file at SKIIN_REAL_CSV", f.isFile)
        val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
        val rec = input.bufferedReader(Charsets.UTF_8).use { RecReader.read(it.lineSequence()) }
        val maps = File("src/main/assets/maps")
        val doc = SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText())
        val reader = DayReader(doc, Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText()))
        val out = StringBuilder()
        for (d in 15..17) {
            val from = LocalDate.of(2026, 12, d).atStartOfDay().toInstant(ZoneOffset.ofHours(1)).toEpochMilli()
            val story = reader.read(rec, from, from + 86_400_000L)
            val rows = DayRows.of(story, doc)
            assertEquals(story.lifts.size + story.descents.size, rows.size)
            assertEquals(story.totals.runs, rows.count { !it.lift })
            assertEquals(story.totals.lifts, rows.count { it.lift })
            // in order, and every named lift carries the code of the map
            assertTrue(rows.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
            assertEquals(story.lifts.count { it.liftId != null }, rows.count { it.lift && (it.signs.isNotEmpty() || it.name != null) })
            out.append("$d.12: ${rows.size} lines = ${rows.count { it.lift }} lifts (${rows.count { it.lift && it.signs.isNotEmpty() }} with a code) + ")
            out.append("${rows.count { !it.lift }} descents (${rows.count { !it.lift && it.signs.isNotEmpty() }} with run numbers, ${rows.count { it.routeUnknown }} way unknown)\n")
        }
        File("build").mkdirs()
        File("build/day-rows-report.txt").writeText(out.toString())
    }
}
