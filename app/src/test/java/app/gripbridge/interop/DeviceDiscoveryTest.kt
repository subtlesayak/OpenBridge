package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDiscoveryTest {
    private val camera = DiscoveredDevice(DeviceRef(AdapterId("camera"), "1"), "Camera", Transport.BLUETOOTH,
        setOf(DeviceRole.OUTPUT), "camera setup")

    private class CameraSearch : DeviceSearch<String> {
        val observations = mutableListOf<DiscoveredDevice<String>>()
        var closes = 0
        override fun snapshot() = DiscoverySnapshot(observations, searching = true)
        override fun close() { closes++ }
    }

    @Test
    fun discoveryKeepsRolesSeparateAndMergesDuplicateObservations() {
        val watch = DiscoveredDevice(DeviceRef(AdapterId("watch"), "1"), "Watch", Transport.BLUETOOTH,
            setOf(DeviceRole.INPUT), "watch setup")
        val speaker = DiscoveredDevice(DeviceRef(AdapterId("speaker"), "1"), "Speaker", Transport.BLUETOOTH,
            setOf(DeviceRole.OUTPUT), "speaker setup")
        val console = DiscoveredDevice(DeviceRef(AdapterId("console"), "1"), "Console", Transport.NETWORK,
            setOf(DeviceRole.INPUT, DeviceRole.OUTPUT), "console setup")
        val observations = listOf(watch, speaker, watch.copy(label = "Secondary observation"), console)
        assertEquals(listOf(console, watch), discoveredFor(DeviceRole.INPUT, observations))
        assertEquals(listOf(console, speaker), discoveredFor(DeviceRole.OUTPUT, observations))
    }

    @Test
    fun stoppingAVisibleScanKeepsOnlyDevicesAlreadySeen() {
        val search = CameraSearch()
        val discovery = DeviceDiscoverySession(DeviceRole.OUTPUT) { emptyList<DiscoveredDevice<String>>() }
        discovery.start { search }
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
        val discovery = DeviceDiscoverySession(DeviceRole.OUTPUT) { emptyList<DiscoveredDevice<String>>() }
        discovery.start { original }
        discovery.close()
        original.observations += camera
        assertEquals(1, original.closes)
        assertTrue(discovery.snapshot().devices.isEmpty())
        discovery.start { next }
        assertTrue(discovery.snapshot().devices.isEmpty())
        discovery.start { null }
        assertEquals(1, next.closes)
        assertFalse(discovery.snapshot().searching)
    }
}
