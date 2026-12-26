package app.skiin.group

import app.skiin.group.WalkieRules.Ago
import app.skiin.group.WalkieRules.Release
import app.skiin.group.WalkieRules.Tick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The walkie-talkie's timing against spec 05 and the constants of spec 10. */
class WalkieRulesTest {
    @Test
    fun holdBeforeAskingForTheFloor() {
        assertFalse(WalkieRules.startsRecording(0))
        assertFalse(WalkieRules.startsRecording(299))
        assertTrue(WalkieRules.startsRecording(300))
    }

    @Test
    fun underHalfASecondIsDropped() {
        assertEquals(Release.TooShort, WalkieRules.onRelease(499, 0f))
        assertEquals(Release.Send, WalkieRules.onRelease(500, 0f))
        assertEquals(Release.Send, WalkieRules.onRelease(3_000, 20f))
    }

    @Test
    fun slidingDown80dpCancels() {
        assertFalse(WalkieRules.cancels(79.9f))
        assertTrue(WalkieRules.cancels(80f))
        assertFalse(WalkieRules.cancels(-200f))                    // up is not down
        assertEquals(Release.Cancelled, WalkieRules.onRelease(10_000, 85f))
        assertEquals(Release.Cancelled, WalkieRules.onRelease(200, 85f))
    }

    @Test
    fun warningAt25AndStopAt30() {
        assertEquals(Tick.None, WalkieRules.tick(24_999, warned = false))
        assertEquals(Tick.Warn, WalkieRules.tick(25_000, warned = false))
        assertEquals(Tick.None, WalkieRules.tick(27_000, warned = true))
        assertEquals(Tick.Stop, WalkieRules.tick(30_000, warned = true))
        assertEquals(Tick.Stop, WalkieRules.tick(30_050, warned = false))   // a late tick still stops, not warns
    }

    @Test
    fun theServerIsToldAtMost30Seconds() {
        assertEquals(30_000, WalkieRules.lengthHeader(30_080))
        assertEquals(3_000, WalkieRules.lengthHeader(3_000))
    }

    @Test
    fun threeRetriesWithin30Seconds() {
        assertEquals(0L, WalkieRules.retryAt(0))
        val retries = (1..10).mapNotNull { WalkieRules.retryAt(it) }
        assertEquals(3, retries.size)
        assertTrue(retries.zipWithNext().all { (a, b) -> a < b })
        assertTrue(retries.last() <= 30_000)
        assertNull(WalkieRules.retryAt(4))
    }

    @Test
    fun playsByItselfUpToTwoMinutes() {
        assertTrue(WalkieRules.autoplay(0))
        assertTrue(WalkieRules.autoplay(120_000))
        assertFalse(WalkieRules.autoplay(120_001))
    }

    @Test
    fun aFloorEndsAfter35Seconds() {
        assertTrue(WalkieRules.floorHeld(0))
        assertTrue(WalkieRules.floorHeld(34_999))
        assertFalse(WalkieRules.floorHeld(35_000))
    }

    @Test
    fun clockAndAge() {
        assertEquals("0:03", WalkieRules.clock(2_600))
        assertEquals("0:30", WalkieRules.clock(30_000))
        assertEquals("0:00", WalkieRules.clock(-5))
        assertEquals(Ago.Now, WalkieRules.ago(59_000))
        assertEquals(Ago.Minutes(6), WalkieRules.ago(6 * 60_000L + 10_000))
        assertEquals(Ago.Hours(3), WalkieRules.ago(3 * 3_600_000L + 1))
    }
}
