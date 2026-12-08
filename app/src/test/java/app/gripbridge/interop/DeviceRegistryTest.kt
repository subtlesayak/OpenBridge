package app.gripbridge.interop

import app.gripbridge.core.CameraBookmark
import org.junit.Assert.*
import org.junit.Test

class DeviceRegistryTest {
    private class Store : DeviceIdentityStore {
        var saved = emptyMap<String, DeviceId>()
        var writes = 0
        var accept = true

        override fun read() = saved
        override fun write(identities: Map<String, DeviceId>): Boolean {
            writes++
            if (accept) saved = identities.toMap()
            return accept
        }
    }

    @Test
    fun freshInstallRegistersNothingAndBookmarksBecomeSeparateOpaqueDevices() {
        val store = Store()
        val registry = DeviceRegistry(store)
        assertTrue(registry.reconcile(LegacyDeviceRegistrations.snapshot(null, null, emptyList())).devices.isEmpty())
        assertEquals(0, store.writes)

        val address = "02:00:00:00:00:01"
        val other = "02:00:00:00:00:02"
        val cameras = listOf(CameraBookmark(address, "Action 6"), CameraBookmark(other, "Action 6"))
        val snapshot = LegacyDeviceRegistrations.snapshot(address, other, cameras)
        val devices = registry.reconcile(snapshot)
        assertEquals(4, devices.devices.map(Device::id).distinct().size)
        val grip = devices[LegacyDeviceRegistrations.gripRef(address)]!!
        assertTrue(grip.capabilities.controls.any { it.id == ControlId("MOVIE") })
        assertTrue(grip.capabilities.actions.isEmpty())
        val camera = devices[LegacyDeviceRegistrations.djiRef(address)]!!
        assertTrue(camera.capabilities.actions.any { it.id == ActionId("camera.toggle_recording") })
        assertTrue(camera.capabilities.controls.isEmpty())
        assertTrue(store.saved.keys.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(store.saved.values.none { address in it.value || other in it.value })

        val restarted = DeviceRegistry(store)
        val renamed = listOf(cameras[1], cameras[0].copy(name = "Tripod camera"))
        val restored = restarted.reconcile(LegacyDeviceRegistrations.snapshot(address.lowercase(), other, renamed))
        assertEquals(camera.id, restored[LegacyDeviceRegistrations.djiRef(address)]?.id)
        assertEquals("Tripod camera", restored[LegacyDeviceRegistrations.djiRef(address)]?.label)
        assertEquals(grip.id, restored[LegacyDeviceRegistrations.gripRef(address)]?.id)
        assertEquals(1, store.writes)
    }

    @Test
    fun failedWriteRetriesWithoutChangingIdentityAndExplicitRemovalDoesNotResurrectIt() {
        val store = Store().apply { accept = false }
        val registry = DeviceRegistry(store)
        val ref = DeviceRef(AdapterId("test"), "key")
        val candidate = DeviceRegistration(ref, "Test", DeviceCapabilities())
        val first = registry.reconcile(listOf(candidate))[ref]!!.id
        assertTrue(store.saved.isEmpty())
        store.accept = true
        assertEquals(first, registry.reconcile(listOf(candidate))[ref]?.id)
        assertEquals(listOf(first), store.saved.values.toList())

        assertNull(registry.reconcile(emptyList())[ref])
        assertTrue(store.saved.isEmpty())
        assertTrue(DeviceRegistry(store).reconcile(emptyList()).devices.isEmpty())
        assertNotEquals(first, registry.reconcile(listOf(candidate))[ref]?.id)
    }
}
