package app.skiin.core.day

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads a recorded day: the lines of a recording file, the map of the site and its heights go in; the clean
 * track and the day's story (lift rides, descents, rests, the numbers) come out. This is the one cleanup of
 * spec 13-position-cleanup: every screen shows what it returns and none cleans a point itself.
 *
 * The recorded points are never changed. Everything returned is derived and can be computed again from the
 * recording, the map and the rules in [Rules]. Pure, no Android. The network of the site keeps scratch values
 * while a day is read, so [read] lets one thread in at a time; a second caller waits.
 */
class DayReader(private val site: SiteDoc, private val heights: Heights) {
    private val net = DayNet(site, heights)

    /** Tests: when set, what was made of every climb is written here. */
    var trace: StringBuilder? = null

    /** Reads the points whose time is in [fromMs, toMs): one calendar day of the site, or the whole file. */
    @Synchronized
    fun read(rec: Recording, fromMs: Long = Long.MIN_VALUE, toMs: Long = Long.MAX_VALUE): DayStory {
        val all = Ordering.order(rec.points, site)
        return Work(all.filter { it.t >= fromMs && it.t < toMs }).story()
    }

    fun read(lines: Sequence<String>, fromMs: Long = Long.MIN_VALUE, toMs: Long = Long.MAX_VALUE): DayStory = read(RecReader.read(lines), fromMs, toMs)

    /** A lift ride of the story while it is put together. */
    private class LiftLeg(val t0: Long, val t1: Long, val lift: NetLift?, val up: Boolean, val full: Boolean, val verticalM: Double, val parts: List<TrackPart>)

    private inner class Work(val pts: List<CleanPoint>) {
        lateinit var alt: AltLine
        lateinit var stopped: Spans
        lateinit var stops: List<Stop>
        lateinit var good: List<CleanPoint>
        lateinit var builder: TrackBuilder
        val track = ArrayList<TrackPart>()
        val legs = ArrayList<Leg>()
        val byGrade = HashMap<Grade, Double>()

        fun story(): DayStory {
            if (pts.isEmpty()) return DayStory(pts, track, legs, totals(), report(null, 0.0, 0.0, 0))
            val dayStart = pts[0].t
            val dayEnd = pts[pts.size - 1].t
            val alt0 = AltLine.build(pts)
            val u = pts.filter { it.raw.hasPosition && it.accuracy == Accuracy.USABLE && it.mark == Mark.NONE }
            val usableM = path(u)
            PointPass.confirm(u)
            PointPass.jumps(u)
            for (p in u) if (p.mark == Mark.NONE && !p.confirmed) p.mark = Mark.UNCONFIRMED
            PointPass.settle(u)
            level(alt0, u)
            if (alt0.levelKnown) for (p in u) {
                // spec "בדיקת גובה": a position where the ground of the map is far from the altitude (not under a cable)
                // (only next to a run: the ground far from the runs is not the real one on every map)
                if (p.mark != Mark.NONE || !heights.covers(p.e, p.n) || net.liftDistance(p.e, p.n) <= Rules.DAY_RIDE_LEAVE_M) continue
                if (net.runDistance(p.e, p.n, Rules.DAY_OFF_MAP_M) > Rules.DAY_OFF_MAP_M) continue
                val off = heights.at(p.e, p.n) - alt0.mapAt(p.t)
                if (abs(off) > Rules.DAY_MAP_ALT_REJECT_M) {
                    p.mark = Mark.JUMP
                    trace?.append("height ${p.t}: the map is ${off.toInt()} m off the altitude ${alt0.mapAt(p.t).toInt()}, lift ${net.liftDistance(p.e, p.n).toInt()} m, run ${net.runDistance(p.e, p.n, 200.0).toInt()} m\n")
                }
            }
            val stands = PointPass.stands(u, alt0.movingSpans())
            val afterStandingM = path(u.filter { it.good })
            val rides = Rides.find(u, stands, alt0, net)
            good = u.filter { it.good }
            // a stand, and a stop without a position, add no metres up or down
            val altStands = alt0.flattened(stands.filter { !it.onRide }.map { longArrayOf(it.t0, it.t1) })
            stops = Segments.stops(good, stands, Segments.still(altStands), dayStart, dayEnd)
            alt = altStands.flattened(stops.map { longArrayOf(it.t0, it.t1) })
            stopped = Spans.of(stops.map { longArrayOf(it.t0, it.t1) })
            for (p in pts) p.alt = alt.mapAt(p.t)
            builder = TrackBuilder(
                net, alt, stopped,
                pts.filter { it.raw.hasPosition && (it.mark == Mark.UNCONFIRMED || (it.accuracy == Accuracy.DISPLAY_ONLY && it.mark == Mark.NONE)) },
            )

            // ---- the lift rides
            val around = Segments.Around(good, rides, alt, stopped, net, trace)
            val climbs = ArrayList<Climb>()
            for (pieces in Segments.climbs(alt, stops)) {
                if (pieces.size > 1) {
                    // a halt in the middle of one lift is part of the ride
                    val whole = Segments.identify(pieces[0].t0, pieces[pieces.size - 1].t1, alt.at(pieces[pieces.size - 1].t1) - alt.at(pieces[0].t0), around)
                    if (whole.lift != null && whole.full) {
                        whole.ride?.used = true
                        climbs.add(whole); continue
                    }
                }
                for (p in pieces) {
                    if (p.gainM < Rules.DAY_SEGMENT_UP_M) continue
                    val c = Segments.identify(p.t0, p.t1, p.gainM, around)
                    c.ride?.used = true
                    climbs.add(c)
                }
            }
            val lifts = ArrayList<LiftLeg>()
            for (c in climbs) if (!c.walk && !(c.lift == null && offLifts(c.t0, c.t1))) lifts.add(liftLeg(c))
            for (r in rides) {
                // a ride no climb took: a flat lift, or a closed lift ridden down
                if (r.used || lifts.any { it.t0 < r.t1 && it.t1 > r.t0 }) continue
                val parts = liftTrack(r.lift, r, r.t0, r.t1, r.up, false)
                lifts.add(LiftLeg(r.t0, r.t1, r.lift, r.up, false, abs(alt.at(r.t1) - alt.at(r.t0)), parts))
            }
            lifts.sortBy { it.t0 }
            var k = 1
            while (k < lifts.size) if (lifts[k].t0 < lifts[k - 1].t1) lifts.removeAt(k) else k++

            // ---- what lies between them
            for (i in 0..lifts.size) {
                val before = lifts.getOrNull(i - 1)
                val after = lifts.getOrNull(i)
                zone(before?.t1 ?: dayStart, after?.t0 ?: dayEnd, before, after)
                if (after != null) add(after)
            }
            legs.sortBy { it.startMs }
            // a climb that only the altitude saw, hours away from any skiing, was a road or a staircase and no lift
            val sure = legs.filter { (it.kind == LegKind.LIFT && it.liftId != null) || (it.kind == LegKind.DESCENT && it.counted) }
            legs.replaceAll { l ->
                if (l.kind != LegKind.LIFT || l.liftId != null || sure.any { it.startMs - l.endMs <= Rules.DAY_LONELY_LIFT_MS && l.startMs - it.endMs <= Rules.DAY_LONELY_LIFT_MS }) l
                else Leg(LegKind.NOT_SKIING, l.startMs, l.endMs, startAlt = l.startAlt, endAlt = l.endAlt)
            }
            // a rest is told only between the first and the last thing that happened on the mountain
            val first = legs.firstOrNull { it.kind == LegKind.LIFT || (it.kind == LegKind.DESCENT && it.counted) }?.startMs ?: Long.MAX_VALUE
            val last = legs.lastOrNull { it.kind == LegKind.LIFT || (it.kind == LegKind.DESCENT && it.counted) }?.endMs ?: Long.MIN_VALUE
            legs.removeAll { (it.kind == LegKind.REST || it.kind == LegKind.NO_POSITION) && (it.startMs < first || it.endMs > last) }
            track.sortBy { it.startMs }
            return DayStory(pts, track, legs, totals(), report(alt0, usableM, afterStandingM, stands.size))
        }

        // ------------------------------------------------------------------ the level of the altitude

        /**
         * Ties the altitude line to the heights of the map by the confirmed positions that lie on runs: under
         * each of them the ground is known. The level is then followed through the day (the weather moves a
         * barometer by tens of metres in a day). Too few positions and the level stays unknown.
         */
        private fun level(a: AltLine, u: List<CleanPoint>) {
            val ts = ArrayList<Long>()
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            var lastT = 0L
            for (p in u) {
                if (p.mark != Mark.NONE || !p.confirmed || p.t - lastT < Rules.DAY_LEVEL_EVERY_MS || !heights.covers(p.e, p.n)) continue
                if (net.runDistance(p.e, p.n, Rules.RUN_SNAP_M) > Rules.RUN_SNAP_M || net.liftDistance(p.e, p.n) <= Rules.DAY_RIDE_LEAVE_M) continue
                ts.add(p.t); xs.add(heights.at(p.e, p.n).toDouble()); ys.add(a.at(p.t)); lastT = p.t
            }
            var keep = xs.indices.toList()
            var scale = 1.0
            for (pass in 0..1) {
                if (keep.size < Rules.DAY_LEVEL_MIN_POINTS) return
                val mx = keep.sumOf { xs[it] } / keep.size
                val my = keep.sumOf { ys[it] } / keep.size
                val sxx = keep.sumOf { (xs[it] - mx) * (xs[it] - mx) }
                val sxy = keep.sumOf { (xs[it] - mx) * (ys[it] - my) }
                // a barometer reads a little too much or too little per metre climbed; only a tall day can say how much
                scale = if (sxx > keep.size * Rules.DAY_LEVEL_SPREAD_M * Rules.DAY_LEVEL_SPREAD_M) (sxy / sxx).coerceIn(Rules.DAY_ALT_SCALE_MIN, Rules.DAY_ALT_SCALE_MAX) else 1.0
                val rest = keep.map { ys[it] - scale * xs[it] }.sorted()
                val offset = rest[rest.size / 2]
                keep = keep.filter { abs(ys[it] - scale * xs[it] - offset) <= Rules.DAY_MAP_ALT_REJECT_M }
            }
            if (keep.size < Rules.DAY_LEVEL_MIN_POINTS) return
            // the offset at every half hour: the middle one of the positions around that time
            val kt = ArrayList<Long>()
            val ko = ArrayList<Double>()
            var time = ts[keep[0]]
            val end = ts[keep[keep.size - 1]]
            while (true) {
                val near = keep.filter { abs(ts[it] - time) <= Rules.DAY_LEVEL_WINDOW_MS }.map { ys[it] - scale * xs[it] }.sorted()
                if (near.size >= Rules.DAY_LEVEL_KNOT_POINTS) {
                    kt.add(time); ko.add(near[near.size / 2])
                }
                if (time >= end) break
                time = minOf(end, time + Rules.DAY_LEVEL_STEP_MS)
            }
            if (kt.isEmpty()) {
                val rest = keep.map { ys[it] - scale * xs[it] }.sorted()
                kt.add(ts[keep[0]]); ko.add(rest[rest.size / 2])
            }
            a.setLevel(kt.toLongArray(), ko.toDoubleArray(), scale)
        }

        // ------------------------------------------------------------------ lifts

        /** Positions saw this stretch of time, and hardly any of them is near a lift: whatever climbed here was no lift. */
        private fun offLifts(t0: Long, t1: Long): Boolean {
            var all = 0
            var near = 0
            var i = lower(good, t0)
            while (i < good.size && good[i].t <= t1) {
                val p = good[i++]
                all++
                if (net.liftDistance(p.e, p.n) <= Rules.DAY_OFF_MAP_M) near++
            }
            return all >= Rules.DAY_MIN_CLASS_POINTS && near < all * Rules.DAY_OFF_MAP_SHARE
        }

        private fun liftLeg(c: Climb): LiftLeg {
            val l = c.lift ?: return LiftLeg(c.t0, c.t1, null, true, false, c.gainM, emptyList())
            val r = c.ride
            var t0 = c.t0
            var t1 = c.t1
            // the ride lasts as long as the climb does, also when positions saw only a part of it: the track then
            // holds that part alone, and the time and the metres up are those of the whole climb
            if (r != null) {
                if (r.t0 < t0 && r.t0 >= t0 - Rules.DAY_SHORT_GAP_MS) t0 = r.t0
                if (r.t1 > t1 && r.t1 <= t1 + Rules.DAY_SHORT_GAP_MS) t1 = r.t1
            }
            return LiftLeg(t0, t1, l, true, c.full, c.gainM, liftTrack(l, r, t0, t1, true, c.full))
        }

        /**
         * The clean track of a lift ride: measured where positions followed the line, estimated along the
         * rest of it. [full] = from station to station; else only between the first and the last position.
         */
        private fun liftTrack(l: NetLift, r: Ride?, t0: Long, t1: Long, up: Boolean, full: Boolean): List<TrackPart> {
            val kt = ArrayList<Long>()
            val ks = ArrayList<Double>()
            val km = ArrayList<Boolean>()
            if (full) {
                kt.add(t0); ks.add(if (up) 0.0 else l.lengthM); km.add(false)
            }
            if (r != null) for (p in r.points) {
                if (p.t < t0 || p.t > t1 || (kt.isNotEmpty() && p.t <= kt[kt.size - 1])) continue
                l.distance(p.e, p.n)
                var s = l.along
                if (ks.isNotEmpty()) s = if (up) max(s, ks[ks.size - 1]) else minOf(s, ks[ks.size - 1])
                kt.add(p.t); ks.add(s); km.add(true)
            }
            if (kt.isEmpty()) return emptyList()
            if (full && kt[kt.size - 1] < t1) {
                kt.add(t1); ks.add(if (up) l.lengthM else 0.0); km.add(false)
            } else if (full) ks[ks.size - 1] = if (up) l.lengthM else 0.0
            val out = ArrayList<TrackPart>()
            var i = 0
            while (i < kt.size - 1) {
                var j = i + 1
                if (km[i] && km[j] && kt[j] - kt[i] <= Rules.DAY_MEASURED_GAP_MS) {
                    while (j + 1 < kt.size && km[j + 1] && kt[j + 1] - kt[j] <= Rules.DAY_MEASURED_GAP_MS) j++
                    val m = j - i + 1
                    val from = i
                    val t = LongArray(m) { kt[from + it] }
                    out.add(
                        TrackPart(
                            PartKind.MEASURED, l.id, arrayOfNulls(m), t, DoubleArray(m) { l.eAt(ks[from + it]) }, DoubleArray(m) { l.nAt(ks[from + it]) },
                            DoubleArray(m) { alt.mapAt(t[it]) }, abs(ks[j] - ks[i]),
                        ),
                    )
                } else if (abs(ks[j] - ks[i]) > 0.5) {
                    // the line between the two places, in the direction of travel
                    val a = minOf(ks[i], ks[j])
                    val b = max(ks[i], ks[j])
                    val xs = ArrayList<Double>()
                    val ys = ArrayList<Double>()
                    xs.add(l.eAt(a)); ys.add(l.nAt(a))
                    for (q in l.cum.indices) if (l.cum[q] > a && l.cum[q] < b) {
                        xs.add(l.x[q]); ys.add(l.y[q])
                    }
                    xs.add(l.eAt(b)); ys.add(l.nAt(b))
                    if (ks[j] < ks[i]) {
                        xs.reverse(); ys.reverse()
                    }
                    val x = xs.toDoubleArray()
                    val y = ys.toDoubleArray()
                    val frac = DoubleArray(x.size)
                    for (q in 1 until x.size) frac[q] = frac[q - 1] + hypot(x[q] - x[q - 1], y[q] - y[q - 1])
                    val whole = frac[frac.size - 1]
                    for (q in frac.indices) frac[q] /= whole
                    out.add(builder.spread(x, y, frac, null, kt[i], kt[j], l.id, 1.0, false))
                }
                i = j
            }
            return out
        }

        private fun add(f: LiftLeg) {
            track.addAll(f.parts)
            val measured = f.parts.filter { it.kind == PartKind.MEASURED }.sumOf { it.lengthM }
            val est = f.parts.filter { it.kind == PartKind.ESTIMATED }.sumOf { it.lengthM }
            legs.add(
                Leg(
                    LegKind.LIFT, f.t0, f.t1, liftId = f.lift?.id, down = !f.up, lengthM = measured + est, measuredM = measured, estimatedM = est,
                    verticalM = abs(f.verticalM), movingMs = f.t1 - f.t0 - stopped.inside(f.t0, f.t1),
                    estimated = if (f.lift == null || (est > 0 && measured == 0.0)) Estimated.ALL else if (f.parts.any { it.kind == PartKind.ESTIMATED && !join(it) }) Estimated.PART else Estimated.NONE,
                    startAlt = alt.mapAt(f.t0), endAlt = alt.mapAt(f.t1),
                ),
            )
        }

        // ------------------------------------------------------------------ between two lifts

        private fun zone(z0: Long, z1: Long, before: LiftLeg?, after: LiftLeg?) {
            if (z1 <= z0) return
            val anchors = ArrayList<Anchor>()
            val bl = before?.lift
            if (before != null && bl != null && before.full) {
                // where the ride before let the skier off
                val top = bl.x.size - 1
                anchors.add(if (before.up) Anchor(z0, bl.x[top], bl.y[top], null) else Anchor(z0, bl.x[0], bl.y[0], null))
            }
            var i = lower(good, z0 + 1)
            while (i < good.size && good[i].t < z1) {
                val p = good[i++]
                if (p.mark != Mark.ON_LIFT) anchors.add(Anchor(p.t, p.e, p.n, p))
            }
            val al = after?.lift
            if (after != null && al != null && after.full) {
                val top = al.x.size - 1
                anchors.add(if (after.up) Anchor(z1, al.x[0], al.y[0], null) else Anchor(z1, al.x[top], al.y[top], null))
            }
            val parts = ArrayList<TrackPart>()
            // before the first place and after the last one nobody knows where the skier was
            if (anchors.isEmpty()) parts.add(unknown(z0, z1, Double.NaN, Double.NaN, Double.NaN, Double.NaN))
            else {
                val a = anchors[0]
                val b = anchors[anchors.size - 1]
                if (a.t > z0) parts.add(unknown(z0, a.t, Double.NaN, Double.NaN, a.e, a.n))
                parts.addAll(builder.build(anchors))
                if (b.t < z1) parts.add(unknown(b.t, z1, b.e, b.n, Double.NaN, Double.NaN))
            }
            track.addAll(parts)
            // a closed lift ridden down that only the altitude saw is a lift ride, and cuts the zone in two
            var from = z0
            var first = 0
            for ((k, p) in parts.withIndex()) {
                val id = p.liftId ?: continue
                ski(parts.subList(first, k), from, p.startMs)
                legs.add(
                    Leg(
                        LegKind.LIFT, p.startMs, p.endMs, liftId = id, down = true, lengthM = p.lengthM, estimatedM = p.lengthM,
                        verticalM = abs(alt.at(p.endMs) - alt.at(p.startMs)), movingMs = p.endMs - p.startMs - stopped.inside(p.startMs, p.endMs),
                        estimated = Estimated.ALL, startAlt = alt.mapAt(p.startMs), endAlt = alt.mapAt(p.endMs),
                    ),
                )
                from = p.endMs; first = k + 1
            }
            ski(parts.subList(first, parts.size), from, z1)
        }

        private fun unknown(t0: Long, t1: Long, e0: Double, n0: Double, e1: Double, n1: Double): TrackPart = TrackPart(
            PartKind.GAP, null, emptyArray(), longArrayOf(t0, t1), doubleArrayOf(e0, e1), doubleArrayOf(n0, n1),
            doubleArrayOf(alt.mapAt(t0), alt.mapAt(t1)), 0.0,
        )

        /** The descents and the rests of a stretch of time that has no lift ride in it. */
        private fun ski(parts: List<TrackPart>, z0: Long, z1: Long) {
            var from = z0
            for (s in stops) {
                if (s.t1 <= z0 || s.t0 >= z1) continue
                val a = max(s.t0, z0)
                val b = minOf(s.t1, z1)
                if (b - a < Rules.DAY_REST_MIN_MS) continue
                descent(parts, from, a)
                legs.add(Leg(LegKind.REST, a, b, e = s.e, n = s.n, placeId = place(s), startAlt = alt.mapAt(a), endAlt = alt.mapAt(b)))
                from = b
            }
            descent(parts, from, z1)
        }

        private fun place(s: Stop): String? {
            if (!s.hasPlace) return null
            val p = site.places.minByOrNull { hypot(it.e - s.e, it.n - s.n) } ?: return null
            return if (hypot(p.e - s.e, p.n - s.n) <= Rules.DAY_REST_PLACE_M) p.id else null
        }

        /** One descent: what the clean track holds between a lift or a rest and the next one. */
        private fun descent(all: List<TrackPart>, from: Long, to: Long) {
            // the stop at either end (the queue for the lift) is not part of it
            var s0 = from
            var s1 = to
            for (s in stops) if (s.t0 <= s0 + Rules.DAY_MEASURED_GAP_MS && s.t1 > s0) s0 = minOf(s.t1, to)
            for (s in stops.asReversed()) if (s.t1 >= s1 - Rules.DAY_MEASURED_GAP_MS && s.t0 < s1) s1 = max(s.t0, s0)
            if (s1 - s0 < Rules.DAY_MIN_LEG_MS) return
            // (a gap that a stop at either end cut short still has the two places it lies between)
            val whole = ArrayList<TrackPart>()
            val parts = ArrayList<TrackPart>()
            for (p in all) clip(p, s0, s1)?.let {
                whole.add(p); parts.add(it)
            }
            val measured = parts.filter { it.kind == PartKind.MEASURED }.sumOf { it.lengthM }
            val est = parts.filter { it.kind == PartKind.ESTIMATED }.sumOf { it.lengthM }
            // the metres down of the whole stretch are counted in one go (a change under the counting step at the
            // seam of two parts is not lost), and each of them belongs to the part it was measured in
            val cuts = LongArray(parts.size) { parts[it].endMs }
            val down = alt.descentBy(s0, s1, cuts)
            var drop = 0.0
            var unknownDrop = 0.0
            var lostMs = 0L
            var gaps = 0
            for ((k, p) in parts.withIndex()) {
                val d = down[k]
                if (p.kind != PartKind.GAP) drop += d
                else {
                    gaps++
                    // spec "ירידה בלי מיקום": the altitude fell, both ends are on the mountain, and no closed lift explains it
                    val ends = whole[k]
                    val why = if (d <= 0) "no drop" else if (!nearMap(ends, 0) || !nearMap(ends, 1)) "an end far from the map" else closedLift(p, ends)
                    if (why == null) unknownDrop += d
                    else {
                        lostMs += (p.endMs - p.startMs) - stopped.inside(p.startMs, p.endMs)
                        if (d >= Rules.DAY_SEGMENT_DOWN_M) trace?.append("gap ${p.startMs}..${p.endMs} drop ${d.toInt()} not counted: $why\n")
                    }
                }
            }
            val vertical = drop + unknownDrop
            val length = measured + est
            val moving = max(0L, (s1 - s0) - stopped.inside(s0, s1) - lostMs)
            val startAlt = alt.mapAt(s0)
            val endAlt = alt.mapAt(s1)
            if (notSkiing(s0, s1, parts)) {
                legs.add(Leg(LegKind.NOT_SKIING, s0, s1, startAlt = startAlt, endAlt = endAlt))
                return
            }
            if (length < 1.0 && vertical < alt.countStepM) {
                // nothing that can be told: a hole in the day, shown when it is long
                if (s1 - s0 >= Rules.DAY_REST_MIN_MS && gaps > 0) {
                    val i = lower(pts, s0)
                    legs.add(Leg(LegKind.NO_POSITION, s0, s1, hasPoints = i < pts.size && pts[i].t < s1, startAlt = startAlt, endAlt = endAlt))
                }
                return
            }
            // ---- which runs, in the order they were skied
            val ids = ArrayList<String>()
            val lens = ArrayList<Double>()
            val grades = HashMap<Grade, Double>()
            for (p in parts) {
                if (p.kind == PartKind.GAP || p.t.size < 2) continue
                var geo = 0.0
                for (i in 1 until p.t.size) geo += hypot(p.e[i] - p.e[i - 1], p.n[i] - p.n[i - 1])
                val k = if (geo > 0) p.lengthM / geo else 0.0
                for (i in 1 until p.t.size) {
                    val id = p.runIds[i] ?: continue
                    val d = hypot(p.e[i] - p.e[i - 1], p.n[i] - p.n[i - 1]) * k
                    site.runs.firstOrNull { it.id == id }?.let { grades[it.grade] = (grades[it.grade] ?: 0.0) + d }
                    if (ids.isNotEmpty() && ids[ids.size - 1] == id) lens[lens.size - 1] += d
                    else {
                        ids.add(id); lens.add(d)
                    }
                }
            }
            // (a few metres across another run are not that run)
            val names = ArrayList<String>()
            for (i in ids.indices) if ((lens[i] >= Rules.DAY_MIN_RUN_PIECE_M || ids.size == 1) && ids[i] !in names) names.add(ids[i])
            var grade: Grade? = null
            for (id in names) {
                val g = site.runs.firstOrNull { it.id == id }?.grade ?: continue
                if (grade == null || rank(g) > rank(grade)) grade = g
            }
            val counted = vertical >= Rules.DAY_RUN_MIN_DROP_M && (length >= Rules.DAY_RUN_MIN_M || unknownDrop >= Rules.DAY_RUN_MIN_DROP_M)
            if (counted) for ((g, m) in grades) byGrade[g] = (byGrade[g] ?: 0.0) + m
            val fast = fastest(parts, s0, s1)
            legs.add(
                Leg(
                    LegKind.DESCENT, s0, s1, runIds = names, grade = grade, lengthM = length, measuredM = measured, estimatedM = est,
                    verticalM = vertical, unknownVerticalM = unknownDrop, movingMs = moving, avgKmh = fast?.let { (it[0] / (it[1] / 1000.0) * 3.6).roundToInt() },
                    avgOverM = fast?.get(0) ?: 0.0, avgOverMs = fast?.get(1)?.toLong() ?: 0L,
                    estimated = if (est > 0 && measured == 0.0) Estimated.ALL else if (parts.any { it.kind == PartKind.ESTIMATED && !join(it) }) Estimated.PART else Estimated.NONE,
                    counted = counted, routeUnknown = counted && length < Rules.DAY_RUN_MIN_M, startAlt = startAlt, endAlt = endAlt,
                ),
            )
        }

        private fun rank(g: Grade): Int = when (g) {
            Grade.BLACK -> 3
            Grade.RED -> 2
            Grade.BLUE -> 1
            else -> 0
        }

        /** One end of a gap (0 = start, 1 = end) lies within 100 m of a run or of a station. */
        private fun nearMap(p: TrackPart, end: Int): Boolean {
            val at = endPlace(p, end) ?: return false
            return net.runDistance(at[0], at[1], Rules.DAY_UNKNOWN_RUN_END_M) <= Rules.DAY_UNKNOWN_RUN_END_M || net.stationDistance(at[0], at[1]) <= Rules.DAY_UNKNOWN_RUN_END_M
        }

        /**
         * Where one end of a gap is (0 = start, 1 = end). When the end is not known, the nearest good position
         * in time on that side stands for it; null when there is none.
         */
        private fun endPlace(p: TrackPart, end: Int): DoubleArray? {
            val e = p.e[end * (p.e.size - 1)]
            val n = p.n[end * (p.n.size - 1)]
            if (!e.isNaN()) return doubleArrayOf(e, n)
            val i = if (end == 0) lower(good, p.startMs + 1) - 1 else lower(good, p.endMs)
            val g = good.getOrNull(i) ?: return null
            return doubleArrayOf(g.e, g.n)
        }

        /**
         * The closed lift whose two stations are as high as the two ends of the gap [p] and that has a station
         * within 300 m of one of the places it lies between ([ends], the gap before a stop cut it short): it may
         * have carried the skier down. Null when there is none.
         */
        private fun closedLift(p: TrackPart, ends: TrackPart): String? {
            if (!alt.levelKnown) return null
            val top = alt.mapAt(p.startMs)
            val bottom = alt.mapAt(p.endMs)
            for (l in net.rides) {
                if (!l.closed || l.flat) continue
                if (abs(top - l.topH) > Rules.DAY_ALT_MATCH_M || abs(bottom - l.bottomH) > Rules.DAY_ALT_MATCH_M) continue
                for (end in 0..1) {
                    val at = endPlace(ends, end) ?: continue
                    if (minOf(l.toTop(at[0], at[1]), l.toBottom(at[0], at[1])) <= Rules.DAY_UNKNOWN_RUN_LIFT_M) return "closed lift ${l.id} fits"
                }
            }
            return null
        }

        /** Spec "תנועה בלי גלישה" and "נסיעה ברכב", by the positions that were measured in the stretch. */
        private fun notSkiing(s0: Long, s1: Long, parts: List<TrackPart>): Boolean {
            val v = ArrayList<CleanPoint>()
            var i = lower(good, s0)
            while (i < good.size && good[i].t <= s1) good[i++].let { if (it.mark == Mark.NONE) v.add(it) }
            if (v.size < Rules.DAY_MIN_CLASS_POINTS || v[v.size - 1].t - v[0].t < Rules.DAY_WALK_MIN_MS) return false
            val speeds = DoubleArray(v.size) { k ->
                val own = v[k].raw.speed
                if (!own.isNaN()) own.toDouble()
                else if (k > 0 && v[k].t > v[k - 1].t) PointPass.dist(v[k - 1], v[k]) / ((v[k].t - v[k - 1].t) / 1000.0) else 0.0
            }
            speeds.sort()
            val median = speeds[speeds.size / 2]
            var onRun = 0
            var onMap = 0
            var nearMap = 0
            for (p in v) {
                val run = net.runDistance(p.e, p.n, Rules.DAY_OFF_MAP_M)
                val lift = net.liftDistance(p.e, p.n)
                if (run <= Rules.RUN_SNAP_M) onRun++
                if (run <= Rules.RUN_SNAP_M || lift <= Rules.DAY_LIFT_SNAP_M) onMap++
                if (run <= Rules.DAY_OFF_MAP_M || lift <= Rules.DAY_OFF_MAP_M) nearMap++
            }
            val length = parts.filter { it.kind == PartKind.MEASURED }.sumOf { it.lengthM }
            val measuredDrop = parts.filter { it.kind == PartKind.MEASURED }.sumOf { abs(alt.at(it.startMs) - alt.at(it.endMs)) }
            val flat = length > 0 && measuredDrop / length < Rules.DAY_SKI_SLOPE
            if (median < Rules.DAY_WALK_SPEED_MPS && onRun < v.size * Rules.DAY_WALK_ON_RUN_SHARE) return true
            if (nearMap < v.size * Rules.DAY_OFF_MAP_SHARE && flat) return true
            // (not in the spec: flat ground and most positions off every run is a road or a path, at any speed)
            if (flat && onRun < v.size * Rules.DAY_WALK_ON_RUN_SHARE) return true
            val far = net.runDistance(v[0].e, v[0].n, Rules.DAY_VEHICLE_FAR_M) > Rules.DAY_VEHICLE_FAR_M ||
                net.runDistance(v[v.size - 1].e, v[v.size - 1].n, Rules.DAY_VEHICLE_FAR_M) > Rules.DAY_VEHICLE_FAR_M
            return onMap <= v.size * Rules.DAY_OFF_MAP_SHARE && median > Rules.DAY_LIFT_MAX_SPEED_MPS && flat && far
        }

        /**
         * The fastest qualifying continuous descent of a descent: metres and milliseconds, or null. Continuous =
         * no stop over 20 s; qualifying = wholly measured, from the stop (or the lift) before it to the one
         * after it, and 800 m or 90 s long. A stretch next to an estimated part or a gap never qualifies.
         */
        private fun fastest(parts: List<TrackPart>, s0: Long, s1: Long): DoubleArray? {
            var best: DoubleArray? = null
            for ((k, p) in parts.withIndex()) {
                if (p.kind != PartKind.MEASURED) continue
                val m = p.t.size
                // a part is closed at an end when the descent itself starts or ends there
                val openStart = !(parts.subList(0, k).all { join(it) } && p.startMs - s0 <= Rules.DAY_MEASURED_GAP_MS)
                val openEnd = !(parts.subList(k + 1, parts.size).all { join(it) } && s1 - p.endMs <= Rules.DAY_MEASURED_GAP_MS)
                var from = 0
                var fromOk = !openStart
                var i = 0
                while (i < m) {
                    // a stop: from here the skier stays below 3 km/h for more than 20 s
                    var j = i
                    while (j + 1 < m && hypot(p.e[j + 1] - p.e[i], p.n[j + 1] - p.n[i]) < Rules.STOP_SPEED_MPS * (p.t[j + 1] - p.t[i]) / 1000.0 + Rules.DAY_ACC_EXTRA_M) j++
                    val stop = p.t[j] - p.t[i] > Rules.DAY_CONT_SPLIT_MS
                    val end = i == m - 1
                    if (stop || end) {
                        if (fromOk && (stop || !openEnd) && i > from) {
                            var len = 0.0
                            for (q in from + 1..i) len += hypot(p.e[q] - p.e[q - 1], p.n[q] - p.n[q - 1])
                            val ms = (p.t[i] - p.t[from]).toDouble()
                            val b = best
                            if ((len >= Rules.DAY_CONT_RUN_M || ms >= Rules.DAY_CONT_RUN_MS) && ms > 0 && (b == null || len / ms > b[0] / b[1])) best = doubleArrayOf(len, ms)
                        }
                        from = j; fromOk = true
                        i = if (stop) max(j, i + 1) else i + 1
                    } else i++
                }
            }
            return best
        }

        /**
         * The few metres drawn between a station and the first position beside it. They are part of the line, and
         * they do not make a ride or a descent "partly estimated".
         */
        private fun join(p: TrackPart): Boolean =
            p.kind == PartKind.ESTIMATED && p.lengthM <= Rules.DAY_STATION_M && p.endMs - p.startMs <= Rules.DAY_MEASURED_GAP_MS

        /** The stretch of a part inside [s0, s1], or null. */
        private fun clip(p: TrackPart, s0: Long, s1: Long): TrackPart? {
            if (p.endMs <= s0 || p.startMs >= s1) return null
            if (p.startMs >= s0 && p.endMs <= s1) return p
            val t = ArrayList<Long>()
            val e = ArrayList<Double>()
            val n = ArrayList<Double>()
            val ids = ArrayList<String?>()
            fun cut(time: Long) {
                var i = 1
                while (i < p.t.size - 1 && p.t[i] < time) i++
                val span = p.t[i] - p.t[i - 1]
                val u = if (span > 0) (time - p.t[i - 1]).toDouble() / span else 0.0
                t.add(time)
                // (inside a gap nobody knows the place)
                e.add(if (p.kind == PartKind.GAP) Double.NaN else p.e[i - 1] + (p.e[i] - p.e[i - 1]) * u)
                n.add(if (p.kind == PartKind.GAP) Double.NaN else p.n[i - 1] + (p.n[i] - p.n[i - 1]) * u)
                ids.add(p.runIds.getOrNull(i))
            }
            if (p.startMs < s0) cut(s0)
            for (i in p.t.indices) if (p.t[i] >= s0 && p.t[i] <= s1) {
                t.add(p.t[i]); e.add(p.e[i]); n.add(p.n[i]); ids.add(p.runIds.getOrNull(i))
            }
            if (p.endMs > s1) cut(s1)
            fun geo(xs: List<Double>, ys: List<Double>): Double {
                var d = 0.0
                for (i in 1 until xs.size) d += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                return d
            }
            val whole = geo(p.e.asList(), p.n.asList())
            val len = if (p.kind == PartKind.GAP || whole <= 0) 0.0 else p.lengthM * geo(e, n) / whole
            val ta = t.toLongArray()
            return TrackPart(
                p.kind, p.liftId, if (p.kind == PartKind.GAP) emptyArray() else ids.toTypedArray(), ta, e.toDoubleArray(), n.toDoubleArray(),
                DoubleArray(ta.size) { alt.mapAt(ta[it]) }, len, p.runUnsure,
            )
        }

        // ------------------------------------------------------------------ numbers

        private fun totals(): DayTotals {
            // a stretch on skis that is no descent by the dictionary (under 300 m, or under 50 m down) is in no number
            val down = legs.filter { it.kind == LegKind.DESCENT && it.counted }
            val lifts = legs.filter { it.kind == LegKind.LIFT }
            return DayTotals(
                runs = down.count { it.counted }, lifts = lifts.size,
                skiM = down.sumOf { it.lengthM }, skiEstimatedM = down.sumOf { it.estimatedM }, descentM = down.sumOf { it.verticalM },
                liftM = lifts.sumOf { it.lengthM }, liftEstimatedM = lifts.sumOf { it.estimatedM }, liftUpM = lifts.filter { !it.down }.sumOf { it.verticalM },
                netSkiMs = down.sumOf { it.movingMs }, restMs = legs.filter { it.kind == LegKind.REST }.sumOf { it.durationMs }, skiMByGrade = byGrade,
            )
        }

        private fun path(v: List<CleanPoint>): Double {
            var d = 0.0
            for (i in 1 until v.size) d += PointPass.dist(v[i - 1], v[i])
            return d
        }

        private fun report(alt0: AltLine?, usableM: Double, afterStandingM: Double, stands: Int): CleanReport {
            val pos = pts.filter { it.raw.hasPosition && it.mark != Mark.OUT_OF_ORDER }
            var fastRaw = 0
            var rawM = 0.0
            var stepsRaw = 0
            for (i in 1 until pos.size) {
                val d = hypot(site.east(pos[i].raw.lon) - site.east(pos[i - 1].raw.lon), site.north(pos[i].raw.lat) - site.north(pos[i - 1].raw.lat))
                val dt = (pos[i].t - pos[i - 1].t) / 1000.0
                rawM += d
                if (dt > 0 && d / dt > Rules.DAY_MAX_SPEED_MPS) fastRaw++
                if (dt <= Rules.DAY_ALT_STEP_MS / 1000.0 && abs(pos[i].raw.gpsAlt - pos[i - 1].raw.gpsAlt) > Rules.DAY_MAX_ALT_RATE_MPS) stepsRaw++
            }
            val g = pts.filter { it.raw.hasPosition && it.good }
            var fastClean = 0
            for (i in 1 until g.size) {
                val dt = (g[i].t - g[i - 1].t) / 1000.0
                val d = PointPass.dist(g[i - 1], g[i])
                // (as in the speed check: a distance the reported accuracy explains is no speed)
                // (and the step from the place of one stand to the place of the next is no measured speed either)
                if (g[i - 1].mark == Mark.STANDING && g[i].mark == Mark.STANDING) continue
                if (dt > 0 && dt <= Rules.DAY_SPEED_CHECK_MAX_MS / 1000.0 && d / dt > Rules.DAY_MAX_SPEED_MPS &&
                    d > Rules.DAY_JUMP_ACC_FACTOR * (PointPass.acc(g[i - 1]) + PointPass.acc(g[i])) + Rules.DAY_ACC_EXTRA_M
                ) {
                    fastClean++
                    trace?.append("fast ${g[i - 1].t} ${g[i - 1].mark} -> ${g[i].t} ${g[i].mark}: ${d.toInt()} m in ${dt} s, accuracy ${g[i - 1].raw.hAcc} ${g[i].raw.hAcc}, speed ${g[i].raw.speed}\n")
                }
            }
            var stepsClean = 0
            if (alt0 != null) for (i in 1 until alt0.size) if (alt0.t[i] - alt0.t[i - 1] <= Rules.DAY_ALT_STEP_MS && abs(alt0.a[i] - alt0.a[i - 1]) > Rules.DAY_MAX_ALT_RATE_MPS) stepsClean++
            return CleanReport(
                points = pts.size,
                usable = pts.count { it.accuracy == Accuracy.USABLE },
                displayOnly = pts.count { it.accuracy == Accuracy.DISPLAY_ONLY },
                unusable = pts.count { it.raw.hasPosition && it.accuracy == Accuracy.UNUSABLE },
                marks = pts.groupingBy { it.mark }.eachCount(),
                fastPairsRaw = fastRaw, fastPairsClean = fastClean, rawM = rawM, usableM = usableM, usableAfterStandingM = afterStandingM,
                descentBeforeLevelM = if (alt0 == null || pts.isEmpty()) 0.0 else alt0.descent(pts[0].t, pts[pts.size - 1].t),
                altStepsRaw = stepsRaw, altStepsClean = stepsClean, baro = alt0?.baro ?: false, levelKnown = alt0?.levelKnown ?: false,
                levelOffset = if (alt0 == null || pts.isEmpty()) Double.NaN else alt0.offsetAt(pts[0].t), levelOffsetEnd = if (alt0 == null || pts.isEmpty()) Double.NaN else alt0.offsetAt(pts[pts.size - 1].t),
                levelScale = alt0?.scale ?: 1.0, stands = stands,
            )
        }
    }

    private companion object {
        fun lower(list: List<CleanPoint>, time: Long): Int {
            var lo = 0
            var hi = list.size
            while (lo < hi) {
                val m = (lo + hi) ushr 1
                if (list[m].t < time) lo = m + 1 else hi = m
            }
            return lo
        }
    }
}
