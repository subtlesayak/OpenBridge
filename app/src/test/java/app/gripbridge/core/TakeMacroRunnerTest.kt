package app.gripbridge.core

import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import org.junit.Assert.*
import org.junit.Test

class TakeMacroRunnerTest {
    @Test fun assignmentReceivesTheTerminalResultAndDistinguishesSendFromConfirmation() {
        var finishSecond: ((TargetDelivery) -> Unit)? = null
        val outcomes = mutableListOf<TargetDelivery.State>()
        val runner = TakeMacroRunner({ 0L }) {}
        val steps = listOf(
            TakeMacroRunner.Step("First", MacroStepPolicy(1)) { _, finish ->
                finish(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "done"))
            },
            TakeMacroRunner.Step("Second", MacroStepPolicy(1)) { _, finish -> finishSecond = finish },
        )
        assertTrue(runner.start("Two steps", steps, onFinished = { outcomes += it.delivery.state }))
        assertTrue(outcomes.isEmpty())
        runner.tick()
        assertTrue(outcomes.isEmpty())
        checkNotNull(finishSecond)(TargetDelivery.sent("sent"))
        assertEquals(listOf(TargetDelivery.State.SENT), outcomes)
        checkNotNull(finishSecond)(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "late"))
        assertEquals(listOf(TargetDelivery.State.SENT), outcomes)
    }

    @Test fun interruptionSettlesTheAssignmentOnceWithoutReplayingItsStep() {
        var completion: ((TargetDelivery) -> Unit)? = null
        val outcomes = mutableListOf<TargetDelivery.State>()
        var canceled = 0
        val runner = TakeMacroRunner({ 0L }) {}
        val step = TakeMacroRunner.Step("Step", MacroStepPolicy(1), cancel = { canceled++ }) { _, finish ->
            completion = finish
        }
        assertTrue(runner.start("Test", listOf(step), onFinished = { outcomes += it.delivery.state }))
        assertFalse(runner.start("Feedback loop", listOf(step)))
        runner.cancel("Disconnected")
        checkNotNull(completion)(TargetDelivery.sent("late"))
        runner.tick()
        assertEquals(1, canceled)
        assertEquals(listOf(TargetDelivery.State.UNKNOWN), outcomes)
    }

    @Test fun routineCompletionRequiresEvidenceFromEveryStep() {
        val outcomes = mutableListOf<ActionStatus>()
        val runner = TakeMacroRunner({ 0L }) {}
        val verified = TakeMacroRunner.Step("Recording", MacroStepPolicy(1),
            observesCompletion = true) { _, finish ->
            finish(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Camera reported recording"))
        }
        val acknowledged = TakeMacroRunner.Step("Photo", MacroStepPolicy(1)) { _, finish ->
            finish(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Camera accepted shutter"))
        }
        assertTrue(runner.start("Recording and photo", listOf(verified, acknowledged), onFinished = { outcomes += it.status }))
        runner.tick()
        assertTrue(runner.summary.contains("Recording · Confirmed"))
        assertTrue(runner.summary.contains("Photo · Acknowledged"))
        val deviceStep = TakeMacroRunner.Step.withReceipt("Device action", MacroStepPolicy(1), cancel = {}) { _, finish ->
            finish(ActionReceipt(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Readback matched"), observedCompletion = true))
        }
        assertTrue(runner.start("Recording and device", listOf(verified, deviceStep), onFinished = { outcomes += it.status }))
        runner.tick()
        assertEquals(listOf(ActionStatus.ACKNOWLEDGED, ActionStatus.CONFIRMED), outcomes)
    }

    @Test fun anOldAssignmentsCleanupCannotCancelANewerRoutine() {
        val runner = TakeMacroRunner({ 0L }) {}
        val original = Any()
        val next = Any()
        var cancelled = 0
        val running = TakeMacroRunner.Step("Waiting", MacroStepPolicy(5), cancel = { cancelled++ }) { _, _ -> }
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
        val runner = TakeMacroRunner({ time }) {}
        val steps = listOf(TakeMacroRunner.Step("Output", MacroStepPolicy(1)) { _, complete ->
            sends++
            complete(TargetDelivery.sent("Sent"))
        })
        fun arm() = runner.start("Follow camera", steps,
            TakeMacroRunner.Trigger(time + 900_000L, "Wait", RecordingRoutineStart(Recording.RECORDING, Recording.RECORDING)) { null })
        assertTrue(arm())
        assertFalse(runner.observeRecording(Recording.RECORDING))
        runner.tick()
        assertEquals(0, sends)
        runner.observeRecording(Recording.UNKNOWN)
        runner.observeRecording(Recording.RECORDING)
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("Missed"))

        assertTrue(arm())
        assertFalse(runner.observeRecording(Recording.IDLE))
        assertTrue(runner.observeRecording(Recording.RECORDING))
        assertFalse(runner.observeRecording(Recording.RECORDING))
        runner.observeRecording(Recording.IDLE)
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("changed recording state again"))

        assertTrue(arm())
        assertFalse(runner.observeRecording(Recording.IDLE))
        time += 900_000L
        assertFalse(runner.observeRecording(Recording.RECORDING))
        runner.tick()
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("No matching camera change"))
    }

    @Test fun cameraConnectionChangeOnlyInvalidatesArmedRoutinesThatDependOnIt() {
        var time = 0L
        var sends = 0
        val runner = TakeMacroRunner({ time }) {}
        val output = TakeMacroRunner.Step("Android media", MacroStepPolicy(1)) { _, finish ->
            sends++
            finish(TargetDelivery.sent("Play requested"))
        }
        val triggeredByCamera = RecordingRoutineStart(Recording.RECORDING, Recording.IDLE)
        for (trigger in listOf(
            TakeMacroRunner.Trigger(1000, "Countdown", requiresCamera = true) { null },
            TakeMacroRunner.Trigger(1000, "Next recording", triggeredByCamera) { null },
        )) {
            assertTrue(runner.start("Camera-dependent", listOf(output), trigger))
            runner.cameraConnectionChanged()
            runner.observeRecording(Recording.RECORDING)
            runner.tick()
            assertFalse(runner.armed)
            assertTrue(runner.summary.contains("Android media · Skipped"))
            assertTrue(runner.summary.contains("Missed · Camera connection changed"))
        }
        assertEquals(0, sends)
        assertTrue(runner.start("Phone only", listOf(output), TakeMacroRunner.Trigger(1000, "Countdown") { null }))
        runner.cameraConnectionChanged()
        assertTrue(runner.armed)
        time = 1000
        runner.tick()
        assertEquals(1, sends)
    }

    @Test fun recordingTriggerUsesOnlyTheSelectedCameraLink() {
        val runner = TakeMacroRunner({ 0L }) {}
        var sends = 0
        val steps = listOf(TakeMacroRunner.Step("Output", MacroStepPolicy(1)) { _, complete ->
            sends++
            complete(TargetDelivery.sent("Sent"))
        })
        fun arm() = runner.start("Second camera", steps, TakeMacroRunner.Trigger(
            1000, "Next recording", RecordingRoutineStart(Recording.RECORDING, Recording.IDLE),
            cameraLink = RoutineCameraLink.SECONDARY,
        ) { null })

        assertTrue(arm())
        assertFalse(runner.observeRecording(Recording.RECORDING))
        runner.cameraConnectionChanged()
        runner.tick()
        assertTrue(runner.armed)
        assertEquals(0, sends)
        assertTrue(runner.observeRecording(Recording.RECORDING, RoutineCameraLink.SECONDARY))
        assertEquals(0, sends)
        runner.tick()
        assertEquals(1, sends)

        assertTrue(arm())
        runner.cameraConnectionChanged(RoutineCameraLink.SECONDARY)
        runner.observeRecording(Recording.RECORDING, RoutineCameraLink.SECONDARY)
        runner.tick()
        assertEquals(1, sends)
        assertTrue(runner.summary.contains("Missed · Camera connection changed"))
    }

    @Test fun wifiCountdownIgnoresUnrelatedBluetoothCameraChanges() {
        var now = 0L
        var sends = 0
        val runner = TakeMacroRunner({ now }) {}
        val step = TakeMacroRunner.Step("Wi-Fi camera", MacroStepPolicy(1)) { _, complete ->
            sends++
            complete(TargetDelivery.sent("Sent"))
        }
        assertTrue(runner.start("Wi-Fi routine", listOf(step), TakeMacroRunner.Trigger(
            1000, "Countdown", requiresCamera = true, cameraLink = RoutineCameraLink.WIFI,
        ) { null }))
        runner.cameraConnectionChanged(RoutineCameraLink.PRIMARY)
        runner.cameraConnectionChanged(RoutineCameraLink.SECONDARY)
        assertTrue(runner.armed)
        now = 1_000
        runner.tick()
        assertEquals(1, sends)
    }

    @Test fun desktopLinkLossMissesAnArmedRoutineButAnExecutingStepOwnsItsFailurePolicy() {
        var time = 0L
        var sends = 0
        var confirmations = 0
        val runner = TakeMacroRunner({ time }) {}
        val steps = listOf(
            TakeMacroRunner.Step("Computer media", MacroStepPolicy(1, continueOnFailure = true)) { _, finish ->
                runner.desktopConnectionChanged()
                finish(TargetDelivery.failed("Computer connection changed"))
            },
            TakeMacroRunner.Step("Next step", MacroStepPolicy(1)) { _, finish ->
                sends++
                finish(TargetDelivery.sent("Sent"))
            },
        )
        assertTrue(runner.start("Computer", steps,
            TakeMacroRunner.Trigger(1000, "Countdown", requiresDesktop = true) { null }))
        runner.desktopConnectionChanged()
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
        val runner = TakeMacroRunner({ time }) {}
        val mic = TakeMacroRunner.Step("USB microphone", MacroStepPolicy(1)) { _, finish ->
            sends++
            finish(TargetDelivery.sent("Mic requested"))
        }
        assertTrue(runner.start("Studio", listOf(mic),
            TakeMacroRunner.Trigger(1000, "Countdown", requiresMicrophone = true) {
                if (available) null else "No receiver"
            }))
        available = false
        runner.microphoneConnectionChanged()
        available = true
        time = 1000
        runner.tick()
        assertFalse(runner.armed)
        assertEquals(0, sends)
        assertTrue(runner.summary.contains("Missed · USB microphone connection changed"))
        assertTrue(runner.summary.contains("USB microphone · Skipped"))

        assertTrue(runner.start("Phone only", listOf(TakeMacroRunner.Step("Android media", MacroStepPolicy(1)) {
                _, finish -> finish(TargetDelivery.sent("Play requested"))
            }), TakeMacroRunner.Trigger(2000, "Countdown") { null }))
        runner.microphoneConnectionChanged()
        assertTrue(runner.armed)
        time = 2000
        runner.tick()
        assertTrue(runner.summary.contains("Android media · Sent"))
    }

    @Test fun microphoneDetachCancelsInFlightRequestAndRespectsFailurePolicy() {
        for (continueOnFailure in listOf(false, true)) {
            val runner = TakeMacroRunner({ 0L }) {}
            var cancels = 0
            var sends = 0
            var confirmations = 0
            lateinit var completeMic: (TargetDelivery) -> Unit
            val mic = TakeMacroRunner.Step("USB microphone", MacroStepPolicy(5, continueOnFailure),
                cancel = { cancels++ }, kind = RoutineStepKind.MIC) { _, finish -> completeMic = finish }
            val next = TakeMacroRunner.Step("Next output", MacroStepPolicy(1)) { _, finish ->
                sends++
                finish(TargetDelivery.sent("Sent"))
            }
            assertTrue(runner.start("Studio", listOf(mic, next), onSuccess = { confirmations++ }))

            runner.microphoneConnectionChanged()
            assertEquals(1, cancels)
            assertEquals(0, sends)
            assertTrue(runner.summary.contains("USB microphone · Unconfirmed"))
            assertEquals(continueOnFailure, runner.executing)
            completeMic(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Late receiver status"))
            assertFalse(runner.summary.contains("Late receiver status"))

            runner.tick()
            assertEquals(if (continueOnFailure) 1 else 0, sends)
            assertEquals(0, confirmations)
            assertFalse(runner.executing)
        }
    }

    @Test fun microphoneDetachLeavesAnUnrelatedInFlightStepAlone() {
        val runner = TakeMacroRunner({ 0L }) {}
        lateinit var complete: (TargetDelivery) -> Unit
        val step = TakeMacroRunner.Step("Android media", MacroStepPolicy(1),
            cancel = { throw AssertionError("Unexpected cancellation") }) { _, finish -> complete = finish }
        assertTrue(runner.start("Phone", listOf(step)))
        runner.microphoneConnectionChanged()
        assertTrue(runner.executing)
        complete(TargetDelivery.sent("Sent"))
        assertTrue(runner.summary.contains("Android media · Sent"))
    }

    @Test fun aReplacementRideCannotFireAnArmedRoutine() {
        for (useCameraTrigger in listOf(false, true)) {
            var time = 0L
            var sends = 0
            val runner = TakeMacroRunner({ time }) {}
            val output = TakeMacroRunner.Step("Output", MacroStepPolicy(1)) { _, finish ->
                sends++
                finish(TargetDelivery.sent("Sent"))
            }
            val recordingChange = if (useCameraTrigger) RecordingRoutineStart(Recording.RECORDING, Recording.IDLE) else null
            assertTrue(runner.start("Ride routine", listOf(output), TakeMacroRunner.Trigger(
                1000, "Wait", recordingChange, rideId = "original"
            ) { null }))
            runner.rideSessionChanged("original")
            assertTrue(runner.armed)

            runner.rideSessionChanged("replacement")
            time = if (useCameraTrigger) 500 else 1000
            runner.observeRecording(Recording.RECORDING)
            runner.tick()
            assertFalse(runner.armed)
            assertEquals(0, sends)
            assertTrue(runner.summary.contains("Missed · The original ride is no longer active"))
            assertTrue(runner.summary.contains("Output · Skipped"))
        }
    }

    @Test fun endingARideDoesNotCancelAnUnrelatedCountdown() {
        var time = 0L
        val runner = TakeMacroRunner({ time }) {}
        val output = TakeMacroRunner.Step("Output", MacroStepPolicy(1)) { _, finish ->
            finish(TargetDelivery.sent("Sent"))
        }
        assertTrue(runner.start("Unrelated routine", listOf(output), TakeMacroRunner.Trigger(1000, "Wait") { null }))
        runner.rideSessionChanged(null)
        assertTrue(runner.armed)
        time = 1000
        runner.tick()
        assertTrue(runner.summary.contains("Output · Sent"))
    }

    @Test fun armedRoutineRunsOnceAtDeadline() {
        var time = 0L
        var sends = 0
        val runner = TakeMacroRunner({ time }) {}
        val steps = listOf(TakeMacroRunner.Step("Ride highlight", MacroStepPolicy(1)) { _, complete ->
            sends++
            complete(TargetDelivery.sent("Saved"))
        })
        assertTrue(runner.start("Highlight", steps, TakeMacroRunner.Trigger(1000, "Test countdown") { null }))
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
            val runner = TakeMacroRunner({ time }) {}
            val steps = listOf(TakeMacroRunner.Step("Output", MacroStepPolicy(1)) { _, _ ->
                fail("An expired or invalidated trigger must never send")
            })
            val trigger = TakeMacroRunner.Trigger(1000, "Test schedule") {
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
        val runner = TakeMacroRunner({ time }) {}
        lateinit var camera: (TargetDelivery) -> Unit
        var phone = 0

        fun start(continueOnFailure: Boolean = false) = runner.start(TakeMacro.START.label, listOf(
            TakeMacroRunner.Step("Camera", MacroStepPolicy(1, continueOnFailure),
                observesCompletion = true) { _, finish -> camera = finish },
            TakeMacroRunner.Step("Android media", MacroStepPolicy(1)) { _, finish ->
                phone++
                finish(TargetDelivery.sent("Media command sent"))
            },
        ))
    }

    @Test fun confirmationAdvancesOnceAndSeparatesConfirmedFromSent() {
        val trial = Trial()
        assertTrue(trial.start())
        assertFalse(trial.start())
        trial.runner.tick()
        assertEquals(0, trial.phone)
        val confirmed = TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Recording confirmed")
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
            trial.camera(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Late confirmation"))
            trial.runner.tick()
            assertEquals(if (continueOnFailure) 1 else 0, trial.phone)
            assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · Timed out"))
        }
    }

    @Test fun resultDurationsUseTheStartOfEachStepRatherThanDeviceUptime() {
        var time = 80_000L
        lateinit var confirm: (TargetDelivery) -> Unit
        val runner = TakeMacroRunner({ time }) {}
        val steps = listOf(
            TakeMacroRunner.Step("Camera", MacroStepPolicy(1), observesCompletion = true) { _, finish -> confirm = finish },
            TakeMacroRunner.Step("OBS", MacroStepPolicy(1)) { _, _ -> },
        )
        assertTrue(runner.start("Take", steps))
        time += 300
        confirm(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Recorded"))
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
            val camera = TakeMacroRunner.Step("Camera", MacroStepPolicy(1, continueOnFailure = true), cancel = {
                canceled++
                trial.camera(TargetDelivery.failed("Unsent camera write discarded"))
            }) { deadline, finish ->
                assertEquals(1000L, deadline)
                trial.camera = finish
            }
            val obs = TakeMacroRunner.Step("OBS", MacroStepPolicy(1), observesCompletion = true) { _, finish ->
                obsRuns++
                finish(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Recording confirmed"))
            }
            assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
            trial.time = 1000
            if (completionAtDeadline) trial.camera(TargetDelivery.sent("Late write"))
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
        firstCamera(TargetDelivery.failed("Old connection"))
        trial.runner.tick()
        assertEquals(0, trial.phone)
        assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · Interrupted."))
        assertTrue(trial.runner.summary.contains("Android media · Skipped"))
        assertTrue(trial.runner.summary.contains("Camera disconnected."))
        assertTrue(trial.start())
        firstCamera(TargetDelivery.failed("Old connection"))
        trial.runner.tick()
        assertEquals(0, trial.phone)
        assertTrue(trial.runner.summary.contains("Waiting for Camera"))
    }

    @Test fun sendExceptionDiscardsThePendingRequestBeforeContinuing() {
        val trial = Trial()
        var pending = false
        val camera = TakeMacroRunner.Step("Camera", MacroStepPolicy(1, continueOnFailure = true), cancel = {
            assertTrue(pending)
            pending = false
            trial.camera(TargetDelivery.failed("Discarded"))
        }) { _, finish ->
            trial.camera = finish
            pending = true
            throw IllegalStateException("Transport ended during dispatch")
        }
        val obs = TakeMacroRunner.Step("OBS", MacroStepPolicy(1)) { _, finish ->
            assertFalse(pending)
            finish(TargetDelivery.sent("OBS command sent"))
        }

        assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
        trial.camera(TargetDelivery.sent("Late camera command"))
        trial.runner.tick()
        assertTrue(trial.runner.summary.contains("Camera · Unconfirmed · The target ended the request"))
        assertTrue(trial.runner.summary.contains("OBS · Sent"))
    }

    @Test fun timeoutCleanupFailureSkipsRemainingStepsWithoutRepeatingTheFailedRequest() {
        val trial = Trial()
        var cameraRequests = 0
        val camera = TakeMacroRunner.Step("Camera", MacroStepPolicy(1, continueOnFailure = true), cancel = {
            throw IllegalStateException("Transport cleanup failed")
        }) { _, finish ->
            cameraRequests++
            trial.camera = finish
        }
        val obs = TakeMacroRunner.Step("OBS", MacroStepPolicy(1)) { _, _ ->
            fail("OBS ran after camera cleanup failed")
        }

        assertTrue(trial.runner.start(TakeMacro.START.label, listOf(camera, obs)))
        trial.time = 1000
        repeat(3) { trial.runner.tick() }
        trial.camera(TargetDelivery.sent("Late camera command"))
        assertEquals(1, cameraRequests)
        assertTrue(trial.runner.summary.contains("Pending request cleanup failed"))
        assertTrue(trial.runner.summary.contains("OBS · Skipped"))
        assertTrue(trial.start())
    }
}
