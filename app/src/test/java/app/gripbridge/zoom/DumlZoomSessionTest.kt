package app.gripbridge.zoom

import app.gripbridge.gallery.protocol.*
import org.junit.Assert.*
import org.junit.Test

class DumlZoomSessionTest {
    private class Rig(model: Int=0xFF55) {
        var time=1000L
        var autoComplete=true
        var writable=true
        data class Write(val frame: DumlFrame,val done: (Boolean)->Unit)
        val writes=mutableListOf<Write>()
        val identity=GalleryIdentity.load(object: GalleryIdentity.Store {
            override fun read()="0123456789abcdef0123456789abcdef"
            override fun save(value: String)=true
        })
        val session=DumlZoomSession(model,identity,{time},{frame,done ->
            writes.add(Write(DumlFrame.decode(frame.encode())!!,done))
            if(writable && autoComplete) done(true)
            writable
        })
        fun advance(ms: Long) { time+=ms;session.tick() }
        fun last(set: Int,id: Int)=writes.last { it.frame.commandSet==set && it.frame.commandId==id }
        fun reply(w: Write,bytes: ByteArray=byteArrayOf(0)) = session.accept(DumlFrame(
            w.frame.receiver,w.frame.sender,w.frame.sequence,0xC0,w.frame.commandSet,w.frame.commandId,bytes))
        fun begin() { session.start(true);advance(120) }
        fun auth() { begin();reply(last(7,0x45),byteArrayOf(0,1)) }
        fun state(mode: Int=1,flags: Long=0) = DumlFrame(1,2,0x20,0,2,0x80,ByteArray(13).also {
            repeat(4) { i -> it[i]=(flags ushr(i*8)).toByte() };it[4]=mode.toByte()
        })
        fun zoom(value: Int=100) = DumlFrame(1,2,0x21,0,2,0x81,ByteArray(91).also {
            it[89]=value.toByte();it[90]=(value ushr 8).toByte()
        })
        fun status(value: Int=100) { session.accept(state());session.accept(zoom(value)) }
        fun ready() { auth();status();assertTrue(session.canZoom) }
        fun command()=last(2,0x34)
    }
    @Test fun requiresPerSessionExplicitOptIn() {
        val r=Rig();r.session.start();assertTrue(r.writes.isEmpty());assertFalse(r.session.canZoom)
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
    }
    @Test fun unsupportedAndUnknownModelsCannotEvenBeginPairing() {
        for(model in listOf(0,0xFF33,0xFF44,0xFF66,0x28)) {
            val r=Rig(model);r.session.start(true)
            assertTrue(r.writes.isEmpty());assertFalse(r.session.setZoomHundredths(150))
        }
    }
    @Test fun setupWaitsForActualWriteAndSettleAndNeverStartsWifiOrPlayback() {
        val r=Rig();r.autoComplete=false;r.session.start(true)
        r.advance(1000);assertEquals(1,r.writes.size)
        r.writes[0].done(true);r.advance(119);assertEquals(1,r.writes.size)
        r.advance(1);val pair=r.last(7,0x45)
        assertArrayEquals(GalleryCommands.pairing(r.identity).payload,pair.frame.payload)
        pair.done(true);r.reply(pair,byteArrayOf(0,1));r.status();r.advance(1000)
        assertTrue(r.writes.none { it.frame.commandSet==0x53 || it.frame.commandId in setOf(7,0x0E,0x0C) })
    }
    @Test fun queueReceiptAndRsdkEntryModelDoNotAuthorizeDumlZoom() {
        val r=Rig();r.begin();r.status();assertFalse(r.session.canZoom)
        assertFalse(r.session.setZoomHundredths(150));assertTrue(r.writes.none { it.frame.commandSet==2 })
    }
    @Test fun pairingReplyMustMatchSenderReceiverFlagsSequenceAndExactPayload() {
        for(kind in 0..4) {
            val r=Rig();r.begin();val p=r.last(7,0x45).frame
            r.session.accept(DumlFrame(if(kind==0) 1 else 7,if(kind==1) 3 else 2,
                if(kind==2) p.sequence+1 else p.sequence,if(kind==3) 0x40 else 0xC0,7,0x45,
                if(kind==4) byteArrayOf(0,1,0) else byteArrayOf(0,1)))
            r.status();assertFalse(r.session.canZoom)
        }
    }
    @Test fun earlyPairReplyWaitsForThePairWriteCompletion() {
        val r=Rig();r.session.start(true);r.autoComplete=false;r.advance(120)
        val pair=r.last(7,0x45);r.reply(pair,byteArrayOf(0,1));r.status();assertFalse(r.session.canZoom)
        pair.done(true);r.status();assertTrue(r.session.canZoom)
    }
    @Test fun expiredApprovalCannotAuthorizeEvenBeforeTheNextTick() {
        val r=Rig();r.begin();val pair=r.last(7,0x45)
        r.time+=8000;r.reply(pair,byteArrayOf(0,1));r.status()
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase);assertFalse(r.session.canZoom)
    }
    @Test fun enqueueFailureCannotEnableOrReplayZoom() {
        val r=Rig();r.ready();r.writable=false;r.session.setZoomHundredths(150)
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
        val n=r.writes.size;r.writable=true;r.advance(1000);r.status(150)
        assertEquals(n,r.writes.size);assertFalse(r.session.canZoom)
    }
    @Test fun cameraApprovalIsAcknowledgedAndAuthorizationWaitsForAckWriteCompletion() {
        val r=Rig();r.begin();r.reply(r.last(7,0x45),byteArrayOf(0,2))
        assertEquals(DumlZoomSession.Phase.CAMERA_APPROVAL,r.session.phase)
        r.autoComplete=false;r.session.accept(DumlFrame(7,2,42,0x40,7,0x46,byteArrayOf(1)))
        val ack=r.last(7,0x46);assertEquals(0xC0,ack.frame.flags)
        r.status();assertFalse(r.session.canZoom);ack.done(true);r.status();assertTrue(r.session.canZoom)
    }
    @Test fun unsolicitedApprovalBeforePairWriteDoesNotAuthorize() {
        val r=Rig();r.session.start(true)
        r.session.accept(DumlFrame(7,2,42,0x40,7,0x46,byteArrayOf(1)))
        r.status();assertFalse(r.session.canZoom)
    }
    @Test fun repeatedApprovalIsAcknowledgedWithoutDiscardingCurrentTelemetry() {
        val r=Rig();r.ready()
        r.session.accept(DumlFrame(7,2,42,0x40,7,0x46,byteArrayOf(1)))
        assertEquals(0xC0,r.last(7,0x46).frame.flags)
        assertTrue(r.session.canZoom);assertEquals(100,r.session.zoomHundredths)
    }
    @Test fun preauthorizationTelemetryIsDiscardedAndBothStreamsAreRequired() {
        val r=Rig();r.begin();r.status();r.reply(r.last(7,0x45),byteArrayOf(0,1))
        assertFalse(r.session.canZoom);r.session.accept(r.zoom());assertFalse(r.session.canZoom)
        r.session.accept(r.state());assertTrue(r.session.canZoom)
    }
    @Test fun missingTelemetryTimesOutWithoutAnyZoomCommand() {
        val r=Rig();r.auth();r.advance(10000)
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
        assertTrue(r.writes.none { it.frame.commandSet==2 })
    }
    @Test fun onlyIdleVideoOutsidePlaybackCanZoom() {
        for(frame in listOf(Rig().state(mode=0),Rig().state(flags=0x40),Rig().state(flags=0x80),
            Rig().state(flags=0xC0),Rig().state(flags=0x40000000))) {
            val r=Rig();r.auth();r.session.accept(frame);r.session.accept(r.zoom())
            assertFalse(r.session.setZoomHundredths(150))
        }
    }
    @Test fun staleFutureAndMissingStatusNeverEnablesZoom() {
        val r=Rig();r.ready();r.time+=3001;assertFalse(r.session.canZoom);assertNull(r.session.zoomHundredths)
        r.status();assertTrue(r.session.canZoom);r.time-=1;assertFalse(r.session.canZoom)
    }
    @Test fun wrongRoutesEncryptedFramesAcksAndShortCapturePayloadsAreNotTelemetry() {
        val r=Rig();r.auth();r.session.accept(r.state())
        val good=r.zoom(150)
        for(frame in listOf(DumlFrame(7,2,1,0,2,0x81,good.payload),DumlFrame(1,3,1,0,2,0x81,good.payload),
            DumlFrame(1,2,1,0xC0,2,0x81,good.payload),DumlFrame(1,2,1,3,2,0x81,good.payload),
            DumlFrame(1,2,1,0,2,0x81,ByteArray(90)))) r.session.accept(frame)
        assertFalse(r.session.canZoom)
    }
    @Test fun zeroSentinelAndOutOfExperimentRangeZoomFailClosed() {
        for(value in listOf(0,99,201,1000,65535)) {
            val r=Rig();r.auth();r.session.accept(r.state());r.session.accept(r.zoom(value))
            assertFalse(r.session.canZoom);assertNull(r.session.zoomHundredths)
        }
    }
    @Test fun unsupportedStatusAfterLongReadySessionGetsANewBoundedRecoveryWindow() {
        val r=Rig();r.ready()
        repeat(12) { r.time+=1000;r.status() }
        r.session.accept(r.zoom(0));assertEquals(DumlZoomSession.Phase.WAITING_STATUS,r.session.phase)
        r.session.accept(r.zoom(100));assertEquals(DumlZoomSession.Phase.READY,r.session.phase)
        assertTrue(r.session.canZoom);assertTrue(r.writes.none { it.frame.commandSet==2 && it.frame.commandId==0x34 })
    }
    @Test fun repeatedUnsupportedStatusCannotExtendRecoveryForever() {
        val r=Rig();r.ready();repeat(12) { r.time+=1000;r.status() }
        r.session.accept(r.zoom(0))
        repeat(9) { r.time+=1000;r.session.accept(r.state());r.session.accept(r.zoom(0)) }
        r.time+=1000;r.session.tick()
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
    }
    @Test fun zoomBuilderMatchesNativePayloadAndSeparateDumlFraming() {
        val r=Rig();r.ready();assertTrue(r.session.setZoomHundredths(150))
        val f=r.command().frame
        assertEquals(2,f.sender);assertEquals(1,f.receiver);assertEquals(0x40,f.flags)
        assertEquals(2,f.commandSet);assertEquals(0x34,f.commandId)
        assertArrayEquals(byteArrayOf(9,0,0,0x96.toByte(),0),f.payload)
        assertEquals(0x55,f.encode()[0].toInt());assertNotNull(DumlFrame.decode(f.encode()))
        assertArrayEquals(byteArrayOf(9,0,0,0xC8.toByte(),0),DumlZoomSession.payload(200))
    }
    @Test fun rejectsOutOfRangeDuplicateAndConcurrentRequests() {
        val r=Rig();r.ready();val n=r.writes.size
        for(target in listOf(-1,0,99,201,65535,100)) assertFalse(r.session.setZoomHundredths(target))
        assertEquals(n,r.writes.size);assertTrue(r.session.setZoomHundredths(150))
        assertFalse(r.session.setZoomHundredths(160));assertEquals(n+1,r.writes.size)
    }
    @Test fun ackAloneCannotConfirm() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150);r.reply(r.command())
        assertTrue(r.session.busy);assertEquals(DumlZoomSession.Phase.CONFIRMING,r.session.phase)
    }
    @Test fun telemetryAloneCannotConfirm() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150);r.session.accept(r.zoom(150));assertTrue(r.session.busy)
    }
    @Test fun queuedOrPrewriteTelemetryCannotConfirmEvenWithMatchingAck() {
        val r=Rig();r.ready();r.autoComplete=false;r.session.setZoomHundredths(150)
        val w=r.command();r.session.accept(r.zoom(150));r.reply(w);assertTrue(r.session.busy)
        w.done(true);assertTrue(r.session.busy);r.session.accept(r.zoom(150))
        assertFalse(r.session.busy);assertTrue(r.session.result.contains("confirmed"))
    }
    @Test fun unrelatedAckCannotConfirm() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150);r.session.accept(r.zoom(150))
        val w=r.command().frame
        for(f in listOf(DumlFrame(7,2,w.sequence,0xC0,2,0x34,byteArrayOf(0)),
            DumlFrame(1,2,w.sequence+1,0xC0,2,0x34,byteArrayOf(0)),
            DumlFrame(1,2,w.sequence,0xC0,2,0x10,byteArrayOf(0)))) r.session.accept(f)
        assertTrue(r.session.busy);r.reply(r.command());assertFalse(r.session.busy)
    }
    @Test fun matchingAckAndPostwriteStatusConfirmInEitherOrder() {
        for(ackFirst in listOf(true,false)) {
            val r=Rig();r.ready();r.session.setZoomHundredths(150)
            if(ackFirst) r.reply(r.command()) else r.session.accept(r.zoom(150))
            if(ackFirst) r.session.accept(r.zoom(150)) else r.reply(r.command())
            assertEquals(DumlZoomSession.Phase.READY,r.session.phase);assertEquals(150,r.session.zoomHundredths)
            assertTrue(r.session.result.contains("confirmed"))
        }
    }
    @Test fun rejectedOrMalformedAckClosesInsteadOfOptimisticallyUpdating() {
        for(bytes in listOf(byteArrayOf(1),byteArrayOf(),byteArrayOf(0,0))) {
            val r=Rig();r.ready();r.session.setZoomHundredths(150);r.reply(r.command(),bytes)
            assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase);assertNull(r.session.zoomHundredths)
        }
    }
    @Test fun laterDifferentTelemetryInvalidatesAnEarlierMatchingObservation() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150)
        r.session.accept(r.zoom(150));r.session.accept(r.zoom(140));r.reply(r.command())
        assertTrue(r.session.busy);assertFalse(r.session.result.contains("confirmed"))
        r.session.accept(r.zoom(150));assertFalse(r.session.busy)
    }
    @Test fun timeoutAndLatePacketsCannotConfirmOrReplay() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150);val w=r.command()
        r.time+=6000;r.status(150);r.reply(w)
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
        val n=r.writes.size;r.advance(10000);assertEquals(n,r.writes.size)
    }
    @Test fun recordingOrPlaybackDuringPendingCommandInvalidatesOutcome() {
        val r=Rig();r.ready();r.session.setZoomHundredths(150);r.session.accept(r.state(flags=0x40))
        assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase);assertFalse(r.session.canZoom)
    }
    @Test fun writeFailureClosesAndOldCallbackCannotAuthorizeNewSession() {
        val r=Rig();r.ready();r.autoComplete=false;r.session.setZoomHundredths(150);val w=r.command()
        w.done(false);assertEquals(DumlZoomSession.Phase.FAILED,r.session.phase)
        w.done(true);r.status(150);r.reply(w);assertFalse(r.session.canZoom)
    }
    @Test fun closeDropsPendingAndAllLaterCallbacksWithoutReplay() {
        val r=Rig();r.ready();r.autoComplete=false;r.session.setZoomHundredths(150);val w=r.command()
        r.session.close();val n=r.writes.size;w.done(true);r.reply(w);r.status(150);r.advance(10000)
        assertEquals(n,r.writes.size);assertEquals(DumlZoomSession.Phase.CLOSED,r.session.phase)
        assertFalse(r.session.canZoom);assertNull(r.session.zoomHundredths)
    }
}
