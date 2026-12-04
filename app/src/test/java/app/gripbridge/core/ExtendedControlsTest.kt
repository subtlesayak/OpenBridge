package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class ExtendedControlsTest {
    private class Rig {
        var time = 100L
        var writeSucceeds = true
        val sent = mutableListOf<DjiProtocol.Frame>()
        val messages = mutableListOf<String>()
        val session = DjiSession(0x12345678,ByteArray(6),{time},{ bytes,done -> sent += DjiProtocol.decode(bytes)!!; done(writeSucceeds) },messages::add,{})
        init {
            session.begin(true,1234)
            session.receive(DjiProtocol.Frame(2,7,0,0x19,DjiProtocol.connection(0xFF55,ByteArray(6),2,0)))
        }
        fun status(mode: Int = 1, state: Int = 1, power: Int = 0) {
            val bytes = ByteArray(38)
            bytes[0] = mode.toByte(); bytes[1] = state.toByte(); bytes[28] = power.toByte(); bytes[29] = mode.toByte()
            session.receive(DjiProtocol.Frame(0,8,0x1D,2,bytes))
        }
        fun keyAck(sequence: Int = sent.last().sequence, result: Int = 0) = session.receive(DjiProtocol.Frame(0x20,sequence,0,0x11,byteArrayOf(result.toByte())))
    }
    @Test fun qsUsesDocumentedKeyEventAndRequiresMatchingAck() {
        val r = Rig(); r.status(); r.session.nextMode()
        val f = r.sent.last()
        assertEquals(0,f.set); assertEquals(0x11,f.id); assertEquals(2,f.type)
        assertArrayEquals(byteArrayOf(2,1,0,0),f.payload)
        assertTrue(r.session.busy)
        r.keyAck(f.sequence+1); assertTrue(r.session.busy)
        r.keyAck(f.sequence); assertFalse(r.session.busy)
        assertTrue(r.session.lastCommand.contains("acknowledged QS"))
        assertFalse(r.session.lastCommand.contains("confirmed"))
    }
    @Test fun shutterCannotAccidentallyToggleRecordingInVideoMode() {
        val r = Rig(); r.status(); val before = r.sent.size
        r.session.capturePhoto()
        assertEquals(before,r.sent.size); assertTrue(r.session.lastCommand.contains("Photo mode"))
    }
    @Test fun photoModeShutterUsesRecordKeySingleEvent() {
        val r = Rig(); r.status(5); r.session.capturePhoto()
        assertArrayEquals(byteArrayOf(1,1,0,0),r.sent.last().payload)
        r.keyAck(); assertFalse(r.session.busy)
        assertEquals(Recording.UNKNOWN,r.session.recording)
        assertTrue(r.session.lastCommand.contains("verify mode/photo result"))
    }
    @Test fun busySleepingAndStaleStateRejectKeyCommands() {
        val r = Rig(); val initial = r.sent.size
        r.session.nextMode(); assertEquals(initial,r.sent.size)
        r.status(5,3); r.session.capturePhoto(); assertEquals(initial,r.sent.size)
        r.status(5,1,3); r.session.capturePhoto(); assertEquals(initial,r.sent.size)
        r.status(5); r.time += 3001; r.session.capturePhoto(); assertEquals(initial,r.sent.size)
    }
    @Test fun keyCommandTimeoutNeverReplays() {
        val r = Rig(); r.status(); r.session.nextMode(); val before = r.sent.size
        r.time += 6001; r.session.tick()
        assertFalse(r.session.busy); assertEquals(before,r.sent.size)
        assertTrue(r.session.lastCommand.contains("outcome unknown"))
    }
    @Test fun pendingKeyPreventsRecordingAndAdditionalKey() {
        val r = Rig(); r.status(); r.session.nextMode(); val before = r.sent.size
        r.session.record(true); r.session.nextMode()
        assertEquals(before,r.sent.size)
        r.session.disconnect(); assertFalse(r.session.busy)
    }
    @Test fun keyRejectionAndWriteFailureDoNotClaimPhoto() {
        val r = Rig(); r.status(5); r.session.capturePhoto(); r.keyAck(result=2)
        assertTrue(r.session.lastCommand.contains("rejected")); assertFalse(r.session.busy)
        r.writeSucceeds = false; r.session.capturePhoto()
        assertTrue(r.session.lastCommand.contains("write failed")); assertFalse(r.session.busy)
    }
    @Test fun extendedControlsRequireOptInAndIgnoreHalfPressHoldRelease() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.C1,Edge.PRESS)); assertEquals(before,r.sent.size)
        c.extendedControls = true
        c.accept(SonyEvent(SonyKey.SHUTTER_HALF,Edge.PRESS))
        c.accept(SonyEvent(SonyKey.C1,Edge.HOLD)); c.accept(SonyEvent(SonyKey.C1,Edge.RELEASE))
        assertEquals(before,r.sent.size)
        c.accept(SonyEvent(SonyKey.C1,Edge.PRESS)); assertEquals(before+1,r.sent.size)
    }
    @Test fun fullShutterMappingWorksOnlyInPhotoMode() {
        val r = Rig(); r.status(5); val c = BridgeCoordinator(r.session,r.messages::add)
        c.extendedControls = true; c.accept(SonyEvent(SonyKey.SHUTTER_FULL,Edge.PRESS))
        assertArrayEquals(byteArrayOf(1,1,0,0),r.sent.last().payload)
    }
    @Test fun zoomMappingUsesSupportedActionOnlyOncePerPress() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        c.setMapping(SonyKey.TELE,MappingAction.START_RECORDING)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.TELE,Edge.PRESS,16))
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,80))
        c.accept(SonyEvent(SonyKey.TELE,Edge.RELEASE))
        assertEquals(before+1,r.sent.size); assertEquals(3,r.sent.last().id)
    }
    @Test fun pairingSuspendsAllMappedActions() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        c.extendedControls = true; c.setMapping(SonyKey.WIDE,MappingAction.NEXT_MODE)
        c.beginSonyPairing(); val before = r.sent.size
        c.accept(SonyEvent(SonyKey.C1,Edge.PRESS)); c.accept(SonyEvent(SonyKey.WIDE,Edge.PRESS))
        assertEquals(before,r.sent.size)
    }
    @Test fun cameraFocusDirectionsAreUnassignedByDefaultAndIgnoreHoldAndRelease() {
        val r = Rig()
        r.status(5)
        val c = BridgeCoordinator(r.session, r.messages::add)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.FOCUS_FAR, Edge.PRESS, 32))
        c.accept(SonyEvent(SonyKey.FOCUS_NEAR, Edge.PRESS, 32))
        assertEquals(before, r.sent.size)

        c.setMapping(SonyKey.FOCUS_NEAR, MappingAction.CAPTURE_PHOTO)
        c.accept(SonyEvent(SonyKey.FOCUS_FAR, Edge.PRESS, 32))
        assertEquals(before, r.sent.size)
        c.accept(SonyEvent(SonyKey.FOCUS_NEAR, Edge.PRESS, 32))
        c.accept(SonyEvent(SonyKey.FOCUS_NEAR, Edge.HOLD, 32))
        c.accept(SonyEvent(SonyKey.FOCUS_NEAR, Edge.RELEASE))
        assertEquals(before + 1, r.sent.size)
        assertArrayEquals(byteArrayOf(1, 1, 0, 0), r.sent.last().payload)
    }
    @Test fun lightZoomPressDoesNothingUntilFirmStageAndNeverRepeats() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        c.setMapping(SonyKey.TELE,MappingAction.START_RECORDING)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.TELE,Edge.PRESS,0x10))
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x10))
        assertEquals(before,r.sent.size)
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x50))
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x50))
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x10))
        assertEquals(before+1,r.sent.size)
    }
    @Test fun releaseBeforeFirmStageDoesNotSendStop() {
        val r = Rig(); r.status(state=3); val c = BridgeCoordinator(r.session,r.messages::add)
        c.setMapping(SonyKey.WIDE,MappingAction.STOP_RECORDING)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.WIDE,Edge.PRESS,0x10))
        c.accept(SonyEvent(SonyKey.WIDE,Edge.RELEASE))
        assertEquals(before,r.sent.size)
        c.accept(SonyEvent(SonyKey.WIDE,Edge.PRESS,0x50))
        assertEquals(before+1,r.sent.size)
    }
    @Test fun lightStageCanBeExplicitlyEnabled() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        c.zoomThreshold = 0; c.setMapping(SonyKey.TELE,MappingAction.START_RECORDING)
        val before = r.sent.size
        c.accept(SonyEvent(SonyKey.TELE,Edge.PRESS,0x10))
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x50))
        assertEquals(before+1,r.sent.size)
    }
    @Test fun heldZoomFromPairingOrDisconnectedSessionCannotFire() {
        val r = Rig(); r.status(); val c = BridgeCoordinator(r.session,r.messages::add)
        c.setMapping(SonyKey.TELE,MappingAction.START_RECORDING)
        c.beginSonyPairing(); c.accept(SonyEvent(SonyKey.TELE,Edge.PRESS,0x10))
        c.finishSonyPairing(); val before = r.sent.size
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x50)); assertEquals(before,r.sent.size)
        c.accept(SonyEvent(SonyKey.TELE,Edge.PRESS,0x10)); c.resetInput()
        c.accept(SonyEvent(SonyKey.TELE,Edge.HOLD,0x50)); assertEquals(before,r.sent.size)
    }
}
