package app.gripbridge.core

import android.media.session.PlaybackState
import app.gripbridge.remote.MediaPlaybackCommand
import app.gripbridge.remote.DesktopMediaReport
import org.junit.Assert.*
import org.junit.Test

class RemoteProfileTest {
    @Test fun desktopModeRequiresAtLeastOneDirectComputerAction() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.DESKTOP_MEDIA)
        assertTrue(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))

        bridge.setMediaMapping(SonyKey.C1, MediaMappingAction.UNASSIGNED, RemoteProfile.DESKTOP_MEDIA)
        bridge.rideMarkerKey = { SonyKey.MOVIE }
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        bridge.rideMarkerKey = { null }
        bridge.sonyRoutine = { if (it == SonyKey.MOVIE) TakeMacro.START.routine else null }
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        bridge.sonyRoutine = { null }
        bridge.setMediaMapping(SonyKey.MOVIE, MediaMappingAction.UNASSIGNED, RemoteProfile.DESKTOP_MEDIA)
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
    }

    @Test fun combinedModeCountsOnlyTheComputerActionsAvailableThroughItsRouting() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        assertTrue(bridge.gripUsesDesktop(MediaMappingAction.PLAY_PAUSE))
        bridge.sonyRoutine = { if (it == SonyKey.MOVIE) TakeMacro.START.routine else null }
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.PLAY_PAUSE))
        bridge.sonyRoutine = { null }

        val unassigned = RockerRoute.defaults(RockerTarget.UNASSIGNED)
        var focus = RockerRoute(RockerTarget.DESKTOP, RockerAction.UNASSIGNED, RockerAction.UNASSIGNED)
        bridge.rockerRoute = { if (it == RockerMode.FOCUS) focus else unassigned }
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        focus = focus.copy(upper = RockerAction.VOLUME_UP)
        assertTrue(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        focus = focus.copy(upper = RockerAction.UNASSIGNED)
        bridge.wholeGripRouting = { true }
        assertTrue(bridge.gripUsesDesktop(MediaMappingAction.UNASSIGNED))
        focus = unassigned
        assertFalse(bridge.gripUsesDesktop(MediaMappingAction.PLAY_PAUSE))
    }

    @Test fun cameraDispatchUsesTheBankSelectedByTheRocker() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected primary camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.wholeGripRouting = { true }
        bridge.rockerRoute = { RockerRoute(RockerTarget.CAMERA, RockerAction.UNASSIGNED, RockerAction.UNASSIGNED) }
        bridge.bankCameraMapping = { _, _ -> MappingAction.CAPTURE_PHOTO }
        bridge.bankCameraDestination = { bank, _ -> if (bank == RockerMode.ZOOM) "Ride camera" else "Tripod camera" }
        val sent = mutableListOf<Pair<RockerMode, SonyKey>>()
        bridge.bankCameraOutput = { bank, key, _ -> sent.add(bank to key) }
        fun press(key: SonyKey) = Edge.entries.forEach { bridge.accept(SonyEvent(key, it)) }

        press(SonyKey.MOVIE)
        assertTrue(sent.isEmpty())
        press(SonyKey.TELE)
        press(SonyKey.MOVIE)
        press(SonyKey.FOCUS_FAR)
        press(SonyKey.MOVIE)
        assertEquals(listOf(RockerMode.ZOOM to SonyKey.MOVIE, RockerMode.FOCUS to SonyKey.MOVIE), sent)
        var dryRun = ""
        bridge.learnAssignment = { _, action, target -> dryRun = "$action · $target" }
        press(SonyKey.MOVIE)
        assertEquals("Take photo · FOCUS · Tripod camera", dryRun)
        assertEquals(2, sent.size)
    }

    @Test fun buttonTestUsesLiveBankResolutionWithoutSendingAnyCommand() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.wholeGripRouting = { true }
        bridge.rockerRoute = { bank ->
            RockerRoute.defaults(if (bank == RockerMode.ZOOM) RockerTarget.CAMERA else RockerTarget.DESKTOP)
        }
        bridge.bankCameraMapping = { _, _ -> MappingAction.CAPTURE_PHOTO }
        bridge.bankCameraDestination = { _, _ -> "Ride camera" }
        bridge.playbackDestination = { _, _, _ -> "Saved laptop" }
        val live = mutableListOf<MappingAction>()
        bridge.bankCameraOutput = { _, _, action -> live += action }
        bridge.desktopOutput = { _, _ -> error("Unexpected desktop command during test") }
        fun preview(key: SonyKey): Pair<String, String>? {
            var result: Pair<String, String>? = null
            Edge.entries.forEach { edge -> bridge.preview(SonyEvent(key, edge)) { _, action, target -> result = action to target } }
            return result
        }

        assertTrue(preview(SonyKey.MOVIE)?.first?.startsWith("Press the rocker") == true)
        preview(SonyKey.TELE)
        assertEquals("Take photo" to "ZOOM · Ride camera", preview(SonyKey.MOVIE))
        preview(SonyKey.FOCUS_FAR)
        assertEquals("Play or pause" to "FOCUS · Saved laptop", preview(SonyKey.MOVIE))
        assertEquals(RockerMode.FOCUS, bridge.activeGripBank)
        assertTrue(live.isEmpty())
        assertNull(bridge.learnAssignment)

        bridge.resetInput()
        preview(SonyKey.TELE)
        Edge.entries.forEach { bridge.accept(SonyEvent(SonyKey.MOVIE, it)) }
        assertEquals(listOf(MappingAction.CAPTURE_PHOTO), live)
    }

    @Test fun cameraGripMappingRoutesOnceAndShowsTheAssignedDestinationInDryRun() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.setMapping(SonyKey.MOVIE, MappingAction.CAPTURE_PHOTO)
        bridge.sonyCameraDestination = { _, _, _ -> "Saved camera · Reconnect camera" }
        val sent = mutableListOf<MappingAction>()
        bridge.sonyCameraOutput = { _, action, _ -> sent.add(action) }
        for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
        assertEquals(listOf(MappingAction.CAPTURE_PHOTO), sent)
        var summary = ""
        bridge.learnAssignment = { _, action, destination -> summary = "$action · $destination" }
        for (edge in Edge.entries) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
        assertEquals("Take photo · Saved camera · Reconnect camera", summary)
        assertEquals(1, sent.size)
    }

    @Test fun registeredGripOverrideKeepsDryRunAndExtendedControlGates() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        val assigned = mutableListOf<SonyKey>()
        val legacy = mutableListOf<SonyKey>()
        bridge.registeredSonyOutput = { key ->
            if (key == SonyKey.AF_ON) false else {
                assigned += key
                true
            }
        }
        bridge.sonyCameraOutput = { key, _, _ -> legacy += key }

        bridge.preview(SonyEvent(SonyKey.MOVIE, Edge.PRESS)) { _, _, _ -> }
        bridge.accept(SonyEvent(SonyKey.C1, Edge.PRESS))
        assertTrue(assigned.isEmpty())
        bridge.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        bridge.accept(SonyEvent(SonyKey.MOVIE, Edge.HOLD))
        bridge.accept(SonyEvent(SonyKey.MOVIE, Edge.RELEASE))
        bridge.accept(SonyEvent(SonyKey.AF_ON, Edge.PRESS))
        assertEquals(listOf(SonyKey.MOVIE), assigned)
        assertEquals(listOf(SonyKey.AF_ON), legacy)
    }

    @Test fun bankRoutineFollowsTheLastRockerWithoutChangingVolumeActions() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.wholeGripRouting = { true }
        bridge.rockerRoute = { RockerRoute.defaults(RockerTarget.ANDROID) }
        bridge.bankRoutine = { mode, key ->
            if (key != SonyKey.MOVIE) null
            else if (mode == RockerMode.ZOOM) TakeMacro.START.routine else TakeMacro.STOP.routine
        }
        val actions = mutableListOf<String>()
        bridge.sonyRoutineOutput = { _, routine -> actions += routine.label }
        bridge.rockerMediaOutput = { mode, _, action -> actions += "$mode:$action" }
        fun press(key: SonyKey) {
            for (edge in Edge.entries) bridge.accept(SonyEvent(key, edge))
        }
        press(SonyKey.MOVIE)
        assertTrue(actions.isEmpty())
        press(SonyKey.TELE)
        press(SonyKey.MOVIE)
        press(SonyKey.FOCUS_FAR)
        press(SonyKey.MOVIE)
        assertEquals(listOf("ZOOM:VOLUME_UP", "Start take", "FOCUS:VOLUME_UP", "Stop take"), actions)
        var dryRun = ""
        bridge.learnAssignment = { _, action, target -> dryRun = "$action · $target" }
        press(SonyKey.MOVIE)
        assertEquals("Stop take · Focus routine", dryRun)
        assertEquals(4, actions.size)
    }

    @Test fun sonyRideHighlightUsesOnePressAndBypassesTheCurrentTarget() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.wholeGripRouting = { true }
        bridge.rideMarkerKey = { SonyKey.MOVIE }
        bridge.mediaOutput = { _, _ -> error("Unexpected phone media") }
        bridge.desktopOutput = { _, _ -> error("Unexpected desktop media") }
        bridge.combinedOutput = { error("Unexpected combined action") }
        val actions = mutableListOf<SessionAction>()
        bridge.sessionOutput = actions::add
        for (profile in RemoteProfile.entries) {
            bridge.selectProfile(profile)
            for (edge in listOf(Edge.PRESS, Edge.HOLD, Edge.RELEASE)) bridge.accept(SonyEvent(SonyKey.MOVIE, edge))
        }
        assertEquals(List(RemoteProfile.entries.size) { SessionAction.ADD_HIGHLIGHT }, actions)
        var learned = ""
        bridge.learnAssignment = { key, action, target -> learned = "$key · $action · $target" }
        bridge.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        assertEquals("MOVIE · Add ride highlight · Ride session", learned)
        assertEquals(RemoteProfile.entries.size, actions.size)
    }

    @Test fun casioFindCyclesThroughIndividualProfilesAndLeavesCombinedForCamera() {
        assertEquals(RemoteProfile.ANDROID_MEDIA, RemoteProfile.CAMERA.casioFindTarget())
        assertEquals(RemoteProfile.DESKTOP_MEDIA, RemoteProfile.ANDROID_MEDIA.casioFindTarget())
        assertEquals(RemoteProfile.CAMERA, RemoteProfile.DESKTOP_MEDIA.casioFindTarget())
        assertEquals(RemoteProfile.CAMERA, RemoteProfile.COMBINED.casioFindTarget())
    }

    @Test fun rockerPlaybackIdentitySeparatesTheComputerAndAndroidPlayers() {
        val phone = RockerRoute.defaults(RockerTarget.ANDROID)
        val computer = RockerRoute.defaults(RockerTarget.DESKTOP)
        assertEquals(phone.playbackOutput("com.example.player"), phone.playbackOutput("com.example.player"))
        assertNotEquals(phone.playbackOutput("com.example.player"), phone.playbackOutput("com.example.other"))
        assertNotEquals(phone.playbackOutput("com.example.player"), computer.playbackOutput("com.example.player"))
        assertNull(RockerRoute.defaults(RockerTarget.CAMERA).playbackOutput(null))
    }

    @Test fun exclusiveCameraShutterBlocksTheOtherInput() {
        assertTrue(ShutterAccess.SHARED.allows(ShutterInput.SONY))
        assertTrue(ShutterAccess.SHARED.allows(ShutterInput.CASIO))
        assertTrue(ShutterAccess.CASIO.allows(ShutterInput.CASIO))
        assertFalse(ShutterAccess.CASIO.allows(ShutterInput.SONY))
        assertTrue(ShutterAccess.SONY.allows(ShutterInput.SONY))
        assertFalse(ShutterAccess.SONY.allows(ShutterInput.CASIO))
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.extendedControls = true
        bridge.setMapping(SonyKey.SHUTTER_FULL, MappingAction.CAPTURE_PHOTO)
        bridge.sonyShutterBlock = { "Reserved for watch" }
        val messages = mutableListOf<String>()
        bridge.reportBlockedOutput = { messages.add(it) }
        bridge.accept(SonyEvent(SonyKey.SHUTTER_FULL, Edge.PRESS))
        assertEquals(listOf("Reserved for watch"), messages)
        assertEquals("No command", camera.lastCommand)
    }

    @Test fun dryRunReportsGripAssignmentsWithoutDispatchingAnyOutput() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.rockerRoute = { mode ->
            RockerRoute.defaults(if (mode == RockerMode.FOCUS) RockerTarget.DESKTOP else RockerTarget.CAMERA)
        }
        bridge.sonyRoutine = { key -> TakeMacro.STOP.routine.takeIf { key == SonyKey.C1 } }
        bridge.routineDestination = { "Ride camera\nSaved computer · Reconnect computer" }
        bridge.sonyRoutineOutput = { _, _ -> error("Unexpected macro") }
        bridge.combinedOutput = { error("Unexpected combined action") }
        bridge.rockerCameraOutput = { error("Unexpected camera action") }
        bridge.desktopOutput = { _, _ -> error("Unexpected desktop action") }

        var cameraName = "Ride camera"
        bridge.cameraDestination = { cameraName }
        bridge.playbackDestination = { _, _, _ -> "Saved computer" }
        val learned = mutableListOf<Triple<SonyKey, String, String>>()
        bridge.learnAssignment = { key, action, target -> learned.add(Triple(key, action, target)) }
        bridge.accept(SonyEvent(SonyKey.TELE, Edge.PRESS, 0x50))
        bridge.accept(SonyEvent(SonyKey.TELE, Edge.HOLD, 0x60))
        bridge.accept(SonyEvent(SonyKey.TELE, Edge.RELEASE))
        cameraName = "Tripod camera"
        bridge.accept(SonyEvent(SonyKey.TELE, Edge.PRESS, 0x50))
        bridge.accept(SonyEvent(SonyKey.FOCUS_NEAR, Edge.PRESS, 0x50))
        bridge.accept(SonyEvent(SonyKey.C1, Edge.PRESS))
        assertEquals(listOf(
            Triple(SonyKey.TELE, "Start recording", "Ride camera"),
            Triple(SonyKey.TELE, "Start recording", "Tripod camera"),
            Triple(SonyKey.FOCUS_NEAR, "Play or pause", "Saved computer"),
            Triple(SonyKey.C1, "Stop take", "Ride camera\nSaved computer · Reconnect computer"),
        ), learned)
    }

    @Test fun sonyPlaybackPreviewUsesTheAssignedActionInBothProfileModes() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.playbackDestination = { _, _, action ->
            if (action == MediaMappingAction.LIKE_TRACK) "Spotify" else "Other player"
        }
        bridge.mediaOutput = { _, _ -> error("Preview sent a phone media command") }
        bridge.rockerMediaOutput = { _, _, _ -> error("Preview sent a bank media command") }
        fun preview(key: SonyKey): Pair<String, String>? {
            var result: Pair<String, String>? = null
            Edge.entries.forEach { edge ->
                bridge.preview(SonyEvent(key, edge, 0x50)) { _, action, target -> result = action to target }
            }
            return result
        }

        bridge.selectProfile(RemoteProfile.ANDROID_MEDIA)
        bridge.setMediaMapping(SonyKey.MOVIE, MediaMappingAction.LIKE_TRACK)
        assertEquals("Like current Spotify song" to "Spotify", preview(SonyKey.MOVIE))

        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.wholeGripRouting = { true }
        bridge.rockerRoute = { RockerRoute.defaults(RockerTarget.ANDROID) }
        bridge.bankMediaMapping = { _, _, _ -> MediaMappingAction.LIKE_TRACK }
        assertEquals("Volume up" to "FOCUS · Other player", preview(SonyKey.FOCUS_FAR))
        assertEquals("Like current Spotify song" to "FOCUS · Spotify", preview(SonyKey.MOVIE))
    }

    @Test fun combinedRockerRoutesEachPhysicalModeToOneTarget() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        var bridgeOwnsCamera = true
        val coordinator = BridgeCoordinator(camera, {}, { bridgeOwnsCamera })
        val calls = mutableListOf<String>()
        val routes = mapOf(
            RockerMode.ZOOM to RockerRoute.defaults(RockerTarget.CAMERA),
            RockerMode.FOCUS to RockerRoute.defaults(RockerTarget.DESKTOP)
        ).toMutableMap()
        coordinator.rockerRoute = routes::getValue
        coordinator.rockerCameraOutput = { calls.add("camera:$it") }
        coordinator.desktopOutput = { _, action -> calls.add("desktop:$action") }
        coordinator.mediaOutput = { _, action -> calls.add("phone:$action") }
        coordinator.combinedOutput = { calls.add("movie") }
        coordinator.selectProfile(RemoteProfile.COMBINED)

        val decoder = SonyCommandDecoder()
        var now = 0L
        fun press(vararg packets: String) {
            for (packet in packets) {
                decoder.decode(hexBytes(packet), now)?.let(coordinator::accept)
                now += 100
            }
        }
        press("024530", "024550", "024560", "024400", "024760", "024600")
        press("026D50", "026D50", "026C00", "026B50", "026A00", "010F", "010E")
        assertEquals(
            listOf("camera:START_RECORDING", "camera:STOP_RECORDING", "desktop:NEXT_TRACK", "desktop:PLAY_PAUSE", "movie"),
            calls
        )

        routes[RockerMode.FOCUS] = RockerRoute.defaults(RockerTarget.ANDROID).copy(upper = RockerAction.UNASSIGNED)
        press("026D50", "026C00", "026B50", "026A00")
        assertEquals("phone:PLAY_PAUSE", calls.last())
        assertEquals(6, calls.size)

        bridgeOwnsCamera = false
        press("024560", "024400", "026B50", "026A00")
        bridgeOwnsCamera = true
        coordinator.beginSonyPairing()
        press("026B50", "026A00")
        coordinator.finishSonyPairing()
        coordinator.selectProfile(RemoteProfile.CAMERA)
        press("026B50", "026A00")
        assertEquals(6, calls.size)
    }

    @Test fun halfShutterFiresOnReleaseOnlyWhenThePressNeverReachedFull() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera command") }, {}, {})
        val coordinator = BridgeCoordinator(camera, {})
        val actions = mutableListOf<MediaMappingAction>()
        val decoder = SonyCommandDecoder()
        var now = 0L
        fun press(vararg packets: String) {
            for (packet in packets) {
                decoder.decode(hexBytes(packet), now)?.let(coordinator::accept)
                now += 100
            }
        }
        coordinator.selectProfile(RemoteProfile.ANDROID_MEDIA)
        coordinator.mediaOutput = { _, action -> actions.add(action) }
        coordinator.setMediaMapping(SonyKey.SHUTTER_HALF, MediaMappingAction.PLAY_PAUSE)
        coordinator.setMediaMapping(SonyKey.SHUTTER_FULL, MediaMappingAction.NEXT_TRACK)

        press("0107", "0107")
        assertTrue(actions.isEmpty())
        press("0106", "0106")
        assertEquals(listOf(MediaMappingAction.PLAY_PAUSE), actions)

        press("0107", "0109", "0109", "0108", "0107", "0106")
        assertEquals(listOf(MediaMappingAction.PLAY_PAUSE, MediaMappingAction.NEXT_TRACK), actions)

        press("0107")
        coordinator.resetInput()
        press("0106")
        press("0107")
        coordinator.selectProfile(RemoteProfile.DESKTOP_MEDIA)
        coordinator.selectProfile(RemoteProfile.ANDROID_MEDIA)
        press("0106")
        assertEquals(2, actions.size)
    }

    @Test fun focusAndAfOnUseIndependentAndroidAndDesktopAssignments() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera command") }, {}, {})
        val coordinator = BridgeCoordinator(camera, {})
        val android = mutableListOf<MediaMappingAction>()
        val desktop = mutableListOf<MediaMappingAction>()
        coordinator.mediaOutput = { _, action -> android.add(action) }
        coordinator.desktopOutput = { _, action -> desktop.add(action) }
        val androidProfile = RemoteProfile.ANDROID_MEDIA
        val desktopProfile = RemoteProfile.DESKTOP_MEDIA
        val addedKeys = listOf(SonyKey.FOCUS_FAR, SonyKey.FOCUS_NEAR, SonyKey.AF_ON, SonyKey.SHUTTER_HALF)
        for (key in addedKeys) {
            assertEquals(MappingAction.UNASSIGNED, coordinator.mapping(key))
            assertEquals(MediaMappingAction.UNASSIGNED, coordinator.mediaMapping(key, androidProfile))
            assertEquals(MediaMappingAction.UNASSIGNED, coordinator.mediaMapping(key, desktopProfile))
        }
        coordinator.setMediaMapping(SonyKey.AF_ON, MediaMappingAction.PLAY_PAUSE, androidProfile)
        coordinator.setMediaMapping(SonyKey.FOCUS_NEAR, MediaMappingAction.NEXT_TRACK, desktopProfile)

        for (profile in listOf(androidProfile, desktopProfile)) {
            coordinator.selectProfile(profile)
            for (key in addedKeys) {
                for (edge in Edge.entries) coordinator.accept(SonyEvent(key, edge))
            }
        }
        assertEquals(listOf(MediaMappingAction.PLAY_PAUSE), android)
        assertEquals(listOf(MediaMappingAction.NEXT_TRACK), desktop)
    }

    @Test fun combinedMovieReportsIndependentOutcomesAndIgnoresAnOldCameraCallback() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Camera went through the individual route") }, {}, {})
        val coordinator = BridgeCoordinator(camera, {})
        val combined = CombinedDispatch()
        val completion = mutableListOf<(TargetDelivery) -> Unit>()
        val plan = CombinedActions(photo = true, android = MediaMappingAction.PLAY_PAUSE, desktop = MediaMappingAction.NEXT_TRACK)
        val calls = mutableListOf<String>()
        var confirmations = 0
        var desktopReady = false
        coordinator.combinedOutput = {
            combined.send(plan,
                photo = { calls.add("Camera"); completion.add(it) },
                android = { calls.add("Android"); TargetDelivery.sent("Pause requested") },
                desktop = {
                    calls.add("Desktop")
                    if (desktopReady) TargetDelivery.sent("Next track requested") else TargetDelivery.failed("Desktop disconnected")
                },
                onSuccess = { confirmations++ },
            )
        }
        coordinator.selectProfile(RemoteProfile.COMBINED)
        coordinator.accept(SonyEvent(SonyKey.C1, Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.HOLD))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.RELEASE))
        assertEquals(listOf("Camera", "Android", "Desktop"), calls)
        assertTrue(combined.summary().contains("Partial success"))
        completion[0](TargetDelivery.sent("Photo requested"))
        assertEquals(0, confirmations)

        desktopReady = true
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        completion[0](TargetDelivery.failed("Old camera result"))
        assertEquals(TargetDelivery.State.WAITING, combined.results[CombinedDispatch.Target.CAMERA]?.state)
        assertEquals(0, confirmations)
        completion[1](TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Shutter acknowledged"))
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, combined.results[CombinedDispatch.Target.CAMERA]?.state)
        completion[1](TargetDelivery.sent("Duplicate result"))
        assertEquals(1, confirmations)

        combined.clear()
        completion[1](TargetDelivery.failed("Late result"))
        assertTrue(combined.results.isEmpty())
    }


    @Test fun desktopUsesItsOwnMappingsAndOnlyOneRoutePerPress() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Camera route received media input") }, {}, {})
        val coordinator = BridgeCoordinator(camera, {})
        val android = mutableListOf<MediaMappingAction>()
        val desktop = mutableListOf<MediaMappingAction>()
        coordinator.mediaOutput = { _, action -> android.add(action) }
        coordinator.desktopOutput = { _, action -> desktop.add(action) }
        coordinator.setMediaMapping(SonyKey.C1, MediaMappingAction.UNASSIGNED, RemoteProfile.DESKTOP_MEDIA)

        coordinator.selectProfile(RemoteProfile.DESKTOP_MEDIA)
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.HOLD))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.RELEASE))
        coordinator.accept(SonyEvent(SonyKey.C1, Edge.PRESS))
        assertEquals(listOf(MediaMappingAction.PLAY_PAUSE), desktop)
        assertTrue(android.isEmpty())

        coordinator.selectProfile(RemoteProfile.ANDROID_MEDIA)
        coordinator.accept(SonyEvent(SonyKey.C1, Edge.RELEASE))
        coordinator.accept(SonyEvent(SonyKey.C1, Edge.PRESS))
        assertEquals(listOf(MediaMappingAction.NEXT_TRACK), android)
        assertEquals(1, desktop.size)
    }

    @Test fun desktopReportsHaveOnlyTwoMediaBitsAndARelease() {
        assertArrayEquals(byteArrayOf(1), DesktopMediaReport.forAction(MediaMappingAction.PLAY_PAUSE))
        assertArrayEquals(byteArrayOf(2), DesktopMediaReport.forAction(MediaMappingAction.NEXT_TRACK))
        assertArrayEquals(byteArrayOf(0), DesktopMediaReport.neutral())
        assertNull(DesktopMediaReport.forAction(MediaMappingAction.UNASSIGNED))
    }

    @Test fun mediaProfileUsesItsOwnMappingsAndDoesNotDispatchAnyCameraWrites() {
        val cameraWrites = mutableListOf<ByteArray>()
        val video = DjiSession(1, ByteArray(6), { 100L }, { bytes, done -> cameraWrites += bytes; done(true) }, {}, {})
        video.begin(true, 1234)
        video.receive(DjiProtocol.Frame(2, 7, 0, 0x19, DjiProtocol.connection(0xFF55, ByteArray(6), 2, 0)))
        video.receive(DjiProtocol.Frame(0, 8, 0x1D, 2, ByteArray(38).apply { this[0] = 1; this[1] = 1 }))
        val coordinator = BridgeCoordinator(video, {})
        val mediaActions = mutableListOf<MediaMappingAction>()
        coordinator.mediaOutput = { _, action -> mediaActions.add(action) }
        coordinator.setMapping(SonyKey.WIDE, MappingAction.CAPTURE_PHOTO)
        coordinator.setMediaMapping(SonyKey.WIDE, MediaMappingAction.NEXT_TRACK)
        coordinator.selectProfile(RemoteProfile.ANDROID_MEDIA)
        val before = cameraWrites.size
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.HOLD))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.RELEASE))
        coordinator.accept(SonyEvent(SonyKey.WIDE, Edge.PRESS, 0x10))
        coordinator.accept(SonyEvent(SonyKey.WIDE, Edge.HOLD, 0x50))
        coordinator.accept(SonyEvent(SonyKey.WIDE, Edge.HOLD, 0x70))
        assertEquals(listOf(MediaMappingAction.PLAY_PAUSE, MediaMappingAction.NEXT_TRACK), mediaActions)
        assertEquals(before, cameraWrites.size)
        coordinator.selectProfile(RemoteProfile.CAMERA)
        assertEquals(MappingAction.CAPTURE_PHOTO, coordinator.mapping(SonyKey.WIDE))
        coordinator.accept(SonyEvent(SonyKey.MOVIE, Edge.PRESS))
        assertEquals(before + 1, cameraWrites.size)
        assertEquals(2, mediaActions.size)
    }

    @Test fun staleCallbacksAndHeldButtonsNeedAReleaseAfterCutover() {
        val fence = SonyGalleryInputFence()
        fence.cutOver(setOf(SonyKey.WIDE), 100)
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE, Edge.PRESS), 98))
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE, Edge.HOLD), 101))
        assertFalse(fence.allow(SonyEvent(SonyKey.WIDE, Edge.HOLD, 0x50), 102))
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE, Edge.RELEASE), 103))
        assertTrue(fence.allow(SonyEvent(SonyKey.MOVIE, Edge.PRESS), 104))
        assertFalse(fence.allow(SonyEvent(SonyKey.WIDE, Edge.RELEASE), 105))
        assertTrue(fence.allow(SonyEvent(SonyKey.WIDE, Edge.PRESS, 0x50), 106))
    }

    @Test fun playbackUsesCurrentStateAndTheExactAdvertisedCapability() {
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE
        assertEquals(MediaPlaybackCommand.PLAY, MediaPlaybackCommand.resolve(MediaMappingAction.PLAY_PAUSE, PlaybackState.STATE_PAUSED, actions))
        assertEquals(MediaPlaybackCommand.PAUSE, MediaPlaybackCommand.resolve(MediaMappingAction.PLAY_PAUSE, PlaybackState.STATE_PLAYING, actions))
        assertNull(MediaPlaybackCommand.resolve(MediaMappingAction.PLAY_PAUSE, PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PLAY))
        assertNull(MediaPlaybackCommand.resolve(MediaMappingAction.PLAY_PAUSE, PlaybackState.STATE_BUFFERING, actions))
        assertNull(MediaPlaybackCommand.resolve(MediaMappingAction.NEXT_TRACK, PlaybackState.STATE_PLAYING, actions))
        assertEquals(MediaPlaybackCommand.NEXT, MediaPlaybackCommand.resolve(MediaMappingAction.NEXT_TRACK,
            PlaybackState.STATE_PLAYING, PlaybackState.ACTION_SKIP_TO_NEXT))
    }

    @Test fun systemResumeStaysOnPhoneAndTheDesktopReportKeepsItsOriginalBits() {
        val phoneOnly = listOf(MediaMappingAction.PLAY, MediaMappingAction.PAUSE, MediaMappingAction.RESUME_LAST,
            MediaMappingAction.SEEK_BACK, MediaMappingAction.SEEK_FORWARD)
        assertTrue(MediaMappingAction.options(forDesktop = false).containsAll(phoneOnly))
        assertTrue(MediaMappingAction.options(forDesktop = true).none { it in phoneOnly })
        assertTrue(phoneOnly.all { DesktopMediaReport.forAction(it) == null })
        assertTrue(RockerAction.options(RockerTarget.DESKTOP).none { it.media in phoneOnly })
        for ((action, bit) in listOf(
            MediaMappingAction.PREVIOUS_TRACK to 4, MediaMappingAction.VOLUME_UP to 8,
            MediaMappingAction.VOLUME_DOWN to 16, MediaMappingAction.MUTE to 32,
        )) {
            assertTrue(action in MediaMappingAction.options(forDesktop = true))
            assertArrayEquals(byteArrayOf(bit.toByte()), DesktopMediaReport.forAction(action))
        }
    }

    @Test fun rockerPressSelectsTheWholeGripBankAndAdjustsThatOutputOnlyOnce() {
        val camera = DjiSession(1, ByteArray(6), { 100L }, { _, _ -> error("Unexpected camera transport") }, {}, {})
        val bridge = BridgeCoordinator(camera, {})
        bridge.selectProfile(RemoteProfile.COMBINED)
        bridge.wholeGripRouting = { true }
        bridge.rockerRoute = { RockerRoute.defaults(if (it == RockerMode.ZOOM) RockerTarget.ANDROID else RockerTarget.DESKTOP) }
        val calls = mutableListOf<String>()
        bridge.rockerMediaOutput = { bank, _, action -> calls.add("$bank:$action") }
        bridge.desktopOutput = { _, action -> calls.add("desktop:$action") }
        bridge.combinedOutput = { error("Combined fan-out must stay off in bank mode") }
        fun event(key: SonyKey, edge: Edge = Edge.PRESS) = bridge.accept(SonyEvent(key, edge))

        event(SonyKey.MOVIE)
        assertTrue(calls.isEmpty())
        event(SonyKey.TELE)
        event(SonyKey.TELE, Edge.HOLD)
        event(SonyKey.MOVIE)
        event(SonyKey.SHUTTER_HALF)
        event(SonyKey.FOCUS_FAR)
        event(SonyKey.SHUTTER_HALF, Edge.RELEASE)
        event(SonyKey.C1)
        assertEquals(RockerMode.FOCUS, bridge.activeGripBank)
        event(SonyKey.TELE, Edge.RELEASE)
        event(SonyKey.TELE)
        event(SonyKey.MOVIE)
        assertEquals(listOf("ZOOM:VOLUME_UP", "ZOOM:PLAY_PAUSE", "desktop:VOLUME_UP", "desktop:NEXT_TRACK",
            "ZOOM:VOLUME_UP", "ZOOM:PLAY_PAUSE"), calls)
        bridge.resetInput()
        event(SonyKey.MOVIE)
        assertNull(bridge.activeGripBank)
        assertEquals(6, calls.size)
    }

    @Test fun directPlaybackAndSeekRequireTheirAdvertisedFlags() {
        val cases = listOf(
            Triple(MediaMappingAction.PREVIOUS_TRACK, PlaybackState.ACTION_SKIP_TO_PREVIOUS, MediaPlaybackCommand.PREVIOUS),
            Triple(MediaMappingAction.PLAY, PlaybackState.ACTION_PLAY, MediaPlaybackCommand.PLAY),
            Triple(MediaMappingAction.PAUSE, PlaybackState.ACTION_PAUSE, MediaPlaybackCommand.PAUSE),
            Triple(MediaMappingAction.SEEK_BACK, PlaybackState.ACTION_SEEK_TO, MediaPlaybackCommand.SEEK_BACK),
            Triple(MediaMappingAction.SEEK_FORWARD, PlaybackState.ACTION_SEEK_TO, MediaPlaybackCommand.SEEK_FORWARD),
        )
        for ((action, flag, command) in cases) {
            assertEquals(command, MediaPlaybackCommand.resolve(action, PlaybackState.STATE_PAUSED, flag))
            assertNull(MediaPlaybackCommand.resolve(action, PlaybackState.STATE_PAUSED, PlaybackState.ACTION_SKIP_TO_NEXT))
        }
    }

    @Test fun seekUsesPositionUpdateTimeAndStaysWithinDuration() {
        val back = MediaPlaybackCommand.SEEK_BACK
        val ahead = MediaPlaybackCommand.SEEK_FORWARD
        val paused = PlaybackState.STATE_PAUSED
        val playing = PlaybackState.STATE_PLAYING
        assertEquals(0L, back.seekDestination(paused, 5_000L, 0f, 0L, 5_000L, 45_000L))
        assertEquals(45_000L, ahead.seekDestination(paused, 43_000L, 0f, 0L, 5_000L, 45_000L))
        assertEquals(27_000L, ahead.seekDestination(playing, 15_000L, 2f, 4_000L, 5_000L, 45_000L))
        assertNull(ahead.seekDestination(paused, -1L, 0f, 0L, 5_000L, 45_000L))
        assertNull(ahead.seekDestination(paused, 15_000L, 0f, 0L, 5_000L, -1L))
        assertNull(ahead.seekDestination(playing, 15_000L, 1f, 6_000L, 5_000L, 45_000L))
    }
}
