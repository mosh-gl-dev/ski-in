package app.skiin.data

import app.skiin.core.trips.RecSplit
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.time.LocalDate
import java.time.ZoneId

/** What an import did. Counts only: nothing of the content of a recording is ever reported or logged. */
class ImportResult(val daysAdded: Int, val daysKept: Int, val lines: Int, val skippedLines: Int)

/**
 * The one-time import of a recording of the first app (H, P and E lines, plain or gzip): its lines are copied,
 * untouched, into the recording folder as one file per day, the way the recording service files them. A day
 * that already has a file is left as it is, so nothing recorded is ever overwritten and a second import of the
 * same file adds nothing.
 */
class RecImporter(private val dir: File, private val zone: ZoneId) {
    fun import(input: InputStream): ImportResult {
        dir.mkdirs()
        val parts = HashMap<LocalDate, File>()
        // few files are kept open at a time; a day whose turn comes again is opened to be added to
        val open = LinkedHashMap<LocalDate, BufferedWriter>(8, .75f, true)
        val split = RecSplit(zone)
        try {
            RecFiles.open(input).bufferedReader(Charsets.UTF_8).use { reader ->
                split.split(reader.lineSequence()) { day, line ->
                    val w = open[day] ?: run {
                        if (open.size >= MAX_OPEN) {
                            val oldest = open.keys.first()
                            open.remove(oldest)?.close()
                        }
                        val f = parts.getOrPut(day) { File(dir, "$day.csv$PART").also { it.delete() } }
                        BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8), 64 * 1024).also { open[day] = it }
                    }
                    w.write(line)
                    w.write("\n")
                }
            }
            open.values.forEach { it.close() }
            open.clear()
            var added = 0
            var kept = 0
            for ((day, part) in parts) {
                val target = File(dir, "$day.csv")
                if (target.exists() || File(dir, "$day.csv.gz").exists() || !part.renameTo(target)) {
                    part.delete()
                    kept++
                } else added++
            }
            return ImportResult(added, kept, split.days.values.sum(), split.skipped)
        } catch (t: Throwable) {
            open.values.forEach { runCatching { it.close() } }
            parts.values.forEach { it.delete() }
            throw t
        }
    }

    private companion object {
        const val PART = ".part"
        const val MAX_OPEN = 8
    }
}
