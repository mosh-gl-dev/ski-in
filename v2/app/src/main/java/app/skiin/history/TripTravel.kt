package app.skiin.history

import android.content.Context
import android.util.Log
import app.skiin.core.day.RecReader
import app.skiin.core.trips.Trip
import app.skiin.core.trips.travel.Places
import app.skiin.core.trips.travel.Travel
import app.skiin.core.trips.travel.TravelFix
import app.skiin.core.trips.travel.TravelRules
import app.skiin.core.trips.travel.TravelSummary
import app.skiin.data.RecFiles
import app.skiin.rec.RecordingService
import app.skiin.sites.Sites

/**
 * How the skier got to a holiday and back, told from the recording files on the phone: the flights and the big
 * cities of the days around it. Nothing here is stored and nothing leaves the phone. It tells only what the
 * recording holds: by default no position farther than 100 km from a ski site is kept (the promise of the first
 * screens), so for most people there is no travel to tell and the summary is empty.
 */
object TripTravel {
    private const val ASSET = "places/places.bin"

    @Volatile
    private var loaded: Places? = null

    /**
     * The airports and big cities of the asset, read once (about 365 KB): never call it on the main thread. A
     * missing or damaged asset gives no places, which means no airport and no city anywhere.
     */
    fun places(context: Context): Places {
        loaded?.let { return it }
        synchronized(this) {
            loaded?.let { return it }
            val p = try {
                context.applicationContext.assets.open(ASSET).use { Places.read(it) }
            } catch (t: Throwable) {
                Log.e("SkiIn", "cannot read the places (" + t.javaClass.simpleName + ")")
                Places(emptyList(), emptyList())
            }
            loaded = p
            return p
        }
    }

    /**
     * The travel of [trip], from the recordings of its days and of [TravelRules.AROUND_DAYS] before and after.
     * Reads files: never call it on the main thread.
     */
    fun summary(context: Context, trip: Trip): TravelSummary {
        val app = context.applicationContext
        val files = RecFiles(RecordingService.recDir(app))
        val from = trip.first.minusDays(TravelRules.AROUND_DAYS)
        val to = trip.last.plusDays(TravelRules.AROUND_DAYS)
        val fixes = ArrayList<TravelFix>()
        for (date in files.dates()) {
            if (date.isBefore(from) || date.isAfter(to)) continue
            // a day that cannot be read is left out, and the others still tell their part
            try {
                val lines = files.lines(date) ?: continue
                fixes.addAll(Travel.fixes(RecReader.read(lines)))
            } catch (_: Exception) {
            }
        }
        if (fixes.size < 2) return NONE
        return of(fixes, trip, places(app), Travel.skiTest(Sites.catalog(app)))
    }

    /** The same from positions that were read already. No Android here. */
    fun of(fixes: List<TravelFix>, trip: Trip, places: Places, isSki: (Double, Double) -> Boolean): TravelSummary =
        TravelSummary.of(Travel(places, isSki).events(fixes), trip)

    val NONE = TravelSummary(emptyList(), emptyList(), emptyList(), emptyList())
}
