package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceDiscoveryTest {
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
}
