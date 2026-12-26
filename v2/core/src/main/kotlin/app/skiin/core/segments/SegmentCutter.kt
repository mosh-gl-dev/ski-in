package app.skiin.core.segments

import app.skiin.core.Rules
import app.skiin.core.day.CleanPoint
import app.skiin.core.day.DayNet
import app.skiin.core.day.DayStory
import app.skiin.core.day.Leg
import app.skiin.core.day.LegKind
import app.skiin.core.day.Mark
import app.skiin.core.day.PartKind
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** What a segment is, by the server's name for it (spec 12, the contract of POST /v1/segments). */
enum class SegKind(val wire: String) { RUN("run"), LIFT("lift") }

/**
 * The element a segment is on, as the server names it. The contract says `"piste:<id>"`, `"lift:<id>"` or `"off"`,
 * where `<id>` is the site document's own id ("run:7", "lift:b2"). Read literally that gives "piste:run:7" and
 * "lift:lift:b2". The server (v2/server/skiin/sitegeo.py canon_ref) reads both spellings as the same element and
 * stores the short one ("piste:7", "lift:b2").
 */
object SegRef {
    const val OFF = "off"

    fun run(docId: String): String = "piste:$docId"

    fun lift(docId: String): String = "lift:$docId"
}

/**
 * One anonymous segment as cut from the day, before it has an id. [startMs] and [endMs] never leave the phone:
 * only the part of the day of [startMs] is sent (spec 12: no time per point, no start time, no duration).
 */
class SegPiece(
    val kind: SegKind,
    val ref: String,
    /** The run or lift of the site document, null off the map. */
    val elementId: String?,
    /** Off the map: the 200 m cell its first position is in; null on the map. */
    val cell: Long?,
    val startMs: Long,
    val endMs: Long,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** Metres; the day's clean altitude where it is known. */
    val alt: DoubleArray,
    /** Metres, by the measured-distance rule of the day reader (spec "צבירת מרחק נמדד"). */
    val lengthM: Double,
) {
    val size: Int get() = lat.size
}

/**
 * Cuts the anonymous segments out of a day the day reader read (spec 12 "איך מיקומים נשמרים בלי קשר לאדם",
 * spec 10 rule 19, spec 13 "מה נשלח לשרת"):
 * - of every counted descent, for every marked run, the longest measured stretch the reader put on that run,
 *   when it alone is at least half the run's length;
 * - of every counted descent, every continuous measured stretch whose positions are all farther than 40 m
 *   from any run, when it is at least 300 m long ("off");
 * - of every lift ride on a lift of the map, its longest measured stretch.
 * Only measured parts: an estimated part or a gap cuts a stretch (the reader's measured parts end there). The
 * points are the usable positions as they were recorded, never moved onto a run or a lift line. Positions
 * outside the site's own outline ([inside], without the 2 km margin) are never part of a segment: a stretch is
 * cut there and the longest piece inside is kept. Rests, walking, vehicles and climbs off the lifts are never cut.
 *
 * The run each position is on is the day reader's own (RunSnap); nothing is matched here a second time.
 * Not thread-safe (the run network keeps scratch values): one caller at a time.
 */
class SegmentCutter(
    private val doc: SiteDoc,
    private val heights: Heights,
    /** Inside the site's outline itself, by latitude and longitude. */
    private val inside: (Double, Double) -> Boolean,
) {
    private val net = DayNet(doc, heights)
    private val runLength: Map<String, Double> = doc.runs.associate { r -> r.id to wayDown(r.lines) }

    /**
     * The segments of [story], in the order they started. [finishedOnly]: only descents and rides that have
     * ended (see [finished]); false when the recording is over and the last one has ended with it.
     */
    fun cut(story: DayStory, finishedOnly: Boolean): List<SegPiece> {
        val byT = HashMap<Long, CleanPoint>()
        for (p in story.points) if (p.raw.hasPosition && p.good) byT.putIfAbsent(p.t, p)
        val lastT = story.points.maxOfOrNull { it.t } ?: return emptyList()
        val out = ArrayList<SegPiece>()
        for ((k, leg) in story.legs.withIndex()) {
            if (finishedOnly && !finished(story.legs, k, lastT)) continue
            when {
                leg.kind == LegKind.DESCENT && leg.counted -> descent(story, leg, byT, out)
                leg.kind == LegKind.LIFT && leg.liftId != null -> ride(story, leg, byT, out)
            }
        }
        out.sortBy { it.startMs }
        return out
    }

    /**
     * A leg has ended when the recording went on for [Rules.SEG_SETTLE_MS] after it and something followed it
     * (a ride, a descent, a rest), or when the recording went on for as long as a rest takes: until then the
     * descent may still go on after a stop.
     */
    private fun finished(legs: List<Leg>, k: Int, lastT: Long): Boolean {
        val after = lastT - legs[k].endMs
        if (after < Rules.SEG_SETTLE_MS) return false
        return k + 1 < legs.size || after >= Rules.DAY_REST_MIN_MS
    }

    // ------------------------------------------------------------------ descents

    private fun descent(story: DayStory, leg: Leg, byT: Map<Long, CleanPoint>, out: MutableList<SegPiece>) {
        val best = HashMap<String, List<CleanPoint>>()
        val bestLen = HashMap<String, Double>()
        fun onRun(run: String?, pts: List<CleanPoint>) {
            if (run == null) return
            val piece = longestInside(pts) ?: return
            val len = pathM(piece)
            if (len > (bestLen[run] ?: -1.0)) {
                best[run] = piece; bestLen[run] = len
            }
        }
        fun offMap(pts: List<CleanPoint>) {
            for (piece in piecesInside(pts)) {
                val len = pathM(piece)
                if (len < Rules.SEG_OFF_MAP_MIN_M) continue
                val e = doc.east(piece[0].raw.lon)
                val n = doc.north(piece[0].raw.lat)
                out.add(piece(SegKind.RUN, SegRef.OFF, null, cell(e, n), piece, len))
            }
        }
        for (part in story.track) {
            if (part.kind != PartKind.MEASURED || part.liftId != null || part.endMs < leg.startMs || part.startMs > leg.endMs) continue
            var run: String? = null
            var onIt = ArrayList<CleanPoint>()
            var off = ArrayList<CleanPoint>()
            for (i in part.t.indices) {
                val t = part.t[i]
                if (t < leg.startMs || t > leg.endMs) continue
                val id = part.runIds.getOrNull(i)
                if (id != run) {
                    onRun(run, onIt)
                    run = id; onIt = ArrayList()
                }
                // a standing point has been moved to the place of the stand: it is no measured position, and a
                // short stand in the middle does not cut the stretch either
                val p = byT[t] ?: continue
                if (p.mark != Mark.NONE) continue
                onIt.add(p)
                if (net.runDistance(p.e, p.n, Rules.SEG_OFF_MAP_RUN_M) > Rules.SEG_OFF_MAP_RUN_M) off.add(p)
                else {
                    offMap(off); off = ArrayList()
                }
            }
            onRun(run, onIt)
            offMap(off)
        }
        for ((run, pts) in best) {
            val whole = runLength[run] ?: continue
            val len = bestLen[run] ?: continue
            if (whole <= 0 || len < Rules.SEG_RUN_MIN_SHARE * whole) continue
            out.add(piece(SegKind.RUN, SegRef.run(run), run, null, pts, len))
        }
    }

    // ------------------------------------------------------------------ lift rides

    private fun ride(story: DayStory, leg: Leg, byT: Map<Long, CleanPoint>, out: MutableList<SegPiece>) {
        val id = leg.liftId ?: return
        var best: List<CleanPoint>? = null
        var bestLen = -1.0
        for (part in story.track) {
            if (part.kind != PartKind.MEASURED || part.liftId != id || part.endMs < leg.startMs || part.startMs > leg.endMs) continue
            val pts = ArrayList<CleanPoint>()
            for (t in part.t) {
                if (t < leg.startMs || t > leg.endMs) continue
                val p = byT[t] ?: continue
                if (p.mark == Mark.ON_LIFT || p.mark == Mark.NONE) pts.add(p)
            }
            val piece = longestInside(pts) ?: continue
            val len = pathM(piece)
            if (len > bestLen) {
                best = piece; bestLen = len
            }
        }
        val pts = best ?: return
        if (bestLen < Rules.SEG_LIFT_MIN_M) return
        out.add(piece(SegKind.LIFT, SegRef.lift(id), id, null, pts, bestLen))
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The segment of [all]: of its positions, those the measured-distance rule counts (a step longer than the
     * accuracy and than 8 m), and always the last one. A skier standing at the top or waiting for a moment adds
     * a heap of positions at one place that tell the server nothing.
     */
    private fun piece(kind: SegKind, ref: String, id: String?, cell: Long?, all: List<CleanPoint>, len: Double): SegPiece {
        val pts = ArrayList<CleanPoint>()
        pts.add(all[0])
        for (i in 1 until all.size) if (i == all.size - 1 || step(pts[pts.size - 1], all[i])) pts.add(all[i])
        return SegPiece(
            kind, ref, id, cell, all[0].t, all[all.size - 1].t,
            DoubleArray(pts.size) { pts[it].raw.lat }, DoubleArray(pts.size) { pts[it].raw.lon }, DoubleArray(pts.size) { altOf(pts[it]) }, len,
        )
    }

    private fun step(from: CleanPoint, to: CleanPoint): Boolean {
        val d = hypot(doc.east(to.raw.lon) - doc.east(from.raw.lon), doc.north(to.raw.lat) - doc.north(from.raw.lat))
        val acc = to.raw.hAcc.toDouble().takeIf { !it.isNaN() } ?: 0.0
        return d > max(Rules.DAY_MEASURED_STEP_M, acc)
    }

    /** The clean altitude; the satellites' one where the day's level is not known; the ground of the map as the last resort. */
    private fun altOf(p: CleanPoint): Double {
        if (!p.alt.isNaN()) return p.alt
        if (!p.raw.gpsAlt.isNaN()) return p.raw.gpsAlt
        val e = doc.east(p.raw.lon)
        val n = doc.north(p.raw.lat)
        return if (heights.covers(e, n)) heights.at(e, n).toDouble() else 0.0
    }

    /** The runs of positions inside the outline, in order, each of at least two. */
    private fun piecesInside(pts: List<CleanPoint>): List<List<CleanPoint>> {
        val out = ArrayList<List<CleanPoint>>()
        var cur = ArrayList<CleanPoint>()
        for (p in pts) {
            if (inside(p.raw.lat, p.raw.lon)) cur.add(p)
            else {
                if (cur.size >= 2) out.add(cur)
                cur = ArrayList()
            }
        }
        if (cur.size >= 2) out.add(cur)
        return out
    }

    private fun longestInside(pts: List<CleanPoint>): List<CleanPoint>? = piecesInside(pts).maxByOrNull { pathM(it) }

    /** Spec "צבירת מרחק נמדד", on the positions as recorded: a step counts when it is longer than the accuracy and than 8 m. */
    private fun pathM(pts: List<CleanPoint>): Double {
        var len = 0.0
        var last = 0
        for (i in 1 until pts.size) if (step(pts[last], pts[i])) {
            len += hypot(doc.east(pts[i].raw.lon) - doc.east(pts[last].raw.lon), doc.north(pts[i].raw.lat) - doc.north(pts[last].raw.lat))
            last = i
        }
        return len
    }

    /**
     * "The run's length" (rule 19): the longest way down through the run's own pieces, each piece travelled from
     * its higher end to its lower one and chained to the next where their ends meet. A run drawn as one line is
     * that line; a run of many pieces (variants, joins) is not the sum of them all.
     */
    fun wayDown(lines: List<Line>): Double {
        if (lines.isEmpty()) return 0.0
        // the ends of the pieces, joined into places
        val px = ArrayList<Double>()
        val py = ArrayList<Double>()
        fun place(e: Double, n: Double): Int {
            for (i in px.indices) if (hypot(px[i] - e, py[i] - n) <= Rules.SEG_RUN_ENDS_MEET_M) return i
            px.add(e); py.add(n)
            return px.size - 1
        }
        val from = IntArray(lines.size)
        val to = IntArray(lines.size)
        val len = DoubleArray(lines.size)
        for ((k, l) in lines.withIndex()) {
            if (l.size < 2) continue
            val ae = l.xy[0].toDouble()
            val an = l.xy[1].toDouble()
            val be = l.xy[l.xy.size - 2].toDouble()
            val bn = l.xy[l.xy.size - 1].toDouble()
            val down = !heights.covers(ae, an) || !heights.covers(be, bn) || heights.at(ae, an) >= heights.at(be, bn)
            val a = place(ae, an)
            val b = place(be, bn)
            from[k] = if (down) a else b
            to[k] = if (down) b else a
            len[k] = length(l)
        }
        // the longest chain from each place (a piece that leads back to where the chain already is ends it)
        val best = DoubleArray(px.size) { -1.0 }
        val busy = BooleanArray(px.size)
        fun longest(at: Int): Double {
            if (best[at] >= 0) return best[at]
            if (busy[at]) return 0.0
            busy[at] = true
            var m = 0.0
            for (k in lines.indices) if (len[k] > 0 && from[k] == at && to[k] != at) m = max(m, len[k] + longest(to[k]))
            busy[at] = false
            best[at] = m
            return m
        }
        return px.indices.maxOf { longest(it) }
    }

    private fun length(l: Line): Double {
        var d = 0.0
        for (i in 1 until l.size) d += hypot((l.xy[i * 2] - l.xy[i * 2 - 2]).toDouble(), (l.xy[i * 2 + 1] - l.xy[i * 2 - 1]).toDouble())
        return d
    }

    companion object {
        /** The 200 m cell of a place of the site, as one number. */
        fun cell(e: Double, n: Double): Long {
            val cx = floor(e / Rules.SEG_CELL_M).toLong()
            val cy = floor(n / Rules.SEG_CELL_M).toLong()
            return (cx shl 32) or (cy and 0xFFFFFFFFL)
        }
    }
}
