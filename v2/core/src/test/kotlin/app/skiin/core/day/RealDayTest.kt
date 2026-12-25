package app.skiin.core.day

import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

/**
 * The reader on the real Ischgl recording (15 to 17 December 2026). The file is not in the repository: its
 * path comes from the environment variable SKIIN_REAL_CSV, and the tests are skipped without it. They write
 * what was read (times and numbers, no coordinates) to build/day-report.txt.
 */
class RealDayTest {
    private val zone = ZoneOffset.ofHours(1)

    private fun recording(): Recording {
        val path = System.getenv("SKIIN_REAL_CSV")
        assumeTrue("SKIIN_REAL_CSV is not set", !path.isNullOrBlank())
        val f = File(path!!)
        assumeTrue("no file at SKIIN_REAL_CSV", f.isFile)
        val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
        return input.bufferedReader(Charsets.UTF_8).use { RecReader.read(it.lineSequence()) }
    }

    private fun reader(): DayReader {
        val site = SiteDocParser.parse(File("../app/src/main/assets/maps/3e67d6a45d39.doc.json").readText(Charsets.UTF_8))
        val heights = Heights.parse(File("../app/src/main/assets/maps/3e67d6a45d39.heights.json").readText(Charsets.UTF_8))
        return DayReader(site, heights)
    }

    private fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atOffset(zone).toLocalTime().withNano(0).toString()

    @Test
    fun ischglThreeDays() {
        val rec = recording()
        val reader = reader()
        val out = StringBuilder()
        var runs = 0
        var lifts = 0
        val wrong = ArrayList<String>()
        val traces = StringBuilder()
        for (d in 15..17) {
            val from = LocalDate.of(2026, 12, d).atStartOfDay().toInstant(zone).toEpochMilli()
            val trace = StringBuilder()
            reader.trace = trace
            val t0 = System.nanoTime()
            val s = reader.read(rec, from, from + 86_400_000L)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val x = s.totals
            val r = s.report
            out.append("==== $d.12  read in $ms ms\n")
            out.append("runs ${x.runs}  lifts ${x.lifts} (named ${s.lifts.count { it.liftId != null }})  ski ${"%.1f".format(x.skiM / 1000)} km (estimated ${"%.1f".format(x.skiEstimatedM / 1000)})  ")
            out.append("descent ${x.descentM.toInt()} m  lift ${"%.1f".format(x.liftM / 1000)} km (estimated ${"%.1f".format(x.liftEstimatedM / 1000)})  lift up ${x.liftUpM.toInt()} m  ")
            out.append("net ski ${x.netSkiMs / 60000} min  rest ${x.restMs / 60000} min\n")
            out.append("by grade ${x.skiMByGrade.mapValues { it.value.toInt() }}\n")
            out.append("points ${r.points} usable ${r.usable} display ${r.displayOnly} unusable ${r.unusable} marks ${r.marks}\n")
            out.append("fast pairs raw ${r.fastPairsRaw} clean ${r.fastPairsClean}  raw ${"%.1f".format(r.rawM / 1000)} km usable ${"%.1f".format(r.usableM / 1000)} km after standing ${"%.1f".format(r.usableAfterStandingM / 1000)} km\n")
            out.append("descent before level ${r.descentBeforeLevelM.toInt()} m  alt steps raw ${r.altStepsRaw} clean ${r.altStepsClean}  baro ${r.baro} level ${r.levelKnown} offset ${r.levelOffset.toInt()}..${r.levelOffsetEnd.toInt()} scale ${"%.3f".format(r.levelScale)} stands ${r.stands}\n")
            val kinds = s.track.groupBy { it.kind }.mapValues { e -> "${e.value.size} parts ${e.value.sumOf { it.lengthM }.toInt()} m" }
            out.append("track $kinds\n")
            for (l in s.legs) {
                out.append("${clock(l.startMs)}-${clock(l.endMs)} ${l.kind}")
                when (l.kind) {
                    LegKind.LIFT -> out.append(" ${l.liftId ?: "?"}${if (l.down) " down" else ""} ${l.verticalM.toInt()} m, ${l.lengthM.toInt()} m (${l.measuredM.toInt()} measured) ${l.estimated}")
                    LegKind.DESCENT -> out.append(" ${if (l.counted) "" else "(not counted) "}${if (l.routeUnknown) "route unknown " else ""}${l.runIds} ${l.grade ?: ""} ${l.lengthM.toInt()} m (${l.measuredM.toInt()} measured, ${l.estimatedM.toInt()} estimated) drop ${l.verticalM.toInt()} m moving ${l.movingMs / 1000} s avg ${l.avgKmh ?: "-"}")
                    LegKind.REST -> out.append(" ${l.durationMs / 60000} min ${l.placeId ?: if (l.e.isNaN()) "(no position)" else ""}")
                    else -> out.append(" ${l.durationMs / 60000} min")
                }
                out.append("  alt ${l.startAlt.toInt()}..${l.endAlt.toInt()}\n")
            }
            runs += x.runs; lifts += x.lifts
            // the ski window of the spec's acceptance tests, 09:30 to 17:15 by the clock of the site
            val w = reader.also { it.trace = null }.read(rec, from + (9 * 60 + 30) * 60_000L, from + (17 * 60 + 15) * 60_000L)
            val wr = w.report
            out.append("ski window 09:30-17:15: runs ${w.totals.runs} lifts ${w.totals.lifts} (named ${w.lifts.count { it.liftId != null }}) ski ${"%.1f".format(w.totals.skiM / 1000)} km descent ${w.totals.descentM.toInt()} m; ")
            out.append("fast pairs raw ${wr.fastPairsRaw} clean ${wr.fastPairsClean}; raw ${"%.1f".format(wr.rawM / 1000)} km usable ${"%.1f".format(wr.usableM / 1000)} km after standing ${"%.1f".format(wr.usableAfterStandingM / 1000)} km; ")
            out.append("descent before level ${wr.descentBeforeLevelM.toInt()} m; alt steps raw ${wr.altStepsRaw} clean ${wr.altStepsClean}; measured ${"%.1f".format(w.track.filter { it.kind == PartKind.MEASURED }.sumOf { it.lengthM } / 1000)} km; ")
            out.append("duplicate or out of order (whole day) ${(r.marks[Mark.DUPLICATE] ?: 0) + (r.marks[Mark.OUT_OF_ORDER] ?: 0)}\n")
            // ---- spec 13, "בדיקות על הקלטת הבדיקה של אישגל": what does not depend on a number that is still to be computed
            fun at(h: Int, m: Int, sec: Int = 0) = from + ((h * 60 + m) * 60 + sec) * 1000L
            fun legAt(time: Long) = s.legs.firstOrNull { it.startMs <= time && it.endMs >= time }
            if (!s.points.all { rec.points[it.raw.index] === it.raw }) wrong.add("$d.12: a recorded point is not the one of the file")
            // (numbers of the spec that the first run of the rules confirmed: all recorded distance, and the metres down of the clean altitude)
            val specRawKm = doubleArrayOf(256.4, 296.7, 410.8)[d - 15]
            val specDownM = doubleArrayOf(5803.0, 7840.0, 8320.0)[d - 15]
            if (Math.abs(wr.rawM / 1000 - specRawKm) > 0.5) wrong.add("$d.12: ${wr.rawM / 1000} km between all recorded positions, the spec has $specRawKm")
            if (Math.abs(wr.descentBeforeLevelM - specDownM) > specDownM * 0.05) wrong.add("$d.12: ${wr.descentBeforeLevelM} m down in the clean altitude, the spec has $specDownM")
            if (wr.fastPairsClean != 0 || wr.altStepsClean != 0) wrong.add("$d.12: the ski window has fast pairs or altitude steps in the clean day")
            if (w.totals.descentM > wr.descentBeforeLevelM * 1.08) wrong.add("$d.12: ${w.totals.descentM.toInt()} m down is more than the altitude line holds (${wr.descentBeforeLevelM.toInt()} m)")
            if (d == 15) {
                val lunch = legAt(at(12, 0))
                if (lunch?.kind != LegKind.REST || Math.abs(lunch.durationMs / 60_000.0 - 41.0) > 2.0) wrong.add("15.12: the stop of 11:43 to 12:24 is not one rest of 41 minutes")
                val second = legAt(at(13, 30))
                if (second?.kind != LegKind.REST || second.startMs > at(13, 8) || second.endMs < at(13, 53)) wrong.add("15.12: the stop of 13:06 to 13:52 is not one rest, or the position of 13:52:47 ended it")
            }
            if (d == 16) {
                if (legAt(at(11, 34))?.kind != LegKind.LIFT) wrong.add("16.12: 11:31 to 11:36 is no lift ride")
                val late = legAt(at(16, 20))
                if (late?.kind != LegKind.DESCENT || !late.routeUnknown || Math.abs(late.verticalM - 580.0) > 30.0 || late.avgKmh != null) wrong.add("16.12: the descent of 16:10 is not 'route unknown' with 580 m")
            }
            if (d == 17) {
                val ride = legAt(at(12, 15))
                if (ride?.kind != LegKind.LIFT || ride.startMs > at(12, 13, 41) || ride.endMs < at(12, 17, 27)) wrong.add("17.12: 12:13:41 to 12:17:27 is not inside one lift ride")
                if (s.points.any { it.raw.hasPosition && it.accuracy != Accuracy.UNUSABLE && Math.abs(it.t - at(13, 29, 1)) < 1000 }) wrong.add("17.12: the position of 13:29:01 is not classed unusable")
            }
            traces.append("==== $d.12\n").append(trace.replace(Regex("(\\d{13})")) { clock(it.value.toLong()) })
            // what every day must hold, whatever the numbers turn out to be
            if (r.fastPairsClean != 0) wrong.add("$d.12: ${r.fastPairsClean} pairs of good positions need more than 120 km/h")
            if (r.altStepsClean != 0) wrong.add("$d.12: ${r.altStepsClean} steps in the clean altitude")
            if (!s.legs.zipWithNext().all { (a, b) -> a.endMs <= b.startMs }) wrong.add("$d.12: legs overlap")
            if (s.legs.any { it.avgKmh != null && it.avgOverM > it.measuredM + 1 }) wrong.add("$d.12: a speed over a stretch that was not measured")
        }
        File("build").mkdirs()
        File("build/day-report.txt").writeText(out.toString())
        File("build/day-trace.txt").writeText(traces.toString())
        assertEquals(emptyList<String>(), wrong)
        assertTrue("three ski days", runs > 0 && lifts > 0)
    }
}
