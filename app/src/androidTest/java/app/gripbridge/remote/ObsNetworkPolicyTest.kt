package app.gripbridge.remote

import android.security.NetworkSecurityPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsNetworkPolicyTest {
    @Test fun cleartextPolicyAllowsOnlyExplicitLocalEndpoints() {
        val policy = NetworkSecurityPolicy.getInstance()
        assertTrue(policy.isCleartextTrafficPermitted(ObsOutput.LOCAL_HOST))
        assertTrue(policy.isCleartextTrafficPermitted("192.168.2.1"))
        assertFalse(policy.isCleartextTrafficPermitted("other.obs.open-grip.invalid"))
        assertFalse(policy.isCleartextTrafficPermitted("192.168.2.2"))
        assertFalse(policy.isCleartextTrafficPermitted("example.com"))
    }
}
