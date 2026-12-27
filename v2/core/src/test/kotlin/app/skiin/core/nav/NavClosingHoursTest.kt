package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * The closing hours of the lifts (decision 113), as the site state will bring them: `"hours": {"*": "HH:MM",
 * "lift:<doc id>": "HH:MM"}` on the site's clock. The made-up hill of [NavClosureGuideTest]: the easiest way from A's
 * top to the hut is run 1, chair B, run 2; without B it is run 1, run 5, chair C, run 6.
 */
class NavClosingHoursTest {
    private val now = 1_766_660_700_000L
    private val zone = ZoneId.of("Europe/Vienna")
    /** The site's clock at [now], whole minutes. */
    private val local = Instant.ofEpochMilli(now).atZone(zone).toLocalTime().withSecond(0).withNano(0)

    private val doc = SiteDocParser.parse(
        """{"doc":"sitedoc/1","site":"t","key":"t","rev":1,"frame":{"origin_ll":[47.0,10.0],"r_km":6},"objects":{
        "lift:a":{"kind":"lift","ref":"A","name":"Alpha","props":{"lift_kind":"chair"},"sections":[{"line":[[0,0],[0,2000]]}]},
        "lift:b":{"kind":"lift","ref":"B","name":"Beta","props":{"lift_kind":"chair"},"sections":[{"line":[[1000,0],[1000,2000]]}]},
        "lift:c":{"kind":"lift","ref":"C","name":"Gamma","props":{"lift_kind":"chair"},"sections":[{"line":[[3000,-200],[3000,2000]]}]},
        "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,2000],[500,1000],[1000,0]]}]},
        "run:5":{"kind":"run","ref":"5","props":{"grade":"blue"},"segs":[{"line":[[1000,0],[2000,-100],[3000,-200]]}]},
        "run:2":{"kind":"run","ref":"2","props":{"grade":"blue"},"segs":[{"line":[[1000,2000],[1500,1500],[2000,1000]]}]},
        "run:7":{"kind":"run","ref":"7","props":{"grade":"red"},"segs":[{"line":[[1000,2000],[1300,1200],[2000,1000]]}]},
        "run:6":{"kind":"run","ref":"6","props":{"grade":"red"},"segs":[{"line":[[3000,2000],[2500,1500],[2000,1000]]}]},
        "place:hut":{"kind":"place","name":"Hut","he":"בקתה","at":[2000,1000],"props":{"place_kind":"food"}}
        }}""",
    )

    /** What the site state says now; the tests change it as the server would. */
    private var hours: ClosingHours? = null
    private val planner = NavPlanner(SiteNet(doc, Ground { _, n -> n * 0.3f }), hours = { hours })
    private val top = planner.endAt(0f, 2000f, "top")
    private val hut = planner.endOf(doc.places.first { it.id == "place:hut" })

    private fun NavRoute.ids() = legs.map { it.id }
    private fun hm(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)
    private fun easiest(at: Long = now) = planner.plan(top, hut, Level.UP_TO_RED, at).options.firstOrNull()

    @Test
    fun theHoursOfTheSiteStateAreReadByLiftRefWithADefault() {
        assertTrue("the test needs a day time", local.hour in 6..20)
        val h = ClosingHours.parse(
            mapOf("*" to "16:30", "lift:lift:b" to "16:00", "lift:c" to "9:15", "piste:run:1" to "15:00", "lift:a" to "soon"),
            zone,
        )
        assertEquals(LocalTime.of(16, 0), h.timeOf("lift:b"))
        // the short spelling of decision 94: "lift:c" is the doc's "lift:c"
        assertEquals(LocalTime.of(9, 15), h.timeOf("lift:c"))
        // a value that is no time is skipped, and the lift takes the site's hour
        assertEquals(LocalTime.of(16, 30), h.timeOf("lift:a"))
        assertEquals(LocalTime.of(16, 30), h.timeOf("lift:other"))
        // on the site's date of the moment asked, in its zone
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        assertEquals(day.atTime(16, 0).atZone(zone).toInstant().toEpochMilli(), h.closesAtMs("lift:b", now))
        // no default: a lift without an hour has none
        assertNull(ClosingHours.parse(mapOf("lift:lift:b" to "16:00"), zone).closesAtMs("lift:a", now))
        assertTrue(ClosingHours.parse(mapOf("piste:run:1" to "15:00"), zone).isEmpty)
    }

    @Test
    fun aLiftReachedAfterItClosesIsLeftOutOfEveryPlan() {
        assertEquals(listOf("run:1", "lift:b", "run:2"), easiest()!!.route.ids())
        // B stops in 5 minutes and is 9 minutes away; the others an hour from now
        hours = ClosingHours.parse(mapOf("*" to hm(local.plusMinutes(60)), "lift:lift:b" to hm(local.plusMinutes(5))), zone)
        val o = easiest()!!
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), o.route.ids())
        assertNull("C is reached more than 30 minutes before it closes", o.tag)
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), planner.replan(top, hut, Level.UP_TO_RED, OptionKind.EASIEST, now).route!!.ids())
        // an hour the call itself gives wins over the site's
        val late = NavConditions(closesAtMs = mapOf("lift:b" to now + 3 * 3_600_000L))
        assertEquals(listOf("run:1", "lift:b", "run:2"), planner.replan(top, hut, Level.UP_TO_RED, OptionKind.EASIEST, now, late).route!!.ids())
    }

    @Test
    fun aLiftReachedShortlyBeforeItClosesIsWarnedOf() {
        hours = ClosingHours.parse(mapOf("*" to hm(local.plusMinutes(25))), zone)
        val o = easiest()!!
        assertEquals(listOf("run:1", "lift:b", "run:2"), o.route.ids())
        assertEquals(OptionTag.LIFT_CLOSING, o.tag)
        assertEquals(1, o.tagLeg)
        assertNotNull(o.route.legs[1].closingAtMs)
    }

    @Test
    fun afterTheLastLiftClosedThereIsNoWayUp() {
        hours = ClosingHours.parse(mapOf("*" to hm(local.minusMinutes(1))), zone)
        assertNull(easiest())
        assertEquals(NoRoute.NO_WAY, planner.plan(top, hut, Level.UP_TO_RED, now).noRoute)
    }

    @Test
    fun hoursThatComeDuringGuidanceReplaceARouteWhoseLiftWouldBeReachedTooLate() {
        val first = easiest()!!.route
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        var ms = now
        guide.start(ms)
        ms += 1000
        guide.onFix(GuideFix(ms, 0f, 1990f, Rules.NAV_SIM_ACCURACY_M))
        // the state brings B's hour: in 5 minutes, and B is 9 minutes away
        hours = ClosingHours.parse(mapOf("lift:lift:b" to hm(local.plusMinutes(5))), zone)
        val said = ArrayList<VoicePrompt>()
        repeat((Rules.NAV_CLOSED_SETTLE_MS / 1000).toInt()) {
            ms += 1000
            said += guide.onClosures(ms)
        }
        assertTrue("not before it settled", said.isEmpty())
        assertSame(first, guide.route)
        ms += 1000
        said += guide.onClosures(ms)
        assertEquals(1, guide.closureReroutes)
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), guide.route.ids())
        assertEquals("B", guide.snap(ms).closedSign)
        assertEquals(PromptKind.CLOSED_NEW, said.single().kind)
    }
}
