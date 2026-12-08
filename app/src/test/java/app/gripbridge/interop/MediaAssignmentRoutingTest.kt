package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.TargetDelivery
import org.junit.Assert.*
import org.junit.Test

class MediaAssignmentRoutingTest {
    @Test
    fun selectedPlaybackEndpointKeepsItsCapabilitiesAndTransportReceipt() {
        val input = LegacyInputEvents.activation(DeviceId("remote"), ControlId("play"), 75)
        val calls = mutableListOf<MediaEndpointKind>()
        val phoneReceipt = TargetDelivery.sent("Player request accepted")
        val desktopReceipt = TargetDelivery.failed("Computer connection changed")

        fun send(kind: MediaEndpointKind, action: MediaMappingAction): TargetDelivery =
            MediaAssignmentRouting.dispatch(input, kind, DeviceId(kind.name), action) {
                calls += kind
                if (kind == MediaEndpointKind.PHONE) phoneReceipt else desktopReceipt
            }

        assertEquals(phoneReceipt, send(MediaEndpointKind.PHONE, MediaMappingAction.LIKE_TRACK))
        assertEquals(TargetDelivery.State.FAILED, send(MediaEndpointKind.COMPUTER, MediaMappingAction.LIKE_TRACK).state)
        assertEquals(TargetDelivery.State.FAILED, send(MediaEndpointKind.PHONE, MediaMappingAction.UNASSIGNED).state)
        assertEquals(desktopReceipt, send(MediaEndpointKind.COMPUTER, MediaMappingAction.PLAY_PAUSE))
        assertEquals(listOf(MediaEndpointKind.PHONE, MediaEndpointKind.COMPUTER), calls)
        assertTrue(MediaAssignmentRouting.phone.capabilities.actions.any { it.id == ActionId("media.like_track") })
        val computer = checkNotNull(MediaAssignmentRouting.computer("02:00:00:00:00:0a", "Computer"))
        assertEquals(MediaAssignmentRouting.computerRef("02:00:00:00:00:0A"), computer.ref)
        assertFalse(computer.capabilities.actions.any { it.id == ActionId("media.like_track") })
    }
}
