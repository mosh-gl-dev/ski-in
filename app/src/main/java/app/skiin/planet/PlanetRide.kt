package app.skiin.planet

import android.util.Log
import app.skiin.data.PointEntity
import app.skiin.logic.LiftRideTracker
import app.skiin.logic.LiftTrack
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** This phone is riding a lift of the planet: which one, where on it, and how fast. Immutable. */
internal class MeRide(
    /** Index of the lift in [Planet.lineCnt] and its sisters. */
    val line: Int,
    val site: PlanetSite,
    /** +1: from the first point of the line to its last, -1: back. */
    val way: Int,
    /** The place: the point [part] (0..1) of the way from point [seg] of the line to the next one. */
    val seg: Int,
    val part: Float,
    /** The same as a share of the whole line: 0 at its first point, 1 at its last. */
    val share: Float,
    val speedKmS: Float,
    /** When the phone was there (the clock of its fixes). */
    val timeMs: Long,
    /** "A1 Silvrettabahn", or empty when the lift has no known name. */
    val name: String,
    /** Unit direction of the place. */
    val dir: FloatArray,
)

/**
 * Finds out from the newest fixes of this phone whether it hangs on a lift ([LiftRideTracker]), with
 * the lifts as they are drawn on the planet. One thread (the one that reads the positions).
 *
 * [fake] (debug builds, "--es ride A1,0.4" or "A1,0.8,down"): a ride that is made up, on the lift of
 * that number or name from that share of it on; it goes through the very same detection.
 */
internal class PlanetRide(
    private val p: Planet,
    private val fake: String? = null,
    /** The newest n fixes of this phone, newest first. */
    private val recent: (Int) -> List<PointEntity>,
) {

    val faked: Boolean get() = fake != null

    private val start = IntArray(p.lineCnt.size + 1).also { for (l in p.lineCnt.indices) it[l + 1] = it[l] + p.lineCnt[l] }
    private var around: List<PlanetSite> = emptyList()
    private var tracker: LiftRideTracker? = null
    private var fedTo = 0L

    /** Where this phone rides at [now] given its newest fix, or null when it is on the snow (or anywhere else). */
    fun update(last: MeFix, now: Long = System.currentTimeMillis()): MeRide? {
        if (now - last.timeMs > OLD_MS) return null
        val near = p.sites.filter { s -> s.real?.let { o -> hypot((last.lon - o[1]) * KM_LON * cos(Math.toRadians(o[0])), (last.lat - o[0]) * KM_LAT) < s.radiusKm + 1.5 } == true }
        if (near.isEmpty()) {
            tracker = null; around = near
            return null
        }
        var t = tracker
        if (t == null || near != around) {
            around = near
            t = LiftRideTracker(near.flatMap { tracks(it) })
            tracker = t
            fedTo = 0L
        }
        feed(t, now)
        val r = t.ride?.takeIf { it.stillOn(now) } ?: return null
        val l = r.lift.key
        val site = near.first { l >= it.line0 && l < it.line0 + it.lineCount }
        val o = (start[l] + r.seg) * 3
        val q = p.linePts
        val dir = FloatArray(3) { q[o + it] + (q[o + 3 + it] - q[o + it]) * r.part }
        norm3(dir)
        val n = site.liftNames.firstOrNull { it.line == l - site.line0 }
        return MeRide(
            l, site, r.way, r.seg, r.part, r.share, r.speedMs / 1000f, r.timeMs,
            if (n == null) "" else (n.ref + " " + n.nameHe.ifEmpty { n.name }).trim(), dir,
        )
    }

    private fun feed(t: LiftRideTracker, now: Long) {
        if (fake != null) {
            val from = if (fedTo == 0L) now - 100_000L else fedTo + 1000L
            var at = from
            while (at <= now) {
                fakeFix(at)?.let { t.add(at, it.lat, it.lon, 5.0) }
                fedTo = at
                at += 1000L
            }
            return
        }
        try {
            var rows = recent(if (fedTo == 0L) HISTORY else TAIL)
            if (fedTo != 0L && rows.size == TAIL && rows.last().timeMs > fedTo) rows = recent(HISTORY)
            for (k in rows.indices.reversed()) {
                val f = rows[k]
                if (f.timeMs > fedTo) t.add(f.timeMs, f.lat, f.lon, f.hAcc)
            }
            if (rows.isNotEmpty()) fedTo = max(fedTo, rows[0].timeMs)
        } catch (e: Throwable) {
            Log.w(PlanetRenderer.TAG, "no fixes for the lift ride: $e")
        }
    }

    /** The lifts of a site, back on the real earth (the reverse of [Planet.place]). */
    private fun tracks(s: PlanetSite): List<LiftTrack> {
        val o = s.real ?: return emptyList()
        val c = s.centre; val e = s.east
        val n = floatArrayOf(c[1] * e[2] - c[2] * e[1], c[2] * e[0] - c[0] * e[2], c[0] * e[1] - c[1] * e[0])
        val kLon = KM_LON * cos(Math.toRadians(o[0]))
        val out = ArrayList<LiftTrack>()
        for (l in s.line0 until min(p.lineCnt.size, s.line0 + s.lineCount)) {
            val m = p.lineCnt[l]
            val kind = p.lineKind[l].toInt()
            if (p.lineCls[l].toInt() != PlanetRenderer.CLS_LIFT || m < 2 || kind == PlanetRenderer.LIFT_ZIP || kind == PlanetRenderer.LIFT_CLOSED) continue
            val lat = DoubleArray(m); val lon = DoubleArray(m)
            var r0 = 0.0; var r1 = 0.0
            for (i in 0 until m) {
                val a = (start[l] + i) * 3
                val x = p.linePts[a].toDouble(); val y = p.linePts[a + 1].toDouble(); val z = p.linePts[a + 2].toDouble()
                val r = sqrt(x * x + y * y + z * z)
                if (i == 0) r0 = r
                r1 = r
                val te = (x * e[0] + y * e[1] + z * e[2]) / r; val tn = (x * n[0] + y * n[1] + z * n[2]) / r
                val sin = hypot(te, tn)
                val k = if (sin > 1e-9) asin(min(1.0, sin)) / sin * p.radiusKm else p.radiusKm.toDouble()
                lat[i] = o[0] + tn * k / KM_LAT; lon[i] = o[1] + te * k / kLon
            }
            val len = hypot((lon[m - 1] - lon[0]) * kLon, (lat[m - 1] - lat[0]) * KM_LAT)
            val rise = if (abs(r1 - r0) < max(0.01, 0.03 * len)) 0 else if (r1 > r0) 1 else -1
            val cabins = kind == PlanetRenderer.LIFT_GONDOLA || kind == PlanetRenderer.LIFT_BIG || kind == PlanetRenderer.LIFT_TRAM || kind == PlanetRenderer.LIFT_DOUBLE
            out.add(LiftTrack(l, lat, lon, rise, cabins))
        }
        return out
    }

    // ------------------------------------------------------------------ a ride that is made up

    private var fakeT0 = 0L
    private var fakeTrack: LiftTrack? = null
    private var fakeFrom = 0.0
    private var fakeUp = true

    /** Where the made-up phone is at [timeMs]; null without one. */
    fun fakeFix(timeMs: Long = System.currentTimeMillis()): MeFix? {
        val w = fake?.split(',') ?: return null
        var t = fakeTrack
        if (t == null) {
            // (many sites have a lift "A1": "<site id>/A1" says which)
            val where = w[0].substringBefore('/', ""); val what = w[0].substringAfter('/')
            for (s in p.sites) {
                if (where.isNotEmpty() && s.id != where) continue
                val n = s.liftNames.firstOrNull { it.ref.equals(what, true) || it.name.equals(what, true) } ?: continue
                t = tracks(s).firstOrNull { it.key == s.line0 + n.line } ?: continue
                break
            }
            if (t == null) return null
            fakeTrack = t
            fakeT0 = timeMs
            fakeFrom = w.getOrNull(1)?.toDoubleOrNull() ?: 0.3
            fakeUp = w.getOrNull(2) != "down"
        }
        val kLon = KM_LON * cos(Math.toRadians(t.lat[0]))
        val m = t.lat.size
        val cum = DoubleArray(m)
        for (i in 1 until m) cum[i] = cum[i - 1] + hypot((t.lon[i] - t.lon[i - 1]) * kLon, (t.lat[i] - t.lat[i - 1]) * KM_LAT)
        val sec = (timeMs - fakeT0) / 1000.0
        val done = (fakeFrom * cum[m - 1] + sec * 0.005).coerceIn(0.0, cum[m - 1])
        val s = if (fakeUp == (t.rise >= 0)) done else cum[m - 1] - done
        var i = 0
        while (i < m - 2 && cum[i + 1] <= s) i++
        val u = (s - cum[i]) / max(1e-9, cum[i + 1] - cum[i])
        // (a few metres off, slowly to and fro)
        val off = 0.004
        return MeFix(
            t.lat[i] + (t.lat[i + 1] - t.lat[i]) * u + kotlin.math.sin(sec / 17) * off / KM_LAT,
            t.lon[i] + (t.lon[i + 1] - t.lon[i]) * u + cos(sec / 23) * off / kLon, timeMs,
        )
    }

    private companion object {
        // the same as tools/build_planet.py and Planet.place
        const val KM_LAT = 111.2
        const val KM_LON = 111.32
        /** Whoever was on a lift this long ago is not there any more. */
        const val OLD_MS = 15 * 60_000L
        /** Fixes read when the screen opens (a whole ride, at one a second), and then every two seconds. */
        const val HISTORY = 1500
        const val TAIL = 20
    }
}
