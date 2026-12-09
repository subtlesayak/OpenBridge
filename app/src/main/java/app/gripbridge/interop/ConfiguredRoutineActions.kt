package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.remote.WakeOnLanTarget

internal object RideHighlightDevice {
    val ref = DeviceRef(AdapterId("ride-logging"), "local")
    val addHighlight = ActionCapability(ActionId("ride.add_highlight"), "Add ride highlight", requiresConfiguration = true)
    val registration = DeviceRegistration(ref, "Ride logging", DeviceCapabilities(actions = listOf(addHighlight)), listed = false)
}

internal object WakeOnLanDevice {
    val adapter = AdapterId("wake-on-lan")
    val wake = ActionCapability(ActionId("network.wake_computer"), "Wake computer", requiresConfiguration = true)

    fun ref(target: WakeOnLanTarget) = DeviceRef(adapter, DeviceRef(adapter, target.mac).storageKey())

    fun registration(target: WakeOnLanTarget) = DeviceRegistration(
        ref(target), "Wake-on-LAN target", DeviceCapabilities(actions = listOf(wake)), listed = false,
    )
}

/** Resolves existing routine settings against the same capabilities used for new assignments. */
internal object ConfiguredRoutineActions {
    fun resolve(
        settings: TakeMacroSettings,
        directory: DeviceDirectory,
        computer: DeviceRef?,
        obs: DeviceRef?,
        microphone: DeviceRef?,
        recording: Boolean = settings.recording,
    ): Map<RoutineStepKind, Action> = buildMap {
        fun bind(kind: RoutineStepKind, ref: DeviceRef?, action: ActionId, configured: Boolean = false) {
            val device = directory[ref]?.takeIf(Device::enabled) ?: return
            if (device.capabilities.actions.any { it.id == action && (!it.requiresConfiguration || configured) }) {
                put(kind, Action(device.id, action))
            }
        }

        if (settings.phoneAction != MediaMappingAction.UNASSIGNED) {
            bind(RoutineStepKind.PHONE, MediaAssignmentRouting.phone.ref, MediaAssignmentRouting.actionId(settings.phoneAction))
        }
        if (settings.desktopAction != MediaMappingAction.UNASSIGNED) {
            bind(RoutineStepKind.DESKTOP, computer, MediaAssignmentRouting.actionId(settings.desktopAction))
        }
        if (settings.obsRecording && !settings.obsNeedsAssignment) {
            val command = if (recording) ObsRecordingAction.START else ObsRecordingAction.STOP
            bind(RoutineStepKind.OBS, obs, command.capability.id)
        }
        val clipping = settings.micPreset.clippingEnabled
        if (clipping != null && !settings.micNeedsAssignment &&
            (settings.micReceiverSerial == null || SavedOutputDevices.receiverRef(settings.micReceiverSerial) == microphone)) {
            val command = if (clipping) MicrophoneAction.CLIPPING_ON else MicrophoneAction.CLIPPING_OFF
            bind(RoutineStepKind.MIC, microphone, command.capability.id)
        }
        val phoneControl = settings.phoneControl?.let(AndroidPhoneDevice::actionId)
        if (phoneControl != null) {
            val shortcutConfigured = settings.phoneControl?.shortcut?.let { shortcut ->
                settings.phoneShortcutValue?.let(shortcut::normalize)
            } != null
            bind(RoutineStepKind.PHONE_CONTROL, AndroidPhoneDevice.ref, phoneControl, configured = shortcutConfigured)
        }
        if (settings.rideHighlight) {
            bind(RoutineStepKind.RIDE, RideHighlightDevice.ref, RideHighlightDevice.addHighlight.id, configured = true)
        }
        if (settings.wakeEnabled && !(settings.waitForObs && settings.obsNeedsAssignment)) {
            val target = settings.wakeTarget
            if (target != null) bind(RoutineStepKind.WAKE, WakeOnLanDevice.ref(target), WakeOnLanDevice.wake.id, configured = true)
        }
    }
}
