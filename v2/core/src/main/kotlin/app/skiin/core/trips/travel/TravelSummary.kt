package app.skiin.core.trips.travel

import app.skiin.core.trips.LegType
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trip

/**
 * What the summary of one holiday tells of its travel, picked out of all the travel events around it. No
 * words here: the words of "הגלישות שלי" live in the app (history/TravelWords.kt), which reads the string
 * resources.
 */
class TravelSummary(
    /**
     * The flights there, in time order: the last flight that landed before the first ski day began (no more
     * than [TravelRules.TRIP_FLIGHT_EDGE_MS] before), with the legs of a connection before it
     * ([TravelRules.CONNECTION_MS]).
     */
    val outbound: List<Flight>,
    /** The flights home, in time order: the first flight that took off after the last ski day ended, and its connections. */
    val homeward: List<Flight>,
    /** Flights while the holiday went on (from one ski area to another). */
    val between: List<Flight>,
    /** City stays from the first landing of [outbound] to the last take-off of [homeward], in time order. */
    val stays: List<CityStay>,
) {
    val isEmpty: Boolean get() = outbound.isEmpty() && homeward.isEmpty() && between.isEmpty() && stays.isEmpty()

    /** Every flight of the holiday, in time order. */
    val flights: List<Flight> get() = outbound + between + homeward

    companion object {
        /**
         * The travel of a holiday that skied from [tripFromMs] to [tripToMs], out of [events] (from
         * [Travel.events] over the recordings of the holiday's days and [TravelRules.AROUND_DAYS] around them).
         * On a side with no flight, stays count up to [TravelRules.TRIP_EDGE_MS] beyond the ski days (so the
         * night before driving home may be the home town's own; nothing tells home here).
         */
        fun of(events: List<TravelEvent>, tripFromMs: Long, tripToMs: Long): TravelSummary {
            val flights = events.filterIsInstance<Flight>().sortedBy { it.departMs }
            val edge = TravelRules.TRIP_FLIGHT_EDGE_MS

            val outbound = ArrayList<Flight>()
            var k = flights.indexOfLast { it.arriveMs <= tripFromMs }
            if (k >= 0 && flights[k].arriveMs >= tripFromMs - edge) {
                outbound.add(flights[k])
                // a connection: the leg before landed a short while before this one took off
                while (k > 0 && flights[k].departMs - flights[k - 1].arriveMs <= TravelRules.CONNECTION_MS) {
                    k--
                    outbound.add(0, flights[k])
                }
            }

            val homeward = ArrayList<Flight>()
            var n = flights.indexOfFirst { it.departMs >= tripToMs }
            if (n >= 0 && flights[n].departMs <= tripToMs + edge) {
                homeward.add(flights[n])
                while (n < flights.size - 1 && flights[n + 1].departMs - flights[n].arriveMs <= TravelRules.CONNECTION_MS) {
                    n++
                    homeward.add(flights[n])
                }
            }

            val between = flights.filter { it.departMs < tripToMs && it.arriveMs > tripFromMs }
            val from = outbound.firstOrNull()?.arriveMs ?: (tripFromMs - TravelRules.TRIP_EDGE_MS)
            val to = homeward.lastOrNull()?.departMs ?: (tripToMs + TravelRules.TRIP_EDGE_MS)
            val stays = events.filterIsInstance<CityStay>().filter { it.toMs >= from && it.fromMs <= to }.sortedBy { it.fromMs }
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
