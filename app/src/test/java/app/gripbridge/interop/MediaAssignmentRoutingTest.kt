package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import org.junit.Assert.*
import org.junit.Test

class MediaAssignmentRoutingTest {
    @Test
    fun savedPlaybackUsesTheSelectedRegistryIdentityAndKeepsPhoneOnlyCapabilities() {
        assertTrue(MediaAssignmentRouting.phone.capabilities.actions.any { it.id == ActionId("media.like_track") })
        val computer = checkNotNull(MediaAssignmentRouting.computer("02:00:00:00:00:0a", "Computer"))
        assertFalse(computer.capabilities.actions.any { it.id == ActionId("media.like_track") })
        val other = checkNotNull(MediaAssignmentRouting.computer("02:00:00:00:00:0B", "Other computer"))
        val phone = MediaAssignmentRouting.phone
        val directory = DeviceDirectory(listOf(phone, computer, other).associate { registration ->
            registration.ref to Device(DeviceId(registration.label), registration.ref.adapter,
                registration.label, registration.capabilities)
        })
        val selected = MediaAssignmentRouting.computerRef("02:00:00:00:00:0A")
        assertEquals(computer.ref, selected)
        assertEquals(Action(DeviceId(computer.label), ActionId("media.play_pause")),
            MediaAssignmentRouting.savedAction(directory, MediaEndpointKind.COMPUTER, MediaMappingAction.PLAY_PAUSE, selected))
        assertEquals(Action(DeviceId(phone.label), ActionId("media.like_track")),
            MediaAssignmentRouting.savedAction(directory, MediaEndpointKind.PHONE, MediaMappingAction.LIKE_TRACK, selected))
        for (unavailable in listOf(null, MediaAssignmentRouting.computerRef("02:00:00:00:00:0C"), phone.ref)) {
            assertEquals(MediaEndpointKind.COMPUTER.unavailable,
                MediaAssignmentRouting.savedAction(directory, MediaEndpointKind.COMPUTER, MediaMappingAction.PLAY_PAUSE, unavailable).device)
        }
        assertNull(MediaAssignmentRouting.mapping(ActionId("media.unassigned")))
    }
}
