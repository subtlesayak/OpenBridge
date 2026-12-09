package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PressGesturesTest {
    private val timing = PressGestures<String>(tapWindowMs = 300, holdMs = 500)
    private val multiple = setOf(Gesture.DOUBLE_PRESS, Gesture.TRIPLE_PRESS)

    @Test fun aSingleOnlyMappingFiresImmediatelyAndReleaseSendsNothing() {
        assertEquals(listOf(activation("key", Gesture.ACTIVATE, 100)), timing.down("key", 100, emptySet()))
        assertNull(timing.up("key", 120))
        assertNull(timing.nextDeadline)
    }

    @Test fun aTriplePressSendsOneGestureWithTheFirstPhysicalTimestamp() {
        assertTrue(timing.down("key", 100, multiple).isEmpty())
        assertNull(timing.up("key", 170))
        assertEquals(470L, timing.nextDeadline)
        assertTrue(timing.down("key", 260, multiple).isEmpty())
        assertNull(timing.up("key", 350))
        assertTrue(timing.down("key", 530, multiple).isEmpty())
        assertEquals(activation("key", Gesture.TRIPLE_PRESS, 100), timing.up("key", 600))
        assertTrue(timing.expire(1_000).isEmpty())
    }

    @Test fun aDoublePressFinishesOnReleaseWhenThereIsNoTripleMapping() {
        val double = setOf(Gesture.DOUBLE_PRESS)
        timing.down("key", 100, double)
        timing.up("key", 150)
        timing.down("key", 300, double)
        assertEquals(activation("key", Gesture.DOUBLE_PRESS, 100), timing.up("key", 340))
    }

    @Test fun expirationAndHoldsKeepSeparateControlsIndependent() {
        timing.down("held", 100, setOf(Gesture.LONG_PRESS))
        timing.down("tap", 200, multiple)
        timing.up("tap", 250)
        assertTrue(timing.expire(549).isEmpty())
        assertEquals(listOf(activation("tap", Gesture.ACTIVATE, 200)), timing.expire(550))
        assertEquals(activation("held", Gesture.LONG_PRESS, 100), timing.up("held", 600))
    }

    @Test fun canceledReleasesAndCutoversDiscardPendingGestures() {
        timing.down("canceled", 100, multiple)
        timing.up("canceled", 150)
        timing.down("canceled", 200, multiple)
        assertNull(timing.up("canceled", 220, canceled = true))
        timing.down("removed", 100, multiple)
        timing.up("removed", 150)
        timing.down("other", 200, multiple)
        timing.up("other", 240)
        timing.clear { it == "removed" }
        assertEquals(listOf(activation("other", Gesture.ACTIVATE, 200)), timing.expire(600))
        assertTrue(timing.expire(1_000).isEmpty())
    }

    @Test fun aLateSecondPressStartsAFreshSequence() {
        timing.down("key", 100, multiple)
        timing.up("key", 150)
        assertEquals(listOf(activation("key", Gesture.ACTIVATE, 100)), timing.down("key", 450, multiple))
        timing.up("key", 500)
        assertEquals(listOf(activation("key", Gesture.ACTIVATE, 450)), timing.expire(800))
    }

    private fun activation(key: String, gesture: Gesture, at: Long) =
        PressGestures.Activation(key, gesture, at)
}
