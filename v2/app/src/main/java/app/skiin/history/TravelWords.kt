package app.skiin.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.trips.travel.Airport
import app.skiin.core.trips.travel.City
import app.skiin.core.trips.travel.CityStay
import app.skiin.core.trips.travel.Flight
import app.skiin.core.trips.travel.TravelSummary
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnits
import app.skiin.settings.unitRes

/** What a line of "הדרך" on the page of a holiday is about: it picks the icon. */
enum class TravelKind { FLIGHT, STAY }

/** One line of "הדרך": "טיסה מתל אביב למינכן", "לילה באינסברוק". */
class TravelLine(val kind: TravelKind, val text: String)

/**
 * The words of the travel of a holiday (the owner's idea of 2026-12-27; not in spec 06): the flights there and
 * home, and the big cities a night was spent in on the way. [text] looks a string resource up, so the wording
 * lives in strings.xml and a test can read it without a phone. [hebrew] picks the Hebrew name of a place when the
 * data has one. [sys] is the unit system a length is told in ("יחידות", spec 11).
 */
class TravelWords(private val text: (Int, Array<out Any>) -> String, private val hebrew: Boolean = true, private val sys: UnitSystem = UnitSystem.Metric) {
    private fun s(id: Int, vararg args: Any): String = text(id, args)

    /**
     * The lines of [sum] in time order; empty when the recordings hold no travel, and the page then shows nothing
     * about it. A city that was only visited, with no night in it, is left out.
     */
    fun lines(sum: TravelSummary): List<TravelLine> {
        val parts = ArrayList<Pair<Long, TravelLine>>()
        for (f in sum.flights) parts.add(f.departMs to TravelLine(TravelKind.FLIGHT, flight(f)))
        for (st in sum.stays) if (st.nights > 0) parts.add(st.fromMs to TravelLine(TravelKind.STAY, stay(st)))
        return parts.sortedBy { it.first }.map { it.second }
    }

    /**
     * "טיסה מתל אביב למינכן". An end with no airport near it is named by its big city; an end with neither is left
     * out ("טיסה למינכן"), and with no end at all the line tells the length.
     */
    fun flight(f: Flight): String {
        val from = place(f.fromAirport, f.fromCity)
        val to = place(f.toAirport, f.toCity)
        return when {
            from != null && to != null ->
                s(R.string.travel_flight, glued(R.string.travel_from, R.string.travel_from_latin, from), glued(R.string.travel_to, R.string.travel_to_latin, to))
            from != null -> s(R.string.travel_flight_one, glued(R.string.travel_from, R.string.travel_from_latin, from))
            to != null -> s(R.string.travel_flight_one, glued(R.string.travel_to, R.string.travel_to_latin, to))
            else -> Units.km(f.km * 1000.0, sys).let { s(R.string.travel_flight_dist, it.number, s(unitRes(it.unit))) }
        }
    }

    /** "לילה באינסברוק", "שני לילות באינסברוק", "4 לילות באינסברוק". */
    fun stay(st: CityStay): String {
        val where = glued(R.string.travel_in, R.string.travel_in_latin, st.city.name(hebrew))
        return when (st.nights) {
            1 -> s(R.string.travel_night_one, where)
            2 -> s(R.string.travel_nights_two, where)
            else -> s(R.string.travel_nights_n, st.nights, where)
        }
    }

    private fun place(airport: Airport?, city: City?): String? {
        val name = airport?.cityName(hebrew) ?: city?.name(hebrew)
        return if (name.isNullOrBlank()) null else name
    }

    /** A Hebrew prefix is glued to a Hebrew name and takes a hyphen before any other letters: "מ-Friedrichshafen". */
    private fun glued(plain: Int, latin: Int, name: String): String {
        val first = name.firstOrNull { it.isLetterOrDigit() }
        val hebrewName = first != null && first in '\u0590'..'\u05FF'
        return s(if (hebrewName) plain else latin, name)
    }
}

@Composable
fun rememberTravelWords(): TravelWords {
    val context = LocalContext.current
    val res = context.resources
    val sys = rememberUnits()
    return remember(res, sys) {
        // the same rule as the names of the sites: until a language is chosen the app speaks Hebrew
        TravelWords({ id, args -> res.getString(id, *args) }, hebrew = Prefs(context).language.ifEmpty { "he" } == "he", sys = sys)
    }
}
