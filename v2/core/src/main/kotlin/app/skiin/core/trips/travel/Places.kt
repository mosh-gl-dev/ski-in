package app.skiin.core.trips.travel

import app.skiin.core.sites.Geo
import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** An airport with scheduled flights (OurAirports, public domain). */
class Airport(
    /** The three-letter IATA code: "TLV". */
    val iata: String,
    /** The airport's own name: "Ben Gurion International Airport". */
    val name: String,
    /** The city it serves, in Latin letters: "Tel Aviv". May be empty. */
    val city: String,
    /** The city it serves in Hebrew: "תל אביב"; empty when there is none. */
    val cityHe: String,
    /** ISO 3166 alpha-2; "ZZ" when not known. */
    val country: String,
    val lat: Double,
    val lon: Double,
    /** OurAirports "large_airport" (else "medium_airport"). */
    val large: Boolean,
) {
    /** The city it serves in the language asked for, else in the other one, else the airport's name. */
    fun cityName(hebrew: Boolean): String = when {
        hebrew && cityHe.isNotEmpty() -> cityHe
        city.isNotEmpty() -> city
        cityHe.isNotEmpty() -> cityHe
        else -> name
    }

    override fun toString() = iata
}

/** A city of at least 100,000 people (GeoNames, CC BY 4.0: the About screen credits it). */
class City(
    /** Latin letters: "Innsbruck", "Zürich". */
    val name: String,
    /** Hebrew, empty when GeoNames has none: "אינסברוק". */
    val he: String,
    /** ISO 3166 alpha-2. */
    val country: String,
    val lat: Double,
    val lon: Double,
    val population: Long,
) {
    fun name(hebrew: Boolean): String = if (hebrew && he.isNotEmpty()) he else name

    override fun toString() = name
}

/**
 * The airports and big cities of the world, from the asset `places/places.bin` (written by
 * v2/tools/build_places.py). Read once, then only asked: read-only and thread-safe.
 *
 * The file, all numbers big-endian (java.io.DataInputStream):
 *
 *     "SKPL"  u8 version (1)  i32 number of airports  i32 number of cities
 *     per airport (sorted by IATA code):
 *       3 bytes        IATA code, ASCII
 *       i32 i32        latitude and longitude in 1e-5 degrees
 *       2 bytes        country, ISO 3166 alpha-2 ("ZZ" when unknown)
 *       u8             flags: bit 0 = large_airport
 *       u8 + UTF-8     airport name
 *       u8 + UTF-8     the city it serves, Latin letters
 *       u8 + UTF-8     the city it serves in Hebrew, empty when there is none
 *     per city (largest population first):
 *       i32 i32        latitude and longitude in 1e-5 degrees
 *       u32            population
 *       2 bytes        country, ISO 3166 alpha-2
 *       u8 + UTF-8     name
 *       u8 + UTF-8     name in Hebrew, empty when there is none
 */
class Places(val airports: List<Airport>, val cities: List<City>) {
    private val airportGrid = DegreeGrid(airports, { it.lat }, { it.lon })
    private val cityGrid = DegreeGrid(cities, { it.lat }, { it.lon })

    /** The airport with this code, or null. */
    fun airport(iata: String): Airport? = byCode[iata.uppercase()]
    private val byCode = airports.associateBy { it.iata }

    /** The airport whose position is nearest, within [radiusKm]; null when there is none. */
    fun nearestAirport(lat: Double, lon: Double, radiusKm: Double): Airport? =
        airportGrid.near(lat, lon, radiusKm).minByOrNull { it.second }?.first

    /**
     * The airport a journey most likely began or ended at, seen from a position [lat], [lon]: one within
     * [TravelRules.AT_AIRPORT_KM] (the phone was at the airport) wins; else the nearest large airport within
     * [radiusKm]; else the nearest medium one. Null when there is none within [radiusKm].
     */
    fun airportNear(lat: Double, lon: Double, radiusKm: Double = TravelRules.AIRPORT_KM): Airport? {
        val all = airportGrid.near(lat, lon, radiusKm).sortedBy { it.second }
        if (all.isEmpty()) return null
        if (all.first().second <= TravelRules.AT_AIRPORT_KM) return all.first().first
        return (all.firstOrNull { it.first.large } ?: all.first()).first
    }

    /** The big city whose centre is nearest, within [radiusKm]; null when there is none. */
    fun cityNear(lat: Double, lon: Double, radiusKm: Double = TravelRules.CITY_KM): City? =
        cityGrid.near(lat, lon, radiusKm).minByOrNull { it.second }?.first

    companion object {
        const val MAGIC = "SKPL"
        const val VERSION = 1

        fun read(bytes: ByteArray): Places = read(bytes.inputStream())

        /** Reads the asset. Throws on a damaged file. */
        fun read(input: InputStream): Places = DataInputStream(input.buffered(1 shl 16)).use { d ->
            val magic = ByteArray(4)
            d.readFully(magic)
            require(String(magic, Charsets.US_ASCII) == MAGIC) { "not a places file" }
            require(d.readUnsignedByte() == VERSION) { "unknown places version" }
            val na = d.readInt()
            val nc = d.readInt()
            require(na in 0..100_000 && nc in 0..1_000_000) { "bad places counts" }
            val airports = ArrayList<Airport>(na)
            repeat(na) {
                val code = ascii(d, 3)
                val lat = d.readInt() / 1e5
                val lon = d.readInt() / 1e5
                val cc = ascii(d, 2)
                val flags = d.readUnsignedByte()
                val name = text(d)
                val city = text(d)
                val he = text(d)
                airports.add(Airport(code, name, city, he, cc, lat, lon, flags and 1 != 0))
            }
            val cities = ArrayList<City>(nc)
            repeat(nc) {
                val lat = d.readInt() / 1e5
                val lon = d.readInt() / 1e5
                val pop = d.readInt().toLong() and 0xFFFFFFFFL
                val cc = ascii(d, 2)
                val name = text(d)
                val he = text(d)
                cities.add(City(name, he, cc, lat, lon, pop))
            }
            Places(airports, cities)
        }

        private fun ascii(d: DataInputStream, n: Int): String {
            val b = ByteArray(n)
            d.readFully(b)
            return String(b, Charsets.US_ASCII)
        }

        private fun text(d: DataInputStream): String {
            val b = ByteArray(d.readUnsignedByte())
            d.readFully(b)
            return String(b, Charsets.UTF_8)
        }

        /** Great-circle distance, km. Right across the date line. */
        fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = Geo.distanceM(lat1, lon1, lat2, lon2) / 1000.0
    }
}

/**
 * A simple index of things by whole degree of latitude and longitude. A search looks at every cell the circle
 * can touch, wrapping round the date line, and measures the real distance to each thing in them.
 */
internal class DegreeGrid<T>(items: List<T>, private val lat: (T) -> Double, private val lon: (T) -> Double) {
    private val cells = HashMap<Int, MutableList<T>>()

    init {
        for (t in items) cells.getOrPut(key(floor(lat(t)).toInt(), floor(lon(t)).toInt())) { ArrayList() }.add(t)
    }

    private fun key(a: Int, b: Int): Int {
        val lonCell = Math.floorMod(b + 180, 360)
        return (a.coerceIn(-90, 89) + 90) * 360 + lonCell
    }

    /** Every thing within [radiusKm] of [la], [lo], with its distance, km. */
    fun near(la: Double, lo: Double, radiusKm: Double): List<Pair<T, Double>> {
        if (!la.isFinite() || !lo.isFinite() || radiusKm < 0) return emptyList()
        val dLat = radiusKm / KM_PER_DEG
        val c = cos(Math.toRadians(la))
        val dLon = if (c < 1e-6) 180.0 else min(180.0, radiusKm / (KM_PER_DEG * c))
        val out = ArrayList<Pair<T, Double>>()
        val a0 = max(-90, floor(la - dLat).toInt())
        val a1 = min(89, floor(la + dLat).toInt())
        val b0 = floor(lo - dLon).toInt()
        val b1 = if (dLon >= 180.0) b0 + 359 else min(b0 + 359, floor(lo + dLon).toInt())
        for (a in a0..a1) for (b in b0..b1) {
            val list = cells[key(a, b)] ?: continue
            for (t in list) {
                val d = Places.km(la, lo, lat(t), lon(t))
                if (d <= radiusKm) out.add(t to d)
            }
        }
        return out
    }

    private companion object {
        /** A degree of latitude, km, a little short so that no cell is missed. */
        const val KM_PER_DEG = 110.0
    }
}
