package app.gripbridge.interop

import org.junit.Assert.*
import org.junit.Test

class AssignmentProgressTest {
    @Test
    fun aFailedEndpointDoesNotHoldUpAnotherAndDuplicateReceiptsAreIgnored() {
        val trigger = Trigger(DeviceId("input"), ControlId("button"), Gesture.ACTIVATE)
        val first = Action(DeviceId("camera"), ActionId("photo"))
        val second = Action(DeviceId("phone"), ActionId("pause"))
        val progress = AssignmentProgress(listOf(first, second)) { it: String -> it == "sent" }
        val updates = mutableListOf<AssignmentProgress.Update<String>>()
        val engine = AssignmentEngine<String> { device ->
            object : ActionEndpoint<String> {
                override val actions = setOf(first.id, second.id)
                override fun execute(action: ActionId, input: InputEvent, onReceipt: (String) -> Unit) {
                    if (device == first.device) throw SecurityException("Permission ended")
                    onReceipt("sent")
                    onReceipt("duplicate")
                }
            }
        }
        val decisions = engine.route(InputEvent(trigger, 10), listOf(Assignment(trigger, listOf(first, second))),
            isolateDispatchFailures = true) { action, state -> progress.record(action, state)?.let(updates::add) }
        assertEquals(listOf(AssignmentEngine.Outcome.DISPATCH_FAILED, AssignmentEngine.Outcome.DISPATCHED), decisions.map { it.outcome })
        assertEquals(1, updates.size)
        assertTrue(updates.single().firstSuccess)
        assertEquals(listOf(first to null, second to "sent"), updates.single().results)
        val completed = checkNotNull(progress.record(first, "failed"))
        assertFalse(completed.firstSuccess)
        assertEquals(listOf(first to "failed", second to "sent"), completed.results)
    }
}
