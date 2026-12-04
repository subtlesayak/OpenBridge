package app.gripbridge.remote

import android.content.Context
import app.gripbridge.NativeChecks
import app.gripbridge.ble.DjiCameraClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SavedCameraBookmarksTest {
    @Test fun forgettingTheSelectedCameraKeepsOtherAuthorizedShortcutsAndPairings() {
        val app = NativeChecks.instance.targetContext
        val file = "saved_camera_test_${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(file, Context.MODE_PRIVATE)
        val selected = "02:00:00:00:00:31"
        val other = "02:00:00:00:00:32"
        val unapproved = "02:00:00:00:00:33"
        try {
            assertTrue(prefs.edit()
                .putString("saved_address", selected)
                .putString("saved_name", "Ride camera")
                .putBoolean("selection_migrated", true)
                .putBoolean("paired_$selected", true)
                .putBoolean("paired_$other", true)
                .putString("bookmark_$other", "Tripod camera")
                .putString("bookmark_$unapproved", "Unapproved camera")
                .commit())
            val client = DjiCameraClient(app, prefs, log = {})
            assertEquals(listOf("Ride camera", "Tripod camera"), client.savedCameras.map { it.name })

            client.forgetSavedCamera()
            val reopened = DjiCameraClient(app, prefs, log = {})
            assertNull(reopened.savedCamera)
            assertEquals(listOf(other), reopened.savedCameras.map { it.address })
            assertTrue(prefs.getBoolean("paired_$selected", false))
        } finally {
            app.deleteSharedPreferences(file)
        }
    }
}
