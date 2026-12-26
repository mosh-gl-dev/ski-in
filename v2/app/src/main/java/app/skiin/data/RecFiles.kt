package app.skiin.data

import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream

/**
 * The raw recording files: one per calendar day by the clock of the phone, named by its date. This class only
 * reads them. A day's file may be plain or gzip.
 */
class RecFiles(private val dir: File) {
    private val name = Regex("""^(\d{4}-\d{2}-\d{2})\.csv(\.gz)?$""")

    /** The dates that have a recording file. */
    fun dates(): List<LocalDate> =
        (dir.list() ?: emptyArray()).mapNotNull { n -> name.matchEntire(n)?.let { runCatching { LocalDate.parse(it.groupValues[1]) }.getOrNull() } }.distinct().sorted()

    fun file(date: LocalDate): File? =
        File(dir, "$date.csv").takeIf { it.isFile } ?: File(dir, "$date.csv.gz").takeIf { it.isFile }

    /** The lines of a day's file, read as they are asked for; null when the day has no file. */
    fun lines(date: LocalDate): Sequence<String>? {
        val f = file(date) ?: return null
        return sequence { open(f.inputStream()).bufferedReader(Charsets.UTF_8).use { yieldAll(it.lineSequence()) } }
    }

    /**
     * What a day is computed from, as a text that changes when it must be computed again: the files of the day
     * and of the day before and after it (the site's clock may differ from the phone's), by size and time.
     */
    fun stamp(date: LocalDate): String =
        (-1L..1L).joinToString("|") { d -> file(date.plusDays(d))?.let { "${it.name}:${it.length()}:${it.lastModified()}" } ?: "" }

    companion object {
        /** A stream of text lines out of a file that is plain or gzip, told apart by its first two bytes. */
        fun open(input: InputStream): InputStream {
            val peek = PushbackInputStream(input.buffered(), 2)
            val head = ByteArray(2)
            var n = 0
            while (n < 2) {
                val r = peek.read(head, n, 2 - n)
                if (r < 0) break
                n += r
            }
            if (n > 0) peek.unread(head, 0, n)
            return if (n == 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte()) GZIPInputStream(peek) else peek
        }
    }
}
