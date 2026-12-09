package app.gripbridge.interop

import org.junit.Assert.*
import org.junit.Test

class WifiCameraRoutingTest {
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
