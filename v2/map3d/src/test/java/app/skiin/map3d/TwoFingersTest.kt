package app.skiin.map3d

import org.junit.Assert.assertEquals
import org.junit.Test

class TwoFingersTest {
    private val slop = 26f

    private fun kind(ax: Float, ay: Float, bx: Float, by: Float): TwoFingers.Kind {
        val t = TwoFingers(slop)
        t.begin(300f, 1000f, 700f, 1000f)
        return t.update(300f + ax, 1000f + ay, 700f + bx, 1000f + by)
    }

    @Test fun bothFingersUpOrDownTogetherIsATilt() {
        assertEquals(TwoFingers.Kind.TILT, kind(0f, -40f, 3f, -38f))
        assertEquals(TwoFingers.Kind.TILT, kind(-5f, 60f, 4f, 45f))
    }

    @Test fun everythingElseIsAPinch() {
        assertEquals(TwoFingers.Kind.PINCH, kind(-40f, 0f, 40f, 0f))    // apart
        assertEquals(TwoFingers.Kind.PINCH, kind(0f, -40f, 0f, 40f))    // round each other
        assertEquals(TwoFingers.Kind.PINCH, kind(40f, 0f, 40f, 0f))     // sideways together: moves the map
        assertEquals(TwoFingers.Kind.PINCH, kind(30f, -40f, 30f, -40f)) // diagonal: moves the map
        assertEquals(TwoFingers.Kind.PINCH, kind(0f, -40f, 0f, -2f))    // one finger only
    }

    @Test fun decidedOnceAndOnlyAfterTheSlop() {
        val t = TwoFingers(slop)
        assertEquals(TwoFingers.Kind.PINCH, t.kind) // before two fingers are down
        t.begin(300f, 1000f, 700f, 1000f)
        assertEquals(TwoFingers.Kind.UNDECIDED, t.update(300f, 990f, 700f, 992f))
        assertEquals(TwoFingers.Kind.UNDECIDED, t.update(Float.NaN, 990f, 700f, 992f))
        assertEquals(TwoFingers.Kind.TILT, t.update(300f, 960f, 700f, 965f))
        // it stays a tilt whatever the fingers do next, until they leave the glass
        assertEquals(TwoFingers.Kind.TILT, t.update(100f, 960f, 900f, 965f))
        t.end()
        assertEquals(TwoFingers.Kind.PINCH, t.kind)
        t.begin(300f, 1000f, 700f, 1000f)
        assertEquals(TwoFingers.Kind.PINCH, t.update(250f, 1000f, 750f, 1000f))
        assertEquals(TwoFingers.Kind.PINCH, t.update(250f, 900f, 750f, 900f))
    }
}
