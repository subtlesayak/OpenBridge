package app.gripbridge.core

import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.RoutineConnectionId
import app.gripbridge.interop.RoutineReport
import app.gripbridge.interop.RoutineRunner
import app.gripbridge.interop.RoutineStepPolicy
import org.junit.Assert.*
import org.junit.Test

class RoutineRunnerTest {
    private val desktop = RoutineConnectionId("fixture.desktop")
    private val microphone = RoutineConnectionId("fixture.microphone")
    private val ride = RoutineConnectionId("fixture.ride")
    private val cameraChanged = "Camera connection changed. Arm the routine again."

    private fun cameraDependency(link: RoutineCameraLink): Map<RoutineConnectionId, () -> String?> =
        mapOf(link.connection to { cameraChanged })

    @Test fun aWaitingReceiptKeepsTheStepPendingAndPublishesTheTerminalResult() {
        var now = 0L
        lateinit var finish: (ActionReceipt) -> Unit
        val reports = mutableListOf<RoutineReport>()
        val runner = RoutineRunner({ now }, { reports += it })
        val request = RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, complete ->
            finish = complete
        }

        assertTrue(runner.start("Fixture routine", listOf(request)))
        finish(ActionReceipt(ActionStatus.WAITING, "Pending readback"))
        runner.tick()
        assertTrue(runner.executing)
        assertTrue(reports.single().completed.isEmpty())

        now = 50
        finish(ActionReceipt(ActionStatus.CONFIRMED, "Readback matched"))
        val result = reports.last().completed.single()
        assertEquals("Output", result.title)
        assertEquals(ActionStatus.CONFIRMED, result.receipt.status)
        assertEquals(50L, result.elapsedMs)
        assertFalse(runner.executing)
    }

    @Test fun assignmentReceivesTheTerminalResultAndDistinguishesSendFromConfirmation() {
        var finishSecond: ((ActionReceipt) -> Unit)? = null
        val outcomes = mutableListOf<ActionStatus>()
        val runner = RoutineRunner({ 0L }) {}
        val steps = listOf(
            RoutineRunner.Step("First", RoutineStepPolicy(1)) { _, finish ->
                finish(ActionReceipt(ActionStatus.ACKNOWLEDGED, "done"))
            },
            RoutineRunner.Step("Second", RoutineStepPolicy(1)) { _, finish -> finishSecond = finish },
        )
        assertTrue(runner.start("Two steps", steps, onFinished = { outcomes += it.status }))
        assertTrue(outcomes.isEmpty())
        runner.tick()
        assertTrue(outcomes.isEmpty())
        checkNotNull(finishSecond)(ActionReceipt(ActionStatus.SENT, "sent"))
        assertEquals(listOf(ActionStatus.SENT), outcomes)
        checkNotNull(finishSecond)(ActionReceipt(ActionStatus.ACKNOWLEDGED, "late"))
        assertEquals(listOf(ActionStatus.SENT), outcomes)
    }

    @Test fun interruptionSettlesTheAssignmentOnceWithoutReplayingItsStep() {
        var completion: ((ActionReceipt) -> Unit)? = null
        val outcomes = mutableListOf<ActionStatus>()
        var canceled = 0
        val runner = RoutineRunner({ 0L }) {}
        val step = RoutineRunner.Step("Step", RoutineStepPolicy(1), cancel = { canceled++ }) { _, finish ->
            completion = finish
        }
        assertTrue(runner.start("Test", listOf(step), onFinished = { outcomes += it.status }))
        assertFalse(runner.start("Feedback loop", listOf(step)))
        runner.cancel("Disconnected")
        checkNotNull(completion)(ActionReceipt(ActionStatus.SENT, "late"))
        runner.tick()
        assertEquals(1, canceled)
        assertEquals(listOf(ActionStatus.UNCONFIRMED), outcomes)
    }

    @Test fun routineCompletionRequiresEvidenceFromEveryStep() {
        val outcomes = mutableListOf<ActionStatus>()
        val runner = RoutineRunner({ 0L }) {}
        val verified = RoutineRunner.Step("Recording", RoutineStepPolicy(1)) { _, finish ->
            finish(ActionReceipt(ActionStatus.CONFIRMED, "Camera reported recording"))
        }
        val acknowledged = RoutineRunner.Step("Photo", RoutineStepPolicy(1)) { _, finish ->
            finish(ActionReceipt(ActionStatus.ACKNOWLEDGED, "Camera accepted shutter"))
        }
        assertTrue(runner.start("Recording and photo", listOf(verified, acknowledged), onFinished = { outcomes += it.status }))
        runner.tick()
        assertTrue(runner.summary.contains("Recording · Confirmed"))
        assertTrue(runner.summary.contains("Photo · Acknowledged"))
        val deviceStep = RoutineRunner.Step("Device action", RoutineStepPolicy(1), cancel = {}) { _, finish ->
            finish(ActionReceipt(ActionStatus.CONFIRMED, "Readback matched"))
        }
        assertTrue(runner.start("Recording and device", listOf(verified, deviceStep), onFinished = { outcomes += it.status }))
        runner.tick()
        assertEquals(listOf(ActionStatus.ACKNOWLEDGED, ActionStatus.CONFIRMED), outcomes)
    }

    @Test fun anOldAssignmentsCleanupCannotCancelANewerRoutine() {
        val runner = RoutineRunner({ 0L }) {}
        val original = Any()
        val next = Any()
        var cancelled = 0
        val running = RoutineRunner.Step("Waiting", RoutineStepPolicy(5), cancel = { cancelled++ }) { _, _ -> }
        assertTrue(runner.start("First", listOf(running), owner = original))
        runner.cancel("First assignment expired", owner = original)
        assertTrue(runner.start("Next", listOf(running), owner = next))
        runner.cancel("First assignment ended late", owner = original)
        assertTrue(runner.executing)
        assertEquals(1, cancelled)
        runner.cancel("Next assignment expired", owner = next)
        assertFalse(runner.executing)
        assertEquals(2, cancelled)
    }

    @Test fun recordingTriggerIgnoresInitialStateAndRequiresAContinuousFreshCamera() {
        var time = 0L
        var sends = 0
        val runner = RoutineRunner({ time }) {}
        val steps = listOf(RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, complete ->
            sends++
            complete(ActionReceipt(ActionStatus.SENT, "Sent"))
        })
        fun arm() = runner.start("Follow camera", steps,
            RoutineRunner.Trigger(time + 900_000L, "Wait", RecordingRoutineStart(RoutineCameraLink.PRIMARY, Recording.RECORDING, Recording.RECORDING)) { null })
        assertTrue(arm())
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING })
        runner.tick()
        assertEquals(0, sends)
        runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.UNKNOWN }
        runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING }
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("Missed"))

        assertTrue(arm())
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.IDLE })
        assertTrue(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING })
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING })
        runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.IDLE }
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("changed recording state again"))

        assertTrue(arm())
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.IDLE })
        time += 900_000L
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING })
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("No matching camera change"))
    }

    @Test fun cameraConnectionChangeOnlyInvalidatesArmedRoutinesThatDependOnIt() {
        var time = 0L
        var sends = 0
        val runner = RoutineRunner({ time }) {}
        val output = RoutineRunner.Step("Android media", RoutineStepPolicy(1)) { _, finish ->
            sends++
            finish(ActionReceipt(ActionStatus.SENT, "Play requested"))
        }
        val triggeredByCamera = RecordingRoutineStart(RoutineCameraLink.PRIMARY, Recording.RECORDING, Recording.IDLE)
        for (trigger in listOf(
            RoutineRunner.Trigger(1000, "Countdown", dependencies = cameraDependency(RoutineCameraLink.PRIMARY)) { null },
            RoutineRunner.Trigger(1000, "Next recording", triggeredByCamera, cameraDependency(triggeredByCamera.link)) { null },
        )) {
            assertTrue(runner.start("Camera-dependent", listOf(output), trigger))
            runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
            runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING }
            runner.tick()
            assertFalse(runner.armed)
            assertTrue(runner.summary.contains("Android media · Skipped"))
            assertTrue(runner.summary.contains("Missed · Camera connection changed"))
        }
        assertEquals(0, sends)
        assertTrue(runner.start("Phone only", listOf(output), RoutineRunner.Trigger(1000, "Countdown") { null }))
        runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
        assertTrue(runner.armed)
        time = 1000
        runner.tick()
        assertEquals(1, sends)
    }

    @Test fun recordingTriggerUsesOnlyTheSelectedCameraLink() {
        val runner = RoutineRunner({ 0L }) {}
        var sends = 0
        val steps = listOf(RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, complete ->
            sends++
            complete(ActionReceipt(ActionStatus.SENT, "Sent"))
        })
        fun arm() = runner.start("Second camera", steps, RoutineRunner.Trigger(
            1000, "Next recording", RecordingRoutineStart(RoutineCameraLink.SECONDARY, Recording.RECORDING, Recording.IDLE),
            dependencies = cameraDependency(RoutineCameraLink.SECONDARY),
        ) { null })

        assertTrue(arm())
        assertFalse(runner.observeRecording(RoutineCameraLink.PRIMARY) { error("The unselected camera was read") })
        runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
        runner.tick()
        assertTrue(runner.armed)
        assertEquals(0, sends)
        assertTrue(runner.observeRecording(RoutineCameraLink.SECONDARY) { Recording.RECORDING })
        assertEquals(0, sends)
        runner.tick()
        assertEquals(1, sends)

        assertTrue(arm())
        runner.connectionChanged(RoutineCameraLink.SECONDARY.connection)
        runner.observeRecording(RoutineCameraLink.SECONDARY) { Recording.RECORDING }
        runner.tick()
        assertEquals(1, sends)
        assertTrue(runner.summary.contains("Missed · Camera connection changed"))
    }

    @Test fun wifiCountdownIgnoresUnrelatedBluetoothCameraChanges() {
        var now = 0L
        var sends = 0
        val runner = RoutineRunner({ now }) {}
        val step = RoutineRunner.Step("Wi-Fi camera", RoutineStepPolicy(1)) { _, complete ->
            sends++
            complete(ActionReceipt(ActionStatus.SENT, "Sent"))
        }
        assertTrue(runner.start("Wi-Fi routine", listOf(step), RoutineRunner.Trigger(
            1000, "Countdown", dependencies = cameraDependency(RoutineCameraLink.X4_WIFI),
        ) { null }))
        runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
        runner.connectionChanged(RoutineCameraLink.SECONDARY.connection)
        runner.connectionChanged(RoutineCameraLink.SONY_WIFI.connection)
        assertTrue(runner.armed)
        now = 1_000
        runner.tick()
        assertEquals(1, sends)
    }

    @Test fun desktopLinkLossMissesAnArmedRoutineButAnExecutingStepOwnsItsFailurePolicy() {
        var time = 0L
        var sends = 0
        var confirmations = 0
        val runner = RoutineRunner({ time }) {}
        val steps = listOf(
            RoutineRunner.Step("Computer media", RoutineStepPolicy(1, continueOnFailure = true)) { _, finish ->
                runner.connectionChanged(desktop)
                finish(ActionReceipt.failed("Computer connection changed"))
            },
            RoutineRunner.Step("Next step", RoutineStepPolicy(1)) { _, finish ->
                sends++
                finish(ActionReceipt(ActionStatus.SENT, "Sent"))
            },
        )
        assertTrue(runner.start("Computer", steps,
            RoutineRunner.Trigger(1000, "Countdown",
                dependencies = mapOf(desktop to { "Computer connection changed. Arm the routine again." })
            ) { null }))
        runner.connectionChanged(desktop)
        time = 1000
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("Missed · Computer connection changed"))

        assertTrue(runner.start("Computer", steps, onSuccess = { confirmations++ }))
        runner.tick()
        assertEquals(1, sends)
        assertEquals(0, confirmations)
        assertTrue(runner.summary.contains("Computer media · Failed"))

        assertTrue(runner.start("Computer", steps.drop(1), onSuccess = { confirmations++ }))
        assertEquals(1, confirmations)
    }

    @Test fun microphoneDetachMissesAnArmedRoutineEvenIfAReceiverReturnsBeforeTheDeadline() {
        var time = 0L
        var available = true
        var sends = 0
        val runner = RoutineRunner({ time }) {}
        val mic = RoutineRunner.Step("USB microphone", RoutineStepPolicy(1)) { _, finish ->
            sends++
            finish(ActionReceipt(ActionStatus.SENT, "Mic requested"))
        }
        assertTrue(runner.start("Studio", listOf(mic),
            RoutineRunner.Trigger(1000, "Countdown",
                dependencies = mapOf(microphone to { "USB microphone connection changed." })
            ) {
                if (available) null else "No receiver"
            }))
        available = false
        runner.connectionChanged(microphone)
        available = true
        time = 1000
        runner.tick()
        assertFalse(runner.armed)
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("Missed · USB microphone connection changed"))
        assertTrue(runner.summary.contains("USB microphone · Skipped"))

        assertTrue(runner.start("Phone only", listOf(RoutineRunner.Step("Android media", RoutineStepPolicy(1)) {
                _, finish -> finish(ActionReceipt(ActionStatus.SENT, "Play requested"))
            }), RoutineRunner.Trigger(2000, "Countdown") { null }))
        runner.connectionChanged(microphone)
        assertTrue(runner.armed)
        time = 2000
        runner.tick()
        assertTrue(runner.summary.contains("Android media · Sent"))
    }

    @Test fun microphoneDetachCancelsInFlightRequestAndRespectsFailurePolicy() {
        for (continueOnFailure in listOf(false, true)) {
            val runner = RoutineRunner({ 0L }) {}
            var cancels = 0
            var sends = 0
            var confirmations = 0
            lateinit var completeMic: (ActionReceipt) -> Unit
            val mic = RoutineRunner.Step("USB microphone", RoutineStepPolicy(5, continueOnFailure),
                cancel = { cancels++ }, interruptOn = mapOf(microphone to "Receiver disconnected.")) { _, finish ->
                completeMic = finish
            }
            val next = RoutineRunner.Step("Next output", RoutineStepPolicy(1)) { _, finish ->
                sends++
                finish(ActionReceipt(ActionStatus.SENT, "Sent"))
            }
            assertTrue(runner.start("Studio", listOf(mic, next), onSuccess = { confirmations++ }))

            runner.connectionChanged(microphone)
            assertEquals(1, cancels)
            assertEquals(0, sends)
            assertTrue(runner.summary.contains("USB microphone · Unconfirmed"))
            assertEquals(continueOnFailure, runner.executing)
            completeMic(ActionReceipt(ActionStatus.ACKNOWLEDGED, "Late receiver status"))
            assertFalse(runner.summary.contains("Late receiver status"))

            runner.tick()
            assertEquals(if (continueOnFailure) 1 else 0, sends)
            assertEquals(0, confirmations)
            assertFalse(runner.executing)
        }
    }

    @Test fun microphoneDetachLeavesAnUnrelatedInFlightStepAlone() {
        val runner = RoutineRunner({ 0L }) {}
        lateinit var complete: (ActionReceipt) -> Unit
        val otherReceiver = RoutineConnectionId("fixture.other-microphone")
        val step = RoutineRunner.Step("Other receiver", RoutineStepPolicy(1),
            cancel = { throw AssertionError("Unexpected cancellation") },
            interruptOn = mapOf(otherReceiver to "Other receiver disconnected."),
        ) { _, finish -> complete = finish }
        assertTrue(runner.start("Other receiver routine", listOf(step)))
        runner.connectionChanged(microphone)
        assertTrue(runner.executing)
        complete(ActionReceipt(ActionStatus.SENT, "Sent"))
        assertTrue(runner.summary.contains("Other receiver · Sent"))
    }

    @Test fun aReplacementRideCannotFireAnArmedRoutine() {
        for (useCameraTrigger in listOf(false, true)) {
            var time = 0L
            var sends = 0
            val runner = RoutineRunner({ time }) {}
            val output = RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, finish ->
                sends++
                finish(ActionReceipt(ActionStatus.SENT, "Sent"))
            }
            val recordingChange = if (useCameraTrigger) RecordingRoutineStart(RoutineCameraLink.PRIMARY, Recording.RECORDING, Recording.IDLE) else null
            var rideId = "original"
            val dependencies = mapOf<RoutineConnectionId, () -> String?>(ride to {
                "The original ride is no longer active.".takeIf { rideId != "original" }
            })
            assertTrue(runner.start("Ride routine", listOf(output), RoutineRunner.Trigger(
                1000, "Wait", recordingChange, dependencies
            ) { null }))
            runner.connectionChanged(ride)
            assertTrue(runner.armed)

            rideId = "replacement"
            runner.connectionChanged(ride)
            time = if (useCameraTrigger) 500 else 1000
            runner.observeRecording(RoutineCameraLink.PRIMARY) { Recording.RECORDING }
            runner.tick()
            assertFalse(runner.armed)
            assertEquals(0, sends)
            assertTrue(runner.summary.contains("Missed · The original ride is no longer active"))
            assertTrue(runner.summary.contains("Output · Skipped"))
        }
    }

    @Test fun endingARideDoesNotCancelAnUnrelatedCountdown() {
        var time = 0L
        val runner = RoutineRunner({ time }) {}
        val output = RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, finish ->
            finish(ActionReceipt(ActionStatus.SENT, "Sent"))
        }
        assertTrue(runner.start("Unrelated routine", listOf(output), RoutineRunner.Trigger(1000, "Wait") { null }))
        runner.connectionChanged(ride)
        assertTrue(runner.armed)
        time = 1000
        runner.tick()
        assertTrue(runner.summary.contains("Output · Sent"))
    }

    @Test fun armedRoutineRunsOnceAtDeadline() {
        var time = 0L
        var sends = 0
        val runner = RoutineRunner({ time }) {}
        val steps = listOf(RoutineRunner.Step("Ride highlight", RoutineStepPolicy(1)) { _, complete ->
            sends++
            complete(ActionReceipt(ActionStatus.SENT, "Saved"))
        })
        assertTrue(runner.start("Highlight", steps, RoutineRunner.Trigger(1000, "Test countdown") { null }))
        assertTrue(runner.armed)
        assertFalse(runner.start("Another routine", steps))
        time = 999
        runner.tick()
        assertEquals(0, sends)
        time = 1000
        repeat(3) { runner.tick() }
        assertEquals(1, sends)
        assertFalse(runner.armed)
    }

    @Test fun armedRoutineDoesNotRunAfterCancellationReplacementOrMissedDeadline() {
        for (outcome in listOf("Canceled", "Player replaced", "The phone was unavailable")) {
            var time = 0L
            val runner = RoutineRunner({ time }) {}
            val steps = listOf(RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, _ ->
                fail("An expired or invalidated trigger must never send")
            })
            val trigger = RoutineRunner.Trigger(1000, "Test schedule") {
                outcome.takeIf { it == "Player replaced" }
            }
            assertTrue(runner.start("Test", steps, trigger))
            if (outcome == "Canceled") runner.cancel("Bridge stopped.")
            time = if (outcome == "The phone was unavailable") 6000 else 1000
            runner.tick()
            assertFalse(runner.armed)
            assertTrue(runner.summary.contains(outcome))
        }
    }

    @Test fun routineOrderingPreservesOldPresetsAndRejectsDuplicateSteps() {
        assertEquals("WAKE,OBS,CAMERA,PHONE,DESKTOP,RIDE,MIC,TASKER,PHONE_CONTROL",
            RoutineOrder.restore(null, "OBS_FIRST").joinToString(",") { it.name })
        assertEquals(RoutineOrder.PHONE_FIRST.steps, RoutineOrder.restore("RIDE,RIDE,OBS,CAMERA", "PHONE_FIRST"))
        assertEquals("PHONE,DESKTOP,RIDE,WAKE,OBS,CAMERA,MIC,TASKER,PHONE_CONTROL",
            RoutineOrder.restore("PHONE,RIDE,OBS,CAMERA", "OBS_FIRST").joinToString(",") { it.name })
        assertEquals("WAKE,OBS,CAMERA,PHONE,DESKTOP,RIDE,MIC,TASKER,PHONE_CONTROL",
            RoutineOrder.restore("WAKE,OBS,CAMERA,PHONE,RIDE,MIC,TASKER", null).joinToString(",") { it.name })
        assertEquals(RoutineStepKind.MIC, RoutineOrder.restore("MIC,PHONE,RIDE,OBS,CAMERA", null).first())
        assertEquals(RoutineStepKind.TASKER, RoutineOrder.restore("TASKER,PHONE,RIDE,OBS,CAMERA,MIC", null).first())
        assertNull(RoutineStepKind.parseOrder("TASKER,PHONE,RIDE,OBS,CAMERA"))
    }

    private class Trial {
        var time = 0L
        val runner = RoutineRunner({ time }) {}
        lateinit var camera: (ActionReceipt) -> Unit
        var phone = 0

        fun start(continueOnFailure: Boolean = false) = runner.start(TakeMacro.START.label, listOf(
            RoutineRunner.Step("Camera", RoutineStepPolicy(1, continueOnFailure)) { _, finish -> camera = finish },
            RoutineRunner.Step("Android media", RoutineStepPolicy(1)) { _, finish ->
                phone++
                finish(ActionReceipt(ActionStatus.SENT, "Media command sent"))
            },
        ))
    }

    @Test fun confirmationAdvancesOnceAndSeparatesConfirmedFromSent() {
        val trial = Trial()
        assertTrue(trial.start())
        assertFalse(trial.start())
        trial.runner.tick()
        assertEquals(0, trial.phone)
        val confirmed = ActionReceipt(ActionStatus.CONFIRMED, "Recording confirmed")
        trial.camera(confirmed)
        trial.camera(confirmed)
        assertEquals(0, trial.phone)
        trial.runner.tick()
        trial.runner.tick()
        assertEquals(1, trial.phone)
        assertTrue(trial.runner.summary.contains("Camera · Confirmed"))
        assertTrue(trial.runner.summary.contains("Android media · Sent"))
    }

    @Test fun lateConfirmationCannotOverrideTimeoutAndOnlyContinuePolicyAdvances() {
        for (continueOnFailure in listOf(false, true)) {
            val trial = Trial()
            trial.start(continueOnFailure)
            trial.time = 1000
            trial.camera(ActionReceipt(ActionStatus.CONFIRMED, "Late confirmation"))
            trial.runner.tick()
            assertEquals(if (continueOnFailure) 1 else 0, trial.phone)
            assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · Timed out"))
        }
    }

    @Test fun resultDurationsUseTheStartOfEachStepRatherThanDeviceUptime() {
        var time = 80_000L
        lateinit var confirm: (ActionReceipt) -> Unit
        val runner = RoutineRunner({ time }) {}
        val steps = listOf(
            RoutineRunner.Step("Camera", RoutineStepPolicy(1)) { _, finish -> confirm = finish },
            RoutineRunner.Step("OBS", RoutineStepPolicy(1)) { _, _ -> },
        )
        assertTrue(runner.start("Take", steps))
        time += 300
        confirm(ActionReceipt(ActionStatus.CONFIRMED, "Recorded"))
        time += 400
        runner.tick()
        time += 900
        runner.cancel("Canceled")

        assertTrue(runner.summary.contains("Camera · Confirmed · Recorded [300 ms]"))
        assertTrue(runner.summary.contains("OBS · Unconfirmed · Interrupted. Outcome unknown. [900 ms]"))
    }

    @Test fun timeoutDetachesTheCompletionBeforeCancelingThePendingWrite() {
        for (completionAtDeadline in listOf(false, true)) {
            val trial = Trial()
            var canceled = 0
            var obsRuns = 0
            val camera = RoutineRunner.Step("Camera", RoutineStepPolicy(1, continueOnFailure = true), cancel = {
                canceled++
                trial.camera(ActionReceipt.failed("Unsent camera write discarded"))
            }) { deadline, finish ->
                assertEquals(1000L, deadline)
                trial.camera = finish
            }
            val obs = RoutineRunner.Step("OBS", RoutineStepPolicy(1)) { _, finish ->
                obsRuns++
                finish(ActionReceipt(ActionStatus.CONFIRMED, "Recording confirmed"))
            }
            assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
            trial.time = 1000
            if (completionAtDeadline) trial.camera(ActionReceipt(ActionStatus.SENT, "Late write"))
            repeat(3) { trial.runner.tick() }
            assertEquals(1, canceled)
            assertEquals(1, obsRuns)
            assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · Timed out"))
            assertTrue(trial.runner.summary.contains("OBS · Confirmed"))
            assertFalse(trial.runner.summary.contains("Unsent camera write discarded"))
        }
    }

    @Test fun cancellingForLinkChangeInvalidatesPreviousCallbackAndRequiresAnotherStart() {
        val trial = Trial()
        trial.start(true)
        val firstCamera = trial.camera
        trial.runner.cancel("Camera disconnected.")
        firstCamera(ActionReceipt.failed("Old connection"))
        trial.runner.tick()
        assertEquals(0, trial.phone)
        assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · Interrupted."))
        assertTrue(trial.runner.summary.contains("Android media · Skipped"))
        assertTrue(trial.runner.summary.contains("Camera disconnected."))
        assertTrue(trial.start())
        firstCamera(ActionReceipt.failed("Old connection"))
        trial.runner.tick()
        assertEquals(0, trial.phone)
        assertTrue(trial.runner.summary.contains("Waiting for Camera"))
    }

    @Test fun sendExceptionDiscardsThePendingRequestBeforeContinuing() {
        val trial = Trial()
        var pending = false
        val camera = RoutineRunner.Step("Camera", RoutineStepPolicy(1, continueOnFailure = true), cancel = {
            assertTrue(pending)
            pending = false
            trial.camera(ActionReceipt.failed("Discarded"))
        }) { _, finish ->
            trial.camera = finish
            pending = true
            throw IllegalStateException("Transport ended during dispatch")
        }
        val obs = RoutineRunner.Step("OBS", RoutineStepPolicy(1)) { _, finish ->
            assertFalse(pending)
            finish(ActionReceipt(ActionStatus.SENT, "OBS command sent"))
        }

        assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
        trial.camera(ActionReceipt(ActionStatus.SENT, "Late camera command"))
        trial.runner.tick()
        assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · The target ended the request"))
        assertTrue(trial.runner.summary.contains("OBS · Sent"))
    }

    @Test fun timeoutCleanupFailureSkipsRemainingStepsWithoutRepeatingTheFailedRequest() {
        val trial = Trial()
        var cameraRequests = 0
        val camera = RoutineRunner.Step("Camera", RoutineStepPolicy(1, continueOnFailure = true), cancel = {
            throw IllegalStateException("Transport cleanup failed")
        }) { _, finish ->
            cameraRequests++
            trial.camera = finish
        }
        val obs = RoutineRunner.Step("OBS", RoutineStepPolicy(1)) { _, _ ->
            fail("OBS ran after camera cleanup failed")
        }

        assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
        trial.time = 1000
        repeat(3) { trial.runner.tick() }
        trial.camera(ActionReceipt(ActionStatus.SENT, "Late camera command"))
        assertEquals(1, cameraRequests)
        assertTrue(trial.runner.summary.contains("Pending request cleanup failed"))
        assertTrue(trial.runner.summary.contains("OBS · Skipped"))
        assertTrue(trial.start())
    }
}
