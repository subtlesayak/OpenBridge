package app.gripbridge.core

enum class MappingAction { UNASSIGNED, TOGGLE_RECORDING, START_RECORDING, STOP_RECORDING, NEXT_MODE, CAPTURE_PHOTO, PHOTO_MODE, VIDEO_MODE }
class BridgeCoordinator(private val session: DjiSession, private val log: (String) -> Unit, private val cameraActionsAllowed: () -> Boolean = { true }) {
    private val mappings = mutableMapOf<SonyKey, MappingAction>()
    private val mediaMappings = mutableMapOf<SonyKey, MediaMappingAction>()
    private val desktopMappings = mutableMapOf<SonyKey, MediaMappingAction>()
    private val press = RemoteActionPress()
    var profile = RemoteProfile.CAMERA; private set
    internal var mediaOutput: (SonyKey, MediaMappingAction) -> Unit = { _, _ -> }
    internal var desktopOutput: (SonyKey, MediaMappingAction) -> Unit = { _, _ -> }
    internal var rockerMediaOutput: (RockerMode, SonyKey, MediaMappingAction) -> Unit = { _, key, action -> mediaOutput(key, action) }
    internal var combinedOutput: () -> Unit = {}
    internal var combinedPreview: () -> String = { "Configured targets" }
    internal var playbackDestination: (RemoteProfile, RockerMode?, MediaMappingAction?) -> String =
        { profile, _, _ -> profile.label() }
    internal var rideMarkerKey: () -> SonyKey? = { null }
    internal var sessionOutput: (SessionAction) -> Unit = {}
    internal var sonyRoutine: (SonyKey) -> RoutineRef? = { null }
    internal var bankRoutine: (RockerMode, SonyKey) -> RoutineRef? = { _, _ -> null }
    internal var registeredSonyOutput: (SonyKey) -> Boolean = { false }
    internal var sonyRoutineOutput: (SonyKey, RoutineRef) -> Unit = { _, _ -> }
    internal var routineLabel: (RoutineRef) -> String = RoutineRef::label
    internal var routineDestination: (RoutineRef) -> String = { "" }
    internal var sonyShutterBlock: () -> String? = { null }
    internal var rockerBlock: (RockerMode) -> String? = { null }
    internal var reportBlockedOutput: (String) -> Unit = log
    internal var cameraDestination: () -> String = { "DJI camera" }
    internal var sonyCameraDestination: (SonyKey, MappingAction, Boolean) -> String = { _, _, _ -> cameraDestination() }
    internal var sonyCameraOutput: (SonyKey, MappingAction, Boolean) -> Unit = { key, action, modeAware ->
        if (modeAware) session.shutterByMode() else dispatchCameraAction(action, key.name)
    }
    internal var learnAssignment: ((SonyKey, String, String) -> Unit)? = null
    internal var wholeGripRouting: () -> Boolean = { false }
    internal var activeGripBank: RockerMode? = null; private set
    internal var bankMediaMapping: (RockerMode, SonyKey, RemoteProfile) -> MediaMappingAction = { _, key, target -> mediaMapping(key, target) }
    internal var bankCameraMapping: (RockerMode, SonyKey) -> MappingAction = { _, key -> mapping(key) }
    internal var rockerRoute: (RockerMode) -> RockerRoute = { RockerRoute.defaults(RockerTarget.UNASSIGNED) }
    internal var rockerCameraOutput: (MappingAction) -> Unit = { dispatchCameraAction(it, "Sony rocker") }
    internal var bankCameraDestination: (RockerMode, MappingAction) -> String = { _, _ -> cameraDestination() }
    internal var bankCameraOutput: (RockerMode, SonyKey, MappingAction) -> Unit = { _, _, action -> rockerCameraOutput(action) }

    fun selectProfile(value: RemoteProfile) {
        if (profile == value) return
        resetInput()
        profile = value
    }
    var zoomThreshold = 0x50
        set(value) { require(value in 0..255); field = value }
    var extendedControls = false
    var modeAwareShutter = false
    fun setMapping(key: SonyKey, action: MappingAction) {
        require(key in assignableRemoteKeys)
        mappings[key] = action
    }
    fun mapping(key: SonyKey) = mappings[key] ?: defaultMapping(key)
    fun setMediaMapping(key: SonyKey, action: MediaMappingAction, target: RemoteProfile = RemoteProfile.ANDROID_MEDIA) {
        require(key in assignableRemoteKeys)
        require(target != RemoteProfile.DESKTOP_MEDIA || action.availableOnDesktop)
        mediaAssignments(target)[key] = action
    }
    fun mediaMapping(key: SonyKey, target: RemoteProfile = RemoteProfile.ANDROID_MEDIA) =
        mediaAssignments(target)[key] ?: defaultMediaMapping(key)

    private fun mediaAssignments(target: RemoteProfile) = when (target) {
        RemoteProfile.ANDROID_MEDIA -> mediaMappings
        RemoteProfile.DESKTOP_MEDIA -> desktopMappings
        RemoteProfile.CAMERA, RemoteProfile.COMBINED -> error("This profile has its own action mappings")
    }

    internal fun gripUsesDesktop(combinedAction: MediaMappingAction): Boolean {
        val marker = rideMarkerKey()
        fun canUseDirectMapping(key: SonyKey) = key != marker && sonyRoutine(key) == null
        return when (profile) {
            RemoteProfile.DESKTOP_MEDIA -> assignableRemoteKeys.any { key ->
                canUseDirectMapping(key) && mediaMapping(key, profile) != MediaMappingAction.UNASSIGNED
            }
            RemoteProfile.COMBINED -> if (wholeGripRouting()) {
                // A desktop bank always maps both rocker directions to volume.
                RockerMode.entries.any { rockerRoute(it).target == RockerTarget.DESKTOP }
            } else {
                (canUseDirectMapping(SonyKey.MOVIE) && combinedAction != MediaMappingAction.UNASSIGNED) ||
                    RockerMode.entries.any { mode ->
                        val route = rockerRoute(mode)
                        route.target == RockerTarget.DESKTOP &&
                            ((canUseDirectMapping(mode.upper) && route.upper != RockerAction.UNASSIGNED) ||
                                (canUseDirectMapping(mode.lower) && route.lower != RockerAction.UNASSIGNED))
                    }
            }
            else -> false
        }
    }
    var remoteActionsArmed = true; private set
    fun resetInput() {
        press.clear()
        activeGripBank = null
    }
    fun beginSonyPairing() { remoteActionsArmed = false; resetInput(); log("Remote actions suspended for Sony pairing") }
    fun finishSonyPairing() { remoteActionsArmed = true; log("Remote actions enabled automatically after Sony pairing") }
    internal fun preview(event: SonyEvent, result: (SonyKey, String, String) -> Unit) {
        val previous = learnAssignment
        learnAssignment = result
        try {
            accept(event)
        } finally {
            learnAssignment = previous
        }
    }

    fun accept(event: SonyEvent) {
        if (!cameraActionsAllowed()) { resetInput(); log("Camera gallery owns the session; remote action ignored"); return }
        if (!remoteActionsArmed) { log("${event.key} ${event.edge}: logged only during Sony pairing"); return }
        if (event.key == rideMarkerKey()) {
            if (press.ready(event, zoomThreshold)) {
                if (learnAssignment == null && registeredSonyOutput(event.key)) return
                val action = SessionAction.ADD_HIGHLIGHT
                route(event.key, action.label, "Ride session") { sessionOutput(action) }
            }
            return
        }
        if (profile == RemoteProfile.COMBINED && wholeGripRouting()) {
            acceptBankedGrip(event)
            return
        }
        if (!press.ready(event, zoomThreshold)) return
        val configuredControl = profile != RemoteProfile.CAMERA || extendedControls ||
            event.key !in setOf(SonyKey.C1, SonyKey.SHUTTER_FULL)
        if (configuredControl && learnAssignment == null && registeredSonyOutput(event.key)) return
        val routine = sonyRoutine(event.key)
        if (routine != null) {
            val destination = if (learnAssignment == null) "" else routineDestination(routine).ifBlank { "Routine" }
            route(event.key, routineLabel(routine), destination) { sonyRoutineOutput(event.key, routine) }
            return
        }
        if (profile == RemoteProfile.COMBINED) {
            when {
                event.key == SonyKey.MOVIE -> route(event.key, "Combined actions", combinedPreview(), combinedOutput)
                else -> acceptCombinedRocker(event.key)
            }
            return
        }
        if (profile != RemoteProfile.CAMERA) {
            val action = mediaMapping(event.key, profile)
            route(event.key, action.label(), playbackDestination(profile, null, action)) {
                if (action != MediaMappingAction.UNASSIGNED) {
                    if (profile == RemoteProfile.DESKTOP_MEDIA) desktopOutput(event.key, action) else mediaOutput(event.key, action)
                }
            }
            return
        }
        val action = mapping(event.key)
        val modeAware = event.key == SonyKey.SHUTTER_FULL && modeAwareShutter && action == MappingAction.CAPTURE_PHOTO
        val destination = sonyCameraDestination(event.key, action, modeAware)
        if ((event.key == SonyKey.C1 || event.key == SonyKey.SHUTTER_FULL) && !extendedControls) {
            route(event.key, "${action.label()} (C1 and shutter controls off)", destination) {
                log("${event.key}: enable C1/shutter controls to test DJI key commands")
            }
            return
        }
        if (action == MappingAction.CAPTURE_PHOTO) {
            val block = sonyShutterBlock()
            if (block != null) {
                route(event.key, block, destination) { reportBlockedOutput(block) }
                return
            }
        }
        route(event.key, if (modeAware) "Shutter in current mode" else action.label(), destination) {
            sonyCameraOutput(event.key, action, modeAware)
        }
    }

    private fun acceptBankedGrip(event: SonyEvent) {
        val key = event.key
        val rocker = RockerMode.forKey(key)
        if (rocker != null && event.edge == Edge.PRESS && activeGripBank != rocker) {
            press.clear()
            activeGripBank = rocker
        }
        val bank = activeGripBank ?: run {
            if (event.edge == Edge.PRESS) {
                val message = "Press the rocker in Zoom or Focus to select its output."
                route(key, message, "") { reportBlockedOutput(message) }
            }
            return
        }
        if (rocker != null && rocker != bank) return
        if (!press.ready(event, 0)) return
        if (learnAssignment == null && registeredSonyOutput(key)) return
        val routine = if (key in bankRoutineButtons) bankRoutine(bank, key) else null
        if (routine != null) {
            val bankLabel = if (bank == RockerMode.ZOOM) "Zoom routine" else "Focus routine"
            val destination = if (learnAssignment == null) "" else {
                val outputs = routineDestination(routine)
                if (outputs.isBlank()) bankLabel else "$bankLabel\n$outputs"
            }
            route(key, routineLabel(routine), destination) { sonyRoutineOutput(key, routine) }
            return
        }
        val assignment = rockerRoute(bank)
        val block = rockerBlock(bank)
        if (block != null) {
            route(key, block, bank.name) { reportBlockedOutput(block) }
            return
        }
        when (assignment.target) {
            RockerTarget.ANDROID, RockerTarget.DESKTOP -> {
                val target = if (assignment.target == RockerTarget.ANDROID) RemoteProfile.ANDROID_MEDIA else RemoteProfile.DESKTOP_MEDIA
                val action = when (key) {
                    bank.upper -> MediaMappingAction.VOLUME_UP
                    bank.lower -> MediaMappingAction.VOLUME_DOWN
                    else -> bankMediaMapping(bank, key, target)
                }
                route(key, action.label(), "${bank.name} · ${playbackDestination(target, bank, action)}") {
                    if (action != MediaMappingAction.UNASSIGNED) {
                        if (target == RemoteProfile.ANDROID_MEDIA) rockerMediaOutput(bank, key, action) else desktopOutput(key, action)
                    }
                }
            }
            RockerTarget.CAMERA -> {
                val action = when (key) {
                    bank.upper -> assignment.upper.camera ?: MappingAction.UNASSIGNED
                    bank.lower -> assignment.lower.camera ?: MappingAction.UNASSIGNED
                    else -> bankCameraMapping(bank, key)
                }
                val blocked = when {
                    action == MappingAction.CAPTURE_PHOTO -> sonyShutterBlock()
                    else -> null
                }
                route(key, blocked ?: action.label(), "${bank.name} · ${bankCameraDestination(bank, action)}") {
                    when {
                        blocked != null -> reportBlockedOutput(blocked)
                        action != MappingAction.UNASSIGNED -> bankCameraOutput(bank, key, action)
                    }
                }
            }
            RockerTarget.UNASSIGNED -> route(key, "Unassigned", bank.name) {
                reportBlockedOutput("Choose an output for ${bank.name.lowercase()} under Remote → Routing and assignments.")
            }
        }
    }

    private fun acceptCombinedRocker(key: SonyKey) {
        val mode = RockerMode.forKey(key)
        val assignment = mode?.let(rockerRoute) ?: RockerRoute.defaults(RockerTarget.UNASSIGNED)
        val action = if (key == mode?.upper) assignment.upper else assignment.lower
        val target = when (assignment.target) {
            RockerTarget.CAMERA -> cameraDestination()
            RockerTarget.ANDROID -> playbackDestination(RemoteProfile.ANDROID_MEDIA, mode, action.media)
            RockerTarget.DESKTOP -> playbackDestination(RemoteProfile.DESKTOP_MEDIA, mode, action.media)
            RockerTarget.UNASSIGNED -> ""
        }
        val block = mode?.let(rockerBlock)
        route(key, block ?: action.camera?.label() ?: action.media?.label() ?: "Unassigned", target) {
            if (block != null) {
                reportBlockedOutput(block)
                return@route
            }
            if (action == RockerAction.UNASSIGNED) return@route
            when (assignment.target) {
                RockerTarget.CAMERA -> rockerCameraOutput(checkNotNull(action.camera))
                RockerTarget.ANDROID -> rockerMediaOutput(checkNotNull(mode), key, checkNotNull(action.media))
                RockerTarget.DESKTOP -> desktopOutput(key, checkNotNull(action.media))
                RockerTarget.UNASSIGNED -> Unit
            }
        }
    }

    private inline fun route(key: SonyKey, action: String, target: String, send: () -> Unit) {
        val learn = learnAssignment
        if (learn == null) send() else learn(key, action, target)
    }

    internal fun acceptCasioCapture(result: ((TargetDelivery) -> Unit)? = null) {
        if (!remoteActionsArmed || !cameraActionsAllowed()) {
            result?.invoke(TargetDelivery.failed("Remote camera actions are paused."))
            return
        }
        session.shutterByMode(result)
    }

    internal fun dispatchCameraAction(
        action: MappingAction, input: String, result: ((TargetDelivery) -> Unit)? = null,
        session: DjiSession = this.session,
    ) {
        when(action) {
            MappingAction.UNASSIGNED -> log("$input: decoded; no DJI action assigned")
            MappingAction.TOGGLE_RECORDING -> session.toggle(result)
            MappingAction.START_RECORDING -> session.record(true, result)
            MappingAction.STOP_RECORDING -> session.record(false, result)
            MappingAction.NEXT_MODE -> session.cycleShootingMode(result)
            MappingAction.CAPTURE_PHOTO -> session.capturePhoto(result)
            MappingAction.PHOTO_MODE -> session.selectPhotoMode(result)
            MappingAction.VIDEO_MODE -> session.selectVideoMode(result)
        }
    }

    companion object {
        fun defaultMapping(key: SonyKey) = when (key) {
            SonyKey.MOVIE -> MappingAction.TOGGLE_RECORDING
            SonyKey.C1 -> MappingAction.NEXT_MODE
            SonyKey.SHUTTER_FULL -> MappingAction.CAPTURE_PHOTO
            else -> MappingAction.UNASSIGNED
        }

        fun defaultMediaMapping(key: SonyKey) = when (key) {
            SonyKey.MOVIE -> MediaMappingAction.PLAY_PAUSE
            SonyKey.C1 -> MediaMappingAction.NEXT_TRACK
            else -> MediaMappingAction.UNASSIGNED
        }
    }

}

object PermissionPolicy {
    fun required(sdk: Int): List<String> = if (sdk >= 31) listOf(
        "android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE"
    ) else listOf("android.permission.ACCESS_FINE_LOCATION")
    fun ready(sdk: Int, granted: Set<String>, radio: Boolean, advertiser: Boolean): Boolean =
        radio && advertiser && required(sdk).all { it in granted }
}
