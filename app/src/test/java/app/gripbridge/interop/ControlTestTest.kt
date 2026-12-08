package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlTestTest {
    private val first = DeviceId("first-controller")
    private val second = DeviceId("second-controller")
    private val button = ControlId("confirm")
    private val firstPress = ControlTest.Selection("Confirm", Trigger(first, button, Gesture.ACTIVATE))
    private val secondPress = ControlTest.Selection("Confirm", Trigger(second, button, Gesture.ACTIVATE))

    @Test fun scopedTestKeepsTheDeviceOfTheDetectedControl() {
        val test = ControlTest<String>()
        test.start(first)

        assertFalse(test.observe("Second · Confirm", second, secondPress))
        assertFalse(test.observe("Second · Confirm", first, secondPress))
        assertFalse(test.observe("Unknown control", null, null))
        assertNull(test.selection)

        assertTrue(test.observe("First · Confirm", first, firstPress))
        assertTrue(test.observe("First · Released", first, null))
        assertFalse(test.observe("Second · Confirm", second, secondPress))
        assertEquals(firstPress, test.selection)
        assertEquals("2. First · Released\n1. First · Confirm", test.feedback)
    }

    @Test fun stoppingKeepsTheResultUntilTheScopedTestIsDismissed() {
        val test = ControlTest<String>()
        test.start(first)
        test.observe("First · Confirm", first, firstPress)

        test.stop(clearResults = false)
        assertFalse(test.listening)
        assertFalse(test.observe("First · Confirm", first, firstPress))
        assertEquals(first, test.target)
        assertEquals(firstPress, test.selection)

        test.stop(clearResults = true)
        assertNull(test.target)
        assertNull(test.selection)
        assertTrue(test.feedback.isEmpty())
    }

    @Test fun aNewTestResetsTheResultAndAnUnscopedTestReceivesEitherDevice() {
        val test = ControlTest<String>()
        test.start(first)
        test.observe("First · Confirm", first, firstPress)

        test.start(null)
        assertNull(test.selection)
        assertTrue(test.observe("Second · Confirm", second, secondPress))
        assertTrue(test.observe("First · Confirm", first, firstPress))
        assertEquals(firstPress, test.selection)
        assertEquals("2. First · Confirm\n1. Second · Confirm", test.feedback)
    }

    @Test fun connectionCutoverClearsResultsButKeepsTheTestScoped() {
        val test = ControlTest<String>()
        test.start(first)
        test.observe("First · Confirm", first, firstPress)

        test.reset()
        assertTrue(test.listening)
        assertEquals(first, test.target)
        assertNull(test.selection)
        assertFalse(test.observe("Second · Confirm", second, secondPress))
        assertTrue(test.observe("First · Confirm", first, firstPress))
        assertEquals("1. First · Confirm", test.feedback)
    }
}
