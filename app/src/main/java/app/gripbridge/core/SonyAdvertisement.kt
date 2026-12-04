package app.gripbridge.core

import android.bluetooth.le.AdvertiseCallback

/** Sony a6400 manufacturer data captured in normal and explicit pairing states. */
object SonyAdvertisement {
    const val COMPANY_ID = 0x012D
    private const val PAIRING_BIT = 0x40

    internal fun retryDelayMs(errorCode: Int, failures: Int): Long? = when (errorCode) {
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR,
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> when (failures) {
            0 -> 2_000L
            1 -> 4_000L
            2 -> 8_000L
            else -> null
        }
        else -> null
    }

    fun manufacturerData(pairing: Boolean): ByteArray {
        // Real a6400 scans on 2026-10-27 show 20 bytes: this prefix plus twelve
        // zeros. Pairing EC returns to normal AC outside the camera's Pairing menu.
        // Matching this advertisement does not by itself prove stable Android bonding.
        val data = byteArrayOf(3,0,0x64,0,0x45,0x31,0x22,0xEC.toByte()) + ByteArray(12)
        if (!pairing) data[7] = (data[7].toInt() and PAIRING_BIT.inv()).toByte()
        return data
    }
}
