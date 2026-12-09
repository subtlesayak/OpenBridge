package app.gripbridge.interop

import org.junit.Assert.*
import org.junit.Test

class AssignmentExecutionTest {
    private val photo = Action(DeviceId("camera"), ActionId("photo"))
    private val pause = Action(DeviceId("player"), ActionId("pause"))

    @Test
    fun anExpiredStepCannotBeginDispatch() {
        var time = 0L
        var delivery: ActionReceipt? = null
        val execution = AssignmentExecution(listOf(photo), { time }, { 3 }) { delivery = it.receipt }
        time = 3
        assertNull(execution.request(photo))
        assertEquals(ActionStatus.UNCONFIRMED, delivery?.status)
        assertFalse(execution.running)
    }

    @Test
    fun oneTimedOutOutputDoesNotDiscardAnotherOutputsConfirmation() {
        var time = 2L
        val updates = mutableListOf<AssignmentProgress.Update<ActionReceipt>>()
        val execution = AssignmentExecution(listOf(photo, pause), { time },
            timeoutMs = { if (it == photo) 10L else 20L }, publish = updates::add)
        var cancelledCamera = 0
        var cancelledPlayer = 0
        execution.request(photo)!!.onCancel {
            cancelledCamera++
            execution.record(photo, ActionReceipt(ActionStatus.ACKNOWLEDGED, "Synchronous late reply"))
        }
        execution.request(pause)!!.onCancel { cancelledPlayer++ }
        execution.record(photo, ActionReceipt(ActionStatus.WAITING, "Waiting for camera"))
        assertTrue(updates.isEmpty())

        time = 12
        execution.expire()
        assertEquals(listOf(ActionStatus.UNCONFIRMED, null), execution.results().map { it.second?.status })
        assertTrue(execution.running)
        execution.record(photo, ActionReceipt(ActionStatus.SENT, "Late reply"))
        execution.record(pause, ActionReceipt(ActionStatus.CONFIRMED, "Player paused"))
        assertEquals(listOf(ActionStatus.UNCONFIRMED, ActionStatus.CONFIRMED), execution.results().map { it.second?.status })
        assertEquals(listOf(false, true), updates.map { it.firstSuccess })
        assertFalse(execution.running)
        assertEquals(1, cancelledCamera)
        assertEquals(0, cancelledPlayer)
    }

    @Test
    fun retiringAnAssignmentCancelsOnlyItsPendingRequests() {
        val updates = mutableListOf<AssignmentProgress.Update<ActionReceipt>>()
        val old = AssignmentExecution(listOf(photo, pause), { 0 }, { 100 }, updates::add)
        val next = AssignmentExecution(listOf(photo), { 0 }, { 100 }) {}
        var cleaned = 0
        old.request(photo)!!.onCancel { throw IllegalStateException("Cleanup failed") }
        old.request(pause)!!.onCancel { cleaned++ }
        next.request(photo)!!.onCancel { throw AssertionError("A later request must stay active") }
        old.cancel("Profile changed. Outcome unknown.")
        old.record(pause, ActionReceipt(ActionStatus.SENT, "Late reply"))
        assertEquals(1, cleaned)
        assertEquals(2, updates.size)
        assertTrue(updates.first().receipt.detail.contains("Request cleanup failed"))
        assertFalse(old.running)
        assertTrue(next.running)
    }

    @Test
    fun aScopeChangeRetiresRequestsButLetsItsOwnActionReportTheResult() {
        val change = Action(DeviceId("profiles"), ActionId("switch"))
        val old = AssignmentExecution(listOf(photo), { 0 }, { 100 }) {}
        val current = AssignmentExecution(listOf(change, pause), { 0 }, { 100 }) {}
        val switchRequest = checkNotNull(current.request(change))
        val pendingOutput = checkNotNull(current.request(pause))
        assertFalse(old.owns(switchRequest))
        assertTrue(current.owns(switchRequest))

        old.cancel("Profile switched.", keep = switchRequest)
        current.cancel("Profile switched.", keep = switchRequest)
        assertFalse(old.running)
        assertTrue(current.running)
        assertEquals("Profile switched.", pendingOutput.cancellationReason)
        assertNull(switchRequest.cancellationReason)

        current.record(change, ActionReceipt(ActionStatus.CONFIRMED, "Profile switched."))
        assertEquals(listOf(ActionStatus.CONFIRMED, ActionStatus.UNCONFIRMED), current.results().map { it.second?.status })
        assertFalse(current.running)
    }
}
