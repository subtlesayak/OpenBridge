package app.gripbridge.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakeOnLanTest {
    @Test fun packetMatchesMagicPacketFormat() {
        val target = requireNotNull(WakeOnLanTarget.parse("02-12-34-56-78-9A", "255.255.255.255", 9))
        val hardware = byteArrayOf(2, 0x12, 0x34, 0x56, 0x78, 0x9a.toByte())
        assertArrayEquals(ByteArray(6) { -1 } + List(16) { hardware.toList() }.flatten().toByteArray(), target.packet())
        assertEquals("02:12:34:56:78:9a|255.255.255.255|9", WakeOnLanTarget.decode(target.encode())?.encode())
    }

    @Test fun rejectsInvalidAndNonLocalTargets() {
        assertNull(WakeOnLanTarget.parse("01:12:34:56:78:9A", "192.168.1.2", 9))
        assertNull(WakeOnLanTarget.parse("02:12-34:56:78:9A", "192.168.1.2", 9))
        assertNull(WakeOnLanTarget.parse("02:12:34:56:78:9A", "8.8.8.8", 9))
        assertNull(WakeOnLanTarget.parse("02:12:34:56:78:9A", "192.168.1.2", 0))
    }
}
