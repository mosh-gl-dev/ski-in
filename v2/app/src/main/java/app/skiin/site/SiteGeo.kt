package app.skiin.site

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** One usable position the recording wrote, kept in memory only (never on disk, never sent). */
class Pos(val t: Long, val lat: Double, val lon: Double, val alt: Double?)

/**
 * The server's refs against the site document the phone shows. A run is "piste:<doc id>" and a lift "lift:<doc id>"
 * (v2/server/README.md, "Refs"): the doc's "run:12a" is "piste:run:12a", "lift:a1" is "lift:lift:a1". The short
 * spelling the server also reads ("piste:12a", "lift:a1") is understood here too.
 */
object SiteRefs {
    fun run(doc: SiteDoc, ref: String): Run? {
        if (!ref.startsWith("piste:")) return null
        val id = ref.removePrefix("piste:")
        return doc.runs.firstOrNull { it.id == id } ?: doc.runs.firstOrNull { it.id == "run:$id" }
    }

    fun lift(doc: SiteDoc, ref: String): Lift? {
        if (!ref.startsWith("lift:")) return null
        val id = ref.removePrefix("lift:")
        return doc.lifts.firstOrNull { it.id == id } ?: doc.lifts.firstOrNull { it.id == "lift:$id" }
    }

    /**
     * The doc ids of the runs and lifts that are not open by [status]: what the map draws as closed and what route
     * planning never goes through (spec 10, "מצב מסלול או רכבל"; spec 04, "אינם נכללים בחישוב").
     */
    fun closedIds(doc: SiteDoc, status: Map<String, RefStatus>, nowMs: Long): Set<String> {
        val out = HashSet<String>()
        for ((ref, s) in status) {
            if (s.state == "open" || (s.until != null && s.until <= nowMs)) continue
            (run(doc, ref)?.id ?: lift(doc, ref)?.id)?.let { out.add(it) }
        }
        return out
    }

    /**
     * [doc] with the runs and lifts of [closed] marked not open, so both map views draw them the way they draw a
     * closed object of the document (dashed and dim: map3d Ribbons STYLE_CLOSED, Lifts in grey, TopMap's dashed
     * path). The same object when nothing changes, so the map is not rebuilt for nothing.
     */
    fun withClosed(doc: SiteDoc, closed: Set<String>): SiteDoc {
        if (closed.isEmpty() || (doc.runs.none { it.open && it.id in closed } && doc.lifts.none { it.open && it.id in closed })) return doc
        val runs = doc.runs.map { r -> if (r.open && r.id in closed) Run(r.id, r.ref, r.name, r.grade, false, r.lines) else r }
        val lifts = doc.lifts.map { l ->
            if (l.open && l.id in closed) Lift(l.id, l.ref, l.name, l.he, l.liftKind, l.seats, false, l.lines) else l
        }
        return SiteDoc(doc.site, doc.key, doc.titleHe, doc.titleEn, doc.rev, doc.originLat, doc.originLon, doc.radiusKm, runs, lifts, doc.places, doc.otherKinds)
    }

    /** Where to look on the map for a question: the middle of its run, lift or way, in site metres; null when unknown. */
    fun focus(doc: SiteDoc, q: Question): DoubleArray? {
        val lines = Geometry.of(doc, null, q)?.lines ?: return null
        var e = 0.0; var n = 0.0; var c = 0
        for (l in lines) for (i in 0 until l.size / 2) { e += l[i * 2]; n += l[i * 2 + 1]; c++ }
        return if (c == 0) null else doubleArrayOf(e / c, n / c)
    }
}

/** The lines of a question's element in site metres, and the point weight 2 is measured from. */
internal class Geometry(
    /** Each line: e0, n0, e1, n1, ... */
    val lines: List<DoubleArray>,
    /** A run's entry point (its top) or a lift's bottom station; null for a new way. */
    val point: DoubleArray?,
    val isLift: Boolean,
) {
    companion object {
        fun of(doc: SiteDoc, heights: Heights?, q: Question): Geometry? {
            if (q.ref == "off" || q.kind == "new_run") {
                if (q.line.size < 2) return null
                val xy = DoubleArray(q.line.size * 2)
                q.line.forEachIndexed { i, p -> xy[i * 2] = doc.east(p[1]); xy[i * 2 + 1] = doc.north(p[0]) }
                return Geometry(listOf(xy), null, false)
            }
            SiteRefs.run(doc, q.ref)?.let { r -> return ofRun(r, heights) }
            SiteRefs.lift(doc, q.ref)?.let { l -> return ofLift(l, heights) }
            return null
        }

        fun ofRun(r: Run, heights: Heights?): Geometry? {
            val lines = r.lines.filter { it.size >= 2 }.map { l -> DoubleArray(l.xy.size) { l.xy[it].toDouble() } }
            if (lines.isEmpty()) return null
            // spec 12, "נקודת הכניסה למסלול": the top point of the run's line on the map
            var best = doubleArrayOf(lines[0][0], lines[0][1])
            if (heights != null) {
                var top = Double.NEGATIVE_INFINITY
                for (l in lines) for (k in intArrayOf(0, l.size / 2 - 1)) {
                    val h = heights.at(l[k * 2], l[k * 2 + 1]).toDouble()
                    if (h > top) { top = h; best = doubleArrayOf(l[k * 2], l[k * 2 + 1]) }
                }
            }
            return Geometry(lines, best, false)
        }

        fun ofLift(f: Lift, heights: Heights?): Geometry? {
            val lines = f.lines.filter { it.size >= 2 }.map { l -> DoubleArray(l.xy.size) { l.xy[it].toDouble() } }
            if (lines.isEmpty()) return null
            val a = doubleArrayOf(lines.first()[0], lines.first()[1])
            val last = lines.last()
            val b = doubleArrayOf(last[last.size - 2], last[last.size - 1])
            // the bottom station: the lower end; without heights, the first point as drawn
            val bottom = if (heights != null && heights.at(b[0], b[1]) < heights.at(a[0], a[1])) b else a
            return Geometry(lines, bottom, true)
        }
    }
}

/** Distances in site metres. */
internal object Lines {
    /** Distance from (x, y) to the polyline [l], and the metres along it of the nearest point. */
    fun nearest(l: DoubleArray, x: Double, y: Double, out: DoubleArray) {
        var best = Double.MAX_VALUE
        var bestAlong = 0.0
        var along = 0.0
        for (i in 0 until l.size / 2 - 1) {
            val ax = l[i * 2]; val ay = l[i * 2 + 1]; val bx = l[i * 2 + 2]; val by = l[i * 2 + 3]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else max(0.0, min(1.0, ((x - ax) * dx + (y - ay) * dy) / len2))
            val d = hypot(x - (ax + t * dx), y - (ay + t * dy))
            val seg = Math.sqrt(len2)
            if (d < best) { best = d; bestAlong = along + t * seg }
            along += seg
        }
        out[0] = best; out[1] = bestAlong
    }

    fun length(l: DoubleArray): Double {
        var s = 0.0
        for (i in 0 until l.size / 2 - 1) s += hypot(l[i * 2 + 2] - l[i * 2], l[i * 2 + 3] - l[i * 2 + 1])
        return s
    }

    fun minDist(lines: List<DoubleArray>, pts: List<DoubleArray>): Double {
        val o = DoubleArray(2)
        var best = Double.MAX_VALUE
        for (p in pts) for (l in lines) {
            nearest(l, p[0], p[1], o)
            if (o[0] < best) best = o[0]
        }
        return best
    }

    fun minDistTo(point: DoubleArray, pts: List<DoubleArray>): Double =
        pts.minOfOrNull { hypot(it[0] - point[0], it[1] - point[1]) } ?: Double.MAX_VALUE

    /**
     * The share of the lines' length that positions within [onM] of them span: per line, from the first to the last
     * metre along it that such a position is beside. "Skied the run itself" and "rode the lift" are this share.
     */
    fun coverage(lines: List<DoubleArray>, pts: List<DoubleArray>, onM: Double): Double {
        val o = DoubleArray(2)
        var total = 0.0
        var covered = 0.0
        for (l in lines) {
            val len = length(l)
            total += len
            var lo = Double.MAX_VALUE; var hi = -1.0
            for (p in pts) {
                nearest(l, p[0], p[1], o)
                if (o[0] <= onM) { lo = min(lo, o[1]); hi = max(hi, o[1]) }
            }
            if (hi >= lo) covered += hi - lo
        }
        return if (total <= 0.0) 0.0 else covered / total
    }
}

/**
 * Whether a question concerns this skier, and with what weight (rule 18; spec 12, "איך שוקלים תשובות"), from the
 * phone's own usable positions of the last [Condition.windowMin] minutes. Nothing of it leaves the phone but the
 * weight. 0: the question is not for this skier and is not shown.
 *
 * - weight 2: skied the run (or the way) itself; or passed within entry_m (50 m) of the run's entry point, or of the
 *   lift's bottom station;
 * - weight 1: passed within near_m (300 m) of the run (of the lift's bottom station), or rode a lift that leads to the
 *   run;
 * - a new-run or colour question (ran_on) is only for who skied the way or the run itself.
 */
object QuestionCheck {
    fun weight(q: Question, doc: SiteDoc, heights: Heights?, fixes: List<Pos>, nowMs: Long): Int {
        val c = q.condition
        val from = nowMs - c.windowMin * 60_000L
        val recent = fixes.filter { it.t in from..nowMs }
        if (recent.isEmpty()) return 0
        val pts = recent.map { doubleArrayOf(doc.east(it.lon), doc.north(it.lat)) }
        val g = Geometry.of(doc, heights, q) ?: return 0

        val ranOn = Lines.coverage(g.lines, pts, SiteRules.ON_LINE_M) >= SiteRules.ON_SHARE
        if (c.ranOn) return if (ranOn) 2 else 0

        val toPoint = g.point?.let { Lines.minDistTo(it, pts) } ?: Double.MAX_VALUE
        val entry = !g.isLift && toPoint <= c.entryM
        val station = g.isLift && toPoint <= c.entryM
        val near = if (g.isLift) toPoint <= c.nearM else Lines.minDist(g.lines, pts) <= c.nearM
        val leads = c.liftLeads.any { ref ->
            val l = SiteRefs.lift(doc, ref) ?: return@any false
            val lg = Geometry.ofLift(l, heights) ?: return@any false
            Lines.coverage(lg.lines, pts, SiteRules.ON_LINE_M) >= SiteRules.ON_SHARE
        }
        fun flag(name: String?): Boolean = when (name) {
            "ran_on" -> ranOn
            "entry_50" -> entry
            "station_50" -> station
            "near_300" -> near
            "lift_leads" -> leads
            else -> false
        }
        return when {
            ranOn || flag(c.weight2) -> 2
            c.weight1 != null && (flag(c.weight1) || leads) -> 1
            // rule 18 shows a closure question to who passed near or rode a leading lift even when the server's
            // weight names say otherwise; it then counts 1
            near || leads -> 1
            else -> 0
        }
    }
}

/**
 * What the skier is doing now, for "a question is shown only when standing 60 seconds or sitting on a lift, never
 * during a descent" (rule 18), from the usable positions in memory.
 */
object Motion {
    /**
     * Standing: the latest position is fresh, and the positions back to one at least 60 s older are all within 40 m
     * of it.
     */
    fun standing(fixes: List<Pos>, nowMs: Long): Boolean {
        val last = fixes.lastOrNull() ?: return false
        if (nowMs - last.t > SiteRules.FRESH_FIX_MS) return false
        for (i in fixes.indices.reversed()) {
            val p = fixes[i]
            if (dist(p, last) > SiteRules.STAND_RADIUS_M) return false
            if (last.t - p.t >= SiteRules.STAND_MS) return true
        }
        return false
    }

    /** On a lift: the positions of the last 30 s are beside one lift of the map and climbing. */
    fun onLift(fixes: List<Pos>, nowMs: Long, doc: SiteDoc): Boolean {
        val last = fixes.lastOrNull() ?: return false
        if (nowMs - last.t > SiteRules.FRESH_FIX_MS) return false
        val recent = fixes.filter { it.t >= last.t - SiteRules.LIFT_LOOK_MS }
        if (recent.size < 3) return false
        val a = recent.first().alt ?: return false
        val b = recent.last().alt ?: return false
        if (b - a < SiteRules.LIFT_RISE_M) return false
        val pts = recent.map { doubleArrayOf(doc.east(it.lon), doc.north(it.lat)) }
        val o = DoubleArray(2)
        return doc.lifts.any { f ->
            val lines = f.lines.filter { it.size >= 2 }.map { l -> DoubleArray(l.xy.size) { l.xy[it].toDouble() } }
            lines.isNotEmpty() && pts.all { p ->
                lines.any { l -> Lines.nearest(l, p[0], p[1], o); o[0] <= SiteRules.LIFT_ON_M }
            }
        }
    }

    private fun dist(a: Pos, b: Pos): Double {
        val x = (a.lon - b.lon) * 111_320.0 * cos(Math.toRadians(b.lat))
        val y = (a.lat - b.lat) * 111_200.0
        return hypot(x, y)
    }
}
