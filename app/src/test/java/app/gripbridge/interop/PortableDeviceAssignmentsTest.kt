package app.gripbridge.interop

import app.gripbridge.remote.PortableRemoteProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableDeviceAssignmentsTest {
    @Test
    fun exportKeepsOrderedActionsAndGestureForRebindingWithoutLocalIds() {
        val adapter = AdapterId("test")
        val input = Device(DeviceId("private-input-id"), adapter, "Controller",
            DeviceCapabilities(controls = listOf(Control(ControlId("button"), "Top button", setOf(Gesture.LONG_PRESS)))))
        val light = Device(DeviceId("private-light-id"), adapter, "Light",
            DeviceCapabilities(actions = listOf(ActionCapability(ActionId("light.on"), "Turn light on"))))
        val player = Device(DeviceId("private-player-id"), adapter, "Player",
            DeviceCapabilities(actions = listOf(ActionCapability(ActionId("playback.pause"), "Pause"))))
        val devices = DeviceDirectory(listOf(input, light, player).associateBy { DeviceRef(adapter, it.label) })
        val trigger = Trigger(input.id, ControlId("button"), Gesture.LONG_PRESS)
        val settings = mapOf(DeviceAssignments.key(trigger) to DeviceAssignments.encode(
            listOf(Action(light.id, ActionId("light.on")), Action(player.id, ActionId("playback.pause")))))

        val captured = PortableDeviceAssignments.capture(settings, devices)
        val bytes = PortableRemoteProfile.encode("Studio", settings + (PortableDeviceAssignments.FIELD to PortableDeviceAssignments.encode(captured)))
        val exported = bytes.decodeToString()
        assertTrue("opengrip-profile-23" in exported)
        assertFalse("private-" in exported)
        val imported = PortableRemoteProfile.decode(bytes.inputStream()).settings
        assertTrue(DeviceAssignments.stored(imported).isEmpty())
        val binding = PortableDeviceAssignments.decode(imported[PortableDeviceAssignments.FIELD] as String).single()
        assertEquals("Top button", binding.controlLabel)
        assertEquals(Gesture.LONG_PRESS, binding.gesture)
        assertEquals(listOf("Light", "Player"), binding.actions.map { it.device })
        assertEquals(listOf("Turn light on", "Pause"), binding.actions.map { it.label })
    }

    @Test
    fun disconnectedOrRemovedDevicesCanStillBeReassignedAfterImport() {
        val trigger = Trigger(DeviceId("offline-input-id"), ControlId("key_f1"), Gesture.ACTIVATE)
        val settings = mapOf(DeviceAssignments.legacyKey(trigger) to "offline-output-id|media.play_pause")
        val binding = PortableDeviceAssignments.capture(settings, DeviceDirectory(emptyMap())).single()
        assertEquals(ControlId("key_f1"), binding.control)
        assertEquals("Saved input 1", binding.input)
        assertEquals("Saved output 1", binding.actions.single().device)
        assertEquals(ActionId("media.play_pause"), binding.actions.single().action)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedDeviceAssignmentsDuringImport() {
        val file = "format=opengrip-profile-23\nname=Malformed\nportable_device_assignments=wrong"
        PortableRemoteProfile.decode(file.byteInputStream())
    }
}
