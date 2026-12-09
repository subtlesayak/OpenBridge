package app.gripbridge.interop

import app.gripbridge.core.MappingAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssignmentEngineTest {
    @Test
    fun aCapabilityLookupFailureLeavesOtherEndpointsEligible() {
        val trigger = Trigger(DeviceId("input"), ControlId("button"), Gesture.ACTIVATE)
        val denied = Action(DeviceId("denied"), ActionId("photo"))
        val reachable = Action(DeviceId("player"), ActionId("pause"))
        val delivered = mutableListOf<Action>()
        val engine = AssignmentEngine<String> { id ->
            if (id == denied.device) throw SecurityException("Access revoked")
            object : ActionEndpoint<String> {
                override val actions = setOf(reachable.id)
                override fun execute(action: ActionId, input: InputEvent, onReceipt: (String) -> Unit) {
                    onReceipt("sent")
                }
            }
        }
        val decisions = engine.route(InputEvent(trigger, 8), listOf(Assignment(trigger, listOf(denied, reachable))),
            isolateDispatchFailures = true) { action, _ -> delivered += action }
        assertEquals(listOf(AssignmentEngine.Outcome.DISPATCH_FAILED, AssignmentEngine.Outcome.DISPATCHED), decisions.map { it.outcome })
        assertEquals(listOf(reachable), delivered)
    }

    @Test
    fun previewDoesNotExecuteAndUnavailableTargetDoesNotBlockAnotherTarget() {
        val trigger = Trigger(DeviceId("input"), ControlId("button"), Gesture.ACTIVATE)
        val input = InputEvent(trigger, 17)
        val missing = DeviceId("offline")
        val online = DeviceId("online")
        val supported = ActionId("play")
        val rejected = Action(online, ActionId("seek"))
        val selected = Action(online, supported)
        val received = mutableListOf<Pair<Action, String>>()
        var executeCount = 0
        val endpoint = object : ActionEndpoint<String> {
            override val actions = setOf(supported)

            override fun execute(action: ActionId, input: InputEvent, onReceipt: (String) -> Unit) {
                assertEquals(supported, action)
                assertEquals(trigger, input.trigger)
                assertEquals(17L, input.receivedAtNanos)
                executeCount++
                onReceipt("sent")
            }
        }
        val engine = AssignmentEngine<String> { if (it == online) endpoint else null }
        val assignments = listOf(
            Assignment(trigger.copy(control = ControlId("other")), listOf(selected)),
            Assignment(trigger, listOf(Action(missing, supported), rejected, selected, selected)),
        )

        val preview = engine.route(input, assignments, preview = true) { action, receipt ->
            received.add(action to receipt)
        }
        assertEquals(
            listOf(AssignmentEngine.Outcome.UNAVAILABLE, AssignmentEngine.Outcome.UNSUPPORTED, AssignmentEngine.Outcome.PREVIEW),
            preview.map { it.outcome },
        )
        assertEquals(0, executeCount)
        assertEquals(emptyList<Pair<Action, String>>(), received)

        val live = engine.route(input, assignments) { action, receipt -> received.add(action to receipt) }
        assertEquals(AssignmentEngine.Outcome.DISPATCHED, live.last().outcome)
        assertEquals(1, executeCount)
        assertEquals(listOf(selected to "sent"), received)
    }

    @Test
    fun djiExplicitAndModeAwareShuttersKeepDistinctCapabilitiesAndReceipts() {
        val photo = checkNotNull(DjiAssignmentRouting.actionId(MappingAction.CAPTURE_PHOTO))
        val shutter = checkNotNull(DjiAssignmentRouting.actionId(MappingAction.CAPTURE_PHOTO, modeAware = true))
        assertEquals(CameraOperation.PHOTO.action, photo)
        assertEquals(MappingAction.CAPTURE_PHOTO, DjiAssignmentRouting.mapping(shutter))
        assertEquals(2, DjiAssignmentRouting.capabilities.actions.count { it.id in setOf(photo, shutter) })
        assertTrue(DjiAssignmentRouting.isModeAware(shutter))
        assertFalse(DjiAssignmentRouting.observesCompletion(shutter, inVideoMode = false))
        assertTrue(DjiAssignmentRouting.observesCompletion(shutter, inVideoMode = true))
        assertFalse(DjiAssignmentRouting.observesCompletion(photo, inVideoMode = false))
        assertNull(DjiAssignmentRouting.actionId(MappingAction.UNASSIGNED))
    }
}
