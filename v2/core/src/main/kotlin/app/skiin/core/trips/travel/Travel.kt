package app.skiin.core.trips.travel

import app.skiin.core.day.Recording
import app.skiin.core.sites.SiteCatalog

/** One position of the phone with its time: what travel is told from. Never stored by this package. */
class TravelFix(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    /** What the phone reported, metres; NaN when it reported nothing (the fix is then used). */
    val accuracyM: Float = Float.NaN,
)

/** Something that happened between the ski days of a holiday, in time order. */
sealed interface TravelEvent {
    val startMs: Long
    val endMs: Long
}

/**
 * A flight. The two ends are the last fix before it and the first fix after it, so [departMs] may be at the
 * gate (or at home, when the phone went quiet there) and [arriveMs] at the baggage belt.
 */
data class Flight(
    /** The airport at the last fix before the flight (see [Places.airportNear]); null when none is near. */
    val fromAirport: Airport?,
    val toAirport: Airport?,
    /** The big city within [TravelRules.CITY_KM] of the last fix before the flight; null when none is near. */
    val fromCity: City?,
    val toCity: City?,
    val departMs: Long,
    val arriveMs: Long,
    /** From the last fix before to the first after, as the crow flies. */
    val km: Double,
    /** The phone had fixes in the air (else the flight is a silence and a jump). */
    val seenInAir: Boolean,
) : TravelEvent {
    override val startMs: Long get() = departMs
    override val endMs: Long get() = arriveMs
}

/** Time in a big city, outside every ski site: a night there, or a long visit. */
data class CityStay(
    val city: City,
    /** The first and the last fix of the stay. */
    val fromMs: Long,
    val toMs: Long,
    /** Nights inside the stay (see [TravelRules.NIGHT_HOUR]); 0 for a visit of a day. */
    val nights: Int,
) : TravelEvent {
    override val startMs: Long get() = fromMs
    override val endMs: Long get() = toMs
}

/**
 * Tells flights and city stays from the positions of a holiday. Long drives and trains are no flights: they
 * are slower than [TravelRules.FLIGHT_MIN_KMH] from door to door, and with fixes on the way no stretch of
 * them reaches [TravelRules.FLIGHT_SURE_KMH]. A silence at a ski site (the phone dozing) is
 * nothing: it neither jumps far nor lies in a city. Pure: the same fixes always give the same events.
 *
 * [isSki] tells whether a place is inside a ski site; [skiTest] makes it from the site catalogue.
 */
class Travel(private val places: Places, private val isSki: (Double, Double) -> Boolean) {

    /** The flights and city stays of [fixes] (any order; vague and broken fixes are left out), in time order. */
    fun events(fixes: List<TravelFix>): List<TravelEvent> {
        val f = clean(fixes)
        if (f.size < 2) return emptyList()
        val flights = flights(f)
        val inAir = BooleanArray(f.size)
        for ((first, last) in flights.map { it.first }) for (k in first + 1 until last) inAir[k] = true
        val out = ArrayList<TravelEvent>()
        out.addAll(flights.map { it.second })
        out.addAll(stays(f, inAir, flights.map { it.second }))
        return out.sortedWith(compareBy<TravelEvent>({ it.startMs }, { it.endMs }))
    }

    /**
     * Usable fixes in time order, one per [TravelRules.THIN_MS] except the last before a silence, without
     * fixes that jumped away and back.
     */
    private fun clean(fixes: List<TravelFix>): List<TravelFix> {
        val ok = fixes.filter {
            it.lat.isFinite() && it.lon.isFinite() && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 &&
                (it.accuracyM.isNaN() || it.accuracyM <= TravelRules.MAX_FIX_ACCURACY_M)
        }.sortedBy { it.timeMs }
        val out = ArrayList<TravelFix>(ok.size)
        for ((i, p) in ok.withIndex()) {
            val prev = out.lastOrNull()
            if (prev != null && p.timeMs == prev.timeMs) continue
            val lastBeforeSilence = i + 1 < ok.size && ok[i + 1].timeMs - p.timeMs >= TravelRules.THIN_MS
            if (prev == null || i == ok.size - 1 || p.timeMs - prev.timeMs >= TravelRules.THIN_MS || lastBeforeSilence) out.add(p)
        }
        return withoutSpikes(out)
    }

    /**
     * Leaves out a fix far from both its neighbours while they are near each other: a position that jumped
     * away and back (a wrong network fix), not a journey. See [TravelRules.SPIKE_RATIO].
     */
    private fun withoutSpikes(f: List<TravelFix>): List<TravelFix> {
        if (f.size < 3) return f
        val out = ArrayList<TravelFix>(f.size)
        out.add(f[0])
        for (k in 1 until f.size - 1) {
            val prev = out.last()
            val next = f[k + 1]
            val there = km(prev, f[k])
            val back = km(f[k], next)
            val spike = there >= TravelRules.FLIGHT_MIN_KM && back >= TravelRules.FLIGHT_MIN_KM &&
                km(prev, next) <= TravelRules.SPIKE_RATIO * minOf(there, back)
            if (!spike) out.add(f[k])
        }
        out.add(f.last())
        return out
    }

    private fun km(a: TravelFix, b: TravelFix) = Places.km(a.lat, a.lon, b.lat, b.lon)

    private fun kmh(km: Double, ms: Long) = if (ms <= 0) Double.POSITIVE_INFINITY else km / (ms / 3_600_000.0)

    private fun airborne(km: Double, ms: Long): Boolean {
        val v = kmh(km, ms)
        return v >= TravelRules.FLIGHT_MIN_KMH || (km >= TravelRules.LONG_JUMP_KM && v >= TravelRules.LONG_JUMP_MIN_KMH)
    }

    /**
     * Stretches between two fixes that no car or train covers are in the air; such stretches less than
     * [TravelRules.AIR_MERGE_MS] apart are one flight, and it counts when its two ends are at least
     * [TravelRules.FLIGHT_MIN_KM] apart, still too fast for the ground (so a fix that jumped away and back is none).
     * Returns the index of the first and the last fix of every flight with the flight.
     */
    private fun flights(f: List<TravelFix>): List<Pair<Pair<Int, Int>, Flight>> {
        val runs = ArrayList<IntArray>()
        for (i in 0 until f.size - 1) {
            if (!airborne(km(f[i], f[i + 1]), f[i + 1].timeMs - f[i].timeMs)) continue
            val last = runs.lastOrNull()
            if (last != null && f[i].timeMs - f[last[1]].timeMs <= TravelRules.AIR_MERGE_MS) last[1] = i + 1
            else runs.add(intArrayOf(i, i + 1))
        }
        val out = ArrayList<Pair<Pair<Int, Int>, Flight>>()
        for ((a, b) in runs.map { it[0] to it[1] }) {
            val from = f[a]
            val to = f[b]
            val d = km(from, to)
            if (d < TravelRules.FLIGHT_MIN_KM || !airborne(d, to.timeMs - from.timeMs)) continue
            // with fixes on the way the two ends are inside the cruise and not at the stations, so a fast train
            // passes the test above; a silence and a jump (one pair) has its ends where the journey began and ended
            if (b - a >= 2 && !surelyFlew(f, a, b)) continue
            val flight = Flight(
                places.airportNear(from.lat, from.lon), places.airportNear(to.lat, to.lon),
                places.cityNear(from.lat, from.lon), places.cityNear(to.lat, to.lon),
                from.timeMs, to.timeMs, d, b - a >= 2,
            )
            out.add((a to b) to flight)
        }
        return out
    }

    /**
     * Was some stretch of the fixes [a]..[b], at least [TravelRules.FLIGHT_SURE_KM] long, faster than any train
     * ([TravelRules.FLIGHT_SURE_KMH])? A jump between two neighbours that is a flight by its length alone
     * ([TravelRules.LONG_JUMP_KM]) counts as well.
     */
    private fun surelyFlew(f: List<TravelFix>, a: Int, b: Int): Boolean {
        for (i in a until b) {
            var j = i + 1
            while (j < b && km(f[i], f[j]) < TravelRules.FLIGHT_SURE_KM) j++
            val d = km(f[i], f[j])
            val v = kmh(d, f[j].timeMs - f[i].timeMs)
            if (d >= TravelRules.FLIGHT_SURE_KM && v >= TravelRules.FLIGHT_SURE_KMH) return true
            if (j == i + 1 && d >= TravelRules.LONG_JUMP_KM && v >= TravelRules.LONG_JUMP_MIN_KMH) return true
        }
        return false
    }

    /**
     * Rows of fixes in one big city and in no ski site, with silences of at most [TravelRules.CITY_MAX_GAP_MS];
     * rows of the same city less than [TravelRules.CITY_MERGE_MS] apart, with no flight between, are one stay
     * (a ski day away from the hotel). A stay counts with a night or from [TravelRules.CITY_STAY_MIN_MS].
     */
    private fun stays(f: List<TravelFix>, inAir: BooleanArray, flights: List<Flight>): List<CityStay> {
        val raw = ArrayList<CityStay>()
        var city: City? = null
        var first = 0L
        var last = 0L
        fun close() {
            val c = city ?: return
            raw.add(CityStay(c, first, last, nights(first, last, c.lon)))
            city = null
        }
        for ((k, p) in f.withIndex()) {
            val c = if (inAir[k]) null else places.cityNear(p.lat, p.lon)?.takeIf { !isSki(p.lat, p.lon) }
            if (c != null && c === city && p.timeMs - last <= TravelRules.CITY_MAX_GAP_MS) {
                last = p.timeMs
                continue
            }
            close()
            if (c != null) {
                city = c
                first = p.timeMs
                last = p.timeMs
            }
        }
        close()
        val merged = ArrayList<CityStay>()
        for (s in raw) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.city === s.city && s.fromMs - prev.toMs <= TravelRules.CITY_MERGE_MS &&
                flights.none { it.departMs >= prev.toMs && it.arriveMs <= s.fromMs }
            ) {
                // counted anew over the whole stay: a night may lie in the silence between the two rows
                merged[merged.size - 1] = CityStay(s.city, prev.fromMs, s.toMs, nights(prev.fromMs, s.toMs, s.city.lon))
            } else {
                merged.add(s)
            }
        }
        return merged.filter { it.nights > 0 || it.toMs - it.fromMs >= TravelRules.CITY_STAY_MIN_MS }
    }

    companion object {
        private const val DAY_MS = 86_400_000L

        /** The usable positions of a recording (no mock positions), for [events]. */
        fun fixes(rec: Recording): List<TravelFix> =
            rec.points.filter { it.hasPosition && !it.mock }.map { TravelFix(it.timeMs, it.lat, it.lon, it.hAcc) }

        /** "Inside a ski site" by the one answer of the catalogue (spec 10, rule 5). */
        fun skiTest(catalog: SiteCatalog): (Double, Double) -> Boolean = { lat, lon -> catalog.siteAt(lat, lon) != null }

        /** How many times [TravelRules.NIGHT_HOUR] of the solar clock at longitude [lon] falls in [fromMs]..[toMs]. */
        fun nights(fromMs: Long, toMs: Long, lon: Double): Int {
            if (toMs < fromMs) return 0
            val offset = Math.round(lon / 15.0 * 3_600_000.0)
            val h = TravelRules.NIGHT_HOUR * 3_600_000L
            val a = fromMs + offset - h
            val b = toMs + offset - h
            return (Math.floorDiv(b, DAY_MS) - Math.floorDiv(a - 1, DAY_MS)).toInt()
        }
    }
}
