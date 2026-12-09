package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDiscoveryTest {
    private val camera = DiscoveredDevice(DeviceRef(AdapterId("camera"), "1"), "Camera", Transport.BLUETOOTH,
        setOf(DeviceRole.OUTPUT))

    private class CameraSearch : DeviceSearch {
        val observations = mutableListOf<DiscoveredDevice>()
        var closes = 0
        override fun snapshot() = DiscoverySnapshot(observations, searching = true)
        override fun close() { closes++ }
    }

    @Test
    fun discoveryKeepsRolesSeparateAndMergesDuplicateObservations() {
        val watch = DiscoveredDevice(DeviceRef(AdapterId("watch"), "1"), "Watch", Transport.BLUETOOTH,
            setOf(DeviceRole.INPUT))
        val speaker = DiscoveredDevice(DeviceRef(AdapterId("speaker"), "1"), "Speaker", Transport.BLUETOOTH,
            setOf(DeviceRole.OUTPUT))
        val console = DiscoveredDevice(DeviceRef(AdapterId("console"), "1"), "Console", Transport.NETWORK,
            setOf(DeviceRole.INPUT, DeviceRole.OUTPUT))
        val observations = listOf(watch, speaker, watch.copy(label = "Secondary observation"), console)
        assertEquals(listOf(console, watch), discoveredFor(DeviceRole.INPUT, observations))
        assertEquals(listOf(console, speaker), discoveredFor(DeviceRole.OUTPUT, observations))
    }

    @Test
    fun stoppingAVisibleScanKeepsOnlyDevicesAlreadySeen() {
        val search = CameraSearch()
        val discovery = DeviceDiscoverySession(DeviceRole.OUTPUT) { emptyList() }
        discovery.start(camera.ref.adapter) { search }
        search.observations += camera
        assertTrue(discovery.snapshot().searching)
        discovery.stop()
        search.observations += camera.copy(ref = DeviceRef(camera.ref.adapter, "2"))
        assertEquals(listOf(camera), discovery.snapshot().devices)
        assertFalse(discovery.snapshot().searching)
        discovery.close()
        assertTrue(discovery.snapshot().devices.isEmpty())
        assertEquals(1, search.closes)
    }

    @Test
    fun leavingThePickerClosesTheSearchAndDoesNotReuseItsEvents() {
        val original = CameraSearch()
        val next = CameraSearch()
        val discovery = DeviceDiscoverySession(DeviceRole.OUTPUT) { emptyList() }
        discovery.start(camera.ref.adapter) { original }
        discovery.close()
        original.observations += camera
        assertEquals(1, original.closes)
        assertTrue(discovery.snapshot().devices.isEmpty())
        discovery.start(camera.ref.adapter) { next }
        assertTrue(discovery.snapshot().devices.isEmpty())
        discovery.start(camera.ref.adapter) { null }
        assertEquals(1, next.closes)
        assertFalse(discovery.snapshot().searching)
    }

    @Test
    fun activeSearchCannotPublishAnotherAdaptersDevice() {
        val other = camera.copy(ref = DeviceRef(AdapterId("other"), "1"), label = "Other camera")
        val search = CameraSearch().apply { observations += listOf(camera, other) }
        val discovery = DeviceDiscoverySession(DeviceRole.OUTPUT) { listOf(other) }
        discovery.start(camera.ref.adapter) { search }

        assertEquals(listOf(camera, other), discovery.snapshot().devices)
        discovery.stop()
        val stopped = discovery.snapshot().devices
        assertEquals(listOf(camera, other), stopped)
        assertEquals(1, search.closes)

        val activeOnly = DeviceDiscoverySession(DeviceRole.OUTPUT) { emptyList() }
        activeOnly.start(camera.ref.adapter) { CameraSearch().apply { observations += other } }
        activeOnly.stop()
        assertTrue(activeOnly.snapshot().devices.isEmpty())
    }
}
