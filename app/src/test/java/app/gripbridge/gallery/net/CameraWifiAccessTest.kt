package app.gripbridge.gallery.net

import android.Manifest.permission
import app.gripbridge.net.LocalNetworkAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraWifiAccessTest {
    @Test fun android12StillRequiresPreciseLocationForJoining() {
        for (sdk in 31..32) {
            assertEquals(listOf(permission.ACCESS_FINE_LOCATION), CameraWifiAccess.required(sdk, 37))
        }
    }

    @Test fun localNetworkPermissionRequiresAndroid17AndTarget37() {
        val nearbyWifi = listOf(permission.NEARBY_WIFI_DEVICES)
        for (sdk in 33..36) {
            assertEquals(nearbyWifi, CameraWifiAccess.required(sdk, 37))
        }
        assertEquals(nearbyWifi, CameraWifiAccess.required(37, 36))
        assertEquals(nearbyWifi + permission.ACCESS_LOCAL_NETWORK, CameraWifiAccess.required(37, 37))
    }

    @Test fun communicatingOnAnAlreadyJoinedNetworkOnlyRequiresLocalNetworkAccess() {
        for (sdk in 31..36) {
            assertEquals(emptyList<String>(), LocalNetworkAccess.required(sdk, 37))
        }
        assertEquals(emptyList<String>(), LocalNetworkAccess.required(37, 36))
        assertEquals(listOf(permission.ACCESS_LOCAL_NETWORK), LocalNetworkAccess.required(37, 37))
    }
}
