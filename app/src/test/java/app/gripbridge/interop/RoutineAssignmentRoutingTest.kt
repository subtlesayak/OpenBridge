package app.gripbridge.interop

import app.gripbridge.remote.GadgetbridgeGesture
import org.junit.Assert.*
import org.junit.Test

class RoutineAssignmentRoutingTest {
    @Test
    fun gadgetbridgeGesturePreservesItsTimestampAndOnlyLaunchesTheSelectedRoutine() {
        val registration = RoutineAssignmentRouting.registration(listOf("studio" to "Studio", "other" to "Other routine"))
        val routineDevice = Device(DeviceId("routines"), registration.ref.adapter, registration.label,
            registration.capabilities, listed = registration.listed)
        val directory = DeviceDirectory(mapOf(registration.ref to routineDevice))
        val watch = DeviceId("watch-integration")
        val single = GadgetbridgeRegistration.input(watch, GadgetbridgeGesture.SINGLE, 123)
        val double = GadgetbridgeRegistration.input(watch, GadgetbridgeGesture.DOUBLE, 456)
        val launches = mutableListOf<Pair<ActionId, InputEvent>>()
        val blocked = ActionReceipt.failed("Camera connection changed.")
        val outcomes = mutableListOf<ActionReceipt>()
        val selected = RoutineAssignmentRouting.actionId("studio")
        val adapter = DeviceAdapter<Unit, ActionReceipt>(registration.ref.adapter, { listOf(registration) }) {
                _, _, action, input, _, _, complete ->
            launches += action to input
            complete(blocked)
        }
        val adapters = DeviceAdapters(listOf(adapter))
        val engine = AssignmentEngine<ActionReceipt> { id -> adapters.endpoint(directory, id, Unit) { ActionRequest(100) } }
        val assignment = Assignment(single.trigger, listOf(Action(routineDevice.id, selected)))

        fun route(input: InputEvent, preview: Boolean = false) =
            engine.route(input, listOf(assignment), preview) { _, result -> outcomes += result }

        assertTrue(route(double).isEmpty())
        assertTrue(route(single.copy(trigger = single.trigger.copy(device = DeviceId("other")))).isEmpty())
        assertEquals(AssignmentEngine.Outcome.PREVIEW, route(single, preview = true).single().outcome)
        assertTrue(launches.isEmpty())
        assertTrue(outcomes.isEmpty())

        assertEquals(AssignmentEngine.Outcome.DISPATCHED, route(single).single().outcome)
        assertEquals(listOf(selected to single), launches)
        assertEquals(listOf(blocked), outcomes)
    }

    @Test
    fun manualRoutineTriggersAreAvailableToHistoryWithoutAppearingAsAddedInputs() {
        val registration = RoutineAssignmentRouting.registration(listOf("studio" to "Studio"))
        val device = Device(DeviceId("routines"), registration.ref.adapter, registration.label,
            registration.capabilities, listed = registration.listed)
        val directory = DeviceDirectory(mapOf(registration.ref to device))
        assertTrue(directory.listed(DeviceRole.INPUT).isEmpty())
        for (control in RoutineStartControl.entries) {
            val event = RoutineAssignmentRouting.startInput(device.id, control, 456L)
            assertEquals(456L, event.receivedAtNanos)
            assertEquals(control.label, DeviceAssignments.control(device, event.trigger)?.label)
        }
    }

    @Test
    fun gadgetbridgeAdvertisesTheSameGesturesItNormalizes() {
        val device = DeviceId("watch-integration")
        val control = checkNotNull(GadgetbridgeRegistration.saved(enabled = true, configured = true))
            .capabilities.controls.single()
        val triggers = GadgetbridgeGesture.entries.map { GadgetbridgeRegistration.input(device, it, 5).trigger }
        assertTrue(triggers.all { it.control == control.id && it.device == device })
        assertEquals(GadgetbridgeGesture.entries.size, triggers.distinct().size)
        assertEquals(control.gestures, triggers.map { it.gesture }.toSet())
    }
}
