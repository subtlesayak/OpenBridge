package app.gripbridge.core

import android.bluetooth.le.AdvertiseCallback
import org.junit.Assert.*
import org.junit.Test

class SonyAdvertisementTest {
    @Test fun pairingManufacturerRecordPreservesCapturedFixture() {
        val company = SonyAdvertisement.COMPANY_ID
        val record = byteArrayOf(company.toByte(),(company shr 8).toByte()) +
            SonyAdvertisement.manufacturerData(pairing=true)
        assertArrayEquals(hexBytes("2D 01 03 00 64 00 45 31 22 EC 00 00 00 00 00 00 00 00 00 00 00 00"),record)
    }

    @Test fun normalAdvertisingChangesOnlyThePairingBit() {
        val pairing = SonyAdvertisement.manufacturerData(pairing=true)
        val normal = SonyAdvertisement.manufacturerData(pairing=false)
        assertArrayEquals(hexBytes("03 00 64 00 45 31 22 AC 00 00 00 00 00 00 00 00 00 00 00 00"),normal)
        assertEquals(pairing.size,normal.size)
        assertEquals(listOf(7),pairing.indices.filter { pairing[it] != normal[it] })
        assertEquals(0x40,(pairing[7].toInt() xor normal[7].toInt()) and 0xFF)
        assertEquals(0,normal[7].toInt() and 0x40)
    }

    @Test fun callersCannotMutateOtherPayloadsOrFutureCalls() {
        val pairing = SonyAdvertisement.manufacturerData(pairing=true)
        val normal = SonyAdvertisement.manufacturerData(pairing=false)
        val expectedPairing = pairing.copyOf()
        val expectedNormal = normal.copyOf()
        pairing.fill(0x55.toByte())
        assertArrayEquals(expectedNormal,normal)
        normal.fill(0x33.toByte())
        assertArrayEquals(expectedPairing,SonyAdvertisement.manufacturerData(pairing=true))
        assertArrayEquals(expectedNormal,SonyAdvertisement.manufacturerData(pairing=false))
    }
    @Test fun onlyTransientAdvertisingErrorsScheduleThreeBoundedRetries() {
        for (error in listOf(AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS,
                AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)) {
            assertEquals(listOf(2_000L, 4_000L, 8_000L, null),
                (0..3).map { SonyAdvertisement.retryDelayMs(error, it) })
        }
        for (error in listOf(AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED,
                AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE,
                AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED)) {
            assertNull(SonyAdvertisement.retryDelayMs(error, 0))
        }
    }

    @Test fun capturedRecordFitsLegacyAdvertisementWithFlagsAndService() {
        // Manufacturer AD: length+type+company+payload; flags AD:3; 1800 UUID AD:4.
        val manufacturerAdSize=2+2+SonyAdvertisement.manufacturerData(pairing=true).size
        assertEquals(31,manufacturerAdSize+3+4)
    }
}
