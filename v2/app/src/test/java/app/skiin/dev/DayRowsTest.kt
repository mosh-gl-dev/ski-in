package app.skiin.dev

import app.skiin.core.day.CleanReport
import app.skiin.core.day.DayStory
import app.skiin.core.day.DayTotals
import app.skiin.core.day.Estimated
import app.skiin.core.day.Leg
import app.skiin.core.day.LegKind
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines of the day screen. */
class DayRowsTest {
    private val doc = SiteDocParser.parse(
        """
        {"doc":"sitedoc/1","site":"toy","key":"toy","rev":1,"title":{"he":"הר בדיקה","en":"Toy"},
         "frame":{"origin_ll":[47.0,10.0],"r_km":3},
         "objects":{
          "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,0],[100,100]]}]},
          "run:2":{"kind":"run","ref":"22","props":{"grade":"red"},"segs":[{"line":[[100,100],[300,300]]}]},
          "seg:x":{"kind":"seg","props":{"grade":"link"},"line":[[0,0],[10,10]]},
          "lift:c1":{"kind":"lift","ref":"C1","name":"Toybahn","he":"רכבל בדיקה","props":{"lift_kind":"bubble"},"sections":[{"line":[[300,300],[0,0]]}]}
         }}
        """.trimIndent(),
    )

    private fun story(vararg legs: Leg) = DayStory(
        emptyList(), emptyList(), legs.toList(),
        DayTotals(0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0, emptyMap()),
        CleanReport(0, 0, 0, 0, emptyMap(), 0, 0, 0.0, 0.0, 0.0, 0.0, 0, 0, false, false, 0.0, 0.0, 1.0, 0),
    )

    @Test
    fun liftsAndCountedDescentsAreListedInOrderAndNothingElse() {
        val rows = DayRows.of(
            story(
                Leg(LegKind.LIFT, 1000, 2000, liftId = "lift:c1", lengthM = 420.0, verticalM = 300.0),
                Leg(LegKind.REST, 2000, 3000),
                Leg(LegKind.DESCENT, 3000, 4000, runIds = listOf("run:1", "run:1", "seg:x", "run:2"), grade = Grade.RED, lengthM = 900.0, verticalM = 290.0, counted = true, estimated = Estimated.PART),
                Leg(LegKind.DESCENT, 4000, 4500, runIds = listOf("run:1"), counted = false),
                Leg(LegKind.NOT_SKIING, 4500, 5000),
                Leg(LegKind.LIFT, 5000, 6000, verticalM = 120.0),
                Leg(LegKind.DESCENT, 6000, 7000, verticalM = 580.0, counted = true, routeUnknown = true),
                Leg(LegKind.NO_POSITION, 7000, 8000),
            ),
            doc,
        )
        assertEquals(4, rows.size)
        assertTrue(rows[0].lift)
        assertEquals(listOf("C1"), rows[0].signs)
        assertEquals("רכבל בדיקה", rows[0].name)
        // a run named twice in a row is one name, and the piece without a number is left out
        assertFalse(rows[1].lift)
        assertEquals(listOf("1", "22"), rows[1].signs)
        assertEquals(Grade.RED, rows[1].grade)
        assertEquals(Estimated.PART, rows[1].estimated)
        // a lift that only the altitude saw has no name
        assertTrue(rows[2].lift)
        assertTrue(rows[2].signs.isEmpty())
        assertNull(rows[2].name)
        assertTrue(rows[3].routeUnknown)
        assertEquals(580.0, rows[3].verticalM, 0.0)
    }
}
