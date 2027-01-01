package app.skiin.core.trips.travel

/**
 * The thresholds of telling flights and city stays from the positions of a holiday. None of them is in the
 * spec (the idea came from the owner on 2026-12-27, after spec 06 was written); each is a default, and a
 * change is one line here.
 */
object TravelRules {
    /** Not in the spec. A flight covers at least this much ground, km, from the last fix before to the first after. */
    const val FLIGHT_MIN_KM = 150.0

    /**
     * Not in the spec. Faster than this on average between two fixes is no car and no train, km/h: the
     * fastest trains average about 225 km/h station to station.
     */
    const val FLIGHT_MIN_KMH = 250.0

    /**
     * Not in the spec. A journey with fixes on the way is a flight only when some stretch of it, at least
     * [FLIGHT_SURE_KM] long, was faster than this, km/h: the fastest trains run at 320 to 350 km/h and hold
     * more than [FLIGHT_MIN_KMH] for an hour between two fixes of their cruise, a turboprop cruises at 450 and
     * more, a jet at 700 and more.
     */
    const val FLIGHT_SURE_KMH = 400.0

    /**
     * Not in the spec. The speed of [FLIGHT_SURE_KMH] is measured over at least this much ground, km, so a
     * vague fix (up to [MAX_FIX_ACCURACY_M] off) cannot make a train look like a plane for one minute.
     */
    const val FLIGHT_SURE_KM = 50.0

    /**
     * Not in the spec. A jump this long is a flight already at [LONG_JUMP_MIN_KMH] on average, km: nobody
     * drives or rides a train 1,500 km at 120 km/h door to door, and a phone may stay off for hours after landing.
     */
    const val LONG_JUMP_KM = 1500.0

    /** Not in the spec. See [LONG_JUMP_KM], km/h. */
    const val LONG_JUMP_MIN_KMH = 120.0

    /**
     * Not in the spec. Two stretches in the air less than this apart are one flight, ms: a holding pattern or
     * a dip in the reported speed does not land the plane.
     */
    const val AIR_MERGE_MS = 20 * 60_000L

    /**
     * Not in the spec. A fix at least [FLIGHT_MIN_KM] from both its neighbours, while they are no farther apart
     * than this share of those two distances, jumped away and back and is left out (a wrong network fix; a real
     * return flight has fixes at the far end).
     */
    const val SPIKE_RATIO = 0.25

    /** Not in the spec. The airport of a flight is looked for this far from the last or the first fix, km. */
    const val AIRPORT_KM = 25.0

    /** Not in the spec. A fix this near an airport was at it: that airport wins over a larger one farther away, km. */
    const val AT_AIRPORT_KM = 3.0

    /** Not in the spec. A fix belongs to a big city within this distance of its centre, km. */
    const val CITY_KM = 20.0

    /** Not in the spec. A stay in a city that spans no night counts from this long, ms. */
    const val CITY_STAY_MIN_MS = 6 * 3_600_000L

    /**
     * Not in the spec. Inside a city stay, the phone may be silent this long between two fixes in the city
     * (a night with the phone asleep), ms. A longer silence ends the stay.
     */
    const val CITY_MAX_GAP_MS = 16 * 3_600_000L

    /**
     * Not in the spec. Two stays in the same city less than this apart, with no flight between, are one stay,
     * ms: a hotel in the city and a ski day away from it.
     */
    const val CITY_MERGE_MS = 18 * 3_600_000L

    /**
     * Not in the spec. The hour of the local solar clock (longitude / 15) that marks a night: a stay holds one
     * night for every such hour inside it. Solar time is within about two hours of the clock on the wall
     * everywhere skiing happens, and 03:00 is far from both evening and morning.
     */
    const val NIGHT_HOUR = 3

    /** Not in the spec. Fixes vaguer than this are not used, metres. A network fix is good enough for a city. */
    const val MAX_FIX_ACCURACY_M = 3_000f

    /** Not in the spec. Of fixes closer together than this only one is used, ms, except the last before a silence. */
    const val THIN_MS = 60_000L

    /**
     * Not in the spec. The summary of a holiday tells city stays this long before its first ski day and after
     * its last, ms, when no flight bounds it on that side.
     */
    const val TRIP_EDGE_MS = 36 * 3_600_000L

    /**
     * Not in the spec. Two flights are legs of one journey when the second takes off within this long of the
     * landing of the first, ms: a connection, also one with a night at the airport hotel.
     */
    const val CONNECTION_MS = 12 * 3_600_000L

    /**
     * Not in the spec. The flight there landed at most this long before the first ski day began, and the
     * flight home took off at most this long after the last ended, ms. A flight farther away belongs to
     * another journey (the flight home of the holiday before, when this one was driven to).
     */
    const val TRIP_FLIGHT_EDGE_MS = 3 * 86_400_000L

    /**
     * Not in the spec. The travel of a holiday is told from the recordings of this many days before its first
     * ski day and after its last: [TRIP_FLIGHT_EDGE_MS], a connection before it, and a day for a recording
     * file that is cut by another clock than the site's.
     */
    const val AROUND_DAYS = 5L
}
