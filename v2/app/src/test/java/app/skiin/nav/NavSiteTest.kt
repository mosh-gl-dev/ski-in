package app.skiin.nav

import app.skiin.core.nav.Level
import app.skiin.core.nav.OptionKind
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map3d.MapRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The plan screen's side of navigation, on the map of Ischgl that the app ships (read from the assets folder). */
class NavSiteTest {
    private val maps = File("src/main/assets/maps")
    private val doc = SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText())
    private val heights = Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText())
    private val site = NavSite.build(doc, heights)
    private val now = 1_766_000_000_000L

    @Test
    fun everyOpenLiftAndEveryPlaceIsInTheList() {
        val lifts = site.targets.filter { it.kind == TargetKind.LIFT }
        assertEquals(doc.lifts.count { it.open && site.planner.endOfLift(it.id) != null }, lifts.size)
        assertTrue(lifts.size >= 40)
        assertEquals(doc.places.size, site.targets.count { it.kind != TargetKind.LIFT })
        // lifts first and in the order of their codes: A1 before A2 before B1
        val signs = lifts.mapNotNull { it.sign }
        assertEquals(signs.sortedWith(compareBy({ it.length }, { it })), signs)
        assertEquals("A1", lifts.first().sign)
        // a lift without a code comes after every lift that has one
        assertTrue(lifts.indexOfFirst { it.sign == null }.let { it < 0 || it > lifts.indexOfLast { l -> l.sign != null } })
        assertTrue(site.targets.indexOfFirst { it.kind == TargetKind.FOOD } > site.targets.indexOfLast { it.kind == TargetKind.LIFT })
        File("build").mkdirs()
        File("build/nav-site-report.txt").writeText(
            "targets ${site.targets.size}: lifts ${lifts.size}, places ${site.targets.size - lifts.size}, " +
                "places off the map ${site.targets.count { !it.onMap }}\n",
        )
    }

    @Test
    fun aPlannedWayIsDrawnLegByLegAndEndsAtTheDestination() {
        val from = site.target("lift:a1")!!
        var drawn = 0
        var report = ""
        for (to in site.targets.filter { it.onMap && it.id != from.id }) {
            val plan = site.planner.plan(from.end, to.end, Level.ANY, now)
            val option = plan.options.firstOrNull() ?: continue
            val route = option.route
            val map: MapRoute = NavDraw.of(route)
            // one line per leg, and one more for every walked way that has a line
            val walked = route.legs.count { it.approach.size >= 4 } + if (route.finish.size >= 4) 1 else 0
            assertEquals(route.legs.count { it.points.size >= 4 } + walked, map.lines.size)
            assertEquals(walked, map.lines.count { it.dashed })
            assertEquals(to.end.e.toDouble(), map.endE, 0.0)
            assertEquals(to.end.n.toDouble(), map.endN, 0.0)
            // every stretch has a point at least every 20 m for the 3D view, and starts and ends where the leg does
            for (l in map.lines) {
                val dense = MapRoute.densify(l.xy, 20f)
                assertEquals(l.xy[0].toDouble(), dense[0], 0.0)
                assertEquals(l.xy[l.xy.size - 1].toDouble(), dense[dense.size - 1], 0.0)
                for (i in 2 until dense.size step 2) {
                    assertTrue(Math.hypot(dense[i] - dense[i - 2], dense[i + 1] - dense[i - 1]) <= 20.0001)
                }
            }
            assertTrue(map.bounds[0] <= map.endE && map.endE <= map.bounds[2])
            drawn++
            if (drawn <= 3) report += "A1 -> ${to.id}: ${route.legs.joinToString(" ") { it.sign.ifEmpty { "?" } }} = ${route.totalMinutes} min\n"
        }
        assertTrue("routes drawn: $drawn", drawn >= 60)
        File("build/nav-site-report.txt").appendText("routes drawn from A1: $drawn\n$report")
    }

    @Test
    fun theShownWaySurvivesANewMapAndGoesAwayWithItsDestination() {
        val model = NavModel()
        model.use(site, now)
        model.from = site.target("lift:a1")
        model.to = site.targets.first { it.kind == TargetKind.FOOD && it.onMap }
        val plan = site.planner.plan(model.from!!.end, model.to!!.end, model.level, now)
        val option = plan.options.first()
        // the easiest is the open card until another one is opened; a card that cannot open never is
        assertSame(option, model.openOption(plan))
        model.opened = OptionKind.FEWEST_LIFTS
        assertTrue(model.openOption(plan)!!.let { it.canOpen && (OptionKind.FEWEST_LIFTS in it.kinds || it === option) })
        assertNull(model.openOption(null))
        model.show(option)
        assertSame(option.route, model.shown)

        // the quick edit loop gave the same map again: the ends are found by id and the way is planned again
        val again = NavSite.build(SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText()), heights)
        model.use(again, now)
        assertSame(again.target("lift:a1"), model.from)
        assertNotNull(model.shown)
        assertEquals(option.route.signature, model.shown!!.signature)
        assertEquals(OptionKind.EASIEST, option.kinds.first())

        // a map without the destination: nothing is drawn any more
        val text = File(maps, "3e67d6a45d39.doc.json").readText()
        val cut = NavSite.build(SiteDocParser.parse(text.replace("\"" + model.to!!.id + "\"", "\"place:renamed-by-test\"")), heights)
        model.use(cut, now)
        assertNull(model.to)
        assertNull(model.shown)
    }

    @Test
    fun startAndDestinationChangePlacesOnlyBetweenTwoChosenPoints() {
        val model = NavModel()
        model.use(site, now)
        val a = site.target("lift:a1")!!
        val b = site.targets.first { it.kind == TargetKind.FOOD && it.onMap }
        model.to = b
        model.swap() // from is my position: nothing changes
        assertNull(model.from)
        assertSame(b, model.to)
        model.from = a
        model.swap()
        assertSame(b, model.from)
        assertSame(a, model.to)
    }
}
