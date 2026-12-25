package app.skiin.onboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The states of the permission step, as spec 02 ("הרשאות") lists them. */
class PermFlowTest {
    private val all = Perm.entries.toSet()

    @Test
    fun freshInstallStartsAtPreciseLocation() {
        val s = PermState()
        assertEquals(Perm.Fine, s.current)
        assertEquals(PermTag.Now, s.tag(Perm.Fine))
        assertEquals(listOf(PermTag.Waiting, PermTag.Waiting, PermTag.Waiting), listOf(Perm.Always, Perm.Notify, Perm.Battery).map(s::tag))
        assertFalse(s.complete)
    }

    @Test
    fun theDesignedState() {
        val s = PermState(granted = setOf(Perm.Fine))
        assertEquals(PermTag.Granted, s.tag(Perm.Fine))
        assertEquals(Perm.Always, s.current)
        assertEquals(PermTag.Now, s.tag(Perm.Always))
    }

    @Test
    fun allGrantedHasNoCurrentCard() {
        val s = PermState(granted = all)
        assertNull(s.current)
        assertTrue(s.complete)
        assertTrue(s.missing.isEmpty())
    }

    @Test
    fun refusedOnceStaysCurrentAndCanBeSkipped() {
        val s = PermState(refused = setOf(Perm.Fine))
        assertEquals(Perm.Fine, s.current)
        assertEquals(PermTag.Refused, s.tag(Perm.Fine))
        assertTrue(s.canSkip(Perm.Fine))
        assertFalse(s.needsSettings(Perm.Fine))
    }

    @Test
    fun refusedForGoodOpensSettings() {
        val s = PermState(refused = setOf(Perm.Notify), blocked = setOf(Perm.Notify), granted = setOf(Perm.Fine, Perm.Always))
        assertEquals(Perm.Notify, s.current)
        assertTrue(s.needsSettings(Perm.Notify))
    }

    @Test
    fun approximateOnlyIsNotGranted() {
        val s = PermState(coarseOnly = true)
        assertEquals(PermTag.Refused, s.tag(Perm.Fine))
        assertEquals(Perm.Fine, s.current)
    }

    @Test
    fun withoutPreciseLocationAlwaysWaitsButTheRestCanBeAsked() {
        val s = PermState(refused = setOf(Perm.Fine), skipped = setOf(Perm.Fine))
        assertEquals(PermTag.Refused, s.tag(Perm.Fine))
        assertEquals(PermTag.Waiting, s.tag(Perm.Always))
        assertFalse(s.askable(Perm.Always))
        assertEquals(Perm.Notify, s.current)
        assertTrue(s.canReopen(Perm.Fine))
        assertFalse(s.canReopen(Perm.Always))
    }

    @Test
    fun skippingMovesOnAndReopeningComesBack() {
        val skipped = PermState(granted = setOf(Perm.Fine), refused = setOf(Perm.Always), skipped = setOf(Perm.Always))
        assertEquals(Perm.Notify, skipped.current)
        assertEquals(PermTag.Refused, skipped.tag(Perm.Always))
        val reopened = skipped.copy(skipped = emptySet())
        assertEquals(Perm.Always, reopened.current)
    }

    @Test
    fun onlyBatteryMissingIsTheOnlyLineOfTheWindow() {
        assertEquals(listOf(Perm.Battery), PermState(granted = all - Perm.Battery).missing)
    }

    @Test
    fun atMostOneCurrentCardInEveryCombination() {
        val sets = (0 until 16).map { bits -> Perm.entries.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet() }
        for (g in sets) for (k in sets) {
            val s = PermState(granted = g, skipped = k - g)
            assertEquals(Perm.entries.count { it == s.current }, Perm.entries.count { s.tag(it) == PermTag.Now })
            for (p in g) assertEquals(PermTag.Granted, s.tag(p))
        }
    }

    @Test
    fun aRefusedCardThatOnlyWaitsItsTurnIsNotTappable() {
        // notifications were refused once, then precise location was taken away: the first card is current again
        val s = PermState(refused = setOf(Perm.Notify))
        assertEquals(Perm.Fine, s.current)
        assertEquals(PermTag.Refused, s.tag(Perm.Notify))
        assertFalse(s.canReopen(Perm.Notify))
    }

    /** Every combination of granted, skipped, refused, blocked and approximate-only: 16 * 16 * 16 * 16 * 2 states. */
    @Test
    fun theRulesOfTheCardsHoldInEveryState() {
        val sets = (0 until 16).map { bits -> Perm.entries.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet() }
        var states = 0
        for (g in sets) for (k in sets) for (r in sets) for (b in sets) for (coarse in listOf(false, true)) {
            if (coarse && Perm.Fine in g) continue
            // the route never hands over a granted permission as refused, skipped or blocked
            val s = PermState(g, coarse, r - g, k - g, b - g)
            states++
            val cur = s.current
            if (cur != null) {
                assertTrue(cur !in s.granted && cur !in s.skipped && s.askable(cur))
                // nothing that could be asked stands before the current card
                for (p in Perm.entries.takeWhile { it != cur }) assertTrue(p in s.granted || p in s.skipped || !s.askable(p))
            }
            assertEquals(Perm.entries.filter { it !in g }, s.missing)
            assertEquals(g.size == 4, s.complete)
            if (s.complete) assertNull(cur)
            for (p in Perm.entries) {
                val tag = s.tag(p)
                assertEquals(p in g, tag == PermTag.Granted)
                if (tag == PermTag.Now) assertEquals(cur, p)
                // "all the time" waits, and cannot be asked, skipped or reopened, until precise location is given
                if (p == Perm.Always && Perm.Fine !in g && p !in g) {
                    assertEquals(PermTag.Waiting, tag)
                    assertFalse(p == cur || s.canSkip(p) || s.canReopen(p))
                }
                // skipping is offered only on the current card and only after a refusal
                if (s.canSkip(p)) assertTrue(p == cur && (p in s.refused || (p == Perm.Fine && coarse)))
                // a tap on a reopenable card really makes it the next to be asked: it was skipped, and is not current
                if (s.canReopen(p)) {
                    assertTrue(p in s.skipped && p != cur)
                    val after = s.copy(skipped = s.skipped - p)
                    assertTrue(after.current == p || Perm.entries.indexOf(after.current) < Perm.entries.indexOf(p))
                }
                // every skipped card that can be asked shows "לא אושר" and can be brought back
                if (p in s.skipped && s.askable(p)) assertTrue(tag == PermTag.Refused && s.canReopen(p))
                if (s.needsSettings(p)) assertTrue(p !in g)
                // approximate only: the first card is never shown as merely waiting or as a first ask
                if (p == Perm.Fine && coarse) assertEquals(PermTag.Refused, tag)
            }
        }
        assertEquals(16 * 16 * 16 * 16 * 2 - 8 * 16 * 16 * 16, states)
    }
}
