package app.skiin.site

import app.skiin.site.Ischgl.NOW
import app.skiin.site.Ischgl.doc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The state of the site channel as the server sends it (v2/server/README.md), and what the map does with it. */
class SiteStateTest {
    private val json = """{"site":"3e67d6a45d39","version":3,"status":{
        "piste:run:1":{"state":"closed_today","until":${NOW + 3_600_000L},"by":"rules"},
        "lift:lift:a1":{"state":"closed","until":null,"by":"admin"},
        "piste:run:nope":{"state":"closed","until":null,"by":"rules"},
        "piste:run:10":{"state":"closed_today","until":${NOW - 1},"by":"rules"}},
        "questions":[{"id":"q1","kind":"closed","ref":"piste:run:1","text_he":"היית במסלול 1. הוא סגור?",
          "answers":[{"key":"yes","he":"כן"},{"key":"no","he":"לא"},{"key":"unknown","he":"לא יודע"}],"closes":${NOW + 3_600_000L},
          "condition":{"window_min":30,"ran_on":false,"near_m":300,"entry_m":50,"lift_leads":["lift:lift:a2"],"weight2":"entry_50","weight1":"near_300"}},
          {"id":"q2","kind":"new_run","ref":"off","line":[[46.98,10.30],[46.97,10.30]],"text_he":"גלשת עכשיו בדרך שלא מופיעה במפה. זה מסלול מסומן ומטופח?",
          "answers":[{"key":"yes","he":"כן, מסלול מסומן"}],"closes":${NOW + 60_000L},"condition":{"window_min":30,"ran_on":true,"near_m":300,"entry_m":50,"lift_leads":[],"weight2":"ran_on","weight1":null}},
          {"id":"bad"}],
        "t":$NOW}"""

    @Test
    fun readsTheContract() {
        val s = SiteState.parse(json)
        assertEquals("3e67d6a45d39", s.site)
        assertEquals(3, s.version)
        assertEquals(4, s.status.size)
        assertEquals(RefStatus("closed", null, "admin"), s.status["lift:lift:a1"])
        assertEquals(2, s.questions.size)                     // the broken one is left out
        val q = s.questions[0]
        assertEquals("closed", q.kind)
        assertEquals(listOf("yes", "no", "unknown"), q.answers.map { it.key })
        assertEquals(Condition(30, false, 300.0, 50.0, listOf("lift:lift:a2"), "entry_50", "near_300"), q.condition)
        assertEquals(2, s.questions[1].line.size)
        assertEquals(null, s.questions[1].condition.weight1)
        assertTrue(s.questions[1].condition.ranOn)
    }

    @Test
    fun closedRunsAndLiftsAreDrawnClosedAndOnlyThose() {
        val s = SiteState.parse(json)
        val closed = SiteRefs.closedIds(doc, s.status, NOW)
        // run 10's closure ended; an unknown ref is ignored
        assertEquals(setOf("run:1", "lift:a1"), closed)
        val shown = SiteRefs.withClosed(doc, closed)
        assertFalse(shown.runs.first { it.id == "run:1" }.open)
        assertFalse(shown.lifts.first { it.id == "lift:a1" }.open)
        assertTrue(shown.runs.first { it.id == "run:10" }.open)
        assertEquals(doc.runs.count { it.open } - 1, shown.runs.count { it.open })
        assertEquals(doc.lifts.count { it.open } - 1, shown.lifts.count { it.open })
        // nothing closed: the very same document (the map is not rebuilt)
        assertSame(doc, SiteRefs.withClosed(doc, emptySet()))
        assertSame(doc, SiteRefs.withClosed(doc, setOf("run:nope")))
    }

    @Test
    fun theRoutePlannerLeavesOutWhatIsClosed() {
        val s = SiteState.parse(json)
        val closed = SiteRefs.closedIds(doc, s.status, NOW)
        val site = app.skiin.nav.NavSite.build(doc, Ischgl.heights)
        val from = site.target("lift:a1")!!
        val to = site.targets.first { it.kind == app.skiin.nav.TargetKind.FOOD && it.onMap }
        val open = site.planner.plan(from.end, to.end, app.skiin.core.nav.Level.ANY, NOW, app.skiin.core.nav.NavConditions())
        val shut = site.planner.plan(from.end, to.end, app.skiin.core.nav.Level.ANY, NOW, app.skiin.core.nav.NavConditions(closed = closed))
        assertTrue(open.options.isNotEmpty())
        assertTrue(shut.options.all { o -> o.route.legs.none { it.id in closed } })
    }
}
