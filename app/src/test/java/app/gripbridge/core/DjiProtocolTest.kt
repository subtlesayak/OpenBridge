package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class DjiProtocolTest {
    @Test fun officialConnectionVectorsVerifyAndReencode() {
        val vectors = javaClass.getResourceAsStream("/dji_connection_vectors.txt")!!.bufferedReader().readLines()
        assertEquals(10,vectors.size)
        vectors.forEach { raw ->
            val bytes = hexBytes(raw)
            val f = DjiProtocol.decode(bytes)
            assertNotNull(raw,f); assertArrayEquals(bytes,DjiProtocol.encode(f!!))
            assertEquals(0,f.set); assertEquals(0x19,f.id); assertEquals(33,f.payload.size)
        }
    }
    @Test fun officialModeFrameChecksBothCrcs() {
        val bytes = hexBytes("AA1B000100000000050057EE1D04000033FF0A01473936F4FAE1D0")
        val f = DjiProtocol.decode(bytes)!!
        assertEquals(5,f.sequence); assertEquals(0x1D,f.set); assertEquals(4,f.id)
        assertArrayEquals(bytes,DjiProtocol.encode(f))
    }
    @Test fun allSingleByteCorruptionsRejected() {
        val bytes = DjiProtocol.encode(DjiProtocol.Frame(2,2,0x1D,3,DjiProtocol.record(0xFF55,true)))
        bytes.indices.forEach { i -> val b = bytes.copyOf(); b[i] = (b[i].toInt() xor 1).toByte(); assertNull("offset $i",DjiProtocol.decode(b)) }
    }
    @Test fun chunkingNoiseConcatenationAndCrcFailureResync() {
        val bytes = DjiProtocol.encode(DjiProtocol.Frame(2,9,0x1D,3,DjiProtocol.record(0xFF55,true)))
        for (split in 1 until bytes.size) {
            val framer = DjiFramer()
            assertTrue(framer.accept(bytes.copyOfRange(0,split)).isEmpty())
            assertEquals(1,framer.accept(bytes.copyOfRange(split,bytes.size)).size)
        }
        val corrupt = bytes.copyOf().also { it[14] = 99 }
        assertEquals(2,DjiFramer().accept(byteArrayOf(1,2,3)+corrupt+bytes+bytes).size)
    }
    @Test fun falseLengthHeaderDoesNotBlockNextFrame() {
        val good = DjiProtocol.encode(DjiProtocol.Frame(0,7,0,0,byteArrayOf()))
        val wrong = good.copyOf().also { it[1] = 0xFF.toByte(); it[2] = 3 }
        assertEquals(1,DjiFramer().accept(wrong+good).size)
        assertEquals(0,DjiFramer().accept(ByteArray(20000)).size)
    }
    @Test fun payloadSofBytesAndEmbeddedValidFramesNeverResynchronizeBeforeOuterFrameEnds() {
        val inner = DjiProtocol.encode(DjiProtocol.Frame(0,99,0,0,byteArrayOf(0xAA.toByte())))
        val payload = ByteArray(600) { 0xAA.toByte() }.also { inner.copyInto(it,97) }
        val outer = DjiProtocol.encode(DjiProtocol.Frame(0,7,0x1D,6,payload))
        for(split in 12 until outer.size) {
            val errors = mutableListOf<String>(); val framer = DjiFramer(errors::add)
            assertTrue("split $split",framer.accept(outer.copyOfRange(0,split)).isEmpty())
            val frames = framer.accept(outer.copyOfRange(split,outer.size)+inner)
            assertEquals(listOf(7,99),frames.map { it.sequence })
            assertArrayEquals(payload,frames.first().payload)
            assertTrue("split $split errors=$errors",errors.isEmpty())
        }
    }
    @Test fun damagedHeaderAndFrameRecoverAcrossArbitraryNotificationBoundaries() {
        val good = DjiProtocol.encode(DjiProtocol.Frame(0,42,0x1D,6,byteArrayOf(1,2,3)))
        val badHeader = good.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        val badPayload = good.copyOf().also { it[14] = 42 }
        val stream = badHeader+badPayload+good+good
        for(chunkSize in 1..stream.size) {
            val errors = mutableListOf<String>(); val framer = DjiFramer(errors::add)
            val frames = stream.asList().chunked(chunkSize).flatMap { framer.accept(it.toByteArray()) }
            assertEquals(listOf(42,42),frames.map { it.sequence })
            assertEquals(2,errors.size)
        }
    }
    @Test fun encryptedOrNewVersionFramesRejected() {
        val bytes = DjiProtocol.encode(DjiProtocol.Frame(0,0,0,0,byteArrayOf()))
        bytes[4] = 0x20
        DjiProtocol.put(bytes,10,DjiProtocol.crc(bytes,10,16),2)
        DjiProtocol.put(bytes,bytes.size-4,DjiProtocol.crc(bytes,bytes.size-4,32),4)
        assertNull(DjiProtocol.decode(bytes))
    }
    @Test fun payloadLayoutUsesCameraDeviceIdAndExplicitOperation() {
        val start = DjiProtocol.record(0xFF55,true); val stop = DjiProtocol.record(0xFF55,false)
        assertEquals(9,start.size); assertEquals(0xFF55L,DjiProtocol.u32(start,0))
        assertEquals(0,start[4].toInt()); assertEquals(1,stop[4].toInt())
        val auth = DjiProtocol.connection(0x12345678,byteArrayOf(1,2,3,4,5,6),1,1234)
        assertEquals(33,auth.size); assertEquals(1,auth[26].toInt()); assertEquals(1234,DjiProtocol.u16(auth,27))
    }
    @Test fun statusRequiresFullPayloadAndDoesNotInventIdle() {
        assertNull(CameraStatus.parse(ByteArray(37)))
        val b = ByteArray(38); b[0] = 1; b[1] = 3; b[37] = 85
        assertEquals(Recording.RECORDING,CameraStatus.parse(b)!!.recording)
        b[1] = 1; assertEquals(Recording.IDLE,CameraStatus.parse(b)!!.recording)
        b[1] = 5; assertEquals(Recording.UNKNOWN,CameraStatus.parse(b)!!.recording)
        b[1] = 1; b[0] = 0x1A; assertEquals(Recording.UNKNOWN,CameraStatus.parse(b)!!.recording)
        b[0] = 1; b[28] = 3; assertEquals(Recording.UNKNOWN,CameraStatus.parse(b)!!.recording)
    }
}
