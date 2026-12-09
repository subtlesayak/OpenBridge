package app.gripbridge.interop

import app.gripbridge.core.CombinedActions
import app.gripbridge.core.MediaMappingAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedAssignmentTest {
    private val primary = DeviceRef(LegacyDeviceRegistrations.djiAdapter, "primary")
    private val secondary = DeviceRef(LegacyDeviceRegistrations.djiAdapter, "secondary")
    private val selectedComputer = DeviceRef(MediaEndpointKind.COMPUTER.adapter, "SELECTED")
    private val otherComputer = DeviceRef(MediaEndpointKind.COMPUTER.adapter, "OTHER")
    private val phone = MediaAssignmentRouting.phone.ref
    private val directory = DeviceDirectory(listOf(primary, secondary, selectedComputer, otherComputer, phone)
        .associateWith { ref -> Device(DeviceId(ref.localId), ref.adapter, ref.localId, DeviceCapabilities()) })
    private val settings = CombinedActions(photo = true, android = MediaMappingAction.PLAY_PAUSE,
        desktop = MediaMappingAction.NEXT_TRACK)

    @Test
    fun combinedPresetResolvesOnlyTheActivePrimaryCameraAndSelectedComputer() {
        val resolved = CombinedAssignment(settings, directory, primary, selectedComputer)
        assertEquals(listOf(
            Action(DeviceId("primary"), CameraOperation.PHOTO.action),
            Action(DeviceId("local"), MediaAssignmentRouting.actionId(MediaMappingAction.PLAY_PAUSE)),
            Action(DeviceId("SELECTED"), MediaAssignmentRouting.actionId(MediaMappingAction.NEXT_TRACK)),
        ), resolved.outputs.values.toList())
        assertTrue(CombinedAssignment(CombinedActions(), directory, primary, selectedComputer).outputs.isEmpty())
    }

    @Test
    fun missingTargetsKeepTheirOwnResultsWhenPhoneMediaIsSent() {
        val resolved = CombinedAssignment(settings, directory, primaryCamera = null, computer = null)
        val (photo, playback, computerMedia) = resolved.outputs.values.toList()
        assertEquals(CombinedAssignment.Output.CAMERA.unavailable, photo.device)
        assertEquals(CombinedAssignment.Output.COMPUTER.unavailable, computerMedia.device)
        val missing = ActionReceipt.failed("The assigned device is unavailable.")
        val sent = ActionReceipt(ActionStatus.SENT, "Pause requested")
        assertEquals(
            "Partial success\nCamera · Failed · The assigned device is unavailable.\n" +
                "Phone media · Sent · Pause requested\nComputer media · Failed · The assigned device is unavailable.",
            resolved.summary(listOf(photo to missing, playback to sent, computerMedia to missing)),
        )
    }
}
