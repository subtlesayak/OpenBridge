package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyGalleryInputFenceTest {
    private fun bytes(vararg values: Int)=ByteArray(values.size) {values[it].toByte()}
    @Test fun movieHeldBeforeHandoffCannotToggleUntilReleasedAndPressedAgain() {
        val decoder=SonyCommandDecoder();val fence=SonyGalleryInputFence()
        decoder.decode(bytes(1,0x0F),0)
        fence.beginPause(decoder.pressedKeys());decoder.reset();fence.finishPause()
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE,Edge.PRESS)))
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE,Edge.HOLD)))
        assertFalse(fence.allow(SonyEvent(SonyKey.MOVIE,Edge.RELEASE)))
        assertTrue(fence.allow(SonyEvent(SonyKey.MOVIE,Edge.PRESS)))
    }
    @Test fun pressDuringGalleryOrRestoreCannotReplayAfterReady() {
        val fence=SonyGalleryInputFence();fence.beginPause(emptySet())
        fence.observePaused(bytes(2,0x45,0x10),1);fence.observePaused(bytes(2,0x45,0x50),2)
        assertFalse(fence.allow(SonyEvent(SonyKey.TELE,Edge.PRESS,0x50)))
        fence.finishPause();assertFalse(fence.allow(SonyEvent(SonyKey.TELE,Edge.PRESS,0x50)))
        assertFalse(fence.allow(SonyEvent(SonyKey.TELE,Edge.RELEASE)))
        assertTrue(fence.allow(SonyEvent(SonyKey.TELE,Edge.PRESS,0x50)))
    }
    @Test fun releaseDuringPauseClearsOnlyItsKeyWithoutRequiringAnotherPress() {
        val fence=SonyGalleryInputFence();fence.beginPause(setOf(SonyKey.MOVIE,SonyKey.C1))
        fence.observePaused(bytes(1,0x0E),1);fence.finishPause()
        assertTrue(fence.allow(SonyEvent(SonyKey.MOVIE,Edge.PRESS)))
        assertFalse(fence.allow(SonyEvent(SonyKey.C1,Edge.PRESS)))
        assertTrue(fence.allow(SonyEvent(SonyKey.SHUTTER_FULL,Edge.PRESS)))
    }
    @Test fun malformedReleaseCannotClearHeldRockerAndStopResetsTheFence() {
        val fence=SonyGalleryInputFence();fence.beginPause(setOf(SonyKey.WIDE))
        fence.observePaused(bytes(2,0x46,0x10),1);fence.finishPause()
        assertFalse(fence.allow(SonyEvent(SonyKey.WIDE,Edge.PRESS,0x50)))
        fence.reset();assertTrue(fence.allow(SonyEvent(SonyKey.WIDE,Edge.PRESS,0x50)))
    }
    @Test fun ordinaryBridgeAndIdleReconnectHaveNoAdditionalPressPenalty() {
        val fence=SonyGalleryInputFence()
        for(key in listOf(SonyKey.MOVIE,SonyKey.C1,SonyKey.SHUTTER_FULL,SonyKey.TELE,SonyKey.WIDE)) {
            assertTrue(fence.allow(SonyEvent(key,Edge.PRESS)));assertTrue(fence.allow(SonyEvent(key,Edge.RELEASE)))
        }
    }
    @Test fun restoredCoordinatorCannotSendFromHeldMovieButNextReleasedPressCanRecord() {
        val writes=mutableListOf<DjiProtocol.Frame>();var now=100L
        val session=DjiSession(1,ByteArray(6),{now},{bytes,done -> writes+=DjiProtocol.decode(bytes)!!;done(true)},{},{})
        session.begin(true,1234);session.receive(DjiProtocol.Frame(2,7,0,0x19,DjiProtocol.connection(0xFF55,ByteArray(6),2,0)))
        val status=ByteArray(38);status[0]=1;status[1]=1
        session.receive(DjiProtocol.Frame(0,8,0x1D,2,status))
        val fence=SonyGalleryInputFence();val decoder=SonyCommandDecoder();val coordinator=BridgeCoordinator(session,{})
        fence.beginPause(setOf(SonyKey.MOVIE));decoder.reset();fence.finishPause()
        val before=writes.size
        fun dispatch(packet: ByteArray) { now+=100;decoder.decode(packet,now)?.let { if(fence.allow(it))coordinator.accept(it) } }
        dispatch(bytes(1,0x0F));dispatch(bytes(1,0x0F));assertEquals(before,writes.size)
        dispatch(bytes(1,0x0E));assertEquals(before,writes.size)
        dispatch(bytes(1,0x0F));assertEquals(before+1,writes.size)
        assertEquals(0x1D,writes.last().set);assertEquals(3,writes.last().id)
    }
}
