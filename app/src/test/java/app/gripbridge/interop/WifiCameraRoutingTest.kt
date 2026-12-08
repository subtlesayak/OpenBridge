package app.gripbridge.interop

import app.gripbridge.core.TargetDelivery
import org.junit.Assert.*
import org.junit.Test

class WifiCameraRoutingTest {
    @Test
    fun wifiActionsStayOnTheAssignedLinkAndForwardConfirmationFromTheAdapter() {
        val sony = DeviceId("sony")
        val x4 = DeviceId("x4")
        val input = LegacyInputEvents.activation(DeviceId("controller"), ControlId("shutter"), 40)
        val receipts = mutableListOf<TargetDelivery>()
        var complete: ((TargetDelivery) -> Unit)? = null
        val sonyOperations = setOf(CameraOperation.PHOTO)
        fun send(target: DeviceId, connected: DeviceId?, operation: CameraOperation, capabilities: Set<CameraOperation>) {
            WifiCameraRouting.dispatch(input, target, connected, operation, capabilities,
                send = { receipt ->
                    assertNull(complete)
                    complete = receipt
                },
                onReceipt = receipts::add,
            )
        }

        send(sony, null, CameraOperation.PHOTO, sonyOperations)
        send(sony, x4, CameraOperation.PHOTO, WifiCameraRouting.x4Operations)
        send(sony, sony, CameraOperation.PRESET, sonyOperations)
        assertNull(complete)
        assertEquals(List(3) { TargetDelivery.State.FAILED }, receipts.map { it.state })

        send(x4, x4, CameraOperation.PRESET, WifiCameraRouting.x4Operations)
        assertEquals(3, receipts.size)
        val acknowledged = TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Preset confirmed")
        checkNotNull(complete)(acknowledged)
        assertEquals(acknowledged, receipts.last())
    }

    @Test
    fun referencesAreStableAndScopedToEachWifiCameraAdapter() {
        val networkReference = "camera-fixture"
        val ref = WifiCameraKind.SONY.ref(networkReference)
        assertEquals(ref, WifiCameraKind.SONY.ref(networkReference))
        assertNotEquals(ref, WifiCameraKind.SONY.ref("another-fixture"))
        assertNotEquals(ref, WifiCameraKind.INSTA360.ref(networkReference))
        assertTrue(ref.localId.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun reconnectAcceptsOnlyTheSelectedIdentityAndAnUnmigratedX4Bookmark() {
        for (kind in WifiCameraKind.entries) {
            val saved = kind.ref("saved-camera")
            assertTrue(kind.matchesSaved("saved-camera", saved))
            assertFalse(kind.matchesSaved("other-camera", saved))
        }
        val legacy = SavedOutputDevices.legacyX4
        assertTrue(WifiCameraKind.INSTA360.matchesSaved("verified-x4", legacy))
        assertFalse(WifiCameraKind.SONY.matchesSaved("verified-sony", legacy))
    }
}
