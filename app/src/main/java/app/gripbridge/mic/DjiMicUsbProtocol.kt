package app.gripbridge.mic

// DUML USB settings reference: usokawa_'s dji-mic-mo (BSD-2-Clause).
internal object DjiMicUsbProtocol {
    data class Port(val interfaceId: Int, val alternate: Int, val endpoint: Int)

    fun isOriginalMic2Receiver(vendor: Int, product: Int): Boolean =
        vendor == 0x2CA3 && product == 0xB00D

    fun port(vendor: Int, product: Int): Port? {
        if (vendor != 0x2CA3) return null
        return when (product) {
            0x4011 -> Port(6, 0, 6)
            0x4015, 0x4115 -> Port(4, 1, 4)
            else -> null
        }
    }

    data class Identity(val name: String, val firmware: String, val serial: String)
    data class TransmitterStatus(
        val lowCut: Boolean,
        val model: String? = null,
        val gainDb: Int? = null,
        val recording: Boolean? = null,
        val float32: Boolean? = null,
    )
    data class Status(val clippingControl: Boolean, val transmitters: Map<Int, TransmitterStatus>)

    class Reader {
        private var remaining = ByteArray(0)
        private var transmitterModels = emptyMap<Int, String>()
        var identity: Identity? = null; private set
        var status: Status? = null; private set

        fun beginReadback() {
            remaining = ByteArray(0)
            status = null
        }

        fun accept(bytes: ByteArray, count: Int = bytes.size) {
            val data = remaining + bytes.copyOfRange(0, count)
            var offset = 0
            while (offset < data.size) {
                if (data.u8(offset) != 0x55) { offset++; continue }
                if (data.size - offset < 4) break
                val size = data.u16(offset + 1) and 0x3FF
                if (size < 13 || crc(data, offset, offset + 3, 0x77, 0x8C) != data.u8(offset + 3)) {
                    offset++
                    continue
                }
                val end = offset + size
                if (end > data.size) break
                if (data.u16(end - 2) != crc(data, offset, end - 2, 0x3692, 0x8408)) {
                    offset++
                    continue
                }
                if (data.u8(offset + 9) == 0x5B && data.u8(offset + 10) == 3)
                    parse(data.copyOfRange(offset + 11, end - 2))
                offset = end
            }
            remaining = data.copyOfRange(offset, data.size)
        }

        private fun parse(payload: ByteArray) {
            if (payload.size < 4) return
            when (payload.u8(3)) {
                1 -> {
                    if (payload.size < 45) return
                    val length = payload.u8(44)
                    if (length == 0 || length > payload.size - 45) return
                    val name = payload.decodeToString(45, 45 + length).trim()
                    val firmware = (12 downTo 9).joinToString(".") { payload.u8(it).toString().padStart(2, '0') }
                    val serial = payload.decodeToString(13, 27).trim { it <= ' ' }
                    if (name.isBlank() || name.any(Char::isISOControl)) return
                    val reportedIdentity = Identity(name, firmware, serial)
                    if (identity != reportedIdentity) status = null
                    identity = reportedIdentity
                    transmitterModels = buildMap {
                        var offset = 45 + length
                        while (offset + 42 <= payload.size) {
                            val modelLength = payload.u8(offset + 41)
                            val end = offset + 42 + modelLength
                            if (end > payload.size) break
                            val slot = payload.transmitterSlot(offset)
                            if (payload.u8(offset) == 1 && slot != null && modelLength > 0) {
                                val model = payload.decodeToString(offset + 42, end).trim()
                                if (model.isNotEmpty() && model.none(Char::isISOControl)) put(slot, model)
                            }
                            offset = end
                        }
                    }
                }
                3 -> {
                    if (payload.size < 41) return
                    val slots = buildMap {
                        for (offset in 41..payload.size - 32 step 32) {
                            if (payload.u8(offset) != 2) continue
                            val slot = payload.transmitterSlot(offset) ?: continue
                            val model = transmitterModels[slot]
                            val flags = payload.u8(offset + 9)
                            val mini2s = model == "DJI Mic Mini 2S"
                            put(slot, TransmitterStatus(
                                lowCut = flags and 0x20 != 0,
                                model = model,
                                gainDb = payload[offset + 13].toInt().takeIf { mini2s },
                                recording = (flags and 0x10 != 0).takeIf { mini2s },
                                float32 = (flags and 0x08 != 0).takeIf { mini2s },
                            ))
                        }
                    }
                    transmitterModels = transmitterModels.filterKeys { it in slots }
                    status = Status(payload.u8(37) and 0x10 != 0, slots)
                }
            }
        }
    }

    fun clippingCommand(sequence: Int, enabled: Boolean): ByteArray = byteArrayOf(
        0x55, 22, 4, 0, 2, 0x5A, sequence.toByte(), (sequence ushr 8).toByte(),
        0x40, 0x5B, 1, 2, 0, 0, 0, 0, 0x1E, 0, 1, if (enabled) 1 else 0, 0, 0,
    ).apply {
        this[3] = crc(this, 0, 3, 0x77, 0x8C).toByte()
        val checksum = crc(this, 0, 20, 0x3692, 0x8408)
        this[20] = checksum.toByte()
        this[21] = (checksum ushr 8).toByte()
    }

    private fun ByteArray.u8(offset: Int) = this[offset].toInt() and 0xFF
    private fun ByteArray.transmitterSlot(offset: Int): Int? = when (u8(offset + 1)) {
        1 -> 1
        2 -> 2
        4 -> 3
        8 -> 4
        else -> null
    }
    private fun ByteArray.u16(offset: Int) = u8(offset) or (u8(offset + 1) shl 8)
    private fun crc(bytes: ByteArray, start: Int, end: Int, seed: Int, polynomial: Int): Int {
        var value = seed
        for (index in start until end) {
            value = value xor bytes.u8(index)
            repeat(8) { value = (value ushr 1) xor (if (value and 1 == 0) 0 else polynomial) }
        }
        return value
    }
}
