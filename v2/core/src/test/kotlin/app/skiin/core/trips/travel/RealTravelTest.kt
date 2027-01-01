package app.skiin.core.trips.travel

import app.skiin.core.day.RecReader
import app.skiin.core.sites.SiteCatalog
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * The travel rules on a real holiday. The recordings are a person's own and are in no repository: the test runs
 * only where SKIIN_REAL_REC names a folder of first-app day files (P lines, plain or .gz), and is skipped
 * everywhere else. It prints what it found and asks for one thing only: a flight was seen and it has an airport at
 * each end.
 */
class RealTravelTest {
    @Test
    fun aRealHolidayShowsItsFlights() {
        val dir = System.getenv("SKIIN_REAL_REC")?.let { File(it) }
        assumeTrue("SKIIN_REAL_REC not set", dir != null && dir.isDirectory)
        val bin = File("../app/src/main/assets/places/places.bin")
        val sites = File("../app/src/main/assets/sites/sites.bin")
        assumeTrue("assets not built", bin.isFile && sites.isFile)
        val places = bin.inputStream().use { Places.read(it) }
        val catalog = sites.inputStream().use { SiteCatalog.read(it) }
        val fixes = ArrayList<TravelFix>()
        for (f in dir!!.listFiles()!!.sortedBy { it.name }) {
            if (!f.isFile) continue
            val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
            input.bufferedReader(Charsets.UTF_8).use { r -> fixes.addAll(Travel.fixes(RecReader.read(r.lineSequence()))) }
        }
        fixes.sortBy { it.timeMs }
        val events = Travel(places, Travel.skiTest(catalog)).events(fixes)
        println("real travel: ${fixes.size} fixes, ${events.size} events")
        for (e in events) when (e) {
            is Flight -> println("  flight ${e.fromAirport?.iata ?: e.fromCity?.name} -> ${e.toAirport?.iata ?: e.toCity?.name}, ${e.km.toInt()} km, seen in air ${e.seenInAir}")
            is CityStay -> println("  stay ${e.city.name} (${e.city.he}), ${e.nights} nights")
        }
        val flights = events.filterIsInstance<Flight>()
        assertTrue("no flight found", flights.isNotEmpty())
        assertTrue("a flight without an airport", flights.all { it.fromAirport != null && it.toAirport != null })
    }
}
