package app.skiin.core.trips

import app.skiin.core.Rules
import app.skiin.core.day.DayStory
import app.skiin.core.day.Leg
import app.skiin.core.day.LegKind
import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc
import java.time.LocalDate
import kotlin.math.hypot

/**
 * Turns a day that the day reader read into what is stored of it: the numbers, and every lift ride, counted
 * descent, rest and unexplained gap with the names the map gives them now. Nothing here measures anything
 * again; it only keeps what the reader found.
 */
object DayDigest {
    fun of(story: DayStory, doc: SiteDoc, site: SiteRef, date: LocalDate): SkiDay {
        val lifts = doc.lifts.associateBy { it.id }
        val runs = doc.runs.associateBy { it.id }
        val places = doc.places.associateBy { it.id }
        val legs = ArrayList<DayLeg>()
        for (l in story.legs) {
            when (l.kind) {
                LegKind.LIFT -> {
                    val lift = lifts[l.liftId]
                    legs.add(
                        DayLeg(
                            LegType.LIFT, l.startMs, l.endMs, refId = l.liftId, sign = lift?.ref, name = lift?.name ?: lift?.he,
                            down = l.down, lengthM = l.lengthM, estimatedM = l.estimatedM, verticalM = l.verticalM, estimated = l.estimated,
                        ),
                    )
                }
                LegKind.DESCENT -> if (l.counted) {
                    val main = mainRun(l, story.track)
                    val run = runs[main]
                    legs.add(
                        DayLeg(
                            LegType.DESCENT, l.startMs, l.endMs, refId = main, sign = run?.ref, name = endPlace(l, story.track, doc),
                            grade = run?.grade ?: l.grade, lengthM = l.lengthM, estimatedM = l.estimatedM, verticalM = l.verticalM,
                            unknownVerticalM = l.unknownVerticalM, movingMs = l.movingMs, avgKmh = if (l.routeUnknown) null else l.avgKmh,
                            estimated = l.estimated, routeUnknown = l.routeUnknown,
                        ),
                    )
                }
                LegKind.REST -> {
                    val p = places[l.placeId]
                    legs.add(DayLeg(LegType.REST, l.startMs, l.endMs, refId = l.placeId, name = p?.name ?: p?.he))
                }
                LegKind.NO_POSITION -> legs.add(DayLeg(LegType.NO_POSITION, l.startMs, l.endMs, hasPoints = l.hasPoints))
                LegKind.NOT_SKIING -> {}
            }
        }
        val t = story.totals
        val sum = Sum(
            days = if (t.skiDay) 1 else 0, runs = t.runs, lifts = t.lifts, skiM = t.skiM, descentM = t.descentM, liftM = t.liftM,
            estimatedM = t.estimatedM, netSkiMs = t.netSkiMs,
            blueM = t.skiMByGrade[Grade.BLUE] ?: 0.0, redM = t.skiMByGrade[Grade.RED] ?: 0.0, blackM = t.skiMByGrade[Grade.BLACK] ?: 0.0,
            // the heights of a site are metres above the base it is drawn on, not above the sea: no day knows its top yet
            topAltM = null,
            unknownRuns = legs.count { it.type == LegType.DESCENT && it.routeUnknown },
        )
        return SkiDay(date, site, sum, legs, story.points.lastOrNull()?.raw?.timeMs ?: 0L)
    }

    /** The parts of the clean track that lie inside a descent and are not a gap. */
    private fun partsOf(l: Leg, track: List<TrackPart>): List<TrackPart> =
        track.filter { it.liftId == null && it.kind != PartKind.GAP && it.endMs > l.startMs && it.startMs < l.endMs }

    /** The run most of a descent's way was on; the first named one when the track does not say. */
    private fun mainRun(l: Leg, track: List<TrackPart>): String? {
        val metres = HashMap<String, Double>()
        for (p in partsOf(l, track)) {
            for (i in 1 until p.t.size) {
                if (p.t[i] <= l.startMs || p.t[i - 1] >= l.endMs) continue
                val id = p.runIds.getOrNull(i) ?: p.runIds.getOrNull(i - 1) ?: continue
                metres[id] = (metres[id] ?: 0.0) + hypot(p.e[i] - p.e[i - 1], p.n[i] - p.n[i - 1])
            }
        }
        return metres.maxByOrNull { it.value }?.key ?: l.runIds.firstOrNull()
    }

    /** The place of the map a descent ended beside ("עד Idalp"), within the distance a rest is named by. */
    private fun endPlace(l: Leg, track: List<TrackPart>, doc: SiteDoc): String? {
        val last = partsOf(l, track).lastOrNull() ?: return null
        var i = last.t.size - 1
        while (i > 0 && last.t[i] > l.endMs) i--
        val e = last.e[i]
        val n = last.n[i]
        val p = doc.places.minByOrNull { hypot(it.e - e, it.n - n) } ?: return null
        return if (hypot(p.e - e, p.n - n) <= Rules.DAY_REST_PLACE_M) p.name else null
    }
}
