package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.PhoneControl
import app.gripbridge.core.RoutineMicPreset
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.remote.ObsAddress
import app.gripbridge.remote.WakeOnLanTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfiguredRoutineActionsTest {
    private val computer = checkNotNull(MediaAssignmentRouting.computer("02:00:00:00:00:01", "Saved computer"))
    private val obs = checkNotNull(SavedOutputDevices.obs(ObsAddress.parse("192.168.10.20", 4455)))
    private val microphone = SavedOutputDevices.microphone(SavedOutputDevices.receiverRef("fixture-usb").localId, "Receiver")
    private val phone = AndroidPhoneDevice.registration(hasFlashlight = true)
    private val media = MediaAssignmentRouting.phone

    private fun directory(vararg registrations: DeviceRegistration) = DeviceDirectory(registrations.associate {
        it.ref to Device(DeviceId(it.label), it.ref.adapter, it.label, it.capabilities, listed = it.listed, enabled = it.enabled)
    })

    @Test fun existingSettingsResolveToTheRegisteredActionIds() {
        val settings = TakeMacroSettings(
            phoneAction = MediaMappingAction.PLAY,
            desktopAction = MediaMappingAction.VOLUME_DOWN,
            obsRecording = true,
            recording = true,
            micPreset = RoutineMicPreset.CLIPPING_OFF,
            micReceiverSerial = "fixture-usb",
            phoneControl = PhoneControl.DND_OFF,
        )
        val bindings = ConfiguredRoutineActions.resolve(settings, directory(phone, media, computer, obs, microphone),
            computer.ref, obs.ref, microphone.ref, recording = false)
        val actions = mapOf(
            RoutineStepKind.PHONE to Action(DeviceId(media.label), MediaAssignmentRouting.actionId(MediaMappingAction.PLAY)),
            RoutineStepKind.DESKTOP to Action(DeviceId(computer.label), MediaAssignmentRouting.actionId(MediaMappingAction.VOLUME_DOWN)),
            RoutineStepKind.OBS to Action(DeviceId(obs.label), ObsRecordingAction.STOP.capability.id),
            RoutineStepKind.MIC to Action(DeviceId(microphone.label), MicrophoneAction.CLIPPING_OFF.capability.id),
            RoutineStepKind.PHONE_CONTROL to Action(DeviceId(phone.label), ActionId("phone.dnd_off")),
        )
        assertEquals(actions, bindings)
    }

    @Test fun unavailableOrUnassignedTargetsDoNotBindToOtherRegisteredDevices() {
        val otherComputer = checkNotNull(MediaAssignmentRouting.computer("02:00:00:00:00:02", "Other computer"))
        val settings = TakeMacroSettings(
            phoneControl = PhoneControl.FLASHLIGHT_ON,
            desktopAction = MediaMappingAction.PLAY_PAUSE,
            obsRecording = true,
            obsNeedsAssignment = true,
            micPreset = RoutineMicPreset.CLIPPING_ON,
            micReceiverSerial = "different-receiver",
        )
        val bindings = ConfiguredRoutineActions.resolve(settings,
            directory(AndroidPhoneDevice.registration(hasFlashlight = false), otherComputer, obs, microphone),
            computer.ref, obs.ref, microphone.ref)
        assertTrue(bindings.isEmpty())
    }

    @Test fun unsupportedDesktopActionsAndUnconfiguredAppShortcutsDoNotBind() {
        val settings = TakeMacroSettings(desktopAction = MediaMappingAction.LIKE_TRACK, phoneControl = PhoneControl.OPEN_APP)
        val bindings = ConfiguredRoutineActions.resolve(settings, directory(computer, phone), computer.ref, null, null)
        assertTrue(bindings.isEmpty())
    }

    @Test fun savedShortcutHighlightAndWakeUseConfiguredCapabilities() {
        val target = checkNotNull(WakeOnLanTarget.parse("02:00:00:00:00:01", "192.168.10.21", 9))
        val wake = WakeOnLanDevice.registration(target)
        val ride = RideHighlightDevice.registration
        val devices = directory(phone, wake, ride)
        val settings = TakeMacroSettings(phoneControl = PhoneControl.OPEN_APP, phoneShortcutValue = "example.fixture",
            rideHighlight = true, wakeEnabled = true, wakeTarget = target)
        val actions = ConfiguredRoutineActions.resolve(settings, devices, null, null, null)

        assertEquals(mapOf(
            RoutineStepKind.PHONE_CONTROL to Action(DeviceId(phone.label), ActionId("phone.open_app")),
            RoutineStepKind.RIDE to Action(DeviceId(ride.label), RideHighlightDevice.addHighlight.id),
            RoutineStepKind.WAKE to Action(DeviceId(wake.label), WakeOnLanDevice.wake.id),
        ), actions)
        assertEquals(listOf(phone.label), devices.listed(DeviceRole.OUTPUT).map(Device::label))
        val direct = DeviceAssignments.endpoints(devices.devices).values.flatten()
        assertFalse(direct.any { capability -> actions.values.any { it.id == capability.id } })
    }

    @Test fun wakeBindingRequiresTheMatchingTargetAndAnAssignedObsConnectionWhenConfigured() {
        val target = checkNotNull(WakeOnLanTarget.parse("02:00:00:00:00:01", "192.168.10.21", 9))
        val otherTarget = checkNotNull(WakeOnLanTarget.parse("02:00:00:00:00:02", "192.168.10.22", 9))
        val movedTarget = checkNotNull(WakeOnLanTarget.parse("02:00:00:00:00:01", "192.168.10.23", 7))
        assertEquals(WakeOnLanDevice.ref(target), WakeOnLanDevice.ref(movedTarget))
        val settings = TakeMacroSettings(wakeEnabled = true, wakeTarget = target)
        val otherDevices = directory(WakeOnLanDevice.registration(otherTarget))
        assertTrue(ConfiguredRoutineActions.resolve(settings, otherDevices, null, null, null).isEmpty())

        val devices = directory(WakeOnLanDevice.registration(target), obs)
        assertTrue(ConfiguredRoutineActions.resolve(settings.copy(waitForObs = true, obsNeedsAssignment = true),
            devices, null, obs.ref, null).isEmpty())
    }
}
