package app.skiin.core.trips.travel

import app.skiin.core.trips.LegType
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trip

/**
 * What the summary of one holiday tells of its travel, picked out of all the travel events around it. No
 * words here: the words of "הגלישות שלי" live in the app (history/HistoryWords.kt), which reads the string
 * resources. How they are put together is in the comment of [TravelSummary.of].
 */
class TravelSummary(
    /** The flight there: the last flight that landed before the first ski day began. */
    val outbound: Flight?,
    /** The flight home: the first flight that took off after the last ski day ended. */
    val homeward: Flight?,
    /** Flights while the holiday went on (from one ski area to another). */
    val between: List<Flight>,
    /** City stays from the landing of [outbound] to the take-off of [homeward], in time order. */
    val stays: List<CityStay>,
) {
    val isEmpty: Boolean get() = outbound == null && homeward == null && between.isEmpty() && stays.isEmpty()

    companion object {
        /**
         * The travel of a holiday that skied from [tripFromMs] to [tripToMs], out of [events] (from
         * [Travel.events] over the recordings of the holiday's days and the days around it). On a side with no
         * flight, stays count up to [TravelRules.TRIP_EDGE_MS] beyond the ski days (so the night before
         * driving home may be the home town's own; nothing tells home here).
         *
         * The words (the app, Hebrew; a sketch of the contract):
         *  - a place of a flight: the airport's city and its code, "תל אביב (TLV)" ([Airport.cityName]);
         *    with no airport the city alone, "מינכן" ([City.name]); with neither, that end is left out;
         *  - a flight: "טסת מ{from} ל{to}"; the prefix is glued to a Hebrew name and takes a hyphen before
         *    Latin letters ("מ-Friedrichshafen"), as decision 87 does with names;
         *  - a stay: "לילה ב{city}", "{n} לילות ב{city}", and with no night "ביקור ב{city}";
         *  - the parts in time order, joined with " · ", the ski days ("3 ימי גלישה באישגל") between the
         *    outbound flight with the stays before the first ski day, and the rest.
         */
        fun of(events: List<TravelEvent>, tripFromMs: Long, tripToMs: Long): TravelSummary {
            val flights = events.filterIsInstance<Flight>()
            val outbound = flights.lastOrNull { it.arriveMs <= tripFromMs }
            val homeward = flights.firstOrNull { it.departMs >= tripToMs }
            val between = flights.filter { it.departMs < tripToMs && it.arriveMs > tripFromMs }
            val from = outbound?.arriveMs ?: (tripFromMs - TravelRules.TRIP_EDGE_MS)
            val to = homeward?.departMs ?: (tripToMs + TravelRules.TRIP_EDGE_MS)
            val stays = events.filterIsInstance<CityStay>().filter { it.toMs >= from && it.fromMs <= to }
            return TravelSummary(outbound, homeward, between, stays)
        }

        /** The same for a [trip]: from the first lift ride or descent of its first day to the end of its last. */
        fun of(events: List<TravelEvent>, trip: Trip): TravelSummary {
            fun skiing(d: SkiDay) = d.legs.filter { it.type == LegType.LIFT || it.type == LegType.DESCENT }
            val from = skiing(trip.days.first()).minOfOrNull { it.startMs } ?: trip.days.first().lastPointMs
            val to = skiing(trip.days.last()).maxOfOrNull { it.endMs } ?: trip.days.last().lastPointMs
            return of(events, from, to)
        }
    }
}
