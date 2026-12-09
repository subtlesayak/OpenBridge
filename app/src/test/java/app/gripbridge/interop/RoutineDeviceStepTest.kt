package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineDeviceStepTest {
    private val action = Action(DeviceId("fixture"), ActionId("fixture.start"))

    @Test fun aSlowDispatchCannotBeginARequestAtTheRoutineDeadline() {
        var time = 0L
        var ended: ActionReceipt? = null
        val step = routineDeviceStep(action, "Fixture", RoutineStepPolicy(1), { time }) { execution ->
            time = 1_000L
            assertNull(execution.request(action))
        }
        val runner = RoutineRunner({ time }) {}
        assertTrue(runner.start("Routine", listOf(step), onFinished = { ended = it }))
        assertFalse(runner.executing)
        assertEquals(ActionStatus.UNCONFIRMED, ended?.status)
    }

    @Test fun receiptsKeepTheAdaptersReportedLevelOfConfirmation() {
        for (observed in listOf(false, true)) {
            val step = routineDeviceStep(action, "Fixture", RoutineStepPolicy(2), { 0L }) { execution ->
                assertEquals(2_000L, checkNotNull(execution.request(action)).deadlineMs)
                val status = if (observed) ActionStatus.CONFIRMED else ActionStatus.ACKNOWLEDGED
                execution.record(action, ActionReceipt(status, "Fixture reply"))
            }
            var ended: ActionReceipt? = null
            val runner = RoutineRunner({ 0L }) {}
            assertTrue(runner.start("Routine", listOf(step), onFinished = { ended = it }))
            assertEquals(if (observed) ActionStatus.CONFIRMED else ActionStatus.ACKNOWLEDGED, ended?.status)
        }
    }

    @Test fun failedCleanupStopsTheNextStepEvenWithContinueOnFailure() {
        for (failureTime in listOf(500L, 1_000L)) {
            var time = 0L
            var cancellations = 0
            var nextSent = false
            lateinit var execution: AssignmentExecution
            val first = routineDeviceStep(action, "Fixture", RoutineStepPolicy(1, continueOnFailure = true), { time }) {
                execution = it
                checkNotNull(it.request(action)).onCancel {
                    cancellations++
                    throw IllegalStateException("Fixture cleanup failed")
                }
            }
            val next = RoutineRunner.Step("Next action", RoutineStepPolicy(1)) { _, confirm ->
                nextSent = true
                confirm(ActionReceipt(ActionStatus.SENT, "Sent"))
            }
            val runner = RoutineRunner({ time }) {}
            assertTrue(runner.start("Routine", listOf(first, next)))
            time = failureTime
            if (time < 1_000L) execution.failedDispatch(action)
            else execution.record(action, ActionReceipt(ActionStatus.SENT, "Late reply"))
            runner.tick()
            assertEquals(1, cancellations)
            assertFalse(nextSent)
            assertFalse(runner.executing)
            assertTrue(runner.summary.contains("cleanup failed", ignoreCase = true))
            assertTrue(runner.summary.contains("Next action · Skipped"))
        }
    }
}
