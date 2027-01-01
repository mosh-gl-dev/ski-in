package app.skiin.history

import kotlin.math.abs

/**
 * Which ski sites the positions of a recording file lie in, by id only. The recording service tells [HistorySites]
 * where it records as it goes; a file that came to the phone another way (a restore, a transfer from the old phone,
 * an import) was never told of, and its day would be read without the map of its site. No Android here.
 */
object RecSites {
    /** One position in this long is looked at, ms: nobody crosses a ski site in less. */
    const val EVERY_MS = 120_000L

    /** A position nearer than this to the last one looked at, in degrees of latitude (about 300 m), says nothing new. */
    private const val MOVED_DEG = 0.003

    /**
     * The ids that [siteAt] gives for the positions of [lines] (the P lines of a recording file, see
     * `core/rec/RecFormat.kt`: the time is field 2, latitude and longitude fields 4 and 5). Lines that cannot be
     * read are skipped.
     */
    fun of(lines: Sequence<String>, siteAt: (Double, Double) -> String?): Set<String> {
        val out = LinkedHashSet<String>()
        var lastMs = Long.MIN_VALUE
        var lastLat = Double.NaN
        var lastLon = Double.NaN
        for (line in lines) {
            if (!line.startsWith("P,")) continue
            val f = line.split(',', limit = 7)
            if (f.size < 6) continue
            val t = f[2].toLongOrNull() ?: continue
            // files joined from two phones are not in time order: a step back in time is looked at as well
            if (lastMs != Long.MIN_VALUE && t >= lastMs && t - lastMs < EVERY_MS) continue
            val lat = f[4].toDoubleOrNull() ?: continue
            val lon = f[5].toDoubleOrNull() ?: continue
            if (!(lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0)) continue
            lastMs = t
            // a phone asleep in the hotel gives the same place all night
            if (abs(lat - lastLat) < MOVED_DEG && abs(lon - lastLon) < MOVED_DEG) continue
            lastLat = lat
            lastLon = lon
            val id = siteAt(lat, lon)
            if (!id.isNullOrEmpty()) out.add(id)
        }
        return out
    }
}
