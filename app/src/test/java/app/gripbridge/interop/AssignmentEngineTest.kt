package app.gripbridge.interop

import app.gripbridge.core.MappingAction
import app.gripbridge.core.SonyKey
import app.gripbridge.core.TargetDelivery
import org.junit.Assert.assertEquals
import org.junit.Test
import org.avmedia.gshockapi.io.IO.WatchButton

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
    fun gripMovieUsesNormalizedActivationAndForwardsCameraReceipt() {
        val acknowledged = TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Recording started")
        val received = mutableListOf<TargetDelivery>()
        var finish: ((TargetDelivery) -> Unit)? = null

        val outcome = DjiAssignmentRouting.dispatch(
            LegacyInputEvents.gripInput(DeviceId("grip"), SonyKey.MOVIE, 91),
            MappingAction.TOGGLE_RECORDING, false, DeviceId("camera"),
            send = { mapping, modeAware, event, onReceipt ->
                assertEquals(MappingAction.TOGGLE_RECORDING, mapping)
                assertEquals(false, modeAware)
                assertEquals(Gesture.ACTIVATE, event.trigger.gesture)
                assertEquals(ControlId("MOVIE"), event.trigger.control)
                assertEquals(91L, event.receivedAtNanos)
                finish = onReceipt
            },
            onReceipt = { received.add(it) },
        )

        assertEquals(AssignmentEngine.Outcome.DISPATCHED, outcome)
        assertEquals(emptyList<TargetDelivery>(), received)
        checkNotNull(finish)(acknowledged)
        assertEquals(listOf(acknowledged), received)
    }

    @Test
    fun watchShutterUsesTheSameOutputContractAndPreservesModeAwareDispatch() {
        val blocked = TargetDelivery.failed("Camera asleep")
        val input = LegacyInputEvents.watchInput(DeviceId("watch"), WatchButton.FIND_PHONE, 50)
        val received = mutableListOf<TargetDelivery>()

        DjiAssignmentRouting.dispatch(
            input, MappingAction.CAPTURE_PHOTO, true, DeviceId("camera"),
            send = { mapping, modeAware, event, onReceipt ->
                assertEquals(MappingAction.CAPTURE_PHOTO, mapping)
                assertEquals(true, modeAware)
                assertEquals(DeviceId("watch"), event.trigger.device)
                assertEquals(ControlId("FIND_PHONE"), event.trigger.control)
                assertEquals(50L, event.receivedAtNanos)
                onReceipt(blocked)
            },
            onReceipt = { received.add(it) },
        )

        assertEquals(listOf(blocked), received)
    }
}
