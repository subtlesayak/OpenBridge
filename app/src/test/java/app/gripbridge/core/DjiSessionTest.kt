package app.gripbridge.core

import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.RoutineRunner
import app.gripbridge.interop.toActionReceipt
import app.gripbridge.interop.Action
import app.gripbridge.interop.ActionRequest
import app.gripbridge.interop.Assignment
import app.gripbridge.interop.AssignmentEngine
import app.gripbridge.interop.Device
import app.gripbridge.interop.DeviceAdapter
import app.gripbridge.interop.DeviceAdapters
import app.gripbridge.interop.DeviceDirectory
import app.gripbridge.interop.DeviceId
import app.gripbridge.interop.DeviceRef
import app.gripbridge.interop.DeviceRegistration
import app.gripbridge.interop.LegacyDeviceRegistrations
import app.gripbridge.interop.DjiAssignmentRouting
import app.gripbridge.interop.InputEvent
import app.gripbridge.interop.ControlId
import org.junit.Assert.*
import org.junit.Test

class DjiSessionTest {
    @Test fun explicitPhotoDoesNotStartRecordingInVideoMode() {
        val r = Rig()
        r.auth()
        r.status(mode = 1)
        val before = r.frames.size
        val results = mutableListOf<TargetDelivery>()
        r.s.capturePhoto { results += it }
        assertEquals(before, r.frames.size)
        assertEquals(TargetDelivery.State.FAILED, results.single().state)
        assertTrue(results.single().detail.contains("Photo mode"))
    }

    @Test fun shutterResultReportsRejectionAcknowledgmentAndDisconnect() {
        val r = Rig()
        val results = mutableListOf<TargetDelivery>()
        r.s.capturePhoto { results.add(it) }
        assertEquals(TargetDelivery.State.FAILED, results.single().state)
        r.auth()
        r.status(mode = 5)

        r.s.capturePhoto { results.add(it) }
        val shutter = r.frames.last()
        r.s.receive(DjiProtocol.Frame(0x20, shutter.sequence + 1, 0, 0x11, byteArrayOf(0)))
        assertEquals(1, results.size)
        r.s.receive(DjiProtocol.Frame(0x20, shutter.sequence, 0, 0x11, byteArrayOf(0)))
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)

        r.s.capturePhoto { results.add(it) }
        r.s.disconnect()
        assertEquals(TargetDelivery.State.UNKNOWN, results.last().state)
        assertEquals(3, results.size)
    }

    @Test fun gripPacketsRouteThroughAssignmentsToRecordingWithPreviewAndReconnect() {
        val rig = Rig()
        rig.auth()
        rig.status()
        val bridge = BridgeCoordinator(rig.s, rig.logs::add)
        val decoder = SonyCommandDecoder()
        val receipts = mutableListOf<TargetDelivery>()
        val previews = mutableListOf<String>()
        val base = rig.frames.size
        val ref = DeviceRef(LegacyDeviceRegistrations.djiAdapter, "camera-fixture")
        val camera = Device(DeviceId("action-6-fixture"), ref.adapter, "Camera fixture", DjiAssignmentRouting.capabilities)
        val directory = DeviceDirectory(mapOf(ref to camera))
        val adapters = DeviceAdapters(listOf(DeviceAdapter<Unit, TargetDelivery>(ref.adapter, {
            listOf(DeviceRegistration(ref, camera.label, camera.capabilities))
        }) { _, _, action, _, _, _, finish ->
            bridge.dispatchCameraAction(checkNotNull(DjiAssignmentRouting.mapping(action)), "Assigned control", finish)
        }))
        bridge.sonyCameraOutput = { key, mapping, modeAware ->
            val input = InputEvent.activation(DeviceId("grip-fixture"), ControlId(key.name), rig.time * 1_000_000)
            val action = Action(camera.id, checkNotNull(DjiAssignmentRouting.actionId(mapping, modeAware)))
            val engine = AssignmentEngine<TargetDelivery> { id -> adapters.endpoint(directory, id, Unit) { ActionRequest(Long.MAX_VALUE) } }
            engine.route(input, listOf(Assignment(input.trigger, listOf(action)))) { _, result -> receipts += result }
        }

        fun movie(preview: Boolean = false) {
            // A MOVIE press, repeated write while held, and release.
            for (code in listOf(0x0F, 0x0F, 0x0E)) {
                rig.time += 100
                val event = decoder.decode(byteArrayOf(1, code.toByte()), rig.time) ?: continue
                if (preview) bridge.preview(event) { _, action, _ -> previews += action }
                else bridge.accept(event)
            }
        }

        movie(preview = true)
        assertEquals(1, previews.size)
        assertEquals(base, rig.frames.size)
        movie()
        assertEquals(base + 1, rig.frames.size)
        val start = rig.frames.last()
        assertEquals(0x1D, start.set)
        assertEquals(3, start.id)
        rig.ack(start.sequence)
        assertTrue(receipts.isEmpty())
        rig.status(recording = true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, receipts.single().state)

        movie()
        assertEquals(base + 2, rig.frames.size)
        rig.ack()
        rig.status(recording = false)
        assertEquals(List(2) { TargetDelivery.State.ACKNOWLEDGED }, receipts.map { it.state })

        movie()
        assertEquals(base + 3, rig.frames.size)
        val interrupted = rig.frames.last().sequence
        rig.s.disconnect()
        assertEquals(TargetDelivery.State.UNKNOWN, receipts.last().state)
        rig.auth()
        rig.status()
        val reconnected = rig.frames.size
        rig.ack(interrupted)
        assertEquals(reconnected, rig.frames.size)
        assertEquals(3, receipts.size)
    }

    @Test fun recordingReportsObservedConfirmationAndDoesNotReplayOnLinkLoss() {
        val r = Rig()
        r.auth(); r.status()
        val results = mutableListOf<TargetDelivery>()
        r.s.record(true) { results += it }
        r.ack()
        assertTrue(results.isEmpty())
        r.status(true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.single().state)

        r.s.record(false) { results += it }
        val interrupted = r.frames.last().sequence
        r.s.disconnect()
        assertEquals(TargetDelivery.State.UNKNOWN, results.last().state)
        r.auth(); r.status(false); r.ack(interrupted)
        assertEquals(2, results.size)
    }

    @Test fun gamepadPinsKeepRecordingFramesOnTheirOwnLinksAcrossReconnect() {
        val primary = Rig()
        val secondary = Rig()
        val other = Rig()
        primary.auth(); primary.status()
        secondary.auth(); secondary.status()
        val addresses = mapOf(primary to "ride", secondary to "tripod", other to "replacement")
        var secondLink: Rig? = secondary
        val results = mutableListOf<TargetDelivery>()
        fun start(pin: String): Boolean {
            val output = gamepadCameraLink(pin, primary, secondLink) { rig ->
                addresses[rig]?.takeIf { rig.s.auth == DjiSession.Auth.AUTHORIZED }
            } ?: return false
            output.s.record(true, results::add)
            return true
        }

        val primaryBefore = primary.frames.size
        val secondaryBefore = secondary.frames.size
        assertTrue(start("tripod"))
        assertEquals(primaryBefore, primary.frames.size)
        assertEquals(secondaryBefore + 1, secondary.frames.size)
        val interrupted = secondary.frames.last().sequence

        // An acknowledgment and live status from another link cannot confirm a pending write.
        primary.ack(interrupted)
        primary.status()
        assertTrue(results.isEmpty())
        secondary.s.disconnect()
        assertEquals(TargetDelivery.State.UNKNOWN, results.single().state)
        assertFalse(start("tripod"))
        other.auth(); other.status()
        secondLink = other
        val otherBefore = other.frames.size
        assertFalse(start("tripod"))
        assertEquals(otherBefore, other.frames.size)
        assertEquals(primaryBefore, primary.frames.size)

        secondLink = secondary
        secondary.auth(); secondary.status(); secondary.ack(interrupted)
        val afterReconnect = secondary.frames.size
        assertEquals(1, results.size)
        assertTrue(start("ride"))
        primary.ack(); primary.status(recording = true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
        assertEquals(afterReconnect, secondary.frames.size)
        assertTrue(start("tripod"))
        secondary.ack(); secondary.status(recording = true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
        assertEquals(afterReconnect + 1, secondary.frames.size)
        assertEquals(primaryBefore + 1, primary.frames.size)
    }

    @Test fun routineCameraLinkLossUsesStepPolicyWithoutReplayingTheCommand() {
        for (continueOnFailure in listOf(false, true)) {
            val rig = Rig()
            rig.auth()
            rig.status()
            val runner = RoutineRunner({ rig.time }) {}
            val recording = rig.s.prepareRoutineRecording(true)
            var mediaRequests = 0
            val camera = RoutineRunner.Step("Camera", RoutineStepPolicy(6, continueOnFailure)) { _, finish ->
                recording { finish(it.toActionReceipt()) }
            }
            val media = RoutineRunner.Step("Android media", RoutineStepPolicy(1)) { _, finish ->
                mediaRequests++
                finish(TargetDelivery.sent("Play requested").toActionReceipt())
            }
            assertTrue(runner.start("Test take", listOf(camera, media)))
            val interrupted = rig.frames.last().sequence
            runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
            rig.s.disconnect()
            runner.connectionChanged(RoutineCameraLink.PRIMARY.connection)
            rig.auth()
            rig.status()
            val afterReconnect = rig.frames.size
            rig.ack(interrupted)
            repeat(3) { runner.tick() }

            assertEquals(if (continueOnFailure) 1 else 0, mediaRequests)
            assertEquals(afterReconnect, rig.frames.size)
            assertTrue(runner.summary.contains("Camera · Unconfirmed · Camera link ended"))
        }
    }

    @Test fun mappedRecordingReportsConfirmationOrDisconnectWithoutReplay() {
        val rig = Rig()
        rig.auth()
        rig.status()
        val bridge = BridgeCoordinator(rig.s, rig.logs::add)
        val results = mutableListOf<TargetDelivery>()
        bridge.dispatchCameraAction(MappingAction.START_RECORDING, "Casio", results::add)
        rig.ack()
        assertTrue(results.isEmpty())
        rig.status(true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.single().state)

        bridge.dispatchCameraAction(MappingAction.STOP_RECORDING, "Gamepad", results::add)
        val interrupted = rig.frames.last().sequence
        rig.s.disconnect()
        assertEquals(TargetDelivery.State.UNKNOWN, results.last().state)
        rig.auth()
        rig.status()
        val afterReconnect = rig.frames.size
        rig.ack(interrupted)
        assertEquals(afterReconnect, rig.frames.size)
        assertEquals(2, results.size)
    }

    @Test fun assignedSonyMacroUsesOneFreshPressAndPreservesUnassignedCombinedBehavior() {
        val r = Rig()
        val bridge = BridgeCoordinator(r.s, r.logs::add)
        var takePresses = 0
        var combinedPresses = 0
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.combinedOutput = { combinedPresses++ }
        bridge.sonyRoutine = { key -> TakeMacro.START.routine.takeIf { key == SonyKey.C1 } }
        bridge.sonyRoutineOutput = { _, _ -> takePresses++ }
        for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.C1, edge))
        for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
        assertEquals(1, takePresses)
        assertEquals(1, combinedPresses)
    }

    @Test fun gripRoutineReplacesButtonActionInEachTargetAndRunsOnce() {
        for (target in RemoteProfile.entries) {
            val r = Rig()
            val bridge = BridgeCoordinator(r.s, r.logs::add)
            bridge.selectProfile(target)
            var routines = 0
            var normalMedia = 0
            val dryRuns = mutableListOf<String>()
            bridge.sonyRoutine = { key -> TakeMacro.START.routine.takeIf { key == SonyKey.MOVIE } }
            bridge.sonyRoutineOutput = { _, _ -> routines++ }
            bridge.mediaOutput = { _, _ -> normalMedia++ }
            bridge.desktopOutput = { _, _ -> normalMedia++ }
            for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
            assertEquals(1, routines)
            assertEquals(0, normalMedia)
            assertTrue(r.frames.isEmpty())
            bridge.learnAssignment = { _, action, destination -> dryRuns += "$action · $destination" }
            for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
            assertEquals(listOf("Start take · Routine"), dryRuns)
            assertEquals(1, routines)
        }
    }

    private class Rig {
        var time = 100L
        val frames = mutableListOf<DjiProtocol.Frame>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        val logs = mutableListOf<String>()
        var autoWrite = true
        var onChanged: () -> Unit = {}
        val s = DjiSession(0x12345678,ByteArray(6),{time},{ bytes,done -> frames += DjiProtocol.decode(bytes)!!; if(autoWrite) done(true) else callbacks += done },logs::add,{ onChanged() })
        fun auth() { s.begin(true,1234); s.receive(DjiProtocol.Frame(2,77,0,0x19,DjiProtocol.connection(0xFF55,ByteArray(6),2,0))) }
        fun status(recording: Boolean = false, mode: Int = 1, power: Int = 0) {
            val b = ByteArray(38); b[0] = mode.toByte(); b[1] = if(recording) 3 else 1
            b[28] = power.toByte()
            s.receive(DjiProtocol.Frame(0,78,0x1D,2,b))
        }
        fun ack(seq: Int = frames.last().sequence, error: Boolean = false) { s.receive(DjiProtocol.Frame(0x20,seq,0x1D,3,byteArrayOf(if(error) 2 else 0,0,0,0,0))) }
    }
    @Test fun immediateAckIsNotAuthorization() {
        val r = Rig(); r.s.begin(true,1234)
        r.s.receive(DjiProtocol.Frame(0x20,r.frames.last().sequence,0,0x19,DjiProtocol.authReply(0xFF55)))
        assertEquals(DjiSession.Auth.WAITING_CAMERA,r.s.auth)
    }
    @Test fun authorizeOnlyAfterCameraRequestAndReplyWrite() {
        val r = Rig(); r.autoWrite = false; r.auth()
        assertEquals(DjiSession.Auth.REPLYING,r.s.auth)
        assertEquals(77,r.frames.last().sequence)
        r.callbacks.last()(true)
        assertEquals(DjiSession.Auth.AUTHORIZED,r.s.auth)
        assertEquals(Recording.UNKNOWN,r.s.recording)
    }
    @Test fun unknownRejectsToggleAndNoBlindReplay() {
        val r = Rig(); r.auth(); val before = r.frames.size; r.s.toggle(); assertEquals(before,r.frames.size)
        r.s.disconnect(); r.auth(); assertEquals(Recording.UNKNOWN,r.s.recording)
    }
    @Test fun successRequiresAckAndStatus() {
        val r = Rig(); r.auth(); r.status(); r.s.record(true)
        r.ack(); assertTrue(r.s.busy)
        r.status(true); assertFalse(r.s.busy); assertTrue(r.s.lastCommand.contains("Camera confirmed"))
    }
    @Test fun routineFollowsConfirmedCameraRecordingEdgesAndIgnoresAckAlone() {
        for (starting in listOf(true, false)) {
            val r = Rig()
            r.auth()
            r.status(recording = !starting)
            val runner = RoutineRunner({ r.time }) {}
            val target = if (starting) Recording.RECORDING else Recording.IDLE
            var wakeSignals = 0
            r.onChanged = { if (runner.observeRecording(RoutineCameraLink.PRIMARY) { r.s.recording }) wakeSignals++ }
            var runs = 0
            val steps = listOf(RoutineRunner.Step("Output", RoutineStepPolicy(1)) { _, finish ->
                runs++
                finish(TargetDelivery.sent("Sent").toActionReceipt())
            })
            assertTrue(runner.start("Follow camera", steps,
                RoutineRunner.Trigger(10_000, "Wait", RecordingRoutineStart(RoutineCameraLink.PRIMARY, target, r.s.recording)) { null }))
            r.s.record(starting)
            r.ack()
            runner.tick()
            assertEquals(0, runs)
            assertEquals(0, wakeSignals)
            r.status(recording = starting)
            r.status(recording = starting)
            assertEquals(1, wakeSignals)
            assertEquals(0, runs)
            repeat(2) { runner.tick() }
            assertEquals(1, runs)
        }
    }

    @Test fun statusBeforeAckCanConfirmButWrongSequenceCannot() {
        val r = Rig(); r.auth(); r.status(); r.s.record(true)
        val seq = r.frames.last().sequence
        r.status(true); assertTrue(r.s.busy)
        r.ack(seq+1); assertTrue(r.s.busy)
        r.ack(seq); assertFalse(r.s.busy)
    }
    @Test fun duplicatePressDuringCommandDoesNotSendAgain() {
        val r = Rig(); r.auth(); r.status(); r.s.toggle(); val count = r.frames.size
        r.s.toggle(); assertEquals(count,r.frames.size)
    }
    @Test fun timeoutOutcomeUnknownAndNoAutomaticRetry() {
        val r = Rig(); r.auth(); r.status(); r.s.toggle(); val count = r.frames.size
        r.time += 6001; r.s.tick()
        assertEquals(Recording.UNKNOWN,r.s.recording); assertFalse(r.s.busy); assertEquals(count,r.frames.size)
    }
    @Test fun uiReadinessExpiresWithoutWaitingForPeriodicTick() {
        val r = Rig(); assertFalse(r.s.hasFreshStatus)
        r.auth(); assertFalse(r.s.hasFreshStatus)
        r.status(); assertTrue(r.s.hasFreshStatus)
        r.time += 3000; assertTrue(r.s.hasFreshStatus)
        r.time++; assertFalse(r.s.hasFreshStatus)
        r.status(mode=5); assertTrue(r.s.hasFreshStatus)
        r.s.disconnect(); assertFalse(r.s.hasFreshStatus)
    }
    @Test fun routinePhotoRequiresTheOriginalAwakeSessionAndPhotoMode() {
        val r = Rig()
        r.auth()
        r.status(mode = 5)
        val beforeReconnect = r.s.prepareRoutinePhoto()
        r.s.disconnect()
        r.auth()
        r.status(mode = 5)
        val beforeSleep = r.s.prepareRoutinePhoto()
        r.status(mode = 5, power = 3)
        r.status(mode = 1)
        val inVideoMode = r.s.prepareRoutinePhoto()
        val before = r.frames.size
        val results = mutableListOf<TargetDelivery>()

        for (send in listOf(beforeReconnect, beforeSleep, inVideoMode)) send { results += it }
        assertEquals(before, r.frames.size)
        assertEquals(List(3) { TargetDelivery.State.FAILED }, results.map { it.state })

        r.status(mode = 5)
        r.s.prepareRoutinePhoto().invoke { results += it }
        val shutter = r.frames.last()
        assertEquals(before + 1, r.frames.size)
        assertEquals(0x11, shutter.id)
        assertEquals(3, results.size)
        r.s.receive(DjiProtocol.Frame(0x20, shutter.sequence, 0, 0x11, byteArrayOf(0)))
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
    }

    @Test fun routineModeRequiresTheOriginalAwakeSessionAndStatusReadback() {
        val r = Rig()
        r.auth()
        r.status()
        val beforeReconnect = r.s.prepareRoutineMode(photo = true)
        r.s.disconnect()
        r.auth()
        r.status()
        val beforeSleep = r.s.prepareRoutineMode(photo = true)
        r.status(power = 3)
        r.status()
        val results = mutableListOf<TargetDelivery>()
        val count = r.frames.size

        beforeReconnect { results += it }
        beforeSleep { results += it }
        assertEquals(count, r.frames.size)
        assertEquals(List(2) { TargetDelivery.State.FAILED }, results.map { it.state })

        r.s.prepareRoutineMode(photo = true).invoke { results += it }
        val mode = r.frames.last()
        assertEquals(count + 1, r.frames.size)
        assertEquals(4, mode.id)
        r.s.receive(DjiProtocol.Frame(0x20, mode.sequence, 0x1D, 4, byteArrayOf(0)))
        assertEquals(2, results.size)
        r.status(mode = 5)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
    }

    @Test fun sleepingCameraNeverReceivesARecordingCommand() {
        val r = Rig(); r.auth()
        val b = ByteArray(38); b[0] = 1; b[1] = 1; b[28] = 3
        r.s.receive(DjiProtocol.Frame(0,78,0x1D,2,b))
        assertTrue(r.s.hasFreshStatus); assertEquals(3,r.s.camera?.power)
        assertEquals(Recording.UNKNOWN,r.s.recording)
        val count = r.frames.size; r.s.toggle(); r.s.record(true)
        assertEquals(count,r.frames.size)
    }
    @Test fun routineRecordingRequiresTheSameAuthorizedSession() {
        val r = Rig()
        val beforeAuthorization = r.s.prepareRoutineRecording(true)
        r.auth()
        r.status()
        val beforeReconnect = r.s.prepareRoutineRecording(true)
        r.s.disconnect()
        r.auth()
        r.status()
        val count = r.frames.size
        val results = mutableListOf<TargetDelivery>()

        beforeAuthorization { results += it }
        beforeReconnect { results += it }
        assertEquals(count, r.frames.size)
        assertEquals(listOf(TargetDelivery.State.FAILED, TargetDelivery.State.FAILED), results.map { it.state })

        val fresh = r.s.prepareRoutineRecording(true)
        fresh { results += it }
        assertEquals(count + 1, r.frames.size)
        r.ack()
        r.status(true)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
    }
    @Test fun sleepInvalidatesPendingAndPreparedRoutineRecording() {
        val r = Rig()
        r.auth()
        r.status()
        val results = mutableListOf<TargetDelivery>()
        val delayed = r.s.prepareRoutineRecording(true)

        r.s.record(true) { results += it }
        val interrupted = r.frames.last().sequence
        r.status(power = 3)
        assertFalse(r.s.busy)
        val preparedWhileAsleep = r.s.prepareRoutineRecording(true)
        r.status(recording = true)
        r.ack(interrupted)
        assertEquals(TargetDelivery.State.UNKNOWN, results.single().state)

        val count = r.frames.size
        delayed { results += it }
        preparedWhileAsleep { results += it }
        assertEquals(count, r.frames.size)
        assertEquals(listOf(TargetDelivery.State.FAILED, TargetDelivery.State.FAILED), results.drop(1).map { it.state })

        val fresh = r.s.prepareRoutineRecording(false)
        fresh { results += it }
        assertEquals(count + 1, r.frames.size)
        r.ack()
        r.status()
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last().state)
    }
    @Test fun staleStatusBlocksNewRecord() {
        val r = Rig(); r.auth(); r.status(); val count = r.frames.size
        r.time += 3001; r.s.record(true)
        assertEquals(Recording.UNKNOWN,r.s.recording); assertEquals(count,r.frames.size)
    }
    @Test fun cameraRejectsPairingAndNoRetryLoop() {
        val r = Rig(); r.s.begin(true,1234)
        r.s.receive(DjiProtocol.Frame(2,77,0,0x19,DjiProtocol.connection(0xFF55,ByteArray(6),2,1)))
        assertEquals(DjiSession.Auth.FAILED,r.s.auth); assertEquals(1,r.frames.size)
    }
    @Test fun wrongCameraModelRejected() {
        val r = Rig(); r.s.begin(true,1234)
        r.s.receive(DjiProtocol.Frame(2,77,0,0x19,DjiProtocol.connection(0x1234,ByteArray(6),2,0)))
        assertEquals(DjiSession.Auth.FAILED,r.s.auth)
    }
    @Test fun transportFailureIsNotSuccess() {
        val r = Rig(); r.auth(); r.status(); r.autoWrite = false; r.s.record(true)
        r.callbacks.last()(false)
        assertFalse(r.s.busy); assertEquals(Recording.UNKNOWN,r.s.recording)
    }
    @Test fun staleTransportCallbackCannotAuthorizeNewSession() {
        val r = Rig(); r.autoWrite = false; r.auth(); val done = r.callbacks.last()
        r.s.disconnect(); done(true); assertEquals(DjiSession.Auth.DISCONNECTED,r.s.auth)
    }
    @Test fun oldWriteAndAckCannotConfirmRecordingAfterReconnect() {
        val r = Rig()
        r.auth()
        r.status()
        r.autoWrite = false
        r.s.record(true)
        val oldSequence = r.frames.last().sequence
        val oldCompletion = r.callbacks.last()

        r.s.disconnect()
        r.autoWrite = true
        r.auth()
        r.status()
        val recoveredCount = r.frames.size
        assertFalse(r.s.busy)
        oldCompletion(true)
        r.ack(oldSequence)
        assertEquals(recoveredCount, r.frames.size)
        assertEquals(Recording.IDLE, r.s.recording)

        r.s.record(true)
        val newSequence = r.frames.last().sequence
        assertNotEquals(oldSequence, newSequence)
        r.status(true)
        r.ack(oldSequence)
        assertTrue(r.s.busy)
        r.ack(newSequence)
        assertFalse(r.s.busy)
        assertTrue(r.s.lastCommand.contains("Camera confirmed"))
    }
    @Test fun pairingTimeoutFails() {
        val r = Rig(); r.s.begin(true,1234); r.time += 45001; r.s.tick(); assertEquals(DjiSession.Auth.FAILED,r.s.auth)
    }
    @Test fun idempotentStartAndStopDoNotEmitCommand() {
        val r = Rig(); r.auth(); r.status(); val count = r.frames.size
        r.s.record(false); assertEquals(count,r.frames.size)
        r.status(true); r.s.record(true); assertEquals(count,r.frames.size)
    }
    @Test fun deniedCommandDoesNotShowConfirmation() {
        val r = Rig(); r.auth(); r.status(); r.s.record(true); r.ack(error=true)
        assertFalse(r.s.busy); assertFalse(r.s.lastCommand.contains("confirmed"))
    }
    @Test fun oneByteOfficialRecordAckAccepted() {
        val r = Rig(); r.auth(); r.status(); r.s.record(true)
        r.s.receive(DjiProtocol.Frame(0x20,r.frames.last().sequence,0x1D,3,byteArrayOf(0)))
        r.status(true); assertFalse(r.s.busy); assertTrue(r.s.lastCommand.contains("confirmed"))
    }
    @Test fun movieMappingReleaseHoldsAndOtherKeysNeverRecord() {
        val r = Rig(); r.auth(); r.status()
        val bridge = BridgeCoordinator(r.s,r.logs::add); val decoder = SonyCommandDecoder()
        listOf("010E","0121","0120","0107","0109","0108","0106","024510","024550","024400","024710","024600").forEachIndexed { i,raw -> decoder.decode(hexBytes(raw),i*100L)?.let(bridge::accept) }
        val before = r.frames.size
        bridge.accept(decoder.decode(hexBytes("010F"),2000)!!)
        bridge.accept(decoder.decode(hexBytes("010F"),2100)!!)
        bridge.accept(decoder.decode(hexBytes("010E"),2200)!!)
        assertEquals(before+1,r.frames.size); assertEquals(3,r.frames.last().id)
    }
    @Test fun permissionsRadioAndPeripheralAreRequired() {
        val permissions = PermissionPolicy.required(36).toSet()
        assertTrue(PermissionPolicy.ready(36,permissions,true,true))
        permissions.forEach { assertFalse(PermissionPolicy.ready(36,permissions-it,true,true)) }
        assertFalse(PermissionPolicy.ready(36,permissions,false,true))
        assertFalse(PermissionPolicy.ready(36,permissions,true,false))
    }
    @Test fun explicitSonyPairingGestureNeverRecordsThenFirstWakeStillWorks() {
        val r = Rig(); r.auth(); r.status()
        val bridge = BridgeCoordinator(r.s,r.logs::add)
        val count = r.frames.size
        bridge.beginSonyPairing()
        bridge.accept(SonyEvent(SonyKey.C1,Edge.PRESS))
        bridge.accept(SonyEvent(SonyKey.MOVIE,Edge.PRESS))
        assertEquals(count,r.frames.size)
        bridge.finishSonyPairing()
        bridge.accept(SonyEvent(SonyKey.MOVIE,Edge.PRESS))
        assertEquals(count+1,r.frames.size)
    }
    @Test fun heldAndDelayedSonyInputCannotStartRecordingOnAReplacementCameraLink() {
        val r = Rig()
        val bridge = BridgeCoordinator(r.s, r.logs::add)
        val fence = SonyGalleryInputFence()
        bridge.setMapping(SonyKey.WIDE, MappingAction.START_RECORDING)
        r.auth()
        r.status()
        bridge.accept(SonyEvent(SonyKey.WIDE, Edge.PRESS, 0x20))

        r.s.disconnect()
        fence.cutOver(setOf(SonyKey.WIDE), 200)
        bridge.resetInput()
        r.auth()
        r.status()
        val before = r.frames.size

        fun receive(key: SonyKey, edge: Edge, receivedAt: Long, intensity: Int = 0) {
            val event = SonyEvent(key, edge, intensity)
            if (fence.allow(event, receivedAt)) bridge.accept(event)
        }
        receive(SonyKey.MOVIE, Edge.PRESS, 199)
        receive(SonyKey.MOVIE, Edge.RELEASE, 201)
        receive(SonyKey.WIDE, Edge.HOLD, 202, 0x60)
        receive(SonyKey.WIDE, Edge.RELEASE, 203)
        assertEquals(before, r.frames.size)

        receive(SonyKey.WIDE, Edge.PRESS, 204, 0x60)
        receive(SonyKey.WIDE, Edge.HOLD, 205, 0x70)
        assertEquals(before + 1, r.frames.size)
        assertEquals(3, r.frames.last().id)
    }
    @Test fun queuedButNotWrittenStatusCannotConfirmCommand() {
        val r = Rig(); r.auth(); r.status(); r.autoWrite = false; r.s.record(true)
        val seq = r.frames.last().sequence
        r.status(true); r.ack(seq)
        assertTrue(r.s.busy)
        r.callbacks.last()(true)
        assertTrue(r.s.busy)
        r.status(true); assertFalse(r.s.busy)
    }
    @Test fun lateRecordAckCannotConfirmExpiredOrStaleObservation() {
        val r=Rig();r.auth();r.status();r.s.record(true);val seq=r.frames.last().sequence;r.status(true)
        r.time+=3001;r.ack(seq);assertTrue(r.s.busy)
        r.status(true);assertFalse(r.s.busy)
        r.s.record(false);val stop=r.frames.last().sequence;r.status(false)
        r.time+=6001;r.ack(stop);assertFalse(r.s.busy);assertTrue(r.s.lastCommand.contains("outcome unknown"))
    }
}
