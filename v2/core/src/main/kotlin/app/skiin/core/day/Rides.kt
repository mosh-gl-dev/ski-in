package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.hypot

/** A lift ride that positions saw: the points on the line, in time order, and where along the line they are. */
internal class Ride(val lift: NetLift, val up: Boolean) {
    val points = ArrayList<CleanPoint>()
    val along = ArrayList<Double>()
    val t0: Long get() = points[0].t
    val t1: Long get() = points[points.size - 1].t
    val minAlong: Double get() = if (up) along[0] else along[along.size - 1]
    val maxAlong: Double get() = if (up) along[along.size - 1] else along[0]
    /** Set when a climb of the altitude took this ride as its lift. */
    var used = false
}

/**
 * Stage 7 of the cleanup for lifts: where a ride opens, which points belong to it and where it ends. One point
 * near a lift line opens nothing (a skier on the run under the cable matches it for a moment too).
 */
internal object Rides {
    private class Motion(val dx: Double, val dy: Double, val speed: Double)

    /** Direction and speed of travel at a point: from its neighbours within 10 s, else as the receiver says. */
    private fun motion(v: List<CleanPoint>, i: Int): Motion? {
        val p = v[i]
        val a = if (i > 0 && p.t - v[i - 1].t <= Rules.DAY_MEASURED_GAP_MS) v[i - 1] else p
        val b = if (i + 1 < v.size && v[i + 1].t - p.t <= Rules.DAY_MEASURED_GAP_MS) v[i + 1] else p
        val dt = (b.t - a.t) / 1000.0
        val d = hypot(b.e - a.e, b.n - a.n)
        val own = p.raw.speed
        if (dt > 0 && d >= Rules.DAY_HEADING_MIN_M) return Motion(b.e - a.e, b.n - a.n, if (own.isNaN()) d / dt else own.toDouble())
        val bearing = p.raw.bearing
        if (!own.isNaN() && !bearing.isNaN() && own >= Rules.STOP_SPEED_MPS) {
            val r = Math.toRadians(bearing.toDouble())
            return Motion(Math.sin(r), Math.cos(r), own.toDouble())
        }
        return null
    }

    private fun matches(l: NetLift, p: CleanPoint, m: Motion?, up: Boolean): Boolean {
        if (m == null || m.speed < Rules.STOP_SPEED_MPS || m.speed > Rules.DAY_LIFT_MAX_SPEED_MPS) return false
        if (l.distance(p.e, p.n) > Rules.DAY_LIFT_SNAP_M) return false
        val off = l.offLine(m.dx, m.dy)
        return if (up) off <= Rules.DAY_LIFT_HEADING_DEG else off >= 180.0 - Rules.DAY_LIFT_HEADING_DEG
    }

    /** Is a place within [Rules.DAY_STATION_M] of a station where a ride on this lift in this direction can start. */
    private fun atStart(net: DayNet, l: NetLift, p: CleanPoint, up: Boolean): Boolean {
        for (r in net.rides) {
            if (r.lift !== l.lift) continue
            if ((if (up) r.toBottom(p.e, p.n) else r.toTop(p.e, p.n)) <= Rules.DAY_STATION_M) return true
        }
        return false
    }

    /**
     * The rides among the good positions [u] (time order). Their points are marked [Mark.ON_LIFT] and moved
     * onto the lift line; a stand on the line between two stations becomes part of its ride.
     */
    fun find(u: List<CleanPoint>, stands: List<Stand>, alt: AltLine, net: DayNet): List<Ride> {
        val v = u.filter { it.mark == Mark.NONE }
        val motions = arrayOfNulls<Motion>(v.size)
        for (i in v.indices) motions[i] = motion(v, i)
        val out = ArrayList<Ride>()
        var active: Ride? = null
        val far = ArrayList<CleanPoint>()
        var i = 0
        while (i < v.size) {
            val p = v[i]
            val ride = active
            if (ride != null) {
                val l = ride.lift
                val d = l.distance(p.e, p.n)
                val s = l.along
                val back = if (ride.up) ride.maxAlong - s else s - ride.minAlong
                val m = motions[i]
                val prev = ride.points[ride.points.size - 1]
                val dt = (p.t - prev.t) / 1000.0
                val between = if (dt > 0) Math.abs(s - ride.along[ride.along.size - 1]) / dt else 0.0
                // (faster than any lift, and the receiver says so too or the next point does: the ride is over)
                val tooFast = between > Rules.DAY_LIFT_MAX_SPEED_MPS && dt <= Rules.DAY_SPEED_CHECK_MAX_MS / 1000.0 &&
                    m != null && m.speed > Rules.DAY_LIFT_MAX_SPEED_MPS
                when {
                    tooFast || back > Rules.DAY_RIDE_BACK_M -> active = null
                    d > Rules.DAY_RIDE_LEAVE_M -> {
                        far.add(p)
                        if (far.size >= Rules.DAY_RIDE_LEAVE_POINTS && p.t - far[0].t >= Rules.DAY_RIDE_LEAVE_MS) {
                            // the points that left were never part of it
                            i -= far.size - 1
                            active = null
                        } else {
                            i++; continue
                        }
                    }
                    else -> {
                        far.clear()
                        add(ride, p, s)
                        // arrived at the station it was going to
                        if (if (ride.up) l.lengthM - s <= Rules.DAY_LIFT_SNAP_M else s <= Rules.DAY_LIFT_SNAP_M) active = null
                        i++; continue
                    }
                }
                far.clear()
                if (active == null && ride.points.size < 2) out.remove(ride)
                continue
            }
            var opened: Ride? = null
            for (l in net.lifts) {
                for (up in booleanArrayOf(true, false)) {
                    if (!up && !l.closed) continue
                    if (!matches(l, p, motions[i], up)) continue
                    var end = i
                    while (end + 1 < v.size && v[end + 1].t - v[end].t <= Rules.DAY_MEASURED_GAP_MS && matches(l, v[end + 1], motions[end + 1], up)) end++
                    val span = v[end].t - p.t
                    val change = alt.at(v[end].t) - alt.at(p.t)
                    val a0 = l.distance(p.e, p.n).let { l.along }
                    val a1 = l.distance(v[end].e, v[end].n).let { l.along }
                    // (the altitude must not go the other way; on a flat line it says nothing)
                    val altOk = l.flat || alt.size == 0 || (if (up) change > -Rules.DAY_RIDE_OPEN_ALT_SLACK_M else change < Rules.DAY_RIDE_OPEN_ALT_SLACK_M)
                    val open = (atStart(net, l, p, up) && span >= Rules.DAY_RIDE_OPEN_STATION_MS && altOk) ||
                        (up && span >= Rules.DAY_RIDE_OPEN_MID_MS && change >= Rules.DAY_RIDE_OPEN_MID_RISE_M) ||
                        (!up && span >= Rules.DAY_RIDE_OPEN_DOWN_MS && a0 - a1 >= Rules.DAY_RIDE_OPEN_DOWN_M)
                    if (!open) continue
                    val r = Ride(l, up)
                    for (k in i..end) add(r, v[k], l.distance(v[k].e, v[k].n).let { l.along })
                    opened = r
                    i = end + 1
                    break
                }
                if (opened != null) break
            }
            if (opened != null) {
                out.add(opened); active = opened; far.clear()
            } else i++
        }
        for (s in stands) for (r in out) {
            if (s.t0 < r.t0 || s.t1 > r.t1) continue
            if (r.lift.distance(s.e, s.n) <= Rules.DAY_RIDE_LEAVE_M && net.stationDistance(s.e, s.n) > Rules.DAY_STATION_M) s.onRide = true
        }
        return out
    }

    private fun add(r: Ride, p: CleanPoint, s: Double) {
        // (a ride never goes back along its line)
        val last = if (r.along.isEmpty()) s else r.along[r.along.size - 1]
        val on = if (r.up) maxOf(s, last) else minOf(s, last)
        r.points.add(p); r.along.add(on)
        p.mark = Mark.ON_LIFT; p.on = r.lift.id
        p.e = r.lift.eAt(on); p.n = r.lift.nAt(on)
    }
}
