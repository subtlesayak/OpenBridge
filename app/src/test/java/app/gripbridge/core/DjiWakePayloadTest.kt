package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class DjiWakePayloadTest {
    @Test fun manufacturerRecordMatchesOfficialWkpTemplate() {
        // Synthetic locally administered target. Full AD must be [10, FF, W, K, P, MAC reversed].
        val company = DjiWakePayload.manufacturerId
        val ad = byteArrayOf(10,0xFF.toByte(),company.toByte(),(company shr 8).toByte()) + DjiWakePayload.manufacturerData("02:11:22:33:44:55")
        assertArrayEquals(hexBytes("0A FF 57 4B 50 55 44 33 22 11 02"),ad)
    }
    @Test fun addressIsDynamicAndCaseInsensitive() {
        assertArrayEquals(hexBytes("50 FF EE DD CC BB 02"),DjiWakePayload.manufacturerData("02:bb:cc:dd:ee:ff"))
        assertFalse(DjiWakePayload.manufacturerData("02:11:22:33:44:55").contentEquals(DjiWakePayload.manufacturerData("02:BB:CC:DD:EE:FF")))
    }
    @Test fun malformedTargetsNeverBecomeBroadcasts() {
        for(address in listOf("","02:11:22","02:11:22:33:44:XX","02-11-22-33-44-55")) {
            try { DjiWakePayload.manufacturerData(address); fail("Malformed target accepted") }
            catch(_: IllegalArgumentException) {}
        }
    }
}