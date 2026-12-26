package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.Pt
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 10, rule 18: weight 2 from the last 30 minutes of the measured track. */
class EditWeightTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val b3 = EditWeight.Touched("lift:b3", Pt(1000.0, 2000.0))
    private val run7 = EditWeight.Touched("run:7", Pt(5000.0, 5000.0))

    private fun part(kind: PartKind, at: Long, e: Double, n: Double, lift: String? = null, run: String? = null) =
        TrackPart(kind, lift, arrayOf(run, run), longArrayOf(at, at + min), doubleArrayOf(e, e + 5), doubleArrayOf(n, n + 5),
            doubleArrayOf(Double.NaN, Double.NaN), 7.0)

    @Test fun nothingKnownIsOne() {
        assertEquals(1, EditWeight.of(listOf(b3), null, emptyList(), now))
        assertEquals(1, EditWeight.of(emptyList(), Pt(1000.0, 2000.0), emptyList(), now))
    }

    @Test fun phoneAtTheBottomStationIsTwo() {
        assertEquals(2, EditWeight.of(listOf(b3), Pt(1030.0, 2030.0), emptyList(), now))
        assertEquals(1, EditWeight.of(listOf(b3), Pt(1100.0, 2000.0), emptyList(), now))
    }

    @Test fun passedTheStationTenMinutesAgoIsTwo() {
        val t = listOf(part(PartKind.MEASURED, now - 10 * min, 1020.0, 2010.0))
        assertEquals(2, EditWeight.of(listOf(b3), Pt(3000.0, 3000.0), t, now))
    }

    @Test fun rodeTheLiftOrSkiedTheRunIsTwoWherever() {
        assertEquals(2, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 20 * min, 0.0, 0.0, lift = "lift:b3")), now))
        assertEquals(2, EditWeight.of(listOf(b3, run7), null, listOf(part(PartKind.MEASURED, now - 5 * min, 0.0, 0.0, run = "run:7")), now))
        assertEquals(1, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 5 * min, 0.0, 0.0, run = "run:7")), now))
    }

    @Test fun estimatedOrGapPartsNeverCount() {
        for (k in listOf(PartKind.ESTIMATED, PartKind.GAP)) {
            assertEquals(k.name, 1, EditWeight.of(listOf(b3), null, listOf(part(k, now - 5 * min, 1000.0, 2000.0, lift = "lift:b3")), now))
        }
    }

    @Test fun olderThanHalfAnHourDoesNotCount() {
        assertEquals(1, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now - 45 * min, 1000.0, 2000.0, lift = "lift:b3")), now))
        // a part that starts before the window: only its vertices inside it count (the second one is 29 min ago, far away)
        val p = TrackPart(PartKind.MEASURED, null, arrayOf(null, null), longArrayOf(now - 40 * min, now - 29 * min),
            doubleArrayOf(1000.0, 9000.0), doubleArrayOf(2000.0, 9000.0), doubleArrayOf(0.0, 0.0), 1.0)
        assertEquals(1, EditWeight.of(listOf(b3), null, listOf(p), now))
    }

    @Test fun theFutureAndAnUnplacedObjectDoNotCount() {
        assertEquals(1, EditWeight.of(listOf(b3), null, listOf(part(PartKind.MEASURED, now + 5 * min, 1000.0, 2000.0)), now))
        val noPlace = EditWeight.Touched("place:x", null)
        assertEquals(1, EditWeight.of(listOf(noPlace), Pt(0.0, 0.0), listOf(part(PartKind.MEASURED, now - min, 0.0, 0.0)), now))
    }
}
