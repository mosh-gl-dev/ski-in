package app.skiin.core.trips.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Made-up journeys only. The places are public airports and city centres; no position here comes from a
 * recording.
 */
object Trav {
    val tlv = Airport("TLV", "Ben Gurion International Airport", "Tel Aviv", "תל אביב", "IL", 32.0114, 34.8867, true)
    val inn = Airport("INN", "Innsbruck Airport", "Innsbruck", "אינסברוק", "AT", 47.2603, 11.3439, false)
    val muc = Airport("MUC", "Munich Airport", "Munich", "מינכן", "DE", 48.3538, 11.7861, true)
    val nan = Airport("NAN", "Nadi International Airport", "Nadi", "", "FJ", -17.7554, 177.4434, true)
    val vie = Airport("VIE", "Vienna International Airport", "Vienna", "וינה", "AT", 48.1103, 16.5697, true)
    val apw = Airport("APW", "Faleolo International Airport", "Apia", "", "WS", -13.8300, -172.0083, false)

    val telAviv = City("Tel Aviv", "תל אביב", "IL", 32.0809, 34.7806, 432_892)
    val innsbruck = City("Innsbruck", "אינסברוק", "AT", 47.2627, 11.3945, 132_493)
    val munich = City("Munich", "מינכן", "DE", 48.1374, 11.5755, 1_505_005)
    /** Made up, just east of the date line. */
    val eastOfLine = City("East", "", "ZZ", -16.0, -179.95, 200_000)

    val places = Places(listOf(apw, inn, muc, nan, tlv, vie), listOf(munich, telAviv, eastOfLine, innsbruck))

    /** Two made-up round ski sites: one where Ischgl is, one 11 km from the centre of Innsbruck. */
    val ischgl = doubleArrayOf(46.97, 10.29, 8.0)
    val nearInnsbruck = doubleArrayOf(47.19, 11.30, 4.0)
    val isSki: (Double, Double) -> Boolean = { la, lo ->
        listOf(ischgl, nearInnsbruck).any { Places.km(la, lo, it[0], it[1]) <= it[2] }
    }

    val travel = Travel(places, isSki)

    /** 2026-12-13 + [day] days at [h]:[m] UTC. */
    fun at(day: Int, h: Int, m: Int = 0): Long = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli() + day * 86_400_000L + h * 3_600_000L + m * 60_000L

    /** Standing near [lat], [lon] from [from] to [to], a fix every [stepMin] minutes, wobbling a few metres. */
    fun stay(lat: Double, lon: Double, from: Long, to: Long, stepMin: Int = 1): List<TravelFix> {
        val out = ArrayList<TravelFix>()
        var t = from
        var k = 0
        while (t <= to) {
            out.add(TravelFix(t, lat + (k % 5 - 2) * 0.00003, lon + (k % 3 - 1) * 0.00004, 8f))
            t += stepMin * 60_000L
            k++
        }
        return out
    }

    /** Moving in a straight line (in degrees) from one place to another, a fix every [stepMin] minutes, both ends included. */
    fun line(lat1: Double, lon1: Double, lat2: Double, lon2: Double, from: Long, to: Long, stepMin: Int = 1): List<TravelFix> {
        val n = maxOf(1, ((to - from) / (stepMin * 60_000L)).toInt())
        var dLon = lon2 - lon1
        if (dLon > 180) dLon -= 360
        if (dLon < -180) dLon += 360
        return (0..n).map { i ->
            val f = i.toDouble() / n
            var lo = lon1 + dLon * f
            if (lo > 180) lo -= 360
            if (lo < -180) lo += 360
            TravelFix(from + (to - from) * i / n, lat1 + (lat2 - lat1) * f, lo, 10f)
        }
    }

    /** A ski day at the made-up Ischgl: moving about the site with two silences of the phone dozing. */
    fun skiDay(day: Int): List<TravelFix> =
        line(46.97, 10.29, 47.00, 10.25, at(day, 8), at(day, 10)) +
            line(47.00, 10.25, 46.95, 10.31, at(day, 11, 30), at(day, 13)) +
            line(46.95, 10.31, 46.97, 10.29, at(day, 14, 45), at(day, 15, 30))

    /** The night in a hotel in the made-up Ischgl village (inside the site). */
    fun ischglNight(day: Int): List<TravelFix> = stay(46.968, 10.292, at(day, 16), at(day, 21), 10) + stay(46.968, 10.292, at(day + 1, 6), at(day + 1, 7, 30), 10)
}

class TravelTest {
    private fun flights(e: List<TravelEvent>) = e.filterIsInstance<Flight>()
    private fun stays(e: List<TravelEvent>) = e.filterIsInstance<CityStay>()

    @Test
    fun flightInAirplaneModeIsASilenceAndAJump() = with(Trav) {
        val fixes = stay(tlv.lat, tlv.lon, at(0, 4), at(0, 6)) +
            stay(inn.lat, inn.lon, at(0, 10, 30), at(0, 11)) +
            line(inn.lat, inn.lon, 46.97, 10.29, at(0, 11), at(0, 13)) +
            ischglNight(0) + skiDay(1)
        val e = travel.events(fixes.shuffled(java.util.Random(4)))
        assertEquals(1, e.size)
        val f = flights(e).single()
        assertSame(tlv, f.fromAirport)
        assertSame(inn, f.toAirport)
        assertSame(telAviv, f.fromCity)
        assertSame(innsbruck, f.toCity)
        assertEquals(at(0, 6), f.departMs)
        assertEquals(at(0, 10, 30), f.arriveMs)
        assertFalse(f.seenInAir)
        assertEquals(2616.0, f.km, 30.0)
    }

    @Test
    fun flightWithFixesAt800KmhIsOneFlight() = with(Trav) {
        val d = Places.km(tlv.lat, tlv.lon, inn.lat, inn.lon)
        val minutes = (d / 800.0 * 60).toLong()
        val air = line(tlv.lat, tlv.lon, inn.lat, inn.lon, at(0, 6), at(0, 6) + minutes * 60_000L, 10)
        val fixes = stay(tlv.lat, tlv.lon, at(0, 5), at(0, 6)) + air.drop(1).dropLast(1) +
            stay(inn.lat, inn.lon, air.last().timeMs, air.last().timeMs + 3_600_000L)
        val e = travel.events(fixes)
        val f = flights(e).single()
        assertTrue(f.seenInAir)
        assertSame(tlv, f.fromAirport)
        assertSame(inn, f.toAirport)
        assertEquals(at(0, 6), f.departMs)
        assertEquals(air.last().timeMs, f.arriveMs)
        assertTrue(stays(e).isEmpty())
    }

    @Test
    fun aSixHourDriveFromMunichIsNoFlight() = with(Trav) {
        // six hours with fixes on the way, a silence of two hours inside it
        val fixes = stay(munich.lat, munich.lon, at(0, 7), at(0, 7, 30)) +
            line(munich.lat, munich.lon, 47.70, 11.00, at(0, 7, 30), at(0, 9, 30)) +
            line(47.40, 10.70, 46.97, 10.29, at(0, 11, 30), at(0, 13, 30)) +
            ischglNight(0) + skiDay(1)
        assertTrue(travel.events(fixes).isEmpty())
    }

    @Test
    fun aFastTrainAndAPhoneSilentForAWholeDriveAreNoFlights() = with(Trav) {
        // about 720 km in 3 h 20 (216 km/h), and 160 km silent for 2 h (80 km/h)
        val train = stay(48.14, 11.56, at(0, 6), at(0, 7)) + stay(43.30, 5.38, at(0, 10, 20), at(0, 10, 40))
        assertTrue(flights(travel.events(train)).isEmpty())
        val silentDrive = stay(munich.lat, munich.lon, at(0, 7), at(0, 7, 20)) + stay(46.97, 10.29, at(0, 9, 20), at(0, 10))
        assertTrue(travel.events(silentDrive).isEmpty())
    }

    @Test
    fun aPhoneOffForHalfADayAfterAFarJumpIsStillAFlight() = with(Trav) {
        // off at the airport at 05:00, on again at the hotel in Ischgl at 16:00: about 2,700 km at 245 km/h
        val fixes = stay(tlv.lat, tlv.lon, at(0, 4), at(0, 5)) + ischglNight(0) + skiDay(1)
        val f = flights(travel.events(fixes)).single()
        assertSame(tlv, f.fromAirport)
        // Ischgl is about 80 km from Innsbruck: no airport and no big city at that end
        assertNull(f.toAirport)
        assertNull(f.toCity)
        assertEquals(at(0, 16), f.arriveMs)
    }

    @Test
    fun aNightInInnsbruckIsACityStay() = with(Trav) {
        val hotel = doubleArrayOf(47.266, 11.401)
        val fixes = stay(inn.lat, inn.lon, at(0, 17), at(0, 17, 30)) +
            line(inn.lat, inn.lon, hotel[0], hotel[1], at(0, 17, 30), at(0, 18)) +
            stay(hotel[0], hotel[1], at(0, 18), at(0, 22), 10) +
            stay(hotel[0], hotel[1], at(1, 6), at(1, 7), 10) +
            line(hotel[0], hotel[1], 46.97, 10.29, at(1, 7), at(1, 9)) + skiDay(1).filter { it.timeMs >= at(1, 9) }
        val e = travel.events(fixes)
        val s = stays(e).single()
        assertSame(innsbruck, s.city)
        assertEquals(1, s.nights)
        assertEquals(at(0, 17), s.fromMs)
        assertTrue(flights(e).isEmpty())
    }

    @Test
    fun twoNightsInInnsbruckWithASkiDayBetweenAreOneStay() = with(Trav) {
        val hotel = doubleArrayOf(47.266, 11.401)
        val site = doubleArrayOf(47.19, 11.30)
        val fixes = stay(hotel[0], hotel[1], at(0, 18), at(0, 22), 10) + stay(hotel[0], hotel[1], at(1, 6), at(1, 8), 10) +
            stay(site[0], site[1], at(1, 9), at(1, 15), 2) +
            stay(hotel[0], hotel[1], at(1, 16), at(1, 22), 10) + stay(hotel[0], hotel[1], at(2, 6), at(2, 8), 10)
        val s = stays(travel.events(fixes)).single()
        assertSame(innsbruck, s.city)
        assertEquals(2, s.nights)
        assertEquals(at(0, 18), s.fromMs)
        assertEquals(at(2, 8), s.toMs)
    }

    @Test
    fun aFewHoursInACityAreNoStay() = with(Trav) {
        val fixes = stay(innsbruck.lat, innsbruck.lon, at(0, 9), at(0, 13), 5)
        assertTrue(travel.events(fixes).isEmpty())
        val long = stay(innsbruck.lat, innsbruck.lon, at(0, 8), at(0, 15), 5)
        assertEquals(0, stays(travel.events(long)).single().nights)
    }

    @Test
    fun aHolidayWithNoTravelHasNoEvents() = with(Trav) {
        val fixes = (0..3).flatMap { skiDay(it) + ischglNight(it) }
        assertTrue(travel.events(fixes).isEmpty())
        assertTrue(travel.events(emptyList()).isEmpty())
    }

    @Test
    fun aSilenceAtASkiSiteIsJustDoze() = with(Trav) {
        // four hours with no fix in the middle of a ski day, and a far wrong fix in it
        val fixes = line(46.97, 10.29, 47.00, 10.25, at(0, 8), at(0, 10)) +
            line(46.99, 10.27, 46.96, 10.30, at(0, 14), at(0, 15)) +
            TravelFix(at(0, 10, 30), 50.5, 14.0, 20f)
        assertTrue(travel.events(fixes).isEmpty())
    }

    @Test
    fun vagueFixesAreLeftOut() = with(Trav) {
        val fixes = stay(tlv.lat, tlv.lon, at(0, 4), at(0, 6)) +
            listOf(TravelFix(at(0, 8), 40.0, 25.0, 50_000f)) +
            stay(inn.lat, inn.lon, at(0, 10, 30), at(0, 11))
        val f = flights(travel.events(fixes)).single()
        assertEquals(at(0, 6), f.departMs)
        assertEquals(at(0, 10, 30), f.arriveMs)
    }

    @Test
    fun aFlightOverTheDateLineIsMeasuredTheShortWay() = with(Trav) {
        val fixes = stay(nan.lat, nan.lon, at(0, 1), at(0, 2)) + stay(apw.lat, apw.lon, at(0, 4), at(0, 5))
        val f = flights(travel.events(fixes)).single()
        assertSame(nan, f.fromAirport)
        assertSame(apw, f.toAirport)
        assertEquals(1210.0, f.km, 60.0)
    }

    @Test
    fun theGridFindsPlacesAcrossTheDateLine() = with(Trav) {
        assertSame(eastOfLine, places.cityNear(-16.0, 179.95, 20.0))
        assertSame(eastOfLine, places.cityNear(-16.0, -179.99, 20.0))
        assertNull(places.cityNear(-16.0, 179.5, 20.0))
        assertSame(apw, places.nearestAirport(-13.9, -172.1, 25.0))
    }

    @Test
    fun theAirportAtTheFixWinsAndElseALargeOne() {
        val big = Airport("BIG", "Big", "C", "", "ZZ", 10.0, 10.0, true)
        val small = Airport("SML", "Small", "C", "", "ZZ", 10.0, 10.15, false)
        val p = Places(listOf(big, small), emptyList())
        // 5.5 km from the small one, 11 km from the large one: the large one
        assertSame(big, p.airportNear(10.0, 10.1, 25.0))
        // 1 km from the small one: the phone was at it
        assertSame(small, p.airportNear(10.0, 10.141, 25.0))
        assertNull(p.airportNear(10.0, 11.0, 25.0))
    }

    @Test
    fun nightsAreCountedOnTheSolarClock() {
        // at longitude 0 a night is 03:00 UTC
        assertEquals(1, Travel.nights(Trav.at(0, 22), Trav.at(1, 7), 0.0))
        assertEquals(0, Travel.nights(Trav.at(0, 4), Trav.at(0, 23), 0.0))
        assertEquals(3, Travel.nights(Trav.at(0, 3), Trav.at(2, 3), 0.0))
        // at 150 E, 03:00 solar is 17:00 UTC
        assertEquals(1, Travel.nights(Trav.at(0, 16), Trav.at(0, 18), 150.0))
        assertEquals(0, Travel.nights(Trav.at(0, 5), Trav.at(0, 4), 0.0))
    }

    @Test
    fun theSummaryPicksTheFlightsAndTheStaysOfTheHoliday() = with(Trav) {
        val hotel = doubleArrayOf(47.266, 11.401)
        val fixes =
            // two nights at home in Tel Aviv before: not part of the holiday
            stay(telAviv.lat, telAviv.lon, at(-2, 18), at(-1, 6), 30) + stay(telAviv.lat, telAviv.lon, at(-1, 18), at(0, 3), 30) +
                stay(tlv.lat, tlv.lon, at(0, 4), at(0, 6)) +
                stay(inn.lat, inn.lon, at(0, 10, 30), at(0, 11)) + stay(hotel[0], hotel[1], at(0, 12), at(0, 22), 10) +
                stay(hotel[0], hotel[1], at(1, 6), at(1, 7), 10) + line(hotel[0], hotel[1], 46.97, 10.29, at(1, 7), at(1, 8)) +
                skiDay(1) + ischglNight(1) + skiDay(2) + ischglNight(2) + skiDay(3) +
                line(46.97, 10.29, inn.lat, inn.lon, at(3, 16), at(3, 18)) +
                stay(inn.lat, inn.lon, at(3, 18), at(3, 19)) +
                stay(tlv.lat, tlv.lon, at(3, 23), at(4, 0))
        val e = travel.events(fixes)
        assertEquals(2, flights(e).size)
        val s = TravelSummary.of(e, at(1, 8), at(3, 15, 30))
        val there = s.outbound.single()
        assertSame(tlv, there.fromAirport)
        assertSame(inn, there.toAirport)
        val home = s.homeward.single()
        assertSame(inn, home.fromAirport)
        assertSame(tlv, home.toAirport)
        assertEquals(listOf(there, home), s.flights)
        assertTrue(s.between.isEmpty())
        val stay = s.stays.single()
        assertSame(innsbruck, stay.city)
        assertEquals(1, stay.nights)
        assertFalse(s.isEmpty)
        // the nights at home were found, and left out of the summary
        assertTrue(stays(e).any { it.city === telAviv })
    }

    @Test
    fun theSummaryOfAHolidayWithNoTravelIsEmpty() = with(Trav) {
        val e = travel.events((0..2).flatMap { skiDay(it) + ischglNight(it) })
        assertTrue(TravelSummary.of(e, at(0, 8), at(2, 15, 30)).isEmpty)
    }

    @Test
    fun aFastTrainWithFixesOnTheWayIsNoFlight() = with(Trav) {
        // Paris to Lyon: about 390 km in 80 minutes, 295 km/h between every two fixes of the ride
        val paris = doubleArrayOf(48.8443, 2.3740)
        val lyon = doubleArrayOf(45.7606, 4.8594)
        for (step in listOf(1, 10)) {
            val fixes = stay(paris[0], paris[1], at(0, 6), at(0, 7)) +
                line(paris[0], paris[1], lyon[0], lyon[1], at(0, 7), at(0, 8, 20), step) +
                stay(lyon[0], lyon[1], at(0, 8, 21), at(0, 9))
            assertTrue("a fix every $step min", flights(travel.events(fixes)).isEmpty())
            // and with the phone awake only in the middle of the ride, both ends of the row inside the cruise
            val cruise = line(paris[0], paris[1], lyon[0], lyon[1], at(0, 7), at(0, 8, 20), step).drop(1).dropLast(1)
            assertTrue("the cruise alone, a fix every $step min", flights(travel.events(cruise)).isEmpty())
        }
    }

    @Test
    fun aShortFlightWithFixesInTheAirIsStillAFlight() = with(Trav) {
        // a turboprop from Vienna to Innsbruck: about 390 km, 50 minutes, a fix every minute all the way
        val air = line(vie.lat, vie.lon, inn.lat, inn.lon, at(0, 9), at(0, 9, 50))
        val fixes = stay(vie.lat, vie.lon, at(0, 8), at(0, 8, 59)) + air + stay(inn.lat, inn.lon, at(0, 9, 51), at(0, 10, 30))
        val f = flights(travel.events(fixes)).single()
        assertTrue(f.seenInAir)
        assertSame(vie, f.fromAirport)
        assertSame(inn, f.toAirport)
    }

    @Test
    fun aNightInTheSilenceBetweenTwoRowsOfACityIsCounted() = with(Trav) {
        // the last fix in Innsbruck in the afternoon, the next one 17 hours later: two rows, one stay, one night
        val fixes = stay(innsbruck.lat, innsbruck.lon, at(0, 14), at(0, 16), 10) + stay(innsbruck.lat, innsbruck.lon, at(1, 9), at(1, 10), 10)
        val s = stays(travel.events(fixes)).single()
        assertSame(innsbruck, s.city)
        assertEquals(at(0, 14), s.fromMs)
        assertEquals(at(1, 10), s.toMs)
        assertEquals(1, s.nights)
    }

    @Test
    fun bothLegsOfAConnectionAreInTheSummary() = with(Trav) {
        val fixes =
            stay(tlv.lat, tlv.lon, at(0, 3), at(0, 4, 30)) +
                // two hours at the airport of Vienna, with fixes
                stay(vie.lat, vie.lon, at(0, 8), at(0, 10)) +
                stay(inn.lat, inn.lon, at(0, 11), at(0, 11, 30)) + line(inn.lat, inn.lon, 46.97, 10.29, at(0, 11, 30), at(0, 13, 30)) +
                ischglNight(0) + skiDay(1) + ischglNight(1) + skiDay(2) +
                line(46.97, 10.29, inn.lat, inn.lon, at(2, 16), at(2, 18)) + stay(inn.lat, inn.lon, at(2, 18), at(2, 19)) +
                stay(vie.lat, vie.lon, at(2, 20), at(2, 21, 30)) +
                stay(tlv.lat, tlv.lon, at(3, 1), at(3, 2))
        val e = travel.events(fixes)
        assertEquals(4, flights(e).size)
        val s = TravelSummary.of(e, at(1, 8), at(2, 15, 30))
        assertEquals(listOf("TLV>VIE", "VIE>INN"), s.outbound.map { "${it.fromAirport}>${it.toAirport}" })
        assertEquals(listOf("INN>VIE", "VIE>TLV"), s.homeward.map { "${it.fromAirport}>${it.toAirport}" })
        assertTrue(s.between.isEmpty())
        assertEquals(4, s.flights.size)
    }

    private fun flight(from: Airport, to: Airport, departMs: Long, arriveMs: Long) =
        Flight(from, to, null, null, departMs, arriveMs, Places.km(from.lat, from.lon, to.lat, to.lon), false)

    @Test
    fun aFlightLongBeforeOrAfterTheHolidayIsNotItsFlight() = with(Trav) {
        // flew home from the holiday before five days earlier and drove to this one; flew away a week after it
        val before = flight(inn, tlv, at(-5, 10), at(-5, 14))
        val after = flight(tlv, muc, at(10, 6), at(10, 10))
        val s = TravelSummary.of(listOf(before, after), at(0, 8), at(3, 15))
        assertTrue(s.outbound.isEmpty())
        assertTrue(s.homeward.isEmpty())
        assertTrue(s.isEmpty)
        // within three days it is the holiday's own
        val near = flight(tlv, muc, at(-2, 6), at(-2, 10))
        assertEquals(listOf(near), TravelSummary.of(listOf(before, near), at(0, 8), at(3, 15)).outbound)
    }

    @Test
    fun aFlightADayBeforeTheOutboundOneIsNoConnection() = with(Trav) {
        val earlier = flight(inn, tlv, at(-2, 6), at(-2, 10))
        val there = flight(tlv, muc, at(-1, 12), at(-1, 16))
        val hop = flight(muc, inn, at(1, 18), at(1, 19))
        val s = TravelSummary.of(listOf(hop, there, earlier), at(0, 8), at(3, 15))
        assertEquals(listOf(there), s.outbound)
        // a flight while the holiday went on is neither the way there nor the way home
        assertEquals(listOf(hop), s.between)
        assertTrue(s.homeward.isEmpty())
    }
}
