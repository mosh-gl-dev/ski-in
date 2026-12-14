package app.skiin.viewer

import app.skiin.data.CsvFormat
import app.skiin.data.MapEditEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The ready-made map of Ischgl (tools/build_ischgl_edits.py -> data-sources/ischgl/ischgl_map.csv) must be
 * readable by the importer and survive the merge of suggestions as lifts and places. Skipped when the file
 * was not generated.
 */
class IschglPackTest {
    @Test
    fun thePackIsReadAndMerged() {
        val file = sequenceOf("../data-sources/ischgl/ischgl_map.csv", "data-sources/ischgl/ischgl_map.csv").map { File(it) }.firstOrNull { it.exists() }
        assumeTrue(file != null)
        val edits = ArrayList<MapEditEntity>()
        var bad = 0
        for (line in file!!.readLines(Charsets.UTF_8)) {
            when (val r = CsvFormat.decode(line)) {
                null -> bad++
                is CsvFormat.Record.MapEdit -> edits.add(r.edit)
                else -> {}
            }
        }
        assertEquals(0, bad)
        assertTrue(edits.size > 200)
        assertEquals(edits.size, edits.map { it.editId }.toSet().size)
        val merged = EditConsensus.merge(edits, Enu(46.98, 10.31), "me")
        println("ischgl pack: rows=${edits.size} lifts=${merged.lifts.size} points=${merged.points.size} rejected=${merged.rejected.size}")
        val named = merged.lifts.count { it.name.isNotBlank() }
        println("ischgl pack: named lifts=$named subs=${merged.lifts.groupingBy { it.sub }.eachCount()} places=${merged.points.groupingBy { it.sub }.eachCount()}")
        assertTrue(merged.lifts.size >= 40)
        assertTrue(merged.points.size >= 120)
        assertTrue(named >= 40)
    }
}
