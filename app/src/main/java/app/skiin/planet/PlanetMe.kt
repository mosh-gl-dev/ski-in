package app.skiin.planet

import android.content.Context
import android.util.Log
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.PointEntity
import app.skiin.resorts.Resort
import app.skiin.resorts.Resorts
import kotlin.math.cos
import kotlin.math.hypot

/** Where this phone is: its own newest recorded fix. */
internal class MeFix(val lat: Double, val lon: Double, val timeMs: Long)

/** A position of the real earth on a planet. */
internal class MeSpot(
    /** Unit direction of the place, or null when the position is outside every site: then only [site] is known. */
    val dir: FloatArray?,
    /** The site the position is in, or the nearest one. */
    val site: PlanetSite,
    /** Real kilometres to the site (0 inside it). */
    val awayKm: Float,
)

/** "My place in the universe": which planet this phone belongs on now. Blocking, off the UI thread. */
internal object PlanetMe {
    /** A site further than this from the phone has nothing to do with where it is. */
    const val NEAR_KM = 60.0

    fun lastFix(context: Context): MeFix? = try {
        val app = context.applicationContext
        AppDatabase.get(app).points().lastPointForDevice(DeviceIdentity.deviceId(app))?.let { MeFix(it.lat, it.lon, it.timeMs) }
    } catch (t: Throwable) {
        Log.w(PlanetRenderer.TAG, "no last position: $t")
        null
    }

    /** The newest [n] fixes of this phone, newest first. */
    fun lastFixes(context: Context, n: Int): List<PointEntity> {
        val app = context.applicationContext
        return AppDatabase.get(app).points().lastPointsForDevice(DeviceIdentity.deviceId(app), n)
    }

    /** The planet (asset name) of the ski area around a position; null when none is built for it. */
    fun planetFor(context: Context, fix: MeFix): String? {
        val sites = Resorts.sites(context)?.sites ?: return null
        val near = sites.map { it to km(fix, it.lat, it.lon) }.filter { it.second < NEAR_KM }.sortedBy { it.second }
        if (near.isEmpty()) return null
        val planets = HashMap<String, String>()
        for (n in Planet.list(context.assets)) Planet.groupOf(context.assets, n)?.let { planets[it] = n }
        // the nearest centre may be a village tow just across a border: whatever is about as near counts too
        val reach = near[0].second + 12.0
        for ((s, d) in near) {
            if (d > reach) break
            for (g in s.groups) planets[g]?.let { return it }
        }
        return null
    }

    private fun km(fix: MeFix, lat: Double, lon: Double): Double {
        val k = Resort.M_PER_DEG / 1000.0
        return hypot((lon - fix.lon) * k * cos(Math.toRadians((lat + fix.lat) / 2.0)), (lat - fix.lat) * k)
    }
}
