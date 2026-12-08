package app.gripbridge.interop

import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.TargetDelivery.State
import org.junit.Assert.*
import org.junit.Test

class AssignmentExecutionTest {
    private val photo = Action(DeviceId("camera"), ActionId("photo"))
    private val pause = Action(DeviceId("player"), ActionId("pause"))

    @Test
    fun anExpiredStepCannotBeginDispatch() {
        var time = 0L
        var delivery: TargetDelivery? = null
        val execution = AssignmentExecution(listOf(photo), { time }, { 3 }) { delivery = it.receipt.delivery }
        time = 3
        assertNull(execution.request(photo))
        assertEquals(State.UNKNOWN, delivery?.state)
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
            execution.record(photo, TargetDelivery(State.ACKNOWLEDGED, "Synchronous late reply"))
        }
        execution.request(pause)!!.onCancel { cancelledPlayer++ }
        execution.record(photo, TargetDelivery(State.WAITING, "Waiting for camera"))
        assertTrue(updates.isEmpty())

        time = 12
        execution.expire()
        assertEquals(listOf(ActionStatus.UNCONFIRMED, null), execution.results().map { it.second?.status })
        assertTrue(execution.running)
        execution.record(photo, TargetDelivery.sent("Late reply"))
        execution.record(pause, ActionReceipt(TargetDelivery(State.ACKNOWLEDGED, "Player paused"), observedCompletion = true))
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
        old.record(pause, TargetDelivery.sent("Late reply"))
        assertEquals(1, cleaned)
        assertEquals(2, updates.size)
        assertTrue(updates.first().receipt.delivery.detail.contains("Request cleanup failed"))
        assertFalse(old.running)
        assertTrue(next.running)
    }
}
