package app.gripbridge.mic

import org.junit.Assert.*
import org.junit.Test

class DjiMicUsbProtocolTest {
    @Test fun originalMic2CanBeIdentifiedWithoutEnablingSettingsWrites() {
        assertTrue(DjiMicUsbProtocol.isOriginalMic2Receiver(0x2CA3, 0xB00D))
        assertFalse(DjiMicUsbProtocol.isOriginalMic2Receiver(0x1234, 0xB00D))
        assertNull(DjiMicUsbProtocol.port(0x2CA3, 0xB00D))
    }

    private val identity = bytes("5546048b025a0000405b030000000100000000000807020153594e5448455449435f5258303100000000000000000000000000000000000c444a49204d6963204d696e69c410")
    private val enabled = bytes("55560467025a0000405b0300000003000000000000000000000000000000000000000000000000000000000000000000100000000204000000000000002000000000000000000000000000000000000000000000f0a9")
    private val disabled = bytes("55560467025a0000405b03000000030000000000000000000000000000000000000000000000000000000000000000000000000002040000000000000000000000000000000000000000000000000000000000008b8d")

    @Test fun onlySupportedDjiReceiverIdsSelectTheirControlInterface() {
        assertEquals(DjiMicUsbProtocol.Port(6, 0, 6), DjiMicUsbProtocol.port(0x2CA3, 0x4011))
        for (product in listOf(0x4015, 0x4115))
            assertEquals(DjiMicUsbProtocol.Port(4, 1, 4), DjiMicUsbProtocol.port(0x2CA3, product))
        assertNull(DjiMicUsbProtocol.port(0x2CA3, 0x4008))
        assertNull(DjiMicUsbProtocol.port(0x1234, 0x4011))
    }

    @Test fun readsSplitFramesAndRejectsCorruptionBeforeReadingFreshSetting() {
        val reader = DjiMicUsbProtocol.Reader()
        val corrupt = enabled.clone().apply { this[30] = 0x44 }
        val stream = byteArrayOf(0, 0x55, 0x01, 0x01, 0) + identity + corrupt
        stream.toList().chunked(7).forEach { reader.accept(it.toByteArray()) }
        assertEquals("DJI Mic Mini", reader.identity?.name)
        assertEquals("01.02.07.08", reader.identity?.firmware)
        assertNull(reader.status)
        reader.accept(enabled)
        assertEquals(DjiMicUsbProtocol.Status(true, mapOf(3 to DjiMicUsbProtocol.TransmitterStatus(true))), reader.status)
        reader.accept(disabled)
        assertEquals(DjiMicUsbProtocol.Status(false, mapOf(3 to DjiMicUsbProtocol.TransmitterStatus(false))), reader.status)
    }

    @Test fun clippingEnableMatchesReferenceCommand() {
        assertArrayEquals(bytes("551604fc025a0000405b0102000000001e000101bb8e"),
            DjiMicUsbProtocol.clippingCommand(0, true))
    }

    @Test fun readbackRequiresACompleteStatusFrameAfterTheWrite() {
        val reader = DjiMicUsbProtocol.Reader()
        reader.accept(identity + disabled + enabled.copyOfRange(0, 35))
        assertEquals(false, reader.status?.clippingControl)
        reader.beginReadback()
        reader.accept(enabled.copyOfRange(35, enabled.size))
        assertNotNull(reader.identity)
        assertNull(reader.status)
        reader.accept(enabled)
        assertEquals(true, reader.status?.clippingControl)
    }

    @Test fun detachDuringReadbackRejectsTheReturnedFrameAndStopsPolling() {
        val reader = DjiMicUsbProtocol.Reader()
        reader.accept(identity + disabled)
        reader.beginReadback()
        var attached = true
        var transfers = 0
        val result = readMicStatusUntil(
            reader, 3_000, now = { 0 }, isCurrent = { attached },
            transfer = { buffer, wait ->
                assertEquals(150, wait)
                transfers++
                enabled.copyInto(buffer)
                attached = false
                enabled.size
            },
            accept = { it.status.clippingControl },
        )
        assertNull(result)
        assertNull(reader.status)
        assertEquals(1, transfers)
    }

    @Test fun queuedWriteStopsWhenUsbAccessEndsEvenBeforeTheDetachCallback() {
        val parser = DjiMicUsbProtocol.Reader()
        parser.accept(identity)
        val receiver = checkNotNull(parser.identity)
        var available = true
        val result = exchangeMicStatus(
            DjiMicUsb.Change(receiver, enabled = true), deadline = 3_000L, now = { 0L },
            available = { available },
            read = { buffer, _ ->
                val before = identity + disabled
                before.copyInto(buffer)
                available = false
                before.size
            },
            write = { _, _ -> error("A detached receiver must not receive a setting write.") },
        )
        assertFalse(result.confirmed)
        assertFalse(result.unconfirmed)
        assertTrue(result.message.contains("connection changed"))
    }

    @Test fun settingWriteRequiresFreshReadbackFromAnAvailableReceiver() {
        val parser = DjiMicUsbProtocol.Reader()
        parser.accept(identity)
        val receiver = checkNotNull(parser.identity)
        for (detachAfterWrite in listOf(false, true)) {
            val frames = ArrayDeque(listOf(identity + disabled, enabled))
            var available = true
            var writes = 0
            val result = exchangeMicStatus(
                DjiMicUsb.Change(receiver, enabled = true), deadline = 3_000L, now = { 0L },
                available = { available },
                read = { buffer, _ -> frames.removeFirst().let { it.copyInto(buffer); it.size } },
                write = { request, _ ->
                    writes++
                    assertArrayEquals(DjiMicUsbProtocol.clippingCommand(0, true), request)
                    available = !detachAfterWrite
                    request.size
                },
            )
            assertEquals(1, writes)
            assertEquals(!detachAfterWrite, result.confirmed)
            assertEquals(detachAfterWrite, result.unconfirmed)
        }
    }

    @Test fun readbackStopsWhenUsbAccessEndsBeforeTheDetachCallback() {
        val parser = DjiMicUsbProtocol.Reader()
        parser.accept(identity)
        val receiver = checkNotNull(parser.identity)
        var available = true
        var reads = 0
        var writes = 0
        val result = exchangeMicStatus(
            DjiMicUsb.Change(receiver, enabled = true), deadline = 3_000L, now = { 0L },
            available = { available },
            read = { buffer, _ ->
                val frame = when (++reads) {
                    1 -> identity + disabled
                    2 -> {
                        available = false
                        enabled.copyOfRange(0, 35)
                    }
                    else -> error("Readback must stop as soon as USB access ends.")
                }
                frame.copyInto(buffer)
                frame.size
            },
            write = { request, _ ->
                writes++
                request.size
            },
        )
        assertEquals(2, reads)
        assertEquals(1, writes)
        assertFalse(result.confirmed)
        assertTrue(result.unconfirmed)
        assertTrue(result.message.contains("connection changed after sending"))
    }

    @Test fun readbackRejectsAFrameReturnedAfterTheRequestDeadline() {
        val reader = DjiMicUsbProtocol.Reader()
        reader.accept(identity)
        var elapsed = 0L
        val result = readMicStatusUntil(
            reader, 75, now = { elapsed }, isCurrent = { true },
            transfer = { buffer, wait ->
                assertEquals(75, wait)
                enabled.copyInto(buffer)
                elapsed += wait
                enabled.size
            },
            accept = { it.status.clippingControl },
        )
        assertNull(result)
        assertNull(reader.status)
    }

    @Test fun mini2sStatusRequiresTheTransmitterIdentityAndClearsAfterDetach() {
        val mini2sIdentity = bytes("557f0414025a0000405b030000000100000000000807020153594e5448455449435f5258303100000000000000000000000000000000000c444a49204d6963204d696e6901040000000000000000000000000000000000000000000000000000000000000000000000000000000f444a49204d6963204d696e69203253b46e")
        val mini2sStatus = bytes("55560467025a0000405b03000000030000000000000000000000000000000000000000000000000000000000000000001000000002040000000000000038000000fa0000000000000000000000000000000000003e0b")
        val noTransmitter = bytes("5536043d025a0000405b0300000003000000000000000000000000000000000000000000000000000000000000000000100000007621")
        val reader = DjiMicUsbProtocol.Reader()
        reader.accept(identity + mini2sStatus)
        assertEquals(DjiMicUsbProtocol.TransmitterStatus(true), reader.status?.transmitters?.get(3))

        reader.accept(mini2sIdentity + mini2sStatus)
        assertEquals(DjiMicUsbProtocol.TransmitterStatus(true, "DJI Mic Mini 2S", -6, true, true),
            reader.status?.transmitters?.get(3))

        reader.accept(noTransmitter + mini2sStatus)
        assertEquals(DjiMicUsbProtocol.TransmitterStatus(true), reader.status?.transmitters?.get(3))
    }

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
