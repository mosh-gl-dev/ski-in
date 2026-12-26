package app.skiin.core.trips

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Splits a recording of many days (the first app's export: H, P and E lines) into the lines of each calendar
 * day by the clock of [zone], the way the recording service files them. Every line is passed on exactly as it
 * was read; nothing is parsed but its kind and its time, and nothing of it is ever logged.
 */
class RecSplit(private val zone: ZoneId) {
    /** How many lines went to each day, in the order the days first appeared. */
    val days = LinkedHashMap<LocalDate, Int>()
    /** Lines that are no record of a known kind or carry no time: they are left out. */
    var skipped = 0
        private set
    private var header: String? = null

    /**
     * Hands every record of [lines] to [sink] with its day. The header line of the file, when it has one, is
     * handed over as the first line of every day, so each day file is a whole recording file by itself.
     */
    fun split(lines: Sequence<String>, sink: (LocalDate, String) -> Unit) {
        for (line in lines) {
            if (line.length < 3 || line[1] != ',') {
                if (line.isNotBlank()) skipped++
                continue
            }
            when (line[0]) {
                'H' -> if (header == null) header = line
                'P', 'B', 'E' -> {
                    val t = time(line)
                    if (t == null) {
                        skipped++
                        continue
                    }
                    val day = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
                    val n = days[day]
                    if (n == null) header?.let { sink(day, it) }
                    days[day] = (n ?: 0) + 1
                    sink(day, line)
                }
                else -> skipped++
            }
        }
    }

    /** The third field of a record: its time. The second, the device id, may be quoted. */
    private fun time(line: String): Long? {
        var i = 2
        if (i < line.length && line[i] == '"') {
            i++
            while (i < line.length) {
                if (line[i] == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') i++ else break
                }
                i++
            }
        }
        val a = line.indexOf(',', i)
        if (a < 0) return null
        val b = line.indexOf(',', a + 1).let { if (it < 0) line.length else it }
        return line.substring(a + 1, b).toLongOrNull()?.takeIf { it > 0 }
    }
}
