package app.gripbridge.interop

import app.gripbridge.interop.DeviceInputRouter.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceInputRouterTest {
    private val adapter = AdapterId("input-fixture")
    private val control = Control(ControlId("switch"), "Switch", setOf(Gesture.ACTIVATE, Gesture.LONG_PRESS))
    private val first = Device(DeviceId("first"), adapter, "First device", DeviceCapabilities(controls = listOf(control)))
    private val second = first.copy(id = DeviceId("second"), label = "Second device")
    private val output = Action(DeviceId("output"), ActionId("change"))
    private val test = ControlTest<String>()
    private val devices = mutableMapOf(first.id to first, second.id to second)
    private val dispatched = mutableListOf<Trigger>()
    private val lookup = mutableListOf<Trigger>()
    private var mapped = true
    private val router = DeviceInputRouter(test, devices::get, { trigger ->
        lookup += trigger
        if (mapped) listOf(output) else emptyList()
    }) { device, observed, gesture ->
        InputObservation("${device.label} · ${observed.label} · ${gesture.label}", observed.label)
    }

    private fun event(device: Device = first, gesture: Gesture = Gesture.ACTIVATE, time: Long = 100) =
        InputEvent(Trigger(device.id, control.id, gesture), time)

    private fun dispatch(input: InputEvent, actions: List<Action>) {
        assertEquals(listOf(output), actions)
        dispatched += input.trigger
    }

    @Test fun scopedTestConsumesEventsFromEveryDeviceAndOnlySelectsTheMatchingControl() {
        test.start(first.id)
        assertEquals(Outcome.TEST_BLOCKED, router.route(event(second), dispatch = ::dispatch))
        assertNull(test.selection)
        val hold = event(gesture = Gesture.LONG_PRESS)
        assertEquals(Outcome.SELECTED, router.route(hold, dispatch = ::dispatch))
        assertEquals(hold.trigger, test.selection?.trigger)
        assertEquals("1. First device · Switch · Long press", test.feedback)
        assertEquals(Outcome.TEST_BLOCKED,
            router.route(null, InputObservation("Other release", null, second.id), dispatch = null))
        assertEquals(Outcome.OBSERVED,
            router.route(hold, InputObservation("Release", null, second.id), dispatch = null))
        assertEquals(hold.trigger, test.selection?.trigger)
        assertEquals("2. Release\n1. First device · Switch · Long press", test.feedback)
        assertTrue(lookup.isEmpty())
        assertTrue(dispatched.isEmpty())
    }

    @Test fun unregisteredControlsCanBeObservedWithoutExecutingTheirLegacyMapping() {
        test.start(null)
        val note = InputObservation("Unregistered controller · Press", "Press")
        assertEquals(Outcome.SELECTED, router.route(null, note, dispatch = ::dispatch))
        assertNull(test.selection?.trigger)
        assertTrue(lookup.isEmpty())
        assertTrue(dispatched.isEmpty())
        test.stop(clearResults = true)
        assertEquals(Outcome.NO_ASSIGNMENT, router.route(null, note, dispatch = ::dispatch))
    }

    @Test fun staleAndReplayedActivationsAreConsumedAndIndependentControlsStillRoute() {
        router.cutOver(100L)
        assertEquals(Outcome.STALE, router.route(event(), dispatch = ::dispatch))
        val press = event(time = 125)
        val hold = event(gesture = Gesture.LONG_PRESS, time = 125)
        val other = event(device = second, time = 125)
        for (input in listOf(press, hold, other)) {
            assertEquals(Outcome.ROUTED, router.route(input, dispatch = ::dispatch))
            assertEquals(Outcome.REPLAY, router.route(input, dispatch = ::dispatch))
        }
        assertEquals(Outcome.REPLAY, router.route(event(time = 120), dispatch = ::dispatch))
        router.cutOver(130L)
        assertEquals(Outcome.STALE, router.route(press, dispatch = ::dispatch))
        assertEquals(Outcome.ROUTED, router.route(event(time = 131), dispatch = ::dispatch))
        assertEquals(listOf(press.trigger, hold.trigger, other.trigger, press.trigger), dispatched)
    }

    @Test fun savedBindingsCannotDispatchForDisabledMissingOrUnsupportedControls() {
        val input = event()
        devices[first.id] = first.copy(enabled = false)
        assertEquals(Outcome.UNAVAILABLE, router.route(input, dispatch = ::dispatch))
        devices.remove(first.id)
        assertEquals(Outcome.UNAVAILABLE, router.route(input, dispatch = ::dispatch))
        devices[first.id] = first
        assertEquals(Outcome.UNAVAILABLE, router.route(event(gesture = Gesture.DOUBLE_PRESS), dispatch = ::dispatch))
        assertTrue(dispatched.isEmpty())
        mapped = false
        assertEquals(Outcome.NO_ASSIGNMENT, router.route(input, dispatch = ::dispatch))
        mapped = true
        assertEquals(Outcome.NO_ASSIGNMENT, router.route(input, dispatch = null))
        assertEquals(Outcome.ROUTED, router.route(input, dispatch = ::dispatch))
    }
}
