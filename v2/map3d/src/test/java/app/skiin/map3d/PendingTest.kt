package app.skiin.map3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** The dashed marks of my own waiting proposals (spec 11, "דבר אל המפה"). */
class PendingTest {
    @Test fun aLongLineFollowsTheGroundAndKeepsItsEnds() {
        val overlay = PendingOverlay(listOf(PendingShape(listOf(intArrayOf(0, 0, 300, 400)), 150.0, 200.0)), "ממתין לאישור")
        val line = overlay.dense.single().single()
        assertEquals(0.0, line[0], 0.0)
        assertEquals(0.0, line[1], 0.0)
        assertEquals(300.0, line[line.size - 2], 1e-9)
        assertEquals(400.0, line[line.size - 1], 1e-9)
        var i = 2
        while (i + 1 < line.size) {
            val step = hypot(line[i] - line[i - 2], line[i + 1] - line[i - 1])
            assertTrue("a point every ${Map3dRules.ROUTE_STEP_M} m at least, got $step", step <= Map3dRules.ROUTE_STEP_M + 1e-6)
            i += 2
        }
    }

    @Test fun aPointObjectHasNoLineButARing() {
        val shape = PendingShape(emptyList(), 10.0, 20.0, point = true, pointE = 10.0, pointN = 20.0)
        val overlay = PendingOverlay(listOf(shape), "ממתין לאישור")
        assertTrue(overlay.dense.single().isEmpty())
        assertTrue(overlay.shapes.single().point)
    }

    @Test fun theMarkIsThinnerThanARouteSoTheRouteReadsOverIt() {
        assertTrue(Map3dRules.PENDING_CORE_DP < Map3dRules.ROUTE_CORE_DP)
        assertTrue(Map3dRules.PENDING_EDGE_DP > Map3dRules.PENDING_CORE_DP)
    }
}
