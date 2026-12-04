package app.gripbridge.core

enum class SonyKey { MOVIE, C1, AF_ON, SHUTTER_HALF, SHUTTER_FULL, TELE, WIDE, FOCUS_FAR, FOCUS_NEAR }
enum class Edge { PRESS, HOLD, RELEASE }
data class SonyEvent(val key: SonyKey, val edge: Edge, val intensity: Int = 0)

/** Packet boundaries come from individual FF01 write requests, not a byte stream. */
class SonyCommandDecoder(private val debounceMs: Long = 80) {
    private val down = mutableSetOf<SonyKey>()
    private val lastPress = mutableMapOf<SonyKey, Long>()

    fun pressedKeys(): Set<SonyKey> = down.toSet()

    fun reset() { down.clear(); lastPress.clear() }

    fun decode(packet: ByteArray, now: Long): SonyEvent? {
        if (packet.size !in 2..3 || packet[0].toInt() != packet.size - 1) return null
        val code = packet[1].toInt() and 255
        val key = if (packet.size == 2) when (code) {
            0x0F, 0x0E -> SonyKey.MOVIE
            0x21, 0x20 -> SonyKey.C1
            0x15, 0x14 -> SonyKey.AF_ON
            0x07, 0x06 -> SonyKey.SHUTTER_HALF
            0x09, 0x08 -> SonyKey.SHUTTER_FULL
            else -> return null
        } else when (code) {
            0x45, 0x44 -> SonyKey.TELE
            0x47, 0x46 -> SonyKey.WIDE
            0x6D, 0x6C -> SonyKey.FOCUS_FAR
            0x6B, 0x6A -> SonyKey.FOCUS_NEAR
            else -> return null
        }
        val pressed = code and 1 == 1
        val intensity = if (packet.size == 3) packet[2].toInt() and 255 else 0
        if (!pressed) {
            if (packet.size == 3 && intensity != 0) return null
            down.remove(key)
            return SonyEvent(key, Edge.RELEASE)
        }
        if (key in down) return SonyEvent(key, Edge.HOLD, intensity)
        val previous = lastPress[key]
        if (previous != null && now - previous < debounceMs) return null
        down.add(key)
        lastPress[key] = now
        return SonyEvent(key, Edge.PRESS, intensity)
    }
}
