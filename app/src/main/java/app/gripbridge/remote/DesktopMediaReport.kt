package app.gripbridge.remote

import app.gripbridge.core.MediaMappingAction

/** HID Consumer page usages for the one-byte report 1. */
internal object DesktopMediaReport {
    const val ID = 1

    fun descriptor() = byteArrayOf(
        0x05, 0x0c, // Consumer page
        0x09, 0x01, // Consumer Control
        0xa1.toByte(), 0x01, // Application collection
        0x85.toByte(), ID.toByte(),
        0x15, 0x00, 0x25, 0x01, // Logical range 0–1
        0x09, 0xcd.toByte(), // Play/Pause
        0x09, 0xb5.toByte(), // Scan Next Track
        0x09, 0xb6.toByte(), // Scan Previous Track
        0x09, 0xe9.toByte(), // Volume Increment
        0x09, 0xea.toByte(), // Volume Decrement
        0x09, 0xe2.toByte(), // Mute
        0x75, 0x01, 0x95.toByte(), 0x06, // Six one-bit fields
        0x81.toByte(), 0x02, // Data, variable, absolute
        0x75, 0x02, 0x95.toByte(), 0x01,
        0x81.toByte(), 0x03, // Six constant padding bits
        0xc0.toByte()
    )

    fun neutral() = byteArrayOf(0)

    fun forAction(action: MediaMappingAction): ByteArray? = when (action) {
        MediaMappingAction.PLAY_PAUSE -> byteArrayOf(1)
        MediaMappingAction.NEXT_TRACK -> byteArrayOf(2)
        MediaMappingAction.PREVIOUS_TRACK -> byteArrayOf(4)
        MediaMappingAction.VOLUME_UP -> byteArrayOf(8)
        MediaMappingAction.VOLUME_DOWN -> byteArrayOf(16)
        MediaMappingAction.MUTE -> byteArrayOf(32)
        else -> null
    }
}
