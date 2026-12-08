package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceActionAdaptersTest {
    @Test
    fun matchingAdapterReceivesInputAndOriginForARegisteredDevice() {
        val trigger = Trigger(DeviceId("input"), ControlId("switch"), Gesture.ACTIVATE)
        val event = InputEvent(trigger, 127)
        val adapter = AdapterId("test-output")
        val ref = DeviceRef(adapter, "local-ref")
        val device = Device(DeviceId("output"), adapter, "Test output", DeviceCapabilities(actions = listOf(
            ActionCapability(ActionId("on"), "Turn on"),
            ActionCapability(ActionId("configured"), "Needs settings", requiresConfiguration = true),
        )))
        val directory = DeviceDirectory(mapOf(ref to device))
        val received = mutableListOf<String>()
        val request = ActionRequest(200)
        val binding = DeviceActionAdapters<String, String>(mapOf(
            adapter to DeviceActionAdapter { resolved, local, action, input, origin, execution, complete ->
                assertEquals(device, resolved)
                assertEquals(ref, local)
                assertEquals(event, input)
                assertEquals("physical", origin)
                assertEquals(ActionId("on"), action)
                assertEquals(request, execution)
                complete("confirmed")
            },
        ))
        val actions = listOf(Action(device.id, ActionId("on")), Action(device.id, ActionId("configured")))
        val result = AssignmentEngine<String> { binding.endpoint(directory, it, "physical") { request } }
            .route(event, listOf(Assignment(trigger, actions))) { _, receipt -> received += receipt }

        assertEquals(listOf(AssignmentEngine.Outcome.DISPATCHED, AssignmentEngine.Outcome.UNSUPPORTED), result.map { it.outcome })
        assertEquals(listOf("confirmed"), received)
        assertNull(binding.endpoint(directory, DeviceId("missing"), "physical") { request })
        assertNull(DeviceActionAdapters<String, String>(emptyMap()).endpoint(directory, device.id, "physical") { request })
    }
}
