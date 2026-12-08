package app.gripbridge.interop

import app.gripbridge.remote.GadgetbridgeGesture
import org.junit.Assert.*
import org.junit.Test

class RoutineAssignmentRoutingTest {
    @Test
    fun gadgetbridgeGesturePreservesItsTimestampAndOnlyLaunchesTheSelectedRoutine() {
        val device = DeviceId("watch-integration")
        val single = GadgetbridgeRegistration.input(device, GadgetbridgeGesture.SINGLE, 123)
        val double = GadgetbridgeRegistration.input(device, GadgetbridgeGesture.DOUBLE, 456)
        val launches = mutableListOf<Pair<String, InputEvent>>()
        val outcomes = mutableListOf<RoutineLaunchResult>()
        val blocked = RoutineLaunchResult.Blocked("Camera connection changed.")

        fun route(input: InputEvent, routine: String? = "studio", preview: Boolean = false) =
            RoutineAssignmentRouting.route(input, single.trigger, routine, preview,
                launch = { id, event -> launches += id to event; blocked },
                onLaunch = outcomes::add,
            )

        assertTrue(route(double).isEmpty())
        assertTrue(route(single.copy(trigger = single.trigger.copy(device = DeviceId("other")))).isEmpty())
        assertTrue(route(single, routine = null).isEmpty())
        assertEquals(AssignmentEngine.Outcome.PREVIEW, route(single, preview = true).single().outcome)
        assertTrue(launches.isEmpty())
        assertTrue(outcomes.isEmpty())

        assertEquals(AssignmentEngine.Outcome.DISPATCHED, route(single).single().outcome)
        assertEquals(listOf("studio" to single), launches)
        assertEquals(listOf(blocked), outcomes)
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
