package app.skiin.core.transfer

/**
 * What export, import and backup need to know of a line of a recording file (core/rec/RecFormat.kt): its kind,
 * its time, and the same line without the install's id. Nothing else of a line is parsed, and no line is logged.
 */
object RecLines {
    /** The kinds of record a recording file holds. */
    private const val KINDS = "HPBE"

    /** True for a line of a recording file: a header, a position, a pressure record or an event. */
    fun isRecord(line: String): Boolean = line.length >= 2 && line[1] == ',' && line[0] in KINDS

    /** The time of a P, B or E line (its third field); null for a header or a line that has none. */
    fun time(line: String): Long? {
        if (line.length < 3 || line[1] != ',' || line[0] !in "PBE") return null
        val start = skipField(line, 2)
        if (start >= line.length) return null
        var end = line.indexOf(',', start)
        if (end < 0) end = line.length
        return line.substring(start, end).toLongOrNull()
    }

    /**
     * The line without the random id of the install that recorded it, and a header also without the nickname the
     * first app kept there: spec 11, "הקובץ ... אינו כולל שם, מספר טלפון או מזהה חשבון". The day reader never
     * reads either field. Other lines come back unchanged.
     */
    fun scrub(line: String): String {
        if (!isRecord(line)) return line
        if (line[0] != 'H') {
            // P,<deviceId>,<timeMs>,...: the second field goes
            val next = skipField(line, 2)
            return if (next > line.length) line else line.substring(0, 2) + line.substring(next - 1)
        }
        // H,<formatVersion>,<deviceId>,<nickname>,<timeMs>,<appVersion>: the third and fourth fields go
        val id = skipField(line, 2)
        if (id > line.length) return line
        val nick = skipField(line, id)
        if (nick > line.length) return line.substring(0, id)
        val rest = skipField(line, nick)
        return line.substring(0, id) + "," + if (rest > line.length) "" else "," + line.substring(rest)
    }

    /**
     * "זמן הקלטה" of a day: the sum of the steps between consecutive P and B records that are not longer than
     * [TransferRules.RECORDED_STEP_MAX_MS]. A gap adds nothing, so a day with a long pause is not counted longer.
     */
    fun recordedMs(lines: Sequence<String>): Long {
        var last = -1L
        var sum = 0L
        for (line in lines) {
            if (line.isEmpty() || (line[0] != 'P' && line[0] != 'B')) continue
            val t = time(line) ?: continue
            if (last >= 0) {
                val d = t - last
                if (d in 1..TransferRules.RECORDED_STEP_MAX_MS) sum += d
            }
            if (t > last) last = t
        }
        return sum
    }

    /** The index just after the field that starts at [from] and its comma; a quoted field may hold commas. */
    private fun skipField(line: String, from: Int): Int {
        var i = from
        if (i < line.length && line[i] == '"') {
            i++
            while (i < line.length) {
                if (line[i] == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') i++ else break
                }
                i++
            }
        }
        val comma = line.indexOf(',', i)
        return if (comma < 0) line.length + 1 else comma + 1
    }
}
