package app.gripbridge.interop

import org.junit.Assert.*
import org.junit.Test

class DeviceAssignmentsTest {
    @Test
    fun catalogUsesReportedCapabilitiesAndKeepsLocalAssignmentsScopedToTheTrigger() {
        val camera = Device(DeviceId("camera"), AdapterId("fixture-output"), "Camera", DeviceCapabilities(actions = listOf(
            ActionCapability(ActionId("camera.photo"), "Photo"),
            ActionCapability(ActionId("camera.preset"), "Preset", requiresConfiguration = true),
        )))
        val watch = Device(DeviceId("watch"), AdapterId("fixture-input"), "Watch", DeviceCapabilities(controls = listOf(
            Control(ControlId("button"), "Button", setOf(Gesture.ACTIVATE, Gesture.LONG_PRESS)),
        )))
        val actions = DeviceAssignments.endpoints(listOf(camera, watch))
        assertEquals(listOf(ActionId("camera.photo")), actions.getValue(camera).map { it.id })
        val triggers = DeviceAssignments.triggers(watch).map { it.second }
        val single = triggers.first { it.gesture == Gesture.ACTIVATE }
        val hold = triggers.first { it.gesture == Gesture.LONG_PRESS }
        val target = Action(camera.id, actions.getValue(camera).single().id)
        val saved = mapOf(DeviceAssignments.key(hold) to DeviceAssignments.encode(listOf(target)))
        assertEquals(listOf(target), DeviceAssignments.decode(saved[DeviceAssignments.key(hold)]))
        assertTrue(DeviceAssignments.decode(saved[DeviceAssignments.key(single)]).isEmpty())
        assertEquals(watch.id, DeviceAssignments.source(DeviceAssignments.localKeys(saved).single()))
        assertTrue(DeviceAssignments.decode("camera|action|unexpected").isEmpty())
    }

    @Test
    fun versionTwoReplacesLegacyAndKeepsDistinctOutputsInOrder() {
        val trigger = Trigger(DeviceId("input"), ControlId("button"), Gesture.ACTIVATE)
        val first = Action(DeviceId("camera"), ActionId("photo"))
        val second = Action(DeviceId("phone"), ActionId("pause"))
        val oldKey = DeviceAssignments.legacyKey(trigger)
        val newKey = DeviceAssignments.key(trigger)
        val old = mapOf(oldKey to "camera|photo")
        val next = old + (newKey to DeviceAssignments.encode(listOf(first, second)))
        assertEquals(setOf(oldKey), DeviceAssignments.localKeys(old))
        assertEquals(listOf(first), DeviceAssignments.decode(old.getValue(oldKey)))
        assertEquals(setOf(newKey), DeviceAssignments.localKeys(next))
        assertEquals(listOf(first, second), DeviceAssignments.decode(next.getValue(newKey)))
        assertTrue(DeviceAssignments.decode(DeviceAssignments.encode(listOf(first, first.copy(id = second.id)))).isEmpty())
    }
}
