package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class CameraDetailsTest {
    private fun status(mode: Int = 1, resolution: Int = 16, fps: Int = 2, eis: Int = 3, heat: Int = 0): CameraStatus {
        val b = ByteArray(38); b[0]=mode.toByte(); b[1]=1; b[2]=resolution.toByte(); b[3]=fps.toByte(); b[4]=eis.toByte(); b[30]=heat.toByte()
        fun put(i: Int, v: Long) { repeat(4) { b[i+it]=(v shr (8*it)).toByte() } }
        put(15,123456); put(23,0x80000001L)
        return CameraStatus.parse(b)!!
    }
    @Test fun parsesDocumentedOffsetsAsUnsignedWithoutMixingCounts() {
        val s=status(); assertEquals(123456L,s.remainingCapacityMb); assertEquals(0x80000001L,s.remainingRecordingSeconds)
        assertEquals("4K 16:9",CameraDetails.resolution(s)); assertEquals("25 fps",CameraDetails.rate(s)); assertEquals("RS+",CameraDetails.stabilization(s))
    }
    @Test fun unknownCodesStayUnknown() {
        val s=status(resolution=254,fps=254,eis=254,heat=254)
        assertTrue(CameraDetails.resolution(s).contains("Unknown")); assertTrue(CameraDetails.rate(s).contains("Unknown"))
        assertTrue(CameraDetails.stabilization(s).contains("Unknown")); assertTrue(CameraDetails.temperature(s).contains("Unknown"))
    }
    @Test fun photoAndSlowMotionRatesAreNotMislabeledAsVideoFps() {
        val photo=status(mode=5,resolution=4,fps=1)
        assertEquals("Photo L",CameraDetails.resolution(photo)); assertEquals("Single photo",CameraDetails.rate(photo))
        assertEquals("5-photo burst",CameraDetails.rate(photo.copy(fpsCode=5)))
        assertFalse(CameraDetails.rate(status(mode=0,fps=4)).contains("fps"))
    }
    @Test fun staleAndSleepingDetailsAreNotPresentedAsLive() {
        assertTrue(CameraDetails.text(status(),false).contains("unavailable"))
        assertTrue(CameraDetails.text(status().copy(power=3),true).contains("unavailable"))
        assertTrue(CameraDetails.text(null,true).contains("unavailable"))
    }
    @Test fun countersDistinguishZeroAndUnknownSentinel() {
        val b=ByteArray(38); repeat(4){b[15+it]=0xFF.toByte(); b[23+it]=0xFF.toByte()}
        val s=CameraStatus.parse(b)!!; assertNull(s.remainingCapacityMb); assertNull(s.remainingRecordingSeconds)
        assertEquals("0m 00s",CameraDetails.duration(0)); assertEquals("Unknown",CameraDetails.duration(null))
        assertEquals("1h 01m 01s",CameraDetails.duration(3661))
    }
    @Test fun temperatureWarningsDescribeCameraSeverityWithoutInventingDegrees() {
        assertEquals("Normal",CameraDetails.temperature(status()))
        assertTrue(CameraDetails.temperature(status(heat=1)).contains("warning"))
        assertTrue(CameraDetails.temperature(status(heat=2)).contains("blocked"))
        assertTrue(CameraDetails.temperature(status(heat=3)).contains("shutting down"))
    }
    @Test fun malformedPacketsNeverProducePartialDetails() {
        for(size in 0..37) assertNull(CameraStatus.parse(ByteArray(size)))
    }
}
