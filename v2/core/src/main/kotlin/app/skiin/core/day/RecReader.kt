package app.skiin.core.day

/**
 * One line of a recording file as it was written: a position (P) or a pressure-only record (B).
 * NaN = the field is empty. Never changed by the cleanup.
 */
class RawPoint(
    /** Its place in the file, from 0: the order in which the lines were saved. */
    val index: Int,
    val timeMs: Long,
    /** The phone's clock since boot, 0 when the line has none. */
    val elapsedNs: Long,
    val hasPosition: Boolean,
    val lat: Double,
    val lon: Double,
    /** The altitude that came with the position (satellites), metres. */
    val gpsAlt: Double,
    val hAcc: Float,
    val speed: Float,
    val bearing: Float,
    val provider: String,
    val pressureHpa: Float,
    val mock: Boolean,
)

/** An E line: something the recording service noted (doze, boot, power saving). */
class RawEvent(val timeMs: Long, val type: String, val detail: String)

/** What a recording file holds, in file order. */
class Recording(val points: List<RawPoint>, val events: List<RawEvent>)

/**
 * Reads the lines of a recording file (the format is described in `core/rec/RecFormat.kt`). The first app's
 * files have P and E lines only, with the pressure inside P. Lines of other kinds, and lines that cannot be
 * read, are skipped: one bad line must not lose a day. A P line whose latitude or longitude is no place on
 * earth keeps its time and its pressure and has no position.
 */
object RecReader {
    fun read(lines: Sequence<String>): Recording {
        val points = ArrayList<RawPoint>()
        val events = ArrayList<RawEvent>()
        val f = ArrayList<String>(18)
        for (line in lines) {
            if (line.length < 3 || line[1] != ',') continue
            when (line[0]) {
                'P' -> {
                    split(line, f)
                    if (f.size < 14) continue
                    val t = f[2].toLongOrNull() ?: continue
                    val lat = f[4].toDoubleOrNull() ?: continue
                    val lon = f[5].toDoubleOrNull() ?: continue
                    val onEarth = lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0
                    points.add(
                        RawPoint(
                            points.size, t, f[3].toLongOrNull() ?: 0L, onEarth, lat, lon,
                            f[6].toDoubleOrNull() ?: Double.NaN, num(f[8]), num(f[10]), num(f[12]), f[13],
                            num(f.getOrNull(14)), f.getOrNull(16) == "1",
                        ),
                    )
                }
                'B' -> {
                    split(line, f)
                    if (f.size < 5) continue
                    val t = f[2].toLongOrNull() ?: continue
                    val p = num(f[4])
                    if (p.isNaN()) continue
                    points.add(
                        RawPoint(
                            points.size, t, f[3].toLongOrNull() ?: 0L, false, Double.NaN, Double.NaN, Double.NaN,
                            Float.NaN, Float.NaN, Float.NaN, "", p, false,
                        ),
                    )
                }
                'E' -> {
                    split(line, f)
                    if (f.size < 4) continue
                    events.add(RawEvent(f[2].toLongOrNull() ?: continue, f[3], f.getOrNull(4) ?: ""))
                }
            }
        }
        return Recording(points, events)
    }

    private fun num(s: String?): Float = s?.toFloatOrNull() ?: Float.NaN

    /** RFC-4180 fields of one line. */
    private fun split(line: String, out: ArrayList<String>) {
        out.clear()
        if (line.indexOf('"') < 0) {
            var from = 0
            while (true) {
                val c = line.indexOf(',', from)
                if (c < 0) {
                    out.add(line.substring(from)); return
                }
                out.add(line.substring(from, c)); from = c + 1
            }
        }
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"'); i++
                    } else quoted = false
                } else sb.append(ch)
            } else if (ch == '"') quoted = true
            else if (ch == ',') {
                out.add(sb.toString()); sb.setLength(0)
            } else sb.append(ch)
            i++
        }
        out.add(sb.toString())
    }
}
