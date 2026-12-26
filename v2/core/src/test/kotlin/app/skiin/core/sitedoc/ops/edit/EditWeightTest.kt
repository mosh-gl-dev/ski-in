package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.Pt
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 10, rule 18: weight 2 / 1 / 0 from the last 30 minutes of the measured track. */
class EditWeightTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val b3 = EditWeight.Touched("lift:b3", Pt(1000.0, 2000.0), listOf(listOf(Pt(1000.0, 2000.0), Pt(1000.0, 3000.0))))
    private val run7 = EditWeight.Touched("run:7", Pt(5000.0, 5000.0), listOf(listOf(Pt(5000.0, 5000.0), Pt(5000.0, 3000.0))), isRun = true)

    private fun part(kind: PartKind, at: Long, e: Double, n: Double, lift: String? = null, run: String? = null) =
        TrackPart(kind, lift, arrayOf(run, run), longArrayOf(at, at + min), doubleArrayOf(e, e + 5), doubleArrayOf(n, n + 5),
            doubleArrayOf(Double.NaN, Double.NaN), 7.0)

    @Test fun nothingKnownIsZero() {
        assertEquals(0, EditWeight.of(listOf(b3), null, emptyList(), now))
        assertEquals(0, EditWeight.of(emptyList(), Pt(1000.0, 2000.0), emptyList(), now))
    }

    @Test fun phoneAtTheBottomStationIsTwo() {
        assertEquals(2, EditWeight.of(listOf(b3), Pt(1030.0, 2030.0), emptyList(), now))
        assertEquals(1, EditWeight.of(listOf(b3), Pt(1100.0, 2000.0), emptyList(), now))   // 100 m: near, not at
    }

    @Test fun passedTheStationTenMinutesAgoIsTwo() {
        val t = listOf(part(PartKind.MEASURED, now - 10 * min, 1020.0, 2010.0))
        assertEquals(2, EditWeight.of(listOf(b3), Pt(3000.0, 3000.0), t, now))
    }

    @Test fun rodeTheLiftOrSkiedTheRunIsTwoWherever() {
        assertEquals(2, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 20 * min, 0.0, 0.0, lift = "lift:b3")), now))
        assertEquals(2, EditWeight.of(listOf(b3, run7), null, listOf(part(PartKind.MEASURED, now - 5 * min, 0.0, 0.0, run = "run:7")), now))
        assertEquals(0, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 5 * min, 0.0, 0.0, run = "run:7")), now))
    }

    @Test fun estimatedOrGapPartsNeverCount() {
        for (k in listOf(PartKind.ESTIMATED, PartKind.GAP)) {
            assertEquals(k.name, 0, EditWeight.of(listOf(b3), null, listOf(part(k, now - 5 * min, 1000.0, 2000.0, lift = "lift:b3")), now))
        }
    }

    @Test fun olderThanHalfAnHourDoesNotCount() {
        assertEquals(0, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 45 * min, 1000.0, 2000.0, lift = "lift:b3")), now))
        // a part that starts before the window: only its vertices inside it count (the second one is 29 min ago, far away)
        val p = TrackPart(PartKind.MEASURED, null, arrayOf(null, null), longArrayOf(now - 40 * min, now - 29 * min),
            doubleArrayOf(1000.0, 9000.0), doubleArrayOf(2000.0, 9000.0), doubleArrayOf(0.0, 0.0), 1.0)
        assertEquals(0, EditWeight.of(listOf(b3), null, listOf(p), now))
    }

    @Test fun theFutureAndAnUnplacedObjectDoNotCount() {
        assertEquals(0, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now + 5 * min, 1000.0, 2000.0)), now))
        val noPlace = EditWeight.Touched("place:x", null)
        assertEquals(0, EditWeight.of(listOf(noPlace), Pt(0.0, 0.0), listOf(part(PartKind.MEASURED, now - min, 0.0, 0.0)), now))
    }

    @Test fun within300MetresOfTheLineIsOne() {
        // halfway up the lift line, 250 m to the side: far from the bottom station, near the lift
        assertEquals(1, EditWeight.of(listOf(b3), Pt(1250.0, 2500.0), emptyList(), now))
        assertEquals(0, EditWeight.of(listOf(b3), Pt(1350.0, 2500.0), emptyList(), now))
        val t = listOf(part(PartKind.MEASURED, now - 20 * min, 4800.0, 4000.0))           // 200 m beside run 7
        assertEquals(1, EditWeight.of(listOf(run7), null, t, now))
        assertEquals(0, EditWeight.of(listOf(run7), null, listOf(part(PartKind.ESTIMATED, now - 20 * min, 4800.0, 4000.0)), now))
    }

    @Test fun rodeALiftLeadingToTheRunIsOne() {
        val ride = listOf(part(PartKind.MEASURED, now - 15 * min, 0.0, 0.0, lift = "lift:c1"))
        val tops = mapOf("lift:c1" to Pt(5100.0, 5150.0), "lift:far" to Pt(0.0, 0.0))
        assertEquals(1, EditWeight.of(listOf(run7), null, ride, now) { tops[it] })
        assertEquals(0, EditWeight.of(listOf(run7), null, ride, now) { null })
        // a lift does not "lead to" another lift
        assertEquals(0, EditWeight.of(listOf(b3), null, ride, now) { tops[it] })
    }

    @Test fun onlyRunAndLiftStatesAreReportsAsTheServerSplitsThem() {
        val doc = mapOf("objects" to mapOf(
            "lift:b3" to mapOf("kind" to "lift", "props" to mapOf("state" to "open")),
            "lift:c5" to mapOf("kind" to "lift", "props" to mapOf("state" to "removed")),
            "run:7" to mapOf("kind" to "run"),
            "run:8" to mapOf("kind" to "run", "deleted" to true),
            "seg:7/2" to mapOf("kind" to "seg"),
            "place:x" to mapOf("kind" to "hut"),
        ))
        fun set(id: String, vararg kv: Pair<String, String>) =
            mapOf("op" to "set", "id" to id, "props" to kv.map { mapOf("k" to it.first, "v" to it.second) })
        fun of(vararg ops: Map<String, Any?>, res: List<Any?> = emptyList()) = EditReport.of(mapOf("ops" to ops.toList(), "res" to res), doc)

        val two = of(set("lift:b3", "state" to "closed"), set("run:7", "state" to "open"))
        assertEquals(mapOf("lift:b3" to "closed", "run:7" to "open"), two.states)
        assertEquals(true, two.pure)
        assertEquals(false, of(set("seg:7/2", "state" to "closed")).pure)
        assertEquals(emptyMap<String, String>(), of(set("lift:c5", "state" to "open")).states)      // removed: a proposal
        assertEquals(emptyMap<String, String>(), of(set("run:8", "state" to "open")).states)        // deleted
        assertEquals(emptyMap<String, String>(), of(set("lift:b3", "state" to "removed")).states)
        // state + another prop: the state is a report, the rest a proposal
        val mixed = of(set("lift:b3", "state" to "closed", "name" to "X"))
        assertEquals(mapOf("lift:b3" to "closed"), mixed.states)
        assertEquals(false, mixed.pure)
        assertEquals(false, of(set("lift:b3", "state" to "closed"), mapOf("op" to "delete", "id" to "place:x")).pure)
        assertEquals(false, of().pure)
        // the resolved id wins, any case, props as a dict
        val alias = of(mapOf("op" to "SET", "id" to "osm-123", "props" to mapOf("State" to "Closed")), res = listOf(mapOf("id" to "lift:b3")))
        assertEquals(mapOf("lift:b3" to "closed"), alias.states)
        assertEquals(true, alias.pure)
        assertEquals(mapOf("run:7" to "open"), of(set("RUN:7", "state" to "open")).states)
    }
}
