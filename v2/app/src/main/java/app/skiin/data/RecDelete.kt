package app.skiin.data

import java.io.File
import java.time.LocalDate

/**
 * Deletes the recording of one day (spec 10, rule 13: "המחיקה בטלפון מיידית"). The raw file is the only source of a
 * day: once it is gone the processed day is dropped by the next pass of [HistoryStore], and nothing on the phone can
 * compute it again.
 */
object RecDelete {
    /**
     * Every file of [date] in [dir]: the day's file, plain or gzip, and a copy of it that an import or a restore left
     * half written. The files of other days are not touched, also when the day's own name starts theirs.
     * Returns true when no recording of the day is left (also when there was none).
     */
    fun day(dir: File, date: LocalDate): Boolean {
        val own = "$date.csv"
        for (f in dir.listFiles().orEmpty()) {
            if (!f.isFile) continue
            // "2030-01-16.csv", "2030-01-16.csv.gz", "2030-01-16.csv.incoming", "2030-01-16.csv.part"
            if (f.name == own || f.name.startsWith("$own.")) f.delete()
        }
        return RecFiles(dir).file(date) == null
    }
}
