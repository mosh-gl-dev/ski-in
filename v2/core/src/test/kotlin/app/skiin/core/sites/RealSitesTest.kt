package app.skiin.core.sites

import app.skiin.core.Rules
import app.skiin.core.day.RecReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * The catalogue and the state machine on a real recording. The file is not in the repository: its path comes
 * from the environment variable SKIIN_REAL_CSV, and the test is skipped without it. It writes counts only,
 * never a coordinate, to build/sites-report.txt.
 */
class RealSitesTest {
    @Test
    fun everyUsablePositionOfTheRecordingIsReplayed() {
        val path = System.getenv("SKIIN_REAL_CSV")
        assumeTrue("SKIIN_REAL_CSV is not set", !path.isNullOrBlank())
        val f = File(path!!)
        assumeTrue("no file at SKIIN_REAL_CSV", f.isFile)
        val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
        val rec = input.bufferedReader(Charsets.UTF_8).use { RecReader.read(it.lineSequence()) }
        val cat = Places.catalog
        val machine = RecMachine(cat)

        var mem = RecMem()
        val bySite = HashMap<String, Int>()
        val notes = ArrayList<String>()
        var usable = 0
        var nextMs = 0L
        for (p in rec.points.sortedBy { it.timeMs }) {
            if (!p.hasPosition || !(p.hAcc <= Rules.USABLE_ACCURACY_M)) continue
            usable++
            if (p.timeMs < nextMs) continue
            nextMs = p.timeMs + Rules.REC_PLACE_EVERY_MS
            // the first position is taken with the app open, as on the morning the app was installed
            val step = machine.step(mem, RecEvent.Position(p.lat, p.lon, p.hAcc, p.speed.takeUnless { it.isNaN() }, appOpen = mem.anchor.isEmpty(), usable = true), p.timeMs)
            mem = step.mem
            for (n in step.notes) notes.add("${p.timeMs} $n")
            val here = mem.siteNow(p.timeMs)
            bySite[here] = (bySite[here] ?: 0) + 1
        }
        val names = bySite.entries.sortedByDescending { it.value }.joinToString("\n") { (id, n) -> "$n\t${cat.site(id)?.en ?: "(outside every site)"}" }
        File("build").mkdirs()
        File("build/sites-report.txt").writeText("usable positions $usable\nplace worked out, by site:\n$names\n\nnotes:\n${notes.joinToString("\n")}\nend: ${mem.mode} anchor=${cat.site(mem.anchor)?.en}\n")
        assertTrue("usable positions", usable > 100)
        // the days were skied at Ischgl, the phone got there, and the journey home ended the recording
        assertEquals(Places.ISCHGL, bySite.filterKeys { it.isNotEmpty() }.maxByOrNull { it.value }?.key)
        assertTrue(notes.any { Places.ISCHGL in it })
        assertTrue(notes.last().contains("Ended"))
        assertEquals(RecMode.Sleeping, mem.mode)
    }
}
