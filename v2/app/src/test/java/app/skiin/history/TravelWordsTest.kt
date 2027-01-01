package app.skiin.history

import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Sum
import app.skiin.core.trips.Trip
import app.skiin.core.trips.travel.Airport
import app.skiin.core.trips.travel.City
import app.skiin.core.trips.travel.CityStay
import app.skiin.core.trips.travel.Flight
import app.skiin.core.trips.travel.Places
import app.skiin.core.trips.travel.TravelFix
import app.skiin.core.trips.travel.TravelSummary
import app.skiin.core.units.UnitSystem
import app.skiin.nav.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * "הדרך לשם ובחזרה" on the page of a holiday: the words, read from strings.xml, and the whole way from positions
 * to lines. Made-up journeys only; the places are public airports and city centres.
 */
class TravelWordsTest {
    private val tlv = Airport("TLV", "Ben Gurion International Airport", "Tel Aviv", "תל אביב", "IL", 32.0114, 34.8867, true)
    private val muc = Airport("MUC", "Munich Airport", "Munich", "מינכן", "DE", 48.3538, 11.7861, true)
    private val fdh = Airport("FDH", "Friedrichshafen Airport", "Friedrichshafen", "", "DE", 47.6713, 9.5115, false)
    private val innsbruck = City("Innsbruck", "אינסברוק", "AT", 47.2627, 11.3945, 132_493)
    private val kempten = City("Kempten", "", "DE", 47.7267, 10.3139, 70_000)

    private val words = TravelWords(TestStrings::text)

    private fun at(day: Int, h: Int, m: Int = 0): Long = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli() + day * 86_400_000L + h * 3_600_000L + m * 60_000L

    private fun flight(from: Airport?, to: Airport?, departMs: Long, fromCity: City? = null, toCity: City? = null) =
        Flight(from, to, fromCity, toCity, departMs, departMs + 4 * 3_600_000L, 2650.4, false)

    @Test
    fun aFlightIsNamedByTheCitiesOfItsAirports() {
        assertEquals("טיסה מתל אביב למינכן", words.flight(flight(tlv, muc, at(0, 6))))
        // a Hebrew prefix takes a hyphen before Latin letters
        assertEquals("טיסה מ-Friedrichshafen לתל אביב", words.flight(flight(fdh, tlv, at(0, 6))))
        assertEquals("טיסה מתל אביב ל-Friedrichshafen", words.flight(flight(tlv, fdh, at(0, 6))))
        // not the Hebrew names when the app does not speak Hebrew
        assertEquals("טיסה מ-Tel Aviv ל-Munich", TravelWords(TestStrings::text, hebrew = false).flight(flight(tlv, muc, at(0, 6))))
    }

    @Test
    fun anEndWithNoAirportIsNamedByItsCityOrLeftOut() {
        assertEquals("טיסה מתל אביב לאינסברוק", words.flight(flight(tlv, null, at(0, 6), toCity = innsbruck)))
        assertEquals("טיסה מתל אביב", words.flight(flight(tlv, null, at(0, 6))))
        assertEquals("טיסה למינכן", words.flight(flight(null, muc, at(0, 6))))
        assertEquals("טיסה של 2,650 ק״מ", words.flight(flight(null, null, at(0, 6))))
        // "יחידות" (spec 11): the same flight in miles after "רגל ומייל לשעה"
        assertEquals("טיסה של 1,647 מייל", TravelWords(TestStrings::text, sys = UnitSystem.Imperial).flight(flight(null, null, at(0, 6))))
    }

    @Test
    fun nightsInACity() {
        assertEquals("לילה באינסברוק", words.stay(CityStay(innsbruck, at(0, 18), at(1, 8), 1)))
        assertEquals("שני לילות באינסברוק", words.stay(CityStay(innsbruck, at(0, 18), at(2, 8), 2)))
        assertEquals("4 לילות באינסברוק", words.stay(CityStay(innsbruck, at(0, 18), at(4, 8), 4)))
        assertEquals("לילה ב-Kempten", words.stay(CityStay(kempten, at(0, 18), at(1, 8), 1)))
    }

    @Test
    fun theLinesAreInTimeOrderAndAVisitWithNoNightIsLeftOut() {
        val there = flight(tlv, muc, at(0, 6))
        val home = flight(muc, tlv, at(5, 18))
        val night = CityStay(innsbruck, at(0, 14), at(1, 8), 1)
        val visit = CityStay(innsbruck, at(5, 8), at(5, 15), 0)
        val lines = words.lines(TravelSummary(listOf(there), listOf(home), emptyList(), listOf(night, visit)))
        assertEquals(listOf("טיסה מתל אביב למינכן", "לילה באינסברוק", "טיסה ממינכן לתל אביב"), lines.map { it.text })
        assertEquals(listOf(TravelKind.FLIGHT, TravelKind.STAY, TravelKind.FLIGHT), lines.map { it.kind })
    }

    @Test
    fun noTravelGivesNoLineAtAll() {
        assertTrue(words.lines(TripTravel.NONE).isEmpty())
        // a visit alone is no line either, so the page has no empty box
        val visit = CityStay(innsbruck, at(0, 8), at(0, 15), 0)
        assertTrue(words.lines(TravelSummary(emptyList(), emptyList(), emptyList(), listOf(visit))).isEmpty())
    }

    // ---- from positions to lines

    private val site = SiteRef("t", "הר הבדיקה", "Test Mountain", "אוסטריה", 46.97, 10.29, "Europe/Vienna", 8.0)
    private val isSki: (Double, Double) -> Boolean = { la, lo -> Places.km(la, lo, site.lat, site.lon) <= site.radiusKm }
    private val places = Places(listOf(fdh, muc, tlv), listOf(innsbruck))

    private fun stand(lat: Double, lon: Double, from: Long, to: Long, stepMin: Int = 5): List<TravelFix> {
        val out = ArrayList<TravelFix>()
        var t = from
        while (t <= to) {
            out.add(TravelFix(t, lat, lon, 10f))
            t += stepMin * 60_000L
        }
        return out
    }

    /** Ski days of 09:00 to 15:00 UTC on the made-up mountain, from [first] to [last] days after 13.12.2026. */
    private fun trip(first: Int, last: Int) = Trip(
        (first..last).map { d -> SkiDay(LocalDate.of(2026, 12, 13).plusDays(d.toLong()), site, Sum(days = 1, runs = 5), emptyList(), at(d, 15)) },
    )

    private fun skiing(first: Int, last: Int): List<TravelFix> = (first..last).flatMap { d ->
        stand(site.lat, site.lon, at(d, 9), at(d, 15)) + stand(site.lat + 0.01, site.lon, at(d, 16), at(d, 22), 30)
    }

    @Test
    fun aRecordingThatHoldsTheWayTellsTheFlightsAndTheNight() {
        val fixes = stand(tlv.lat, tlv.lon, at(0, 4), at(0, 6)) +
            stand(muc.lat, muc.lon, at(0, 10), at(0, 10, 30)) +
            // the first night in Innsbruck, then three ski days
            stand(innsbruck.lat, innsbruck.lon, at(0, 13), at(0, 22), 30) + stand(innsbruck.lat, innsbruck.lon, at(1, 5), at(1, 7), 30) +
            skiing(1, 3) +
            stand(muc.lat, muc.lon, at(4, 8), at(4, 9)) +
            stand(tlv.lat, tlv.lon, at(4, 13), at(4, 14))
        val lines = words.lines(TripTravel.of(fixes, trip(1, 3), places, isSki))
        assertEquals(listOf("טיסה מתל אביב למינכן", "לילה באינסברוק", "טיסה ממינכן לתל אביב"), lines.map { it.text })
    }

    @Test
    fun aRecordingKeptNearTheSkiSiteTellsNothing() {
        // the default: no position far from a ski site is kept, so the recording begins and ends on the mountain
        assertTrue(words.lines(TripTravel.of(skiing(1, 3), trip(1, 3), places, isSki)).isEmpty())
        assertTrue(words.lines(TripTravel.of(emptyList(), trip(1, 3), places, isSki)).isEmpty())
    }
}
