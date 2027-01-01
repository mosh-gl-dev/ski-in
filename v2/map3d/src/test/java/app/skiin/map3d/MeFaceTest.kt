package app.skiin.map3d

import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * The skier's figure over the 3D map ([MeFace3D]). It used to look at the camera on every frame of the display for
 * as long as the map was open, and to stand one frame behind its ring at every new fix. Now it is drawn again only
 * when the map says its picture changed, at the point the map's own marker is drawn at.
 */
class MeFaceTest {
    private fun camera(): MapCamera {
        val doc = Fixtures.toyDoc
        val c = MapCamera()
        c.setViewport(1080, 2340)
        c.setGround(Ground.around(Fixtures.hills, doc.bounds), doc.bounds)
        c.fit()
        return c
    }

    @Test fun nothingIsDrawnBeforeThereIsGround() {
        assertEquals(0f, meSpot(MapCamera().also { it.setViewport(1080, 2340) }, 0.0, 0.0, DoubleArray(3)), 0f)
    }

    /** The figure and the ring under it ask the same function, which must say what the camera says. */
    @Test fun theSpotIsWhereTheCameraPutsThePointOverTheGround() {
        val c = camera()
        val rnd = Random(3)
        val out = DoubleArray(3)
        val want = DoubleArray(3)
        var plain = 0
        var drawn = 0
        repeat(40) {
            c.beginGesture(540f, 1170f)
            c.gesture(540f + (rnd.nextFloat() - 0.5f) * 300f, 1170f + (rnd.nextFloat() - 0.5f) * 300f, 0.7f + rnd.nextFloat() * 0.6f, (rnd.nextFloat() - 0.5f) * 0.6f)
            c.endGesture()
            repeat(10) {
                val at = c.pick(rnd.nextFloat() * 1080f, rnd.nextFloat() * 2340f) ?: return@repeat
                val alpha = meSpot(c, at[0], at[1], out)
                val z = c.groundHeight(at[0], at[1]) + Map3dRules.ME_HEIGHT_M
                assertTrue(c.project(at[0], at[1], z, want))
                assertEquals(want[0], out[0], 0.0)
                assertEquals(want[1], out[1], 0.0)
                val seen = c.sees(at[0], at[1], z)
                assertEquals(if (seen) 1f else Map3dRules.ME_HIDDEN_ALPHA, alpha, 0f)
                if (seen) plain++
                drawn++
            }
        }
        assertTrue("$drawn points", drawn > 20)
        assertTrue("$plain in plain sight", plain > 0)
        // behind a ridge it is faint, never gone: 0 is kept for "not drawn"
        assertTrue(Map3dRules.ME_HIDDEN_ALPHA > 0f)
    }

    /** What wakes the figure's layer: a count the map bumps, which a draw that read it is told about. */
    @Test fun theControllerCountsChangesAsStateADrawCanObserve() {
        val c = Map3DController()
        val read = ArrayList<Any>()
        val before = Snapshot.observe(readObserver = { read.add(it) }) { c.changes }
        assertEquals("reading the count is a state read", 1, read.size)
        c.changed()
        c.changed()
        assertEquals(before + 2, c.changes)
    }

    /**
     * The defect itself: a loop on the display's frames in the layer of the figure. No unit test can count frames,
     * so the source is asked: the file of the figure must not wait for frames at all.
     */
    @Test fun theFigureDoesNotWaitForFrames() {
        val path = "map3d/src/main/java/app/skiin/map3d/Friends.kt"
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.firstOrNull { it.isFile }
            ?: return // the test runs outside the repo
        val code = file.readText()
        assertFalse(code.contains("withFrameNanos"))
        assertFalse(code.contains("withFrameMillis"))
        assertFalse(code.contains("while (true)"))
    }
}
