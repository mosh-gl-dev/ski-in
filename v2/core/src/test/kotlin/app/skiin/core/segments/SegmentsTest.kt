package app.skiin.core.segments

import app.skiin.core.Rules
import app.skiin.core.day.DayNet
import app.skiin.core.day.RecReader
import app.skiin.core.rec.Fix
import app.skiin.core.rec.RecFormat
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sites.Places
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Anonymous segments on the real Ischgl map with made-up recordings: the lines follow the map's own runs and
 * lifts (or a slope chosen from the height grid), second by second, the way the recording service writes them.
 * No real recording is used. What was chosen and cut is written to build/segments-ischgl.txt.
 */
class SegmentsTest {
    private val doc: SiteDoc = SiteDocParser.parse(File("../app/src/main/assets/maps/3e67d6a45d39.doc.json").readText(Charsets.UTF_8))
    private val heights: Heights = Heights.parse(File("../app/src/main/assets/maps/3e67d6a45d39.heights.json").readText(Charsets.UTF_8))
    private val outline = Places.ischgl
    private val inside: (Double, Double) -> Boolean = { lat, lon -> outline.borderDistM(lat, lon) == 0.0 }
    private val zone: ZoneId = ZoneId.of("Europe/Vienna")
    private val day: LocalDate = LocalDate.of(2026, 12, 20)
    private val net = DayNet(doc, heights)
    private val log = StringBuilder()

    private fun note(s: String) {
        log.append(s).append('\n')
        File("build").mkdirs()
        File("build/segments-ischgl.txt").appendText(s + "\n")
    }

    // ------------------------------------------------------------------ the made-up recording

    private inner class Sim(hour: Int = 9, minute: Int = 30) {
        val lines = ArrayList<String>()
        var t = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        var e = 0.0
        var n = 0.0
        /** The phone's true height, metres of the map. */
        var h = 0.0

        /** The pressure a phone 40 m above the map would read (the barometer is never level with the map). */
        private fun pressure(): Float = (1013.25 * (1.0 - (h + 40.0) / 44330.77).pow(1.0 / 0.190263)).toFloat()

        fun fix(speed: Float) {
            val lat = doc.originLat + n / 111_200.0
            val lon = doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat)))
            lines.add(RecFormat.point("dev", Fix(t, t * 1_000_000L, lat, lon, h + 30.0, 5f, 3f, speed, null, null, "gps", pressure(), 80, false)))
        }

        fun at(pe: Double, pn: Double, ph: Double = ground(pe, pn)): Sim {
            e = pe; n = pn; h = ph
            return this
        }

        fun stand(seconds: Int): Sim {
            repeat(seconds) {
                fix(0.2f); t += 1000
            }
            return this
        }

        /** Along [line] at [speed] m/s; the height is the ground, or between [h0] and [h1] along a cable. [seen] = a position every second. */
        fun along(line: List<DoubleArray>, speed: Double, h0: Double? = null, h1: Double? = null, seen: (Double) -> Boolean = { true }): Sim {
            val cum = DoubleArray(line.size)
            for (i in 1 until line.size) cum[i] = cum[i - 1] + hypot(line[i][0] - line[i - 1][0], line[i][1] - line[i - 1][1])
            val total = cum[cum.size - 1]
            var s = 0.0
            var k = 0
            while (s < total) {
                s = minOf(total, s + speed)
                while (k < line.size - 2 && cum[k + 1] < s) k++
                val u = (s - cum[k]) / maxOf(1e-9, cum[k + 1] - cum[k])
                e = line[k][0] + (line[k + 1][0] - line[k][0]) * u
                n = line[k][1] + (line[k + 1][1] - line[k][1]) * u
                h = if (h0 != null && h1 != null) h0 + (h1 - h0) * s / total else ground(e, n)
                t += 1000
                if (seen(s / total)) fix(speed.toFloat())
                else if ((t / 1000) % 5 == 0L) lines.add(RecFormat.baro("dev", t, t * 1_000_000L, pressure()))
            }
            return this
        }
    }

    private fun ground(e: Double, n: Double): Double = heights.at(e, n).toDouble()

    private fun segmenter(inside: (Double, Double) -> Boolean = this.inside) = Segmenter(doc, heights, inside, zone, Random(7))

    private fun cut(sim: Sim, finishedOnly: Boolean = true, inside: (Double, Double) -> Boolean = this.inside): List<SegPiece> {
        val story = segmenter(inside).read(RecReader.read(sim.lines.asSequence()), day)
        val pieces = SegmentCutter(doc, heights, inside).cut(story, finishedOnly)
        note("---- ${Throwable().stackTrace.first { !it.methodName.startsWith("cut") }.methodName}")
        for (l in story.legs) note("  leg ${l.kind} ${l.liftId ?: ""} ${l.runIds} len ${l.lengthM.toInt()} counted ${l.counted}")
        for (p in pieces) note("  piece ${p.kind} ${p.ref} ${p.size} pts ${p.lengthM.toInt()} m, s ${(p.startMs - story.points[0].t) / 1000}..${(p.endMs - story.points[0].t) / 1000}, (${doc.east(p.lon[0]).toInt()},${doc.north(p.lat[0]).toInt()})..(${doc.east(p.lon.last()).toInt()},${doc.north(p.lat.last()).toInt()})")
        for (part in story.track) note("    part ${part.kind} ${part.liftId ?: ""} s ${(part.startMs - story.points[0].t) / 1000}..${(part.endMs - story.points[0].t) / 1000} ${part.t.size} pts ${part.lengthM.toInt()} m")
        return pieces
    }

    // ------------------------------------------------------------------ choosing the lines on the map

    private fun pts(xy: IntArray): List<DoubleArray> = (0 until xy.size / 2).map { doubleArrayOf(xy[it * 2].toDouble(), xy[it * 2 + 1].toDouble()) }

    private fun lengthOf(line: List<DoubleArray>): Double = (1 until line.size).sumOf { hypot(line[it][0] - line[it - 1][0], line[it][1] - line[it - 1][1]) }

    /** Every metre-ish of a line. */
    private fun dense(line: List<DoubleArray>, step: Double = 10.0): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            val m = maxOf(1, (hypot(b[0] - a[0], b[1] - a[1]) / step).toInt())
            for (k in 0 until m) out.add(doubleArrayOf(a[0] + (b[0] - a[0]) * k / m, a[1] + (b[1] - a[1]) * k / m))
        }
        out.add(line.last())
        return out
    }

    private fun insideAt(e: Double, n: Double): Boolean =
        inside(doc.originLat + n / 111_200.0, doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat))))

    /** The distance from a place to the lines of every run but [except]. */
    private fun otherRunM(e: Double, n: Double, except: String): Double {
        var best = Double.MAX_VALUE
        for (r in doc.runs) {
            if (r.id == except) continue
            for (l in r.lines) for (i in 1 until l.size) {
                val ax = l.xy[i * 2 - 2].toDouble(); val ay = l.xy[i * 2 - 1].toDouble()
                val bx = l.xy[i * 2].toDouble(); val by = l.xy[i * 2 + 1].toDouble()
                val dx = bx - ax; val dy = by - ay
                val u = if (dx * dx + dy * dy > 0) (((e - ax) * dx + (n - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0) else 0.0
                best = minOf(best, hypot(ax + dx * u - e, ay + dy * u - n))
            }
        }
        return best
    }

    /**
     * A run drawn as one line, 0.9 to 3 km, at least 200 m down, wholly inside the outline, with no other run and
     * no lift beside it away from its two ends (where it meets the stations). Its line from the top.
     */
    private val run: Pair<Run, List<DoubleArray>> by lazy {
        val found = doc.runs.sortedBy { it.id }.firstNotNullOfOrNull { r ->
            if (r.lines.size != 1) return@firstNotNullOfOrNull null
            var line = pts(r.lines[0].xy)
            val len = lengthOf(line)
            if (len < 900 || len > 3000) return@firstNotNullOfOrNull null
            if (ground(line[0][0], line[0][1]) < ground(line.last()[0], line.last()[1])) line = line.reversed()
            if (ground(line[0][0], line[0][1]) - ground(line.last()[0], line.last()[1]) < 200) return@firstNotNullOfOrNull null
            val d = dense(line)
            if (d.any { !insideAt(it[0], it[1]) || !heights.covers(it[0], it[1]) }) return@firstNotNullOfOrNull null
            val middle = d.subList(15, d.size - 15)
            if (middle.any { otherRunM(it[0], it[1], r.id) < 50.0 || net.liftDistance(it[0], it[1]) < 60.0 }) return@firstNotNullOfOrNull null
            r to line
        }
        assertNotNull("no run of Ischgl fits the test", found)
        note("run ${found!!.first.id} ${found.first.ref} ${lengthOf(found.second).toInt()} m")
        found
    }

    /** A chair or gondola of one line, 0.8 to 2.5 km, inside the outline; its line from the bottom and its two station heights. */
    private val lift: Triple<Lift, List<DoubleArray>, DoubleArray> by lazy {
        val found = doc.lifts.sortedBy { it.id }.firstNotNullOfOrNull { l ->
            if (l.lines.size != 1 || l.liftKind !in setOf("chair", "double", "bubble", "gondola", "tram", "big")) return@firstNotNullOfOrNull null
            var line = pts(l.lines[0].xy)
            val len = lengthOf(line)
            if (len < 800 || len > 2500) return@firstNotNullOfOrNull null
            if (ground(line[0][0], line[0][1]) > ground(line.last()[0], line.last()[1])) line = line.reversed()
            val h0 = ground(line[0][0], line[0][1])
            val h1 = ground(line.last()[0], line.last()[1])
            if (h1 - h0 < 150) return@firstNotNullOfOrNull null
            if (dense(line).any { !insideAt(it[0], it[1]) || !heights.covers(it[0], it[1]) }) return@firstNotNullOfOrNull null
            Triple(l, line, doubleArrayOf(h0, h1))
        }
        assertNotNull("no lift of Ischgl fits the test: kinds ${doc.lifts.map { it.liftKind }.toSet()}", found)
        note("lift ${found!!.first.id} ${found.first.liftKind} ${lengthOf(found.second).toInt()} m, ${found.third[0].toInt()} -> ${found.third[1].toInt()}")
        found
    }

    /** A straight 600 m line straight down a slope of the grid, inside the outline, farther than 90 m from every run and lift. */
    private val offPiste: List<DoubleArray> by lazy {
        val b = doc.bounds
        var found: List<DoubleArray>? = null
        var e = b[0].toDouble()
        search@ while (e <= b[2]) {
            var n = b[1].toDouble()
            while (n <= b[3]) {
                if (insideAt(e, n) && heights.covers(e, n)) {
                    val gx = ground(e + 20, n) - ground(e - 20, n)
                    val gy = ground(e, n + 20) - ground(e, n - 20)
                    val g = hypot(gx, gy)
                    if (g > 1e-6) {
                        val end = doubleArrayOf(e - gx / g * 600, n - gy / g * 600)
                        val line = listOf(doubleArrayOf(e, n), end)
                        val d = dense(line)
                        val ok = ground(e, n) - ground(end[0], end[1]) >= 150 &&
                            d.all { insideAt(it[0], it[1]) && heights.covers(it[0], it[1]) && net.runDistance(it[0], it[1], 150.0) > 90.0 && net.liftDistance(it[0], it[1]) > 150.0 }
                        if (ok) {
                            found = line; break@search
                        }
                    }
                }
                n += 250
            }
            e += 250
        }
        assertNotNull("no off-piste slope inside Ischgl fits the test", found)
        note("off-piste from ${found!![0][0].toInt()},${found[0][1].toInt()} to ${found[1][0].toInt()},${found[1][1].toInt()}")
        found
    }

    // ------------------------------------------------------------------ the tests

    @Test
    fun aDescentOnOneRunIsOneSegmentOfItsMeasuredPositions() {
        val (r, line) = run
        val sim = Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0).stand(360)
        val pieces = cut(sim)
        assertEquals(1, pieces.size)
        val p = pieces[0]
        assertEquals(SegKind.RUN, p.kind)
        assertEquals("piste:${r.id}", p.ref)
        assertEquals(r.id, p.elementId)
        assertEquals(lengthOf(line), p.lengthM, lengthOf(line) * 0.05)
        // every point is a recorded position, as it was recorded
        val recorded = RecReader.read(sim.lines.asSequence()).points.filter { it.hasPosition }.map { it.lat to it.lon }.toSet()
        for (i in 0 until p.size) assertTrue(p.lat[i] to p.lon[i] in recorded)
        assertTrue((0 until p.size).all { inside(p.lat[it], p.lon[it]) })
        // the wait at the top is not a heap of positions at one place
        assertTrue((1 until p.size).all { p.lat[it] != p.lat[it - 1] || p.lon[it] != p.lon[it - 1] })
        assertEquals(lengthOf(line) / 10.0, p.size.toDouble(), 15.0)
        // heights on the map's level, falling all the way down
        assertTrue(p.alt.first() - p.alt.last() > 150)
    }

    @Test
    fun aRunThatIsLessThanHalfMeasuredSendsNothingAndMoreThanHalfSendsThatPart() {
        val (r, line) = run
        val whole = lengthOf(line)
        // the signal is lost after 60 % of the way: the rest is completed along the run (estimated) or a gap
        val most = cut(Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0, seen = { it < 0.6 }).stand(360))
        val onRun = most.filter { it.ref == "piste:${r.id}" }
        assertEquals(1, onRun.size)
        assertEquals(whole * 0.6, onRun[0].lengthM, whole * 0.05)
        // only 35 %: no segment for the run
        val little = cut(Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0, seen = { it < 0.35 }).stand(360))
        assertTrue(little.none { it.ref == "piste:${r.id}" })
    }

    @Test
    fun aRideIsOneLiftSegmentAlongItsLine() {
        val (l, line, hs) = lift
        val sim = Sim().at(line[0][0], line[0][1], hs[0]).stand(40).along(line, 5.0, hs[0], hs[1]).stand(360)
        val pieces = cut(sim)
        val rides = pieces.filter { it.kind == SegKind.LIFT }
        assertEquals(1, rides.size)
        assertEquals("lift:${l.id}", rides[0].ref)
        assertEquals(lengthOf(line), rides[0].lengthM, lengthOf(line) * 0.1)
        assertTrue(rides[0].alt.last() - rides[0].alt.first() > 100)
    }

    @Test
    fun skiingOffTheRunsIsOneOffMapSegmentWithTheCellItStartsIn() {
        val line = offPiste
        // (arriving at the top on the move: a long wait there would make the walking rule read the stretch as no skiing)
        val sim = Sim().at(line[0][0], line[0][1]).stand(5).along(line, 10.0).stand(360)
        val pieces = cut(sim)
        assertEquals(1, pieces.size)
        val p = pieces[0]
        assertEquals(SegRef.OFF, p.ref)
        assertEquals(SegKind.RUN, p.kind)
        assertNull(p.elementId)
        assertEquals(SegmentCutter.cell(doc.east(p.lon[0]), doc.north(p.lat[0])), p.cell)
        assertEquals(600.0, p.lengthM, 40.0)
        // under 300 m off the runs is no segment
        val short = listOf(line[0], doubleArrayOf(line[0][0] + (line[1][0] - line[0][0]) * 0.4, line[0][1] + (line[1][1] - line[0][1]) * 0.4))
        assertTrue(cut(Sim().at(short[0][0], short[0][1]).stand(5).along(short, 10.0).stand(360)).none { it.ref == SegRef.OFF })
    }

    @Test
    fun aDescentThatIsStillGoingIsNotCutUntilItEnds() {
        val (r, line) = run
        val sim = Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0)
        assertTrue(cut(sim).isEmpty())
        // a minute standing at the bottom is not yet the end: the skier may go on
        sim.stand(70)
        assertTrue(cut(sim).isEmpty())
        // when the recording ends, it has ended with it
        assertEquals(listOf("piste:${r.id}"), cut(sim, finishedOnly = false).map { it.ref })
        // and so after a rest's length of standing
        sim.stand(300)
        assertEquals(listOf("piste:${r.id}"), cut(sim).map { it.ref })
    }

    @Test
    fun positionsOutsideTheOutlineAreNeverPartOfASegment() {
        val (r, line) = run
        val sim = Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0).stand(360)
        // an outline that holds only the upper 70 % of the run (by its height)
        val top = ground(line[0][0], line[0][1])
        val bottom = ground(line.last()[0], line.last()[1])
        val cutAt = top - (top - bottom) * 0.7
        val upper: (Double, Double) -> Boolean = { lat, lon -> ground(doc.east(lon), doc.north(lat)) > cutAt }
        val p = cut(sim, inside = upper).single { it.ref == "piste:${r.id}" }
        assertTrue((0 until p.size).all { upper(p.lat[it], p.lon[it]) })
        assertTrue(p.lengthM < lengthOf(line) * 0.9)
        // nothing at all when the site is elsewhere
        assertTrue(cut(sim, inside = { _, _ -> false }).isEmpty())
    }

    @Test
    fun onlyTheFirstSegmentOfARunADayAndOneOffMapSegmentPerCellAreSent() {
        val (r, line) = run
        val sim = Sim().at(line[0][0], line[0][1]).stand(40).along(line, 10.0).stand(360)
        val seg = segmenter()
        val story = seg.read(RecReader.read(sim.lines.asSequence()), day)
        val quota = DayQuota(doc.site, day)
        val first = seg.next(story, day, quota, true, 1)
        assertEquals(listOf("piste:${r.id}"), first.map { it.ref })
        // the same day read again (more recording came) sends nothing new for that run
        assertTrue(seg.next(story, day, quota, true, 1).isEmpty())
        // the quota survives a restart of the app, and a new day starts from nothing
        val back = DayQuota.decode(quota.encode())!!
        assertTrue(seg.next(story, day, back, true, 1).isEmpty())
        assertEquals(1, seg.next(story, day, DayQuota(doc.site, day), true, 1).size)
        val next = back.forDay(doc.site, day.plusDays(1))
        assertNotNull(next)
        assertEquals(0, next.encode().lines().count { it.startsWith("r ") })
        // off the map: one a day for each cell it starts in
        val off = PieceOf(SegRef.OFF, 42L)
        val q = DayQuota(doc.site, day)
        assertTrue(q.allows(off))
        q.take(off)
        assertFalse(q.allows(off))
        assertTrue(q.allows(PieceOf(SegRef.OFF, 43L)))
        assertTrue(DayQuota.decode(q.encode())!!.allows(PieceOf(SegRef.OFF, 43L)))
        assertFalse(DayQuota.decode(q.encode())!!.allows(off))
    }

    @Test
    fun aStretchIsLookedAtOnceAndNothingSkiedWhileTheSwitchWasOffIsSent() {
        val (r, line) = run
        val sim = Sim().at(line[0][0], line[0][1]).stand(40)
        val descentFrom = sim.t
        sim.along(line, 10.0).stand(360)
        val seg = segmenter()
        val story = seg.read(RecReader.read(sim.lines.asSequence()), day)
        val quota = DayQuota(doc.site, day)
        assertEquals(1, seg.next(story, day, quota, true, 1).size)
        assertTrue(quota.doneMs > descentFrom)
        // a quota that forgot the run (another reading of the same descent) still does not cut that stretch again
        val forgot = DayQuota(doc.site, day, doneMs = quota.doneMs)
        assertTrue(seg.next(story, day, forgot, true, 1).isEmpty())
        // the switch was off while the descent started: nothing of it goes, now or later
        val q = DayQuota(doc.site, day)
        assertTrue(seg.next(story, day, q, true, 1, notBefore = descentFrom + 5_000).isEmpty())
        assertTrue(seg.next(story, day, q, true, 1).isEmpty())
        // off only before it: it goes
        assertEquals(listOf("piste:${r.id}"), seg.next(story, day, DayQuota(doc.site, day), true, 1, notBefore = descentFrom - 30_000).map { it.ref })
        // the watermark survives a restart; a file cut short is not read at all
        val text = quota.encode()
        assertEquals(quota.doneMs, DayQuota.decode(text)!!.doneMs)
        assertNull(DayQuota.decode(text.substring(0, text.indexOf("\nr ") + 1)))
    }

    @Test
    fun aHeightTheServerCannotTakeIsKeptInsideItsRange() {
        val p = SegPiece(SegKind.LIFT, "lift:x", "x", null, 0, 0, doubleArrayOf(47.0, 47.001), doubleArrayOf(10.3, 10.3), doubleArrayOf(-900.0, 12_000.0), 111.0)
        val body = SegBody.json("0123456789abcdef", doc.site, p, 1, day, "am")!!
        assertTrue(body, body.endsWith("\"line\":[[47.000000,10.300000,-500.0],[47.001000,10.300000,9000.0]]}"))
    }

    @Suppress("TestFunctionName")
    private fun PieceOf(ref: String, cell: Long?) =
        SegPiece(SegKind.RUN, ref, null, cell, 0, 0, doubleArrayOf(47.0, 47.001), doubleArrayOf(10.3, 10.3), doubleArrayOf(2000.0, 1990.0), 111.0)

    @Test
    fun theBodyHasTheDateAndPartOfTheDayAndNoTimeNoAccountAndNoSpeed() {
        val (r, line) = run
        val sim = Sim(13, 50).at(line[0][0], line[0][1]).stand(40).along(line, 10.0).stand(360)
        val seg = segmenter()
        val out = seg.next(seg.read(RecReader.read(sim.lines.asSequence()), day), day, DayQuota(doc.site, day), true, 3)
        val body = out.single().body
        note("body ${body.take(300)}...")
        assertTrue(Regex("^[0-9a-f]{16}$").matches(out[0].id))
        assertTrue(body.startsWith("{\"id\":\"${out[0].id}\",\"site\":\"${doc.site}\",\"ref\":\"piste:${r.id}\",\"kind\":\"run\",\"map_version\":3,\"date\":\"2026-12-20\",\"part\":\"mid\",\"line\":[["))
        assertTrue(body.endsWith("]]}"))
        for (word in listOf("\"t\"", "time", "ms", "duration", "speed", "account", "device", "dev")) assertFalse(word, body.contains(word))
        assertTrue(body.toByteArray().size <= Rules.SEG_MAX_BODY_BYTES)
        // two segments never share an id
        assertTrue(SegBody.newId() != SegBody.newId())
    }

    @Test
    fun aLongLineIsThinnedToTwentyKilobytesAndKeepsItsEndsAndHeights() {
        val m = 2000
        val p = SegPiece(
            SegKind.RUN, "off", null, 1L, 0, 0, DoubleArray(m) { 47.0 + it * 1e-5 }, DoubleArray(m) { 10.3 + it * 1e-5 }, DoubleArray(m) { 2500.0 - it * 0.5 }, 3000.0,
        )
        val body = SegBody.json("0123456789abcdef", doc.site, p, 1, day, "am")!!
        assertTrue(body.toByteArray().size <= Rules.SEG_MAX_BODY_BYTES)
        assertTrue(body.toByteArray().size > Rules.SEG_MAX_BODY_BYTES * 0.6)
        assertTrue(body.contains("[47.000000,10.300000,2500.0]"))
        assertTrue(body.contains("[47.019990,10.319990,1500.5]"))
        val kept = Regex("""\[(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+)]""").findAll(body).toList()
        assertTrue(kept.size in 100 until m)
        // each kept position keeps its own height
        for (k in kept) {
            val lat = k.groupValues[1].toDouble()
            val i = Math.round((lat - 47.0) / 1e-5).toInt()
            assertEquals(2500.0 - i * 0.5, k.groupValues[3].toDouble(), 0.051)
        }
        // a short line is sent whole
        val small = SegBody.json("0123456789abcdef", doc.site, SegPiece(SegKind.LIFT, "lift:x", "x", null, 0, 0, p.lat.copyOf(50), p.lon.copyOf(50), p.alt.copyOf(50), 50.0), 1, day, "pm")!!
        assertEquals(50, Regex("""\[(-?[0-9.]+),""").findAll(small).count())
    }

    @Test
    fun thePartOfTheDayFollowsTheSitesClock() {
        fun at(h: Int, m: Int) = SegBody.partOfDay(day.atTime(h, m).atZone(zone).toInstant().toEpochMilli(), zone)
        assertEquals("am", at(10, 59))
        assertEquals("mid", at(11, 0))
        assertEquals("mid", at(13, 59))
        assertEquals("pm", at(14, 0))
        // 10:30 in Vienna is 09:30 in London: by the site's clock it is still the morning there too
        assertEquals("am", SegBody.partOfDay(day.atTime(11, 30).atZone(ZoneId.of("Europe/Vienna")).toInstant().toEpochMilli(), ZoneId.of("Europe/London")))
    }

    @Test
    fun aRunOfManyPiecesIsAsLongAsItsLongestWayDown() {
        val cutter = SegmentCutter(doc, heights, inside)
        val one = doc.runs.first { it.id == run.first.id }
        assertEquals(lengthOf(run.second), cutter.wayDown(one.lines), 1.0)
        // run 1 of Ischgl is 27 pieces, 8.4 km all together: its way down is a part of that and longer than any piece
        val r1 = doc.runs.first { it.id == "run:1" }
        val pieces = r1.lines.map { lengthOf(pts(it.xy)) }
        val way = cutter.wayDown(r1.lines)
        note("run:1 ${r1.lines.size} pieces, ${pieces.sum().toInt()} m together, way down ${way.toInt()} m")
        assertTrue(way > pieces.max() && way < pieces.sum() * 0.8)
    }

    @Test
    fun aLongDayIsReadAndCutInAFewSeconds() {
        // twenty laps: down the run, a wait, back up beside it on foot; four and a half hours, a position a second
        // (only the size of the day matters here: the time it takes on a phone is a few times this)
        val (_, line) = run
        val sim = Sim(9, 0).at(line[0][0], line[0][1])
        repeat(20) { sim.stand(10).along(line, 10.0).stand(120).along(line.reversed(), 2.5) }
        sim.stand(360)
        val seg = segmenter()
        val t0 = System.nanoTime()
        val story = seg.read(RecReader.read(sim.lines.asSequence()), day)
        val out = seg.next(story, day, DayQuota(doc.site, day), true, 1)
        val ms = (System.nanoTime() - t0) / 1_000_000
        note("a day of ${sim.lines.size} lines: read and cut in $ms ms on this PC; ${story.legs.size} legs, ${out.size} segments")
        assertEquals(1, out.count { it.ref == "piste:${run.first.id}" })
        assertTrue("$ms ms", ms < 20_000)
    }

    @Test
    fun theSiteDayReachesIntoTheFilesOfThePhonesNeighbouringDays() {
        val asked = ArrayList<LocalDate>()
        val files: (LocalDate) -> Sequence<String>? = { d -> asked.add(d); sequenceOf("x $d") }
        assertEquals(listOf("x $day"), SiteDay.lines(day, zone, zone, files).toList())
        asked.clear()
        // the phone on London time: the site's day starts an hour before the phone's
        assertEquals(listOf("x ${day.minusDays(1)}", "x $day"), SiteDay.lines(day, zone, ZoneId.of("Europe/London"), files).toList())
        val (from, to) = SiteDay.window(day, zone)
        assertEquals(24 * 3_600_000L, to - from)
        assertTrue(abs(from - day.atStartOfDay(zone).toInstant().toEpochMilli()) == 0L)
    }
}
